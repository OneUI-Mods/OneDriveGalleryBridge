package net.ryuya_dev.galleryonedrive

import android.net.Uri
import org.json.JSONObject
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal data class CloudMedia(val id: String, val name: String, val mime: String?, val size: Long, val revision: String)
internal data class CloudStream(val id: String, val name: String, val mime: String, val size: Long,
    val revision: String, val url: URL)
internal data class GalleryChild(val id: String, val name: String, val mime: String?,
    val size: Long, val modified: String?, val taken: String?, val revision: String,
    val folder: Boolean, val childCount: Int?)
internal data class GalleryPage(val items: List<GalleryChild>, val next: String?, val listedCount: Int = items.size)
internal data class GalleryFolder(val id: String, val name: String, val childCount: Int? = null)
internal data class DriveQuota(val used: Long, val total: Long)
internal class GraphError(val status: Int) : IOException("Microsoft Graph returned HTTP $status")

internal class OneDriveGraph(
    private val token: String,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    fun driveId(): String = json("$BASE/me/drive?\$select=id").getString("id")

    fun quota(): DriveQuota {
        val quota = json("$BASE/me/drive?\$select=quota").getJSONObject("quota")
        return DriveQuota(quota.getLong("used"), quota.getLong("total"))
    }

    fun galleryFolder(): GalleryFolder? = findGalleryFolder(::folderRecord)

    fun galleryChildren(parent: String, link: String?): GalleryPage {
        val response = json(link ?: "${item(parent)}/children?\$select=id,name,folder,file,size,lastModifiedDateTime,photo,eTag&\$top=200")
        val values = response.getJSONArray("value")
        val items = buildList {
            repeat(values.length()) { index ->
                val item = values.getJSONObject(index)
                val name = item.optString("name")
                if (item.has("remoteItem")) return@repeat
                val folder = item.optJSONObject("folder")
                add(GalleryChild(item.getString("id"), name,
                    item.optJSONObject("file")?.let { mediaMime(it.optString("mimeType"), name) },
                    item.optLong("size", -1), item.optString("lastModifiedDateTime"),
                    item.optJSONObject("photo")?.optString("takenDateTime"),
                    item.optString("eTag"), folder != null,
                    folder?.optInt("childCount", -1)?.takeIf { it >= 0 }))
            }
        }
        return GalleryPage(items, response.optString("@odata.nextLink").takeIf(String::isNotBlank), values.length())
    }

    fun folder(path: String): String = folderRecord(path)?.id ?: throw IOException("OneDrive folder required")

    private fun folderRecord(path: String): GalleryFolder? {
        val encoded = path.split('/').joinToString("/") { Uri.encode(it) }
        val item = json("$BASE/me/drive/root:/$encoded?\$select=id,name,folder")
        val facet = item.optJSONObject("folder") ?: return null
        return GalleryFolder(item.getString("id"), item.optString("name", path.substringAfterLast('/')),
            facet.optInt("childCount", -1).takeIf { it >= 0 })
    }

    fun children(parent: String): List<CloudMedia> {
        val result = mutableListOf<CloudMedia>()
        var page = "${item(parent)}/children?\$select=id,name,file,size,eTag&\$top=200"
        repeat(100) {
            val response = json(page)
            val items = response.getJSONArray("value")
            repeat(items.length()) { index ->
                val child = items.getJSONObject(index)
                val file = child.optJSONObject("file")
                val name = child.getString("name")
                result.add(CloudMedia(child.getString("id"), name, file?.let {
                    mediaMime(it.optString("mimeType"), name)
                }, child.optLong("size", -1), child.optString("eTag")))
            }
            page = response.optString("@odata.nextLink")
            if (page.isEmpty()) return result
        }
        throw IOException("OneDrive album has too many entries")
    }

    fun stream(itemId: String): CloudStream {
        val response = json(item(itemId))
        val name = response.getString("name")
        val mime = response.optJSONObject("file")?.let { mediaMime(it.optString("mimeType"), name) }
            ?: throw IOException("Not a photo or video")
        val size = response.getLong("size")
        if (size < 0) throw IOException("Invalid OneDrive file size")
        val url = URL(response.getString("@microsoft.graph.downloadUrl"))
        if (url.protocol != "https" || url.userInfo != null) throw IOException("Invalid OneDrive download URL")
        return CloudStream(response.getString("id"), name, mime, size, response.optString("eTag"), url)
    }

    fun thumbnailUrl(itemId: String): URL {
        val response = json("${item(itemId)}/thumbnails/0/medium")
        val url = URL(response.getString("url"))
        if (url.protocol != "https" || url.userInfo != null) throw IOException("Invalid thumbnail URL")
        return url
    }

    fun readThumbnail(url: URL, output: java.io.OutputStream) {
        val connection = connection(url.toString(), false)
        try {
            if (connection.responseCode != 200) throw GraphError(connection.responseCode)
            if (connection.contentLengthLong > 2 * 1024 * 1024) throw IOException("Thumbnail too large")
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    total += size
                    if (total > 2 * 1024 * 1024) throw IOException("Thumbnail too large")
                    output.write(buffer, 0, size)
                }
            }
        } finally { connection.disconnect() }
    }

    /** 指定範囲を最後まで取得する。全体を要求した場合に限り範囲指定の無視を許容する。 */
    fun readRange(stream: CloudStream, offset: Long, output: ByteArray, requested: Int): Int {
        require(offset >= 0 && requested in 0..output.size)
        if (requested == 0 || offset >= stream.size) return 0
        val count = minOf(requested.toLong(), stream.size - offset).toInt()
        val connection = openConnection(stream.url).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = false
            setRequestProperty("Range", "bytes=$offset-${offset + count - 1}")
        }
        try {
            val status = connection.responseCode
            if (status != 206 && !(status == 200 && offset == 0L && count.toLong() == stream.size)) {
                throw GraphError(status)
            }
            if (status == 206) {
                val range = connection.getHeaderField("Content-Range")
                if (range != "bytes $offset-${offset + count - 1}/${stream.size}") {
                    throw IOException("Invalid range response")
                }
            }
            return connection.inputStream.use { input ->
                var read = 0
                while (read < count) {
                    val n = input.read(output, read, count - read)
                    if (n <= 0) throw EOFException("Incomplete OneDrive range")
                    read += n
                }
                read
            }
        } finally {
            connection.disconnect()
        }
    }

    fun open(media: CloudMedia): InputStream {
        var endpoint = "${item(media.id)}/content"
        var graph = true
        repeat(5) {
            val connection = connection(endpoint, graph)
            try {
                val status = connection.responseCode
                when (status) {
                    200 -> return object : FilterInputStream(connection.inputStream) {
                        override fun close() = try { super.close() } finally { connection.disconnect() }
                    }
                    301, 302, 303, 307, 308 -> {
                        val redirect = connection.getHeaderField("Location") ?: throw GraphError(status)
                        endpoint = URL(URL(endpoint), redirect).toString()
                        graph = false
                        connection.disconnect()
                    }
                    else -> throw GraphError(status)
                }
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
        }
        throw IOException("Too many download redirects")
    }

    fun upload(parent: String, media: LocalMedia, input: InputStream, checkActive: () -> Unit) {
        val metadata = JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "fail")
            .put("name", media.name))
        val session = json("${item(parent)}:/${Uri.encode(media.name)}:/createUploadSession", metadata)
            .getString("uploadUrl")
        val buffer = ByteArray(minOf(CHUNK.toLong(), media.size).toInt())
        var start = 0L
        while (start < media.size) {
            checkActive()
            val count = minOf(buffer.size.toLong(), media.size - start).toInt()
            var read = 0
            while (read < count) {
                val available = input.read(buffer, read, count - read)
                if (available < 0) throw IOException("Local file changed during upload")
                read += available
            }
            val end = start + count
            if (end == media.size && input.read() != -1) throw IOException("Local file changed during upload")
            val connection = connection(session, false)
            try {
                connection.requestMethod = "PUT"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(count)
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setRequestProperty("Content-Range", "bytes $start-${end - 1}/${media.size}")
                connection.outputStream.use { it.write(buffer, 0, count) }
                val status = connection.responseCode
                if ((end == media.size && status !in setOf(200, 201)) || (end < media.size && status != 202)) {
                    throw GraphError(status)
                }
            } finally {
                connection.disconnect()
            }
            start = end
        }
    }

    private fun json(endpoint: String, body: JSONObject? = null): JSONObject {
        val connection = connection(endpoint, true)
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw GraphError(status)
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    private fun connection(endpoint: String, graph: Boolean): HttpURLConnection {
        val url = URL(endpoint)
        require(url.protocol == "https" && url.userInfo == null)
        if (graph) require(url.host.equals("graph.microsoft.com", true) && url.port in listOf(-1, 443) &&
            url.path.startsWith("/v1.0/"))
        return openConnection(url).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = false
            if (graph) setRequestProperty("Authorization", "Bearer $token")
        }
    }

    private fun item(id: String) = "$BASE/me/drive/items/${Uri.encode(id)}"

    companion object {
        private const val BASE = "https://graph.microsoft.com/v1.0"
        private const val CHUNK = 10 * 1024 * 1024 // OneDrive の 320 KiB 単位で 32 個分。
    }
}

/** 同名の通常ファイルと未検出の候補だけを飛ばし、通信や権限のエラーは呼び出し元に返す。 */
internal fun findGalleryFolder(lookup: (String) -> GalleryFolder?): GalleryFolder? {
    for (name in listOf("Galaxy Gallery", "Samsung Gallery")) {
        for (path in listOf("画像/$name", "Pictures/$name", name)) {
            try {
                return lookup(path) ?: continue
            } catch (error: GraphError) {
                if (error.status != 404) throw error
            }
        }
    }
    return null
}

internal fun mediaMime(supplied: String, name: String): String? {
    val value = supplied.trim().lowercase(Locale.ROOT)
    val mime = if (value.isEmpty() || value == "application/octet-stream") {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)).orEmpty()
    } else value
    return mime.takeIf { MIME.matches(it) }
}

private val MIME = Regex("(image|video)/[a-z0-9][a-z0-9.+-]{0,60}")
