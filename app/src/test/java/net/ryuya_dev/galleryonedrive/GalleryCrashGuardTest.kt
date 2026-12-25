package net.ryuya_dev.galleryonedrive

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import net.ryuya_dev.galleryonedrive.GalleryCrashGuard.ExitRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GalleryCrashGuard および GalleryGuardStore の保護・自動解除・手動リセット挙動を検証するテスト。 */
class GalleryCrashGuardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun GalleryCrashGuard.launch(pid: Int, nowMs: Long, vararg exits: ExitRecord) =
        beginLaunch(38, 100L, "fp-1", 0L, nowMs, currentPid = pid, exits = exits.toList())

    @Test
    fun repeatedBenignExitsBeforeHealthyNeverCountOrBlock() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        val reasons = listOf(
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        )
        var pid = 100
        var nowMs = 1_000L
        guard.launch(pid, nowMs)
        for (reason in reasons) {
            repeat(3) {
                val exit = ExitRecord(pid, reason, IMPORTANCE_FOREGROUND_SERVICE + 1, nowMs + 500L)
                pid++
                nowMs += 1_000L
                val decision = guard.launch(pid, nowMs, exit)
                assertEquals("reason=$reason", 0, decision.crashCount)
                assertTrue(decision.allowed)
                assertFalse(decision.blocked)
                assertTrue(guard.readState().pending)
            }
        }
    }

    @Test
    fun countsEachCrashReasonAfterHealthyAndBlocksOnThirdCrash() {
        val reasons = listOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
        )
        for (firstReason in reasons) {
            val guard = GalleryCrashGuard(tempFolder.newFolder())
            guard.launch(101, 1_000L)
            guard.healthy(nowMs = 16_000L, currentPid = 101)

            val first = ExitRecord(101, firstReason, IMPORTANCE_FOREGROUND_SERVICE, 17_000L)
            val second = ExitRecord(102, ApplicationExitInfo.REASON_CRASH_NATIVE, 400, 19_000L)
            val third = ExitRecord(103, ApplicationExitInfo.REASON_ANR, 100, 21_000L)
            assertEquals(1, guard.launch(102, 18_000L, first).crashCount)
            assertEquals(2, guard.launch(103, 20_000L, second, first).crashCount)
            val decision = guard.launch(104, 22_000L, first, third, second)
            assertFalse(decision.allowed)
            assertTrue(decision.blocked)
            assertEquals(3, decision.crashCount)
            val blocked = guard.readState()
            assertTrue(blocked.blocked)
            assertEquals(104, blocked.lastPid)
            assertEquals(third.timestampMs, blocked.lastExitTimestamp)
            assertEquals(first.timestampMs, blocked.windowStartMs)
        }
    }

    @Test
    fun healthyPreservesPidAndIgnoresReplayedExitsEvenWhenPidIsReused() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        val crash = ExitRecord(101, ApplicationExitInfo.REASON_CRASH, 100, 2_000L)
        guard.launch(101, 1_000L)
        assertEquals(1, guard.launch(102, 3_000L, crash).crashCount)
        val healthy = guard.healthy(nowMs = 18_000L, currentPid = 102)
        assertEquals(102, healthy.lastPid)
        assertEquals(crash.timestampMs, healthy.lastExitTimestamp)
        assertEquals(0, healthy.crashCount)
        assertEquals(0L, healthy.windowStartMs)

        guard.launch(101, 20_000L, crash)
        guard.healthy(nowMs = 35_000L, currentPid = 101)
        val replay = guard.launch(103, 36_000L, crash, crash.copy(timestampMs = 1_500L))
        assertEquals(0, replay.crashCount)
        assertEquals(crash.timestampMs, guard.readState().lastExitTimestamp)
    }

    @Test
    fun pendingWithoutMatchingExitStillBlocksOnThirdFailure() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        guard.launch(101, 1_000L)
        val unrelated = ExitRecord(999, ApplicationExitInfo.REASON_OTHER, 400, 2_500L)
        assertEquals(1, guard.launch(102, 2_000L).crashCount)
        assertEquals(2_000L, guard.readState().windowStartMs)
        assertEquals(2, guard.launch(103, 3_000L, unrelated).crashCount)
        val decision = guard.launch(104, 4_000L)
        assertTrue(decision.blocked)
        assertEquals(3, decision.crashCount)
    }

    @Test
    fun samePidAndDelayedHealthyCannotCountOrClearAnotherLaunch() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        guard.launch(101, 1_000L)
        val crash = ExitRecord(101, ApplicationExitInfo.REASON_CRASH, 100, 2_000L)
        assertEquals(0, guard.launch(101, 3_000L, crash).crashCount)
        assertEquals(1, guard.launch(102, 5_000L, crash.copy(timestampMs = 4_000L)).crashCount)
        val current = guard.readState()
        assertEquals(current, guard.healthy(nowMs = 16_000L, currentPid = 101))
        assertEquals(current, guard.readState())
    }

    @Test
    fun unknownReasonCountsOnlyBeforeHealthy() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        val unknown = ExitRecord(101, ApplicationExitInfo.REASON_UNKNOWN, 100, 2_000L)
        guard.launch(101, 1_000L)
        assertEquals(1, guard.launch(102, 3_000L, unknown).crashCount)
        assertEquals(2_000L, guard.readState().windowStartMs)
        guard.healthy(nowMs = 18_000L, currentPid = 102)
        val next = guard.launch(103, 20_000L, unknown.copy(pid = 102, timestampMs = 19_000L))
        assertEquals(0, next.crashCount)
    }

    @Test
    fun newestMatchingExitPreservesCountUntilWindowExpires() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        guard.launch(101, 1_000L)
        val crash = ExitRecord(101, ApplicationExitInfo.REASON_CRASH, 100, 2_000L)
        guard.launch(102, 3_000L, crash)
        val older = crash.copy(pid = 102, timestampMs = 4_000L)
        val benign = ExitRecord(102, ApplicationExitInfo.REASON_OTHER, 400, 5_000L)
        val unrelated = crash.copy(pid = 999, timestampMs = 6_000L)
        val end = crash.timestampMs + GalleryCrashGuard.CRASH_WINDOW_MS
        assertEquals(1, guard.launch(103, end, older, benign, unrelated).crashCount)
        assertEquals(unrelated.timestampMs, guard.readState().lastExitTimestamp)
        assertEquals(crash.timestampMs, guard.readState().windowStartMs)
        val expired = guard.launch(104, end + 1L, benign.copy(pid = 103, timestampMs = end))
        assertEquals(0, expired.crashCount)
        assertEquals(0L, guard.readState().windowStartMs)
    }

    @Test
    fun crashWindowUsesExitTimeEvenWhenRelaunchIsDelayed() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        guard.launch(101, 1_000L)
        val crash = ExitRecord(101, ApplicationExitInfo.REASON_CRASH, 100, 2_000L)
        guard.launch(102, 3_000L, crash)
        val end = crash.timestampMs + GalleryCrashGuard.CRASH_WINDOW_MS
        val delayed = guard.launch(103, end + 1_000L, crash.copy(pid = 102, timestampMs = end))
        assertEquals(2, delayed.crashCount)
        assertEquals(crash.timestampMs, guard.readState().windowStartMs)
    }

    @Test
    fun versionChangeAndManualResetSkipPriorHistory() {
        val guard = GalleryCrashGuard(tempFolder.newFolder())
        val old = ExitRecord(101, ApplicationExitInfo.REASON_CRASH, 100, 2_000L)
        guard.beginLaunch(37, 100L, "fp-1", 0L, 1_000L, currentPid = 101)
        val updated = guard.launch(102, 3_000L, old)
        assertEquals(0, updated.crashCount)
        assertEquals(old.timestampMs, guard.readState().lastExitTimestamp)
        val newer = old.copy(pid = 102, timestampMs = 4_000L)
        guard.beginLaunch(38, 100L, "fp-1", 1L, 5_000L, 103, listOf(newer, old))
        assertEquals(newer.timestampMs, guard.readState().lastExitTimestamp)
        guard.beginLaunch(38, 100L, "fp-1", 2L, 6_000L, 104, listOf(old))
        val reset = guard.readState()
        assertEquals(newer.timestampMs, reset.lastExitTimestamp)
        assertEquals(104, reset.lastPid)
        assertEquals(0, reset.crashCount)
        assertTrue(reset.pending)
    }

    @Test
    fun readsLegacySchemaWithoutLosingBlockOrResetEpoch() {
        val dir = tempFolder.newFolder()
        File(dir, GalleryCrashGuard.GUARD_FILE_NAME).writeText(
            """
            schemaVersion=1
            moduleVersion=37
            hostVersion=100
            fingerprint=fp-1
            resetEpoch=7
            crashCount=3
            windowStartMs=1000
            blocked=true
            blockedAtMs=3000
            """.trimIndent(),
        )
        val guard = GalleryCrashGuard(dir)
        val legacy = guard.readState()
        assertEquals(0, legacy.lastPid)
        assertEquals(0L, legacy.lastExitTimestamp)
        assertEquals(7L, legacy.resetEpoch)
        assertEquals(3, legacy.crashCount)
        assertTrue(legacy.blocked)
        assertTrue(guard.beginLaunch(37, 100L, "fp-1", 0L, 4_000L, currentPid = 101).blocked)
        assertEquals(legacy, guard.readState())
        val updated = guard.launch(102, 5_000L)
        assertTrue(updated.autoCleared)
        assertEquals(7L, updated.resetEpoch)
        assertEquals(102, guard.readState().lastPid)
    }

    @Test
    fun blocksAfterThreeConsecutiveCrashesWithinWindow() {
        val dir = File(tempFolder.root, GalleryCrashGuard.GUARD_DIR_NAME)
        val guard = GalleryCrashGuard(dir)

        // 1 回目起動: pending=true になる
        val first = guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 1_000L)
        assertTrue(first.allowed)
        assertFalse(first.blocked)
        assertEquals(0, first.crashCount)

        // healthy() 未到達のまま 2 回目起動 -> クラッシュ 1 回目計上
        val second = guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 10_000L)
        assertTrue(second.allowed)
        assertEquals(1, second.crashCount)

        // healthy() 未到達のまま 3 回目起動 -> クラッシュ 2 回目計上
        val third = guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 20_000L)
        assertTrue(third.allowed)
        assertEquals(2, third.crashCount)

        // healthy() 未到達のまま 4 回目起動 -> 600 秒以内で 3 回目のためブロック発動
        val fourth = guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 30_000L)
        assertFalse(fourth.allowed)
        assertTrue(fourth.blocked)
        assertEquals(3, fourth.crashCount)

        // 別インスタンスから再読み込みしてもブロック状態が永続化されている
        val reloaded = GalleryCrashGuard(dir).beginLaunch(33, 100L, "fp-1", 0L, nowMs = 40_000L)
        assertFalse(reloaded.allowed)
        assertTrue(reloaded.blocked)
    }

    @Test
    fun healthyClearsPendingAndCrashCount() {
        val dir = File(tempFolder.root, GalleryCrashGuard.GUARD_DIR_NAME)
        val guard = GalleryCrashGuard(dir)

        guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 1_000L)
        // 1 回目・2 回目のクラッシュ
        assertEquals(1, guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 5_000L).crashCount)
        assertEquals(2, guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 10_000L).crashCount)

        // 15 秒経過して安定確認
        val healthyState = guard.healthy(nowMs = 25_000L)
        assertFalse(healthyState.pending)
        assertFalse(healthyState.blocked)
        assertEquals(0, healthyState.crashCount)

        // 次回起動時は通常起動として扱われる
        val next = guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 30_000L)
        assertTrue(next.allowed)
        assertFalse(next.blocked)
        assertEquals(0, next.crashCount)
    }

    @Test
    fun resetsWindowWhenCrashesExceedSixHundredSeconds() {
        val dir = File(tempFolder.root, GalleryCrashGuard.GUARD_DIR_NAME)
        val guard = GalleryCrashGuard(dir)

        guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 1_000L)
        assertEquals(1, guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 10_000L).crashCount)
        assertEquals(2, guard.beginLaunch(33, 100L, "fp-1", 0L, nowMs = 20_000L).crashCount)

        // 最初のクラッシュ時刻 (10_000L) から 600 秒以上経過 -> 窓を張り直しカウント 1 から再計測
        val afterWindow = guard.beginLaunch(
            33, 100L, "fp-1", 0L,
            nowMs = 10_000L + GalleryCrashGuard.CRASH_WINDOW_MS + 1L,
        )
        assertTrue(afterWindow.allowed)
        assertFalse(afterWindow.blocked)
        assertEquals(1, afterWindow.crashCount)
    }

    @Test
    fun autoClearsOnModuleHostOrFingerprintUpdateAndRemoteResetEpoch() {
        val dir = File(tempFolder.root, GalleryCrashGuard.GUARD_DIR_NAME)
        val guard = GalleryCrashGuard(dir)

        fun triggerBlock(moduleVersion: Int, hostVersion: Long, fp: String, epoch: Long, baseMs: Long) {
            guard.beginLaunch(moduleVersion, hostVersion, fp, epoch, baseMs)
            guard.beginLaunch(moduleVersion, hostVersion, fp, epoch, baseMs + 1_000L)
            guard.beginLaunch(moduleVersion, hostVersion, fp, epoch, baseMs + 2_000L)
            val blocked = guard.beginLaunch(moduleVersion, hostVersion, fp, epoch, baseMs + 3_000L)
            assertTrue(blocked.blocked)
        }

        // モジュール更新で自動解除
        triggerBlock(33, 100L, "fp-1", 0L, 1_000L)
        val moduleUpdated = guard.beginLaunch(34, 100L, "fp-1", 0L, 10_000L)
        assertTrue(moduleUpdated.allowed)
        assertTrue(moduleUpdated.autoCleared)

        // Gallery 更新で自動解除
        triggerBlock(34, 100L, "fp-1", 0L, 20_000L)
        val hostUpdated = guard.beginLaunch(34, 200L, "fp-1", 0L, 30_000L)
        assertTrue(hostUpdated.allowed)
        assertTrue(hostUpdated.autoCleared)

        // Build.FINGERPRINT 更新で自動解除
        triggerBlock(34, 200L, "fp-1", 0L, 40_000L)
        val fpUpdated = guard.beginLaunch(34, 200L, "fp-2", 0L, 50_000L)
        assertTrue(fpUpdated.allowed)
        assertTrue(fpUpdated.autoCleared)

        // resetEpoch 増加で手動解除され、直後のクラッシュも正しく 1 回目として計上される
        triggerBlock(34, 200L, "fp-2", 0L, 60_000L)
        val manualReset = guard.beginLaunch(34, 200L, "fp-2", 1L, 70_000L)
        assertTrue(manualReset.allowed)
        assertTrue(manualReset.autoCleared)
        assertEquals(1L, manualReset.resetEpoch)
        val crashRightAfterReset = guard.beginLaunch(34, 200L, "fp-2", 1L, 75_000L)
        assertEquals(1, crashRightAfterReset.crashCount)
    }

    @Test
    fun failedManualResetPreservesTheBlockAndAllowsRetry() {
        val prefs = InMemorySharedPreferences()
        assertTrue(GalleryGuardStore.recordReport(prefs, true, 3, 7L, 41, 100L, "fp", 150L))
        val before = GalleryGuardStore.readUiStatus(prefs, 41, 100L, "fp")
        prefs.commitSucceeds = false
        assertFalse(GalleryGuardStore.requestManualReset(prefs, nowMs = 200L))
        assertEquals(before, GalleryGuardStore.readUiStatus(prefs, 41, 100L, "fp"))
        prefs.commitSucceeds = true
        assertTrue(GalleryGuardStore.requestManualReset(prefs, nowMs = 300L))
        assertEquals(8L, GalleryGuardStore.readResetEpoch(prefs))
        assertFalse(GalleryGuardStore.readUiStatus(prefs, 41, 100L, "fp").blocked)
    }

    @Test
    fun guardStoreUsesCommitIgnoresStaleReportsAndAutoClearsOnVersionChange() {
        val prefs = InMemorySharedPreferences()

        assertTrue(
            GalleryGuardStore.recordReport(
                store = prefs,
                blocked = true,
                crashCount = 3,
                reportEpoch = 0L,
                moduleVersion = 33,
                hostVersion = 100L,
                fingerprint = "fp-1",
                updatedAtMs = 1_000L,
            ),
        )
        assertEquals(1, prefs.commitCount)
        assertEquals(0, prefs.applyCount)

        val blockedStatus = GalleryGuardStore.readUiStatus(prefs, 33, 100L, "fp-1")
        assertTrue(blockedStatus.blocked)
        assertEquals(3, blockedStatus.crashCount)

        // モジュール更新後は UI でもブロック解除扱いにする
        val afterUpdate = GalleryGuardStore.readUiStatus(prefs, 34, 100L, "fp-1")
        assertFalse(afterUpdate.blocked)
        assertEquals(0, afterUpdate.crashCount)

        // 手動リセットは commit() で永続化し resetEpoch を進める
        assertTrue(GalleryGuardStore.requestManualReset(prefs, nowMs = 2_000L))
        assertEquals(1L, GalleryGuardStore.readResetEpoch(prefs))
        assertEquals(2, prefs.commitCount)
        assertEquals(0, prefs.applyCount)
        assertFalse(GalleryGuardStore.readUiStatus(prefs, 33, 100L, "fp-1").blocked)

        // 古い epoch=0 の遅延報告はリセットを上書きできない
        assertFalse(
            GalleryGuardStore.recordReport(
                store = prefs,
                blocked = true,
                crashCount = 3,
                reportEpoch = 0L,
                moduleVersion = 33,
                hostVersion = 100L,
                fingerprint = "fp-1",
                updatedAtMs = 3_000L,
            ),
        )
        assertFalse(GalleryGuardStore.readUiStatus(prefs, 33, 100L, "fp-1").blocked)
    }
}

