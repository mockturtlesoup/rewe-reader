package io.github.mockturtlesoup.rewereader.core.sync

/** A reading position: chapter, character offset in it, share of the book read, and when it was saved. */
data class Position(
    val chapter: Int,
    val offset: Int,
    val fraction: Float,
    val savedAt: Long,
    val device: String = "",
) {
    fun isAheadOf(other: Position) = chapter > other.chapter || (chapter == other.chapter && offset > other.offset)
    fun samePlaceAs(other: Position) = chapter == other.chapter && offset == other.offset
}

/** What to do with a book's position after reading the one saved in Drive. */
sealed interface ProgressDecision {
    /** Local is newer or the same place: upload it if it differs. */
    data class KeepLocal(val upload: Boolean) : ProgressDecision
    /** The other device read further, and more recently: move there without asking. */
    data class TakeRemote(val remote: Position) : ProgressDecision
    /** The other device saved more recently but is behind (re-reading?): ask. */
    data class Ask(val remote: Position) : ProgressDecision
}

object ProgressMerge {
    fun decide(local: Position, remote: Position?): ProgressDecision {
        if (remote == null) return ProgressDecision.KeepLocal(upload = local.savedAt > 0)
        if (remote.samePlaceAs(local)) return ProgressDecision.KeepLocal(upload = false)
        if (local.savedAt >= remote.savedAt) return ProgressDecision.KeepLocal(upload = true)
        // Never moved here: nothing to lose, so just take the other device's place.
        if (local.savedAt == 0L || remote.isAheadOf(local)) return ProgressDecision.TakeRemote(remote)
        return ProgressDecision.Ask(remote)
    }
}

/** A book on this device, as the planner sees it. */
data class LocalBook(val id: String, val md5: String?, val driveId: String?)

/** A book file in the Drive folder. */
data class RemoteBook(val driveId: String, val name: String, val md5: String?, val trashed: Boolean = false)

data class SyncPlan(
    /** Local books with no copy in Drive yet. */
    val upload: List<LocalBook>,
    /** Drive files missing on this device. */
    val download: List<RemoteBook>,
    /** Local book id to the Drive file that holds the same bytes. */
    val link: Map<String, String>,
    /**
     * Local books whose Drive file is in Drive's trash (deleted on another device or in Drive): remove them here too.
     * A file that is gone for good (emptied trash, or a new folder) is uploaded again instead, so nothing is lost.
     */
    val removeLocal: List<LocalBook>,
)

object SyncPlanner {
    /**
     * Matches books by their MD5, which Drive reports for every file.
     * [trashedHere] are Drive ids this device deleted and has not trashed in Drive yet: never download those.
     */
    fun plan(local: List<LocalBook>, remote: List<RemoteBook>, trashedHere: Set<String> = emptySet()): SyncPlan {
        val live = remote.filterNot { it.trashed }
        val liveById = live.associateBy { it.driveId }
        val trashedIds = remote.filter { it.trashed }.map { it.driveId }.toSet()
        val liveByMd5 = live.filter { it.md5 != null }.groupBy { it.md5!! }
        val upload = mutableListOf<LocalBook>()
        val link = mutableMapOf<String, String>()
        val removeLocal = mutableListOf<LocalBook>()
        val claimed = mutableSetOf<String>()

        for (b in local) {
            if (b.driveId != null && b.driveId in liveById) {
                claimed += b.driveId
                continue
            }
            if (b.driveId != null && b.driveId in trashedIds) {
                removeLocal += b
                continue
            }
            val match = b.md5?.let { liveByMd5[it] }?.firstOrNull { it.driveId !in claimed }
            if (match != null) {
                link[b.id] = match.driveId
                claimed += match.driveId
            } else {
                upload += b
            }
        }
        val localMd5 = local.filterNot { it in removeLocal }.mapNotNull { it.md5 }.toSet()
        val download = live.filter {
            it.driveId !in claimed && it.driveId !in trashedHere && (it.md5 == null || it.md5 !in localMd5)
        }.distinctBy { it.md5 ?: it.driveId }
        return SyncPlan(upload, download, link, removeLocal)
    }

    /** Book files the app can open, by name. */
    fun isBookName(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".epub") || n.endsWith(".txt")
    }

    /** A file name for Drive: "Title - Author.epub", without characters other systems dislike. */
    fun driveName(title: String, author: String, format: String): String {
        val base = (if (author.isBlank()) title else "$title - $author")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
            .ifEmpty { "Book" }
        return "$base.$format"
    }
}
