package io.github.mockturtlesoup.rewereader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.mockturtlesoup.rewereader.core.book.EpubParser
import io.github.mockturtlesoup.rewereader.core.book.TxtParser
import io.github.mockturtlesoup.rewereader.core.text.LanguageDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Bookmark(val chapter: Int, val offset: Int, val label: String, val created: Long)

data class BookEntry(
    val id: String,
    val title: String,
    val author: String,
    val format: String,
    val fileName: String,
    val coverFile: String?,
    val language: String?,
    val addedAt: Long,
    val lastOpened: Long,
    val progress: Float,
    val chapter: Int,
    val offset: Int,
    val bookmarks: List<Bookmark>,
    val sizeBytes: Long,
    /** MD5 of the file, hex; matches Drive's md5Checksum, so it identifies the book on every device. */
    val md5: String? = null,
    /** The book's file in Google Drive, once synced. */
    val driveId: String? = null,
    /** When the reading position last changed on this device (0 = never). */
    val progressAt: Long = 0,
)

/** The user's books: files in app storage plus a small JSON index. */
class Library(private val context: Context) {
    private val dir = File(context.filesDir, "books").apply { mkdirs() }
    private val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "library.json")

    private val _books = MutableStateFlow(load())
    val books: StateFlow<List<BookEntry>> = _books.asStateFlow()

    fun file(entry: BookEntry) = File(dir, entry.fileName)
    fun cover(entry: BookEntry) = entry.coverFile?.let { File(coverDir, it) }?.takeIf { it.exists() }
    fun get(id: String) = _books.value.firstOrNull { it.id == id }

    @Synchronized
    fun update(id: String, transform: (BookEntry) -> BookEntry) {
        _books.value = _books.value.map { if (it.id == id) transform(it) else it }
        save()
    }

    /** Removes the book from this device and returns what was removed. */
    @Synchronized
    fun delete(id: String): BookEntry? {
        val e = get(id) ?: return null
        file(e).delete()
        cover(e)?.delete()
        _books.value = _books.value.filterNot { it.id == id }
        save()
        return e
    }

    /** Copies the document into app storage and reads its metadata. Returns the new entry, or the existing one for the same file. */
    suspend fun import(uri: Uri): BookEntry = withContext(Dispatchers.IO) {
        val name = displayName(uri) ?: uri.lastPathSegment ?: "book"
        val tmp = File(dir, "${UUID.randomUUID()}.tmp")
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalArgumentException("Cannot open the file")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        addFile(tmp, name, driveId = null)
    }

    /** A temporary file in the books folder, for downloads. */
    fun tempFile(): File = File(dir, "${UUID.randomUUID()}.tmp")

    /** Adds a downloaded file (moved into the library) that is already in Drive as [driveId]. Blocking. */
    fun importDownloaded(tmp: File, name: String, driveId: String): BookEntry = addFile(tmp, name, driveId)

    /** Fills in the MD5 of books added before sync existed. */
    suspend fun ensureChecksums() = withContext(Dispatchers.IO) {
        for (e in _books.value) if (e.md5 == null) {
            val sum = try { md5(file(e)) } catch (_: Exception) { continue }
            update(e.id) { it.copy(md5 = sum) }
        }
    }

    private fun addFile(tmp: File, name: String, driveId: String?): BookEntry {
        val sum = md5(tmp)
        _books.value.firstOrNull { it.md5 == sum }?.let { existing ->
            tmp.delete()
            if (driveId != null && existing.driveId == null) update(existing.id) { it.copy(driveId = driveId) }
            return get(existing.id) ?: existing
        }
        val id = UUID.randomUUID().toString()
        val isZip = tmp.inputStream().use { s -> val b = ByteArray(2); s.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() }
        val lower = name.lowercase()
        val format = when {
            isZip -> "epub"
            lower.endsWith(".txt") || lower.endsWith(".text") || !lower.contains('.') -> "txt"
            lower.endsWith(".pdf") -> { tmp.delete(); throw IllegalArgumentException("PDF is not supported. Add an EPUB or TXT file.") }
            else -> "txt"
        }
        val target = File(dir, "$id.$format")
        tmp.renameTo(target)
        return try {
            val entry = if (format == "epub") {
                val parser = EpubParser(target)
                val meta = parser.readMeta()
                var coverName: String? = null
                meta.coverPath?.let { p ->
                    val bytes = parser.readResource(p)
                    if (bytes != null && bytes.isNotEmpty()) {
                        coverName = "$id.img"
                        File(coverDir, coverName!!).writeBytes(bytes)
                    }
                }
                newEntry(id, meta.title, meta.author, format, target, coverName, meta.language).copy(md5 = sum, driveId = driveId)
            } else {
                val sample = TxtParser.decode(target.inputStream().use { s -> s.readNBytesCompat(30_000) })
                newEntry(id, txtTitle(name), "", format, target, null, LanguageDetector.detect(sample)).copy(md5 = sum, driveId = driveId)
            }
            synchronized(this) {
                _books.value = listOf(entry) + _books.value
                save()
            }
            entry
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    private fun newEntry(id: String, title: String, author: String, format: String, file: File, cover: String?, lang: String?) =
        BookEntry(
            id = id, title = title, author = author, format = format, fileName = file.name, coverFile = cover,
            language = lang, addedAt = System.currentTimeMillis(), lastOpened = System.currentTimeMillis(), progress = 0f,
            chapter = 0, offset = 0, bookmarks = emptyList(), sizeBytes = file.length(),
        )

    private fun displayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun load(): List<BookEntry> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val bm = o.optJSONArray("bookmarks") ?: JSONArray()
                BookEntry(
                    id = o.getString("id"),
                    title = o.optString("title"),
                    author = o.optString("author"),
                    format = o.optString("format", "epub"),
                    fileName = o.getString("fileName"),
                    coverFile = o.optString("coverFile").ifEmpty { null },
                    language = o.optString("language").ifEmpty { null },
                    addedAt = o.optLong("addedAt"),
                    lastOpened = o.optLong("lastOpened"),
                    progress = o.optDouble("progress", 0.0).toFloat(),
                    chapter = o.optInt("chapter"),
                    offset = o.optInt("offset"),
                    bookmarks = (0 until bm.length()).map { j ->
                        val b = bm.getJSONObject(j)
                        Bookmark(b.getInt("chapter"), b.getInt("offset"), b.optString("label"), b.optLong("created"))
                    },
                    sizeBytes = o.optLong("sizeBytes"),
                    md5 = o.optString("md5").ifEmpty { null },
                    driveId = o.optString("driveId").ifEmpty { null },
                    progressAt = o.optLong("progressAt"),
                )
            }.filter { File(dir, it.fileName).exists() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (e in _books.value) {
            val bm = JSONArray()
            e.bookmarks.forEach { b ->
                bm.put(JSONObject().put("chapter", b.chapter).put("offset", b.offset).put("label", b.label).put("created", b.created))
            }
            arr.put(
                JSONObject()
                    .put("id", e.id).put("title", e.title).put("author", e.author).put("format", e.format)
                    .put("fileName", e.fileName).put("coverFile", e.coverFile ?: "").put("language", e.language ?: "")
                    .put("addedAt", e.addedAt).put("lastOpened", e.lastOpened).put("progress", e.progress.toDouble())
                    .put("chapter", e.chapter).put("offset", e.offset).put("bookmarks", bm).put("sizeBytes", e.sizeBytes)
                    .put("md5", e.md5 ?: "").put("driveId", e.driveId ?: "").put("progressAt", e.progressAt),
            )
        }
        val tmp = File(indexFile.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(indexFile)
    }
}

/** The title of a TXT book is its file name. Sync uploads TXT books as "<title>.txt", so it survives the trip. */
private fun txtTitle(name: String) = name.substringBeforeLast('.').replace('_', ' ')

fun md5(file: File): String {
    val digest = java.security.MessageDigest.getInstance("MD5")
    file.inputStream().use { s ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val buf = ByteArray(n)
    var read = 0
    while (read < n) {
        val r = read(buf, read, n - read)
        if (r < 0) break
        read += r
    }
    return buf.copyOf(read)
}
