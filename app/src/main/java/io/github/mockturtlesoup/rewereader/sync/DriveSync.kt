package io.github.mockturtlesoup.rewereader.sync

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import io.github.mockturtlesoup.rewereader.core.sync.LocalBook
import io.github.mockturtlesoup.rewereader.core.sync.Position
import io.github.mockturtlesoup.rewereader.core.sync.ProgressDecision
import io.github.mockturtlesoup.rewereader.core.sync.ProgressMerge
import io.github.mockturtlesoup.rewereader.core.sync.RemoteBook
import io.github.mockturtlesoup.rewereader.core.sync.SyncPlanner
import io.github.mockturtlesoup.rewereader.data.BookEntry
import io.github.mockturtlesoup.rewereader.data.Library
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class SyncState(
    val enabled: Boolean = false,
    val email: String? = null,
    val running: Boolean = false,
    val lastSync: Long = 0,
    /** Shown in the library; null when all is well. */
    val problem: String? = null,
    /** Access was lost (revoked, or Google asks again): the user must tap "Sign in" once more. */
    val needsSignIn: Boolean = false,
)

/** Outcome of asking Google for Drive access. */
sealed interface AuthStep {
    data object Granted : AuthStep
    /** The user must confirm in Google's own screen: launch this, then pass the result to [DriveSync.finishSignIn]. */
    data class NeedsUser(val intent: PendingIntent) : AuthStep
    data class Failed(val message: String) : AuthStep
}

/**
 * Keeps the library in a "REWE reader" folder in the user's Google Drive and the reading position of each book
 * in that book file's private app properties. Each user signs in with their own Google account.
 */
class DriveSync(private val context: Context, private val library: Library) {
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val libraryLock = Mutex()
    private val pushJobs = mutableMapOf<String, Job>()
    private val auth = Identity.getAuthorizationClient(context)
    private var cachedToken: String? = null

    private val _state = MutableStateFlow(
        SyncState(enabled = prefs.getBoolean("enabled", false), email = prefs.getString("email", null), lastSync = prefs.getLong("lastSync", 0)),
    )
    val state: StateFlow<SyncState> = _state.asStateFlow()

    val enabled get() = _state.value.enabled && !_state.value.needsSignIn

    private val deviceName: String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "another device"

    // ---- Sign-in ----

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Starts sign-in. Google shows an account picker and consent screen the first time. */
    suspend fun startSignIn(): AuthStep = try {
        val result = auth.authorize(request()).await()
        val pi = result.pendingIntent
        if (result.hasResolution() && pi != null) AuthStep.NeedsUser(pi) else finish(result)
    } catch (e: Exception) {
        Log.w(TAG, "authorize failed", e)
        AuthStep.Failed(signInError(e))
    }

    suspend fun finishSignIn(data: Intent?): AuthStep = try {
        finish(auth.getAuthorizationResultFromIntent(data))
    } catch (e: Exception) {
        Log.w(TAG, "consent failed", e)
        AuthStep.Failed(signInError(e))
    }

    private suspend fun finish(result: AuthorizationResult): AuthStep {
        val token = result.accessToken ?: return AuthStep.Failed("Google did not grant access to Drive.")
        cachedToken = token
        val email = withContext(Dispatchers.IO) { runCatching { DriveApi(token).accountEmail() }.getOrNull() }
        prefs.edit().putBoolean("enabled", true).putString("email", email).apply()
        _state.update { it.copy(enabled = true, email = email, needsSignIn = false, problem = null) }
        syncSoon()
        return AuthStep.Granted
    }

