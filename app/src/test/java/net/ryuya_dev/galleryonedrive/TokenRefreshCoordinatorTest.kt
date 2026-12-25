package net.ryuya_dev.galleryonedrive

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenRefreshCoordinatorTest {
    @Test fun concurrentReadersShareOneRefreshAndOneSave() {
        val tokens = TokenRefreshCoordinator()
        val generation = tokens.generation
        val refreshes = AtomicInteger()
        val saves = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun read() = tokens.token(generation) {
            refreshes.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            RefreshedToken("fresh") { saves.incrementAndGet(); true }
        }
        val owner = FutureTask(::read)
        val follower = FutureTask(::read)
        val waiting = Thread(follower)
        Thread(owner).start()
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            waiting.start()
            // 先行要求の結果を待つところまで進めてから通信完了を通知する。
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (waiting.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield()
            assertEquals(Thread.State.WAITING, waiting.state)
        } finally {
            release.countDown()
        }
        assertEquals("fresh", owner.get(5, TimeUnit.SECONDS))
        assertEquals("fresh", follower.get(5, TimeUnit.SECONDS))
        assertEquals(1, refreshes.get())
        assertEquals(1, saves.get())
        assertEquals(generation, tokens.generation)
    }

    @Test fun disconnectInvalidatesInFlightResultWithoutBlockingTheNextSession() {
        val tokens = TokenRefreshCoordinator()
        val oldGeneration = tokens.generation
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var oldSaved = false
        val old = FutureTask {
            tokens.token(oldGeneration) {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                RefreshedToken("old") { oldSaved = true; true }
            }
        }
        Thread(old).start()
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(tokens.changeSession { true })
            assertThrows(SignInRequired::class.java) {
                tokens.token(oldGeneration) { error("古い要求は実行しない") }
            }
            assertEquals("new", tokens.token(tokens.generation) { RefreshedToken("new") })
        } finally {
            release.countDown()
        }
        val error = assertThrows(ExecutionException::class.java) { old.get(5, TimeUnit.SECONDS) }
        assertTrue(error.cause is SignInRequired)
        assertFalse(oldSaved)
    }

    @Test fun failedRefreshCanRetryInTheSameGeneration() {
        val tokens = TokenRefreshCoordinator()
        val generation = tokens.generation
        assertThrows(IOException::class.java) { tokens.token(generation) { throw IOException() } }
        assertThrows(IOException::class.java) { tokens.token(generation) { RefreshedToken("lost") { false } } }
        assertEquals("saved", tokens.token(generation) { RefreshedToken("saved") })
    }

    @Test fun pendingCleanupRetriesUntilBothDeletionAndFlagCommitSucceed() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("session", "old").commit()
        assertTrue(disconnectSession(prefs))
        var attempts = 0
        assertFalse(resumeCatalogCleanup(prefs) { attempts++; throw IOException() })
        assertFalse(resumeCatalogCleanup(prefs) { attempts++; false })
        prefs.commitSucceeds = false
        assertFalse(resumeCatalogCleanup(prefs) { attempts++; true })
        assertTrue(prefs.getBoolean("catalog_cleanup_pending", false))
        prefs.commitSucceeds = true
        assertTrue(resumeCatalogCleanup(prefs) { attempts++; true })
        assertFalse(prefs.getBoolean("catalog_cleanup_pending", false))
        assertTrue(resumeCatalogCleanup(prefs) { error("完了済みの削除を繰り返さない") })
        assertEquals(4, attempts)
    }

    @Test fun pendingCleanupDoesNotEraseAnActiveAccount() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("session", "new").putBoolean("catalog_cleanup_pending", true).commit()
        assertFalse(resumeCatalogCleanup(prefs) { throw AssertionError("連携中のカタログを削除しない") })
        assertEquals("new", prefs.getString("session", null))
    }

    @Test fun failedDisconnectPreservesSessionAndSuccessfulDisconnectSchedulesCleanupAtomically() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("session", "original").putString("pending", "state").putString("client", "id").commit()
        val tokens = TokenRefreshCoordinator()
        val generation = tokens.generation
        prefs.commitSucceeds = false
        assertFalse(tokens.changeSession { disconnectSession(prefs) })
        assertEquals(generation, tokens.generation)
        assertEquals("original", prefs.getString("session", null))
        assertEquals("state", prefs.getString("pending", null))
        assertFalse(prefs.getBoolean("catalog_cleanup_pending", false))

        prefs.commitSucceeds = true
        val before = prefs.commitCount
        assertTrue(tokens.changeSession { disconnectSession(prefs) })
        assertEquals(before + 1, prefs.commitCount)
        assertEquals(generation + 1, tokens.generation)
        assertTrue(prefs.getBoolean("catalog_cleanup_pending", false))
        assertNull(prefs.getString("session", null))
        assertNull(prefs.getString("pending", null))
        assertEquals("id", prefs.getString("client", null))
    }
}