/** commit()/apply()/clear() 呼び出し回数を記録できるインメモリ SharedPreferences フェイク。 */
internal class InMemorySharedPreferences : SharedPreferences {
    private val data = LinkedHashMap<String, Any?>()
    var commitSucceeds = true
    var commitCount: Int = 0
        private set
    var applyCount: Int = 0
        private set
    var clearCount: Int = 0
        private set

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

    override fun getString(key: String?, defValue: String?): String? =
        (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var clearRequested = false
        private val removals = LinkedHashSet<String>()
        private val additions = LinkedHashMap<String, Any?>()

        override fun putString(key: String?, value: String?) = apply {
            if (key != null) additions[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
            if (key != null) additions[key] = values?.toSet()
        }

        override fun putInt(key: String?, value: Int) = apply {
            if (key != null) additions[key] = value
        }

        override fun putLong(key: String?, value: Long) = apply {
            if (key != null) additions[key] = value
        }

        override fun putFloat(key: String?, value: Float) = apply {
            if (key != null) additions[key] = value
        }

        override fun putBoolean(key: String?, value: Boolean) = apply {
            if (key != null) additions[key] = value
        }

        override fun remove(key: String?) = apply {
            if (key != null) {
                removals.add(key)
                additions.remove(key)
            }
        }

        override fun clear() = apply {
            clearRequested = true
            removals.clear()
            additions.clear()
        }

        private fun flush() {
            if (clearRequested) {
                clearCount++
                data.clear()
            }
            for (k in removals) data.remove(k)
            for ((k, v) in additions) {
                if (v == null) data.remove(k) else data[k] = v
            }
        }

        override fun commit(): Boolean {
            flush()
            commitCount++
            return commitSucceeds
        }

        override fun apply() {
            flush()
            applyCount++
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
