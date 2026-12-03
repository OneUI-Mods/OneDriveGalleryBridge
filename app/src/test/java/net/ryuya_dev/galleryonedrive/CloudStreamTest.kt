package net.ryuya_dev.galleryonedrive

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudStreamTest {
    @Test fun readsOnlyRequestedRangeWithoutSendingGraphTokenToBlobHost() {
        var connection: Stub? = null
        val graph = OneDriveGraph("fixture-only") { url ->
            Stub(url, 206, byteArrayOf(3, 4), "bytes 2-3/6").also { connection = it }
        }
        val output = ByteArray(4)
        val media = CloudStream("id", "image.jpg", "image/jpeg", 6, "rev", URL("https://blob.example.test/file"))
        assertEquals(2, graph.readRange(media, 2, output, 2))
        assertArrayEquals(byteArrayOf(3, 4, 0, 0), output)
        assertEquals("bytes=2-3", connection!!.getRequestProperty("Range"))
        assertNull(connection!!.getRequestProperty("Authorization"))
    }

    @Test fun refusesFullResponseWhenSeekingInLargeFile() {
        val graph = OneDriveGraph("fixture-only") { url -> Stub(url, 200, ByteArray(8), null) }
        val media = CloudStream("id", "movie.mp4", "video/mp4", 8, "rev", URL("https://blob.example.test/file"))
        assertThrows(GraphError::class.java) { graph.readRange(media, 4, ByteArray(2), 2) }
    }

    @Test fun nearbyReadsReuseOneRangeAndSeekMissFetchesAnother() {
        val window = RangeWindow(4)
        val source = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
        val requests = mutableListOf<Pair<Long, Int>>()
        fun read(offset: Long, count: Int): ByteArray {
            val output = ByteArray(count)
            val actual = window.read(offset, output, count, source.size.toLong()) { from, buffer, size ->
                requests += from to size
                source.copyInto(buffer, 0, from.toInt(), from.toInt() + size)
                size
            }
            return output.copyOf(actual)
        }
        assertArrayEquals(byteArrayOf(1, 2), read(1, 2))
        assertArrayEquals(byteArrayOf(2, 3), read(2, 2))
        assertArrayEquals(byteArrayOf(6, 7), read(6, 2))
        assertEquals(listOf(1L to 4, 6L to 2), requests)
    }

    private class Stub(url: URL, private val status: Int, private val payload: ByteArray,
        private val range: String?) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(payload)
        override fun getHeaderField(name: String?) = if (name == "Content-Range") range else null
    }
}
