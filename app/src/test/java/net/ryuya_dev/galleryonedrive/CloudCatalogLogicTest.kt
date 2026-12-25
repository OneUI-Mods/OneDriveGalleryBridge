package net.ryuya_dev.galleryonedrive

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCatalogLogicTest {
    @Test fun expiredCheckpointClearsOnlyTheScanThatFailed() {
        for (status in listOf(404, 410, 403, 429, 503)) {
            for (current in listOf("first", "second", null)) {
                var resets = 0
                val error = GraphError(status)
                assertSame(error, assertThrows(GraphError::class.java) {
                    loadScanBatch("first", { current }, { resets++ }) { throw error }
                })
                assertEquals(if (current == "first" && (status == 404 || status == 410)) 1 else 0, resets)
            }
        }
        assertEquals("page", loadScanBatch("first", { error("不要な照合") }, { error("不要な無効化") }) { "page" })
    }

    @Test fun recentSyncNeverSuppressesAResumeOrClockRollback() {
        assertTrue(needsAutoSync(null, false, 500L))
        assertTrue(needsAutoSync(500L, true, 501L))
        assertTrue(needsAutoSync(500L, false, 499L))
        assertFalse(needsAutoSync(500L, false, 501L))
        assertTrue(needsAutoSync(500L, false, 500L + 15 * 60_000))
    }

    @Test fun albumPagesCoverTheExactRequestedRangeWithoutGaps() {
        val requests = mutableListOf<Pair<Int, Int>>()
        val rows = mutableListOf<Int>()
        forEachCatalogPage(2371, 123) { size, start ->
            requests += size to start
            rows += start until start + size
            size
        }
        assertEquals(listOf(1000 to 123, 1000 to 1123, 371 to 2123), requests)
        assertEquals((123 until 2494).toList(), rows)
    }

    @Test fun shortAndEmptyPagesStopPagingAndExactMultiplesNeverOverfetch() {
        val requests = mutableListOf<Int>()
        forEachCatalogPage(3000, 0) { size, offset ->
            requests += offset
            minOf(size, 1100 - offset)
        }
        assertEquals(listOf(0, 1000), requests)
        requests.clear()
        forEachCatalogPage(2000, 0) { size, offset -> requests += offset; size }
        assertEquals(listOf(0, 1000), requests)
        requests.clear()
        forEachCatalogPage(5000, 10) { _, offset -> requests += offset; 0 }
        forEachCatalogPage(0, 0) { _, _ -> error("件数ゼロの要求") }
        assertEquals(listOf(10), requests)
    }

    @Test fun fileIdProjectionKeepsAlbumFilterOrderAndOptionalPaging() {
        val join = "FROM entries e JOIN folders f ON f.remote_id=e.parent_id AND f.active=1 AND f.id NOT IN (2)"
        val expected = "SELECT e.stable_id AS file_id $join WHERE f.id=? ORDER BY e.taken_ms DESC,e.remote_id DESC"
        assertEquals(expected, fileIdQuery(join, "WHERE f.id=?", paged = false))
        assertEquals("$expected LIMIT ? OFFSET ?", fileIdQuery(join, "WHERE f.id=?", paged = true))
    }

    @Test fun countOrRowFailureLeavesOriginalCursorOpenUntilReplacementExists() {
        var closed = false
        val base = AutoCloseable { closed = true }
        assertThrows(IOException::class.java) {
            replaceAfterSuccess(base) { throw IOException() }
        }
        assertFalse(closed)
        val replacement = AutoCloseable {}
        assertSame(replacement, replaceAfterSuccess(base) {
            assertFalse(closed)
            replacement
        })
        assertTrue(closed)
    }
}
