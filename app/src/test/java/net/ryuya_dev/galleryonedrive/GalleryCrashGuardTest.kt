package net.ryuya_dev.galleryonedrive

import android.content.SharedPreferences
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
        val nextEpoch = GalleryGuardStore.requestManualReset(prefs, nowMs = 2_000L)
        assertEquals(1L, nextEpoch)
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
            return true
        }

        override fun apply() {
            flush()
            applyCount++
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
