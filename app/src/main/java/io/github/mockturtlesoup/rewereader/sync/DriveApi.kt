package io.github.mockturtlesoup.rewereader.sync

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class DriveException(val code: Int, message: String) : IOException(message)

data class DriveFile(
    val id: String,
    val name: String,
    val md5: String?,
    val size: Long,
    val trashed: Boolean,
    val appProperties: Map<String, String>,
)

/** The few Google Drive v3 REST calls sync needs. Blocking: call from Dispatchers.IO. */
class DriveApi(private val token: String) {

    fun accountEmail(): String? =
        get("$API/about?fields=user(emailAddress)").optJSONObject("user")?.optString("emailAddress")?.ifEmpty { null }

    /** The app's library folder in the root of My Drive, created if missing. The oldest wins if two devices made one. */
    fun findOrCreateFolder(name: String): String {
        val q = "mimeType='$FOLDER_MIME' and name='${escape(name)}' and 'root' in parents and trashed=false"
        val found = get("$API/files?q=${enc(q)}&orderBy=createdTime&pageSize=10&fields=files(id)").optJSONArray("files")
        if (found != null && found.length() > 0) return found.getJSONObject(0).getString("id")
        val body = JSONObject().put("name", name).put("mimeType", FOLDER_MIME).put("parents", org.json.JSONArray().put("root"))
        return send("POST", "$API/files?fields=id", body).getString("id")
    }

    fun folderExists(id: String): Boolean = try {
        !get("$API/files/$id?fields=trashed").optBoolean("trashed")
    } catch (e: DriveException) {
        if (e.code == 404) false else throw e
    }

    /** Every file in the folder, trashed ones included, so deletes on other devices can be seen. */
    fun listFolder(folderId: String): List<DriveFile> {
        val out = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val q = "'$folderId' in parents and mimeType!='$FOLDER_MIME'"
            val url = "$API/files?q=${enc(q)}&pageSize=1000&fields=nextPageToken,files($FIELDS)" +
                (pageToken?.let { "&pageToken=${enc(it)}" } ?: "")
            val res = get(url)
            val files = res.optJSONArray("files")
            if (files != null) for (i in 0 until files.length()) out += parse(files.getJSONObject(i))
            pageToken = res.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
        return out
    }

    fun getFile(id: String): DriveFile = parse(get("$API/files/$id?fields=$FIELDS"))

    /** Uploads [file] into [folderId] with a resumable upload, which handles books of any size. */
    fun upload(folderId: String, file: File, name: String, mime: String, props: Map<String, String>): DriveFile {
        val meta = JSONObject().put("name", name).put("mimeType", mime)
            .put("parents", org.json.JSONArray().put(folderId))
            .put("appProperties", JSONObject(props))
        val start = open("POST", "$UPLOAD/files?uploadType=resumable&fields=$FIELDS")
        start.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        start.setRequestProperty("X-Upload-Content-Type", mime)
        start.setRequestProperty("X-Upload-Content-Length", file.length().toString())
        start.doOutput = true
        start.outputStream.use { it.write(meta.toString().toByteArray()) }
        check(start)
        val session = start.getHeaderField("Location") ?: throw IOException("Drive gave no upload address")
        start.disconnect()

        val put = (URL(session).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = TIMEOUT
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", mime)
            setFixedLengthStreamingMode(file.length())
        }
        file.inputStream().use { input -> put.outputStream.use { input.copyTo(it) } }
        return parse(JSONObject(read(put)))
    }

    fun download(id: String, dest: File) {
        val c = open("GET", "$API/files/$id?alt=media")
        c.readTimeout = 120_000
        check(c)
        c.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
        c.disconnect()
    }

    fun setAppProperties(id: String, props: Map<String, String>) {
        send("PATCH", "$API/files/$id?fields=id", JSONObject().put("appProperties", JSONObject(props)))
    }

    fun trash(id: String) {
        try {
            send("PATCH", "$API/files/$id?fields=id", JSONObject().put("trashed", true))
        } catch (e: DriveException) {
            if (e.code != 404) throw e // already gone
        }
    }

    // ---- HTTP ----

    private fun get(url: String): JSONObject = JSONObject(read(open("GET", url)))

    private fun send(method: String, url: String, body: JSONObject): JSONObject {
        // HttpURLConnection has no PATCH; Google APIs accept the override header.
        val c = open(if (method == "PATCH") "POST" else method, url)
        if (method == "PATCH") c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        return JSONObject(read(c))
    }

    private fun open(method: String, url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = TIMEOUT
        readTimeout = TIMEOUT
        setRequestProperty("Authorization", "Bearer $token")
    }

    private fun check(c: HttpURLConnection) {
        val code = c.responseCode
        if (code !in 200..299) {
            val msg = c.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
            c.disconnect()
            throw DriveException(code, "Google Drive error $code: ${errorMessage(msg)}")
        }
    }

    private fun read(c: HttpURLConnection): String {
        check(c)
        return c.inputStream.use { it.readBytes().decodeToString() }.also { c.disconnect() }
    }

    private fun errorMessage(body: String) = try {
        JSONObject(body).getJSONObject("error").getString("message")
    } catch (_: Exception) {
        body.take(200)
    }

    private fun parse(o: JSONObject): DriveFile {
        val props = mutableMapOf<String, String>()
        o.optJSONObject("appProperties")?.let { p -> p.keys().forEach { k -> props[k] = p.optString(k) } }
        return DriveFile(
            id = o.getString("id"),
            name = o.optString("name"),
            md5 = o.optString("md5Checksum").ifEmpty { null },
            size = o.optString("size").toLongOrNull() ?: 0L,
            trashed = o.optBoolean("trashed"),
            appProperties = props,
        )
    }

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val FIELDS = "id,name,md5Checksum,size,trashed,appProperties"
        private const val TIMEOUT = 20_000

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun escape(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
    }
}
