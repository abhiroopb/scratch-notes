package app.scratchnotes.data.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal Drive v3 REST client using HttpURLConnection — same no-SDK approach
 * as [app.scratchnotes.ai.GeminiClient]. [apiBase] and [uploadBase] are
 * injectable for tests only.
 */
class DriveClient(
    private val apiBase: String = "https://www.googleapis.com/drive/v3",
    private val uploadBase: String = "https://www.googleapis.com/upload/drive/v3",
) : DriveApi {

    override suspend fun list(
        token: String,
        parentId: String?,
        mimeType: String?,
        name: String?,
    ): List<DriveFile> = withContext(Dispatchers.IO) {
        val q = buildList {
            add("trashed = false")
            add("'${escape(parentId ?: "root")}' in parents")
            mimeType?.let { add("mimeType = '${escape(it)}'") }
            name?.let { add("name = '${escape(it)}'") }
        }.joinToString(" and ")

        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val url = "$apiBase/files?q=${enc(q)}" +
                "&fields=${enc("nextPageToken,files(id,name,appProperties)")}" +
                "&pageSize=1000&spaces=drive" +
                (pageToken?.let { "&pageToken=${enc(it)}" } ?: "")
            val resp = request(url, "GET", token, null, null)
            val json = JSONObject(resp)
            val arr = json.optJSONArray("files")
            if (arr != null) {
                for (i in 0 until arr.length()) files.add(parseFile(arr.getJSONObject(i)))
            }
            pageToken = json.optString("nextPageToken").ifBlank { null }
        } while (pageToken != null)
        files
    }

    override suspend fun createFolder(token: String, name: String, parentId: String?): DriveFile =
        withContext(Dispatchers.IO) {
            val meta = JSONObject()
                .put("name", name)
                .put("mimeType", DriveApi.FOLDER_MIME)
            if (parentId != null) meta.put("parents", org.json.JSONArray().put(parentId))
            val resp = request(
                "$apiBase/files?fields=${enc("id,name,appProperties")}",
                "POST", token, "application/json; charset=UTF-8", meta.toString().toByteArray()
            )
            parseFile(JSONObject(resp))
        }

    override suspend fun createFile(
        token: String,
        name: String,
        mimeType: String,
        content: ByteArray,
        parentId: String,
        appProperties: Map<String, String>,
        contentMimeType: String,
    ): DriveFile = withContext(Dispatchers.IO) {
        val meta = JSONObject()
            .put("name", name)
            .put("mimeType", mimeType)
            .put("parents", org.json.JSONArray().put(parentId))
        if (appProperties.isNotEmpty()) {
            meta.put("appProperties", JSONObject(appProperties.toMap()))
        }
        val resp = request(
            "$uploadBase/files?uploadType=multipart&fields=${enc("id,name,appProperties")}",
            "POST", token, null, null
        ) { conn -> writeMultipart(conn, meta, contentMimeType, content) }
        parseFile(JSONObject(resp))
    }

    override suspend fun updateFile(
        token: String,
        fileId: String,
        name: String?,
        mimeType: String,
        content: ByteArray,
    ): DriveFile = withContext(Dispatchers.IO) {
        val meta = JSONObject()
        if (name != null) meta.put("name", name)
        val resp = request(
            "$uploadBase/files/$fileId?uploadType=multipart&fields=${enc("id,name,appProperties")}",
            "PATCH", token, null, null
        ) { conn -> writeMultipart(conn, meta, mimeType, content) }
        parseFile(JSONObject(resp))
    }

    override suspend fun download(token: String, fileId: String): ByteArray =
        withContext(Dispatchers.IO) {
            val conn = open("$apiBase/files/$fileId?alt=media", "GET", token)
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw httpError(conn, code)
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun delete(token: String, fileId: String) {
        withContext(Dispatchers.IO) {
            val conn = open("$apiBase/files/$fileId", "DELETE", token)
            try {
                val code = conn.responseCode
                // 404 is fine: already gone.
                if (code !in 200..299 && code != 404) throw httpError(conn, code)
                conn.errorStream?.close()
                runCatching { conn.inputStream.close() }
            } finally {
                conn.disconnect()
            }
        }
    }

    // -- internals ----------------------------------------------------------

    private fun open(url: String, method: String, token: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        // PATCH is not supported by HttpURLConnection; use override header.
        if (method == "PATCH") {
            conn.requestMethod = "POST"
            conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else {
            conn.requestMethod = method
        }
        conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }

    private fun request(
        url: String,
        method: String,
        token: String,
        contentType: String?,
        body: ByteArray?,
        writeBody: ((HttpURLConnection) -> Unit)? = null,
    ): String {
        val conn = open(url, method, token)
        try {
            if (writeBody != null) {
                writeBody(conn)
            } else if (body != null) {
                conn.doOutput = true
                contentType?.let { conn.setRequestProperty("Content-Type", it) }
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw httpError(conn, code)
            return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    private fun writeMultipart(
        conn: HttpURLConnection,
        meta: JSONObject,
        contentMime: String,
        content: ByteArray,
    ) {
        val boundary = "scratch-${System.nanoTime()}"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        conn.outputStream.use { out ->
            val head = buildString {
                append("--$boundary\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(meta.toString())
                append("\r\n--$boundary\r\n")
                append("Content-Type: $contentMime\r\n\r\n")
            }
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(content)
            out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }
    }

    private fun httpError(conn: HttpURLConnection, code: Int): DriveException {
        val detail = try {
            conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: IOException) {
            null
        }
        val msg = detail?.let {
            runCatching { JSONObject(it).optJSONObject("error")?.optString("message") }.getOrNull()
        }?.takeIf { it.isNotBlank() }
        return DriveException(msg ?: "Drive request failed (HTTP $code)", code)
    }

    private fun parseFile(o: JSONObject): DriveFile {
        val props = mutableMapOf<String, String>()
        o.optJSONObject("appProperties")?.let { p ->
            p.keys().forEach { k -> props[k] = p.optString(k) }
        }
        return DriveFile(id = o.getString("id"), name = o.optString("name"), appProperties = props)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Escapes single quotes/backslashes inside a Drive query string literal. */
    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("'", "\\'")
}
