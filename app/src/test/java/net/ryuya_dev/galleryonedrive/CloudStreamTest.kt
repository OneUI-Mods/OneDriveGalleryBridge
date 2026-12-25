package net.ryuya_dev.galleryonedrive

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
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

    @Test fun failedFetchInvalidatesBothTheOldWindowAndTheAttemptedPosition() {
        for (retry in listOf(0L, 4L)) {
            val window = RangeWindow(4)
            val output = ByteArray(4)
            window.read(0, output, 4, 8) { _, buffer, size -> buffer.fill(1); size }
            assertThrows(GraphError::class.java) {
                window.read(4, output, 4, 8) { _, buffer, _ ->
                    buffer[0] = 99
                    throw GraphError(503)
                }
            }
            var requests = 0
            assertEquals(4, window.read(retry, output, 4, 8) { from, buffer, size ->
                requests++
                assertEquals(retry, from)
                buffer.fill(2)
                size
            })
            assertEquals(1, requests)
            assertArrayEquals(ByteArray(4) { 2 }, output)
        }
    }

    @Test fun crosses256KiBWindowWithoutShortReadsAndStopsOnlyAtEndOfFile() {
        val capacity = 256 * 1024
        val source = ByteArray(capacity * 2 + 37) { (it % 251).toByte() }
        val window = RangeWindow()
        val offsets = mutableListOf<Long>()
        fun read(offset: Int, count: Int) {
            val output = ByteArray(count)
            val length = window.read(offset.toLong(), output, count, source.size.toLong()) { from, buffer, size ->
                offsets += from
                source.copyInto(buffer, 0, from.toInt(), from.toInt() + size)
                size
            }
            assertEquals(minOf(count, source.size - offset), length)
            assertArrayEquals(source.copyOfRange(offset, offset + length), output.copyOf(length))
        }
        read(0, 1)
        read(capacity - 4096, 8192)
        read(capacity + 4096, capacity)
        read(source.size, 8)
        assertEquals(listOf(0L, capacity.toLong(), 2L * capacity), offsets)
    }

    @Test fun failedSecondWindowNeverReturnsPartialSuccess() {
        val window = RangeWindow(4)
        val output = ByteArray(8)
        assertThrows(IOException::class.java) {
            window.read(0, output, 8, 8) { from, buffer, count ->
                if (from > 0) throw IOException()
                buffer.fill(1)
                count
            }
        }
        assertThrows(EOFException::class.java) {
            window.read(4, output, 4, 8) { _, _, count -> count - 1 }
        }
        assertEquals(4, window.read(4, output, 4, 8) { _, buffer, count -> buffer.fill(7); count })
        assertArrayEquals(ByteArray(4) { 7 }, output.copyOf(4))
    }

    @Test fun throwsOnTruncatedPartialAndFullHttpResponses() {
        val media = CloudStream("id", "movie.mp4", "video/mp4", 8, "rev", URL("https://blob.example.test/file"))
        for (status in listOf(200, 206)) {
            val offset = if (status == 206) 4L else 0L
            val graph = OneDriveGraph("fixture") { url -> Stub(url, status, ByteArray(3), "bytes 4-7/8") }
            assertThrows(EOFException::class.java) { graph.readRange(media, offset, ByteArray(8), 8) }
        }
    }

    @Test fun skipsOrdinaryFilesAndMissingCandidatesButPropagatesOtherGraphErrors() {
        val visited = mutableListOf<String>()
        val expected = GalleryFolder("folder", "Galaxy Gallery")
        val match = findGalleryFolder { path ->
            visited += path
            when (path) {
                "画像/Galaxy Gallery" -> null
                "Pictures/Galaxy Gallery" -> throw GraphError(404)
                "Galaxy Gallery" -> expected
                else -> error(path)
            }
        }
        assertEquals(expected, match)
        assertEquals(listOf("画像/Galaxy Gallery", "Pictures/Galaxy Gallery", "Galaxy Gallery"), visited)
        var count = 0
        assertNull(findGalleryFolder { count++; null })
        assertEquals(6, count)
        assertEquals(403, assertThrows(GraphError::class.java) {
            findGalleryFolder { throw GraphError(403) }
        }.status)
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
