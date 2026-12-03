package net.ryuya_dev.galleryonedrive

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumSyncTest {
    @Test
    fun pairsAlbumsWithoutOverwritingExistingFilesOrRecreatingDeletedCopies() {
        val album = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3APictures%2FOneDrive%20Albums")
        assertEquals(MediaImporter.ALBUM_PATH, LocalAlbum.relativePath(album))
        assertThrows(IllegalArgumentException::class.java) {
            LocalAlbum.relativePath(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3APictures%2F..%2FDCIM"))
        }
        fun local(name: String, size: Long = 7) = LocalMedia(album, name, size)
        fun remote(name: String, size: Long = 7) = CloudMedia(name, name, "image/png", size, "rev")
        val fromLocal = local("Phone.png")
        val fromCloud = remote("Cloud.png")
        val actions = syncPlan(
            listOf(fromLocal, local("MATCH.png"), local("Edited.png", 10), local("RemovedCloud.png")),
            listOf(fromCloud, remote("match.png"), remote("Edited.png"), remote("RemovedLocal.png")),
            setOf("removedcloud.png", "removedlocal.png"),
        )
        assertTrue(SyncItem.Download(fromCloud) in actions)
        assertTrue(SyncItem.Upload(fromLocal) in actions)
        assertTrue(SyncItem.Present("match.png") in actions)
        assertEquals(3, actions.count { it == SyncItem.Skip })
    }

    @Test
    fun graphAuthStaysOnGraphAcrossPagingDownloadAndResumableUpload() {
        val png = byteArrayOf(1, 2, 3)
        val connections = mutableListOf<Stub>()
        val graph = OneDriveGraph("fixture-only") { url ->
            val response = when {
                url.host == "blob.example.test" && url.path == "/download" -> Stub(url, 200, png)
                url.host == "blob.example.test" && url.path == "/upload" -> Stub(url, 201)
                url.path.endsWith("/next") -> Stub(url, 200, """{"value":[] }""".toByteArray())
                url.path.endsWith("/children") -> Stub(url, 200, """{
                    "value":[{"id":"p1","name":"Cloud.png","size":3,"eTag":"r1","file":{"mimeType":"image/png"}}],
                    "@odata.nextLink":"https://graph.microsoft.com/v1.0/next"
                }""".trimIndent().toByteArray())
                url.path.endsWith("/content") -> Stub(url, 302, location = "https://blob.example.test/download")
                url.path.endsWith("/createUploadSession") -> Stub(url, 200,
                    """{"uploadUrl":"https://blob.example.test/upload"}""".toByteArray())
                else -> error("Unexpected route ${url.path}")
            }
            connections.add(response)
            response
        }
        val file = graph.children("folder").single()
        assertEquals("Cloud.png", file.name)
        assertArrayEquals(png, graph.open(file).use { it.readBytes() })
        graph.upload("folder", LocalMedia(Uri.EMPTY, "Phone.png", 3), png.inputStream()) { }
        assertTrue(connections.all { !it.instanceFollowRedirects })
        for (connection in connections) {
            if (connection.url.host == "graph.microsoft.com") {
                assertEquals("Bearer fixture-only", connection.getRequestProperty("Authorization"))
            } else {
                assertNull(connection.getRequestProperty("Authorization"))
            }
        }
        val create = connections.single { it.url.path.endsWith("/createUploadSession") }
        assertEquals("fail", JSONObject(create.request.toString()).getJSONObject("item")
            .getString("@microsoft.graph.conflictBehavior"))
        val upload = connections.single { it.url.path == "/upload" }
        assertEquals("PUT", upload.requestMethod)
        assertEquals("bytes 0-2/3", upload.getRequestProperty("Content-Range"))
        assertArrayEquals(png, upload.request.toByteArray())
        assertFalse(connections.any { it.requestMethod == "DELETE" })
    }

    @Test
    fun paginationRejectsOtherOriginsBeforeMakingAnAuthenticatedRequest() {
        val targets = mutableListOf<String>()
        val graph = OneDriveGraph("fixture-only") { url ->
            targets.add(url.host)
            Stub(url, 200, """{"value":[],"@odata.nextLink":"https://other.example.test/v1.0/next"}""".toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) { graph.children("folder") }
        assertEquals(listOf("graph.microsoft.com"), targets)
    }

    private class Stub(url: URL, private val status: Int, private val payload: ByteArray = byteArrayOf(),
        private val location: String? = null) : HttpURLConnection(url) {
        val request = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(payload)
        override fun getOutputStream() = request
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
    }
}