    private fun signInError(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            "10:" in m || "DEVELOPER_ERROR" in m ->
                "Google sign-in isn't set up for this copy of the app yet (the OAuth client is missing or its SHA-1 doesn't match)."
            "16:" in m || "CANCELED" in m.uppercase() -> "Sign-in was cancelled."
            "7:" in m || "NETWORK" in m.uppercase() -> "No connection to Google. Try again when you're online."
            else -> "Could not sign in to Google: ${m.ifEmpty { e.javaClass.simpleName }}"
        }
    }

    /** Stops syncing on this device and withdraws the app's access to Drive. Books stay on the device and in Drive. */
    fun signOut() {
        val email = _state.value.email
        prefs.edit().clear().apply()
        cachedToken = null
        _state.value = SyncState()
        scope.launch {
            try {
                library.books.value.forEach { b -> if (b.driveId != null) library.update(b.id) { it.copy(driveId = null) } }
                if (email != null) {
                    auth.revokeAccess(
                        RevokeAccessRequest.builder().setAccount(Account(email, "com.google")).setScopes(listOf(Scope(SCOPE))).build(),
                    ).await()
                }
            } catch (e: Exception) {
                Log.w(TAG, "revoke failed", e)
            }
        }
    }

    /** A Drive access token without showing anything; null (and needsSignIn) if Google wants the user again. */
    private suspend fun token(): String? {
        cachedToken?.let { return it }
        return try {
            val result = auth.authorize(request()).await()
            if (result.hasResolution()) {
                _state.update { it.copy(needsSignIn = true) }
                null
            } else {
                result.accessToken.also { cachedToken = it }
            }
        } catch (e: Exception) {
            Log.w(TAG, "silent authorize failed", e)
            _state.update { it.copy(problem = "Could not reach Google to sync.") }
            null
        }
    }

    /** Runs [block] with a Drive client, fetching a fresh token once if the cached one has expired. */
    private suspend fun <T> withDrive(block: (DriveApi) -> T): T? {
        if (!enabled) return null
        val t = token() ?: return null
        return try {
            withContext(Dispatchers.IO) { block(DriveApi(t)) }
        } catch (e: DriveException) {
            if (e.code != 401) throw e
            runCatching { auth.clearToken(ClearTokenRequest.builder().setToken(t).build()).await() }
            cachedToken = null
            val fresh = token() ?: return null
            withContext(Dispatchers.IO) { block(DriveApi(fresh)) }
        }
    }

    // ---- Library ----

    fun syncSoon() {
        if (enabled) scope.launch { syncLibrary() }
    }

    /** Uploads new books, downloads books added on other devices, applies deletes and merges positions. */
    suspend fun syncLibrary() {
        if (!enabled) return
        libraryLock.withLock {
            _state.update { it.copy(running = true) }
            try {
                library.ensureChecksums()
                withDrive { drive -> runLibrarySync(drive) }
                _state.update { it.copy(problem = null, lastSync = System.currentTimeMillis()) }
                prefs.edit().putLong("lastSync", _state.value.lastSync).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sync failed", e)
                _state.update { it.copy(problem = "Sync failed: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _state.update { it.copy(running = false) }
            }
        }
    }

    private fun runLibrarySync(drive: DriveApi) {
        val folder = folderId(drive)

        // Deletes made on this device first, so they are not downloaded again.
        val pending = prefs.getStringSet("pendingTrash", emptySet())!!.toMutableSet()
        for (id in pending.toList()) {
            drive.trash(id)
            pending -= id
            prefs.edit().putStringSet("pendingTrash", pending.toSet()).apply()
        }

        val remote = drive.listFolder(folder).filter { SyncPlanner.isBookName(it.name) }
        val remoteById = remote.associateBy { it.id }
        val local = library.books.value
        val plan = SyncPlanner.plan(
            local.map { LocalBook(it.id, it.md5, it.driveId) },
            remote.map { RemoteBook(it.id, it.name, it.md5, it.trashed) },
            trashedHere = pending,
        )

        for ((bookId, driveId) in plan.link) library.update(bookId) { it.copy(driveId = driveId) }
        for (b in plan.removeLocal) library.delete(b.id)

        for (b in plan.upload) {
            val e = library.get(b.id) ?: continue
            val f = library.file(e)
            if (!f.exists()) continue
            val mime = if (e.format == "epub") "application/epub+zip" else "text/plain"
            val up = drive.upload(folder, f, SyncPlanner.driveName(e.title, e.author, e.format), mime, positionProps(e))
            library.update(e.id) { it.copy(driveId = up.id) }
        }

        for (r in plan.download) {
            val tmp = library.tempFile()
            try {
                drive.download(r.driveId, tmp)
                val entry = library.importDownloaded(tmp, r.name, r.driveId)
                remoteById[r.driveId]?.let { positionOf(it.appProperties) }?.let { p ->
                    library.update(entry.id) {
                        it.copy(chapter = p.chapter, offset = p.offset, progress = p.fraction, progressAt = p.savedAt)
                    }
                }
            } catch (e: Exception) {
                tmp.delete()
                Log.w(TAG, "download of ${r.name} failed", e)
            }
        }

        // Positions of books that are on both sides: newer wins in the library list; the reader asks when it matters.
        for (e in library.books.value) {
            val r = e.driveId?.let { remoteById[it] } ?: continue
            if (r.trashed) continue
            when (val d = ProgressMerge.decide(localPosition(e), positionOf(r.appProperties))) {
                is ProgressDecision.KeepLocal -> if (d.upload) drive.setAppProperties(r.id, positionProps(e))
                is ProgressDecision.TakeRemote -> applyRemote(e.id, d.remote)
                is ProgressDecision.Ask -> applyRemote(e.id, d.remote, onlyPercent = true)
            }
        }
    }

    private fun folderId(drive: DriveApi): String {
        prefs.getString("folderId", null)?.let { if (drive.folderExists(it)) return it }
        return drive.findOrCreateFolder(FOLDER_NAME).also { prefs.edit().putString("folderId", it).apply() }
    }

    /** Called after the user deletes a book here: moves its Drive copy to the trash, so other devices drop it too. */
    fun onDeleted(entry: BookEntry) {
        val id = entry.driveId ?: return
        if (!_state.value.enabled) return
        val pending = prefs.getStringSet("pendingTrash", emptySet())!! + id
        prefs.edit().putStringSet("pendingTrash", pending).apply()
        syncSoon()
    }

    // ---- Reading position ----

    /**
     * The position saved in Drive for this book, or null when offline, signed out or not uploaded yet.
     * Runs in the sync scope, so a caller's timeout returns at once even while the request is still blocked.
     */
    suspend fun remotePosition(bookId: String): Position? = scope.async {
        val e = library.get(bookId) ?: return@async null
        val id = e.driveId ?: return@async null
        try {
            withDrive { it.getFile(id) }?.takeIf { !it.trashed }?.let { positionOf(it.appProperties) }
        } catch (ex: Exception) {
            Log.w(TAG, "fetch position failed", ex)
            null
        }
    }.await()

    fun localPosition(e: BookEntry) = Position(e.chapter, e.offset, e.progress, e.progressAt, deviceName)

    /** Uploads this book's position a little later, so page turns in a row make one upload. */
    fun pushPositionSoon(bookId: String) {
        if (!enabled) return
        synchronized(pushJobs) {
            pushJobs[bookId]?.cancel()
            pushJobs[bookId] = scope.launch {
                delay(PUSH_DELAY_MS)
                pushPosition(bookId)
            }
        }
    }

    /** Uploads now, for example when the book is closed. */
    fun pushPositionNow(bookId: String) {
        if (!enabled) return
        synchronized(pushJobs) {
            pushJobs.remove(bookId)?.cancel()
            scope.launch { pushPosition(bookId) }
        }
    }

    private suspend fun pushPosition(bookId: String) {
        val e = library.get(bookId) ?: return
        val id = e.driveId ?: return
        if (e.progressAt == 0L) return
        try {
            withDrive { it.setAppProperties(id, positionProps(e)) }
        } catch (ex: Exception) {
            Log.w(TAG, "push position failed", ex) // the next library sync uploads it
        }
    }

    private fun applyRemote(bookId: String, p: Position, onlyPercent: Boolean = false) {
        library.update(bookId) {
            if (onlyPercent) it.copy(progress = p.fraction)
            else it.copy(chapter = p.chapter, offset = p.offset, progress = p.fraction, progressAt = p.savedAt)
        }
    }

    private fun positionProps(e: BookEntry) = mapOf(
        "rrChapter" to e.chapter.toString(),
        "rrOffset" to e.offset.toString(),
        "rrProgress" to e.progress.toString(),
        "rrSavedAt" to e.progressAt.toString(),
        "rrDevice" to deviceName.take(60),
    )

    private fun positionOf(p: Map<String, String>): Position? {
        val at = p["rrSavedAt"]?.toLongOrNull() ?: return null
        if (at == 0L) return null
        return Position(
            chapter = p["rrChapter"]?.toIntOrNull() ?: return null,
            offset = p["rrOffset"]?.toIntOrNull() ?: 0,
            fraction = p["rrProgress"]?.toFloatOrNull() ?: 0f,
            savedAt = at,
            device = p["rrDevice"].orEmpty(),
        )
    }

    companion object {
        private const val TAG = "DriveSync"
        const val FOLDER_NAME = "REWE reader"

        /**
         * Only files this app created (or the user opened with it). Google treats it as non-sensitive,
         * so anyone can sign in without the app being reviewed. "https://www.googleapis.com/auth/drive"
         * would also see EPUBs dropped into the folder from a computer, but needs test users or a review.
         */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        private const val PUSH_DELAY_MS = 15_000L
    }
}
