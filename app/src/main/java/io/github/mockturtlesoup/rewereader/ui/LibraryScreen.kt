package io.github.mockturtlesoup.rewereader.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mockturtlesoup.rewereader.ReaderApp
import io.github.mockturtlesoup.rewereader.data.BookEntry
import io.github.mockturtlesoup.rewereader.sync.AuthStep
import io.github.mockturtlesoup.rewereader.sync.SyncState
import io.github.mockturtlesoup.rewereader.translate.ModelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApp
    val books by app.library.books.collectAsState()
    val settings by app.settings.state.collectAsState()
    val model by app.translation.modelState.collectAsState()
    val eink = ReaderApp.isEink(settings)
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<BookEntry?>(null) }
    var confirmDelete by remember { mutableStateOf<BookEntry?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val e = app.library.import(uri)
                message = null
                app.sync.syncSoon()
                onOpen(e.id)
            } catch (ex: Exception) {
                message = ex.message ?: "Could not add this file."
            } finally {
                busy = false
            }
        }
    }

    val sync by app.sync.state.collectAsState()
    var syncMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.sync.syncSoon() }

    fun handle(step: AuthStep, launch: (AuthStep.NeedsUser) -> Unit) {
        when (step) {
            AuthStep.Granted -> message = null
            is AuthStep.NeedsUser -> launch(step)
            is AuthStep.Failed -> message = step.message
        }
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        scope.launch { handle(app.sync.finishSignIn(r.data)) { message = "Google sign-in did not finish." } }
    }
    val signIn: () -> Unit = {
        scope.launch {
            handle(app.sync.startSignIn()) { consent.launch(IntentSenderRequest.Builder(it.intent.intentSender).build()) }
        }
    }

    val sorted = books.sortedByDescending { it.lastOpened }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("REWE reader", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Button(onClick = { picker.launch(arrayOf("application/epub+zip", "text/plain", "application/octet-stream", "*/*")) }, enabled = !busy) {
                Text(if (busy) "Adding…" else "Add book")
            }
        }
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.onBackground)

        SyncBar(sync, onSignIn = signIn, onSyncNow = { app.sync.syncSoon() }, onMenu = { syncMenu = true })

        ModelCard(model, eink, app)

        message?.let { m ->
            Row(Modifier.fillMaxWidth().padding(12.dp).border(2.dp, MaterialTheme.colorScheme.onBackground).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(m, modifier = Modifier.weight(1f))
                TextButton(onClick = { message = null }) { Text("OK") }
            }
        }

        if (sorted.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("Add an EPUB or TXT book to start reading.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            }
        } else if (eink) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(sorted, key = { it.id }) { b ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = { onOpen(b.id) }, onLongClick = { selected = b })
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(app, b, Modifier.width(60.dp).height(86.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(b.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                            if (b.author.isNotBlank()) Text(b.author, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(percent(b), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(132.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(sorted, key = { it.id }) { b ->
                    Column(Modifier.combinedClickable(onClick = { onOpen(b.id) }, onLongClick = { selected = b })) {
                        Cover(app, b, Modifier.fillMaxWidth().aspectRatio(0.68f))
                        Spacer(Modifier.height(6.dp))
                        Text(b.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        if (b.author.isNotBlank()) Text(b.author, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        Text(percent(b), fontSize = 12.sp)
                    }
                }
            }
        }
    }

    selected?.let { b ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(b.title) },
            text = {
                Column {
                    if (b.author.isNotBlank()) Text("Author: ${b.author}")
                    Text("Format: ${b.format.uppercase(Locale.ROOT)}")
                    Text("Language: ${b.language?.uppercase(Locale.ROOT) ?: "unknown"}")
                    Text("Size: ${"%.1f".format(Locale.ROOT, b.sizeBytes / 1_000_000.0)} MB")
                    Text("Read: ${percent(b)}")
                    Text("Bookmarks: ${b.bookmarks.size}")
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { confirmDelete = b; selected = null }) { Text("Delete") } },
        )
    }

    if (syncMenu) {
        AlertDialog(
            onDismissRequest = { syncMenu = false },
            title = { Text("Google Drive sync") },
            text = {
                Text(
                    "Books are kept in the \"${io.github.mockturtlesoup.rewereader.sync.DriveSync.FOLDER_NAME}\" folder in " +
                        (sync.email ?: "your Google Drive") + ". Turning sync off keeps your books on this device and in Drive.",
                )
            },
            confirmButton = { TextButton(onClick = { syncMenu = false }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { app.sync.signOut(); syncMenu = false }) { Text("Turn off sync") } },
        )
    }

    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this book?") },
            text = {
                Text(
                    if (b.driveId != null && sync.enabled) "\"${b.title}\" will be removed from this device and your other devices, and moved to the trash in Google Drive."
                    else "\"${b.title}\" and its bookmarks will be removed from this device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    app.library.delete(b.id)?.let { app.sync.onDeleted(it) }
                    confirmDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SyncBar(s: SyncState, onSignIn: () -> Unit, onSyncNow: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val text = when {
            !s.enabled -> "Sync books and progress with Google Drive"
            s.needsSignIn -> "Google Drive needs you to sign in again"
            s.running -> "Syncing with Google Drive…"
            s.problem != null -> s.problem
            else -> "Synced with Google Drive" + (s.email?.let { " ($it)" } ?: "")
        }
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        when {
            !s.enabled || s.needsSignIn -> TextButton(onClick = onSignIn) { Text("Sign in") }
            else -> {
                TextButton(onClick = onSyncNow, enabled = !s.running) { Text("Sync now") }
                TextButton(onClick = onMenu) { Text("More") }
            }
        }
    }
}

private fun percent(b: BookEntry) = "${(b.progress * 100).roundToInt()}% read"

@Composable
private fun ModelCard(model: ModelState, eink: Boolean, app: ReaderApp) {
    val text = when (model) {
        ModelState.Ready, ModelState.Checking -> return
        ModelState.NotDownloaded -> "Sentence translation needs a one-time 30 MB download. It starts automatically on Wi-Fi."
        ModelState.Downloading -> "Downloading the German translation model (about 30 MB). Word lookups already work."
        is ModelState.Failed -> model.message
    }
    Column(Modifier.fillMaxWidth().padding(12.dp).border(2.dp, MaterialTheme.colorScheme.onBackground).padding(12.dp)) {
        Text(text)
        if (model == ModelState.Downloading && !eink) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (model == ModelState.NotDownloaded || model is ModelState.Failed) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = true) }) { Text("Download on Wi-Fi") }
                OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = false) }) { Text("Use any network") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cover(app: ReaderApp, b: BookEntry, modifier: Modifier) {
    val file: File? = remember(b.id, b.coverFile) { app.library.cover(b) }
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = file?.let {
            withContext(Dispatchers.IO) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(it.path, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 300) sample *= 2
                    BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                } catch (_: Exception) { null }
            }
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(bmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.border(1.dp, Color.Black))
    } else {
        Box(modifier.background(Color.White).border(2.dp, Color.Black).padding(6.dp), contentAlignment = Alignment.Center) {
            Text(b.title, textAlign = TextAlign.Center, fontSize = 12.sp, maxLines = 5, overflow = TextOverflow.Ellipsis, color = Color.Black)
        }
    }
}
