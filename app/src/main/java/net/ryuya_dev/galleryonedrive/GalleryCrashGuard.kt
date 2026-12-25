package net.ryuya_dev.galleryonedrive

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Samsung Gallery プロセス内で動作する軽量 CrashGuard。
 * DE ストレージ専用サブディレクトリ `galleryonedrive_guard/guard.properties` へ
 * `FileChannel.lock()` + `fd.sync()` + 原子リネームで状態を永続化する。
 */
internal class GalleryCrashGuard(
    private val guardDir: File,
) {
    /** ApplicationExitInfo のテスト可能な軽量表現。 */
    data class ExitRecord(
        val pid: Int,
        val reason: Int,
        val importance: Int,
        val timestampMs: Long,
    )

    /** 起動判定結果。 */
    data class LaunchDecision(
        val allowed: Boolean,
        val blocked: Boolean,
        val crashCount: Int,
        val resetEpoch: Long,
        val autoCleared: Boolean = false,
    )

    /** 永続化される保護状態のスナップショット。 */
    data class GuardState(
        val moduleVersion: Int = 0,
        val hostVersion: Long = 0L,
        val fingerprint: String = "",
        val resetEpoch: Long = 0L,
        val pending: Boolean = false,
        val pendingStartMs: Long = 0L,
        val crashCount: Int = 0,
        val windowStartMs: Long = 0L,
        val blocked: Boolean = false,
        val blockedAtMs: Long = 0L,
        val updatedAtMs: Long = 0L,
        val lastPid: Int = 0,
        val lastExitTimestamp: Long = 0L,
    )

    private val stateFile: File get() = File(guardDir, GUARD_FILE_NAME)
    private val tempFile: File get() = File(guardDir, "$GUARD_FILE_NAME.tmp")
    private val lockFile: File get() = File(guardDir, LOCK_FILE_NAME)

    /**
     * 起動時の保護判定を行い、許可された場合は起動監視状態（pending）を永続化する。
     * 前回の終了理由を確認し、600 秒以内に 3 回のクラッシュを計上した場合に自動抑止へ移行する。
     */
    fun beginLaunch(
        moduleVersion: Int,
        hostVersion: Long,
        fingerprint: String,
        remoteResetEpoch: Long,
        nowMs: Long = System.currentTimeMillis(),
        currentPid: Int = 0,
        exits: List<ExitRecord> = emptyList(),
    ): LaunchDecision = withLock {
        val previous = readStateLocked()
        val versionChanged = previous.moduleVersion != 0 && (
            previous.moduleVersion != moduleVersion ||
                previous.hostVersion != hostVersion ||
                previous.fingerprint != fingerprint
            )
        val epochReset = remoteResetEpoch > previous.resetEpoch
        val effectiveEpoch = maxOf(previous.resetEpoch, remoteResetEpoch)

        if (versionChanged || epochReset) {
            val fresh = GuardState(
                moduleVersion = moduleVersion,
                hostVersion = hostVersion,
                fingerprint = fingerprint,
                resetEpoch = effectiveEpoch,
                pending = true,
                pendingStartMs = nowMs,
                crashCount = 0,
                windowStartMs = 0L,
                blocked = false,
                blockedAtMs = 0L,
                updatedAtMs = nowMs,
                lastPid = currentPid,
                lastExitTimestamp = maxOf(
                    if (epochReset) previous.lastExitTimestamp else 0L,
                    maxExitTimestamp(exits, nowMs),
                ),
            )
            writeStateLocked(fresh)
            return@withLock LaunchDecision(
                allowed = true,
                blocked = false,
                crashCount = 0,
                resetEpoch = effectiveEpoch,
                autoCleared = previous.blocked || previous.crashCount > 0,
            )
        }

        if (previous.blocked) {
            return@withLock LaunchDecision(
                allowed = false,
                blocked = true,
                crashCount = previous.crashCount,
                resetEpoch = effectiveEpoch,
            )
        }

        val newerExits = exits.filter { it.timestampMs > previous.lastExitTimestamp }
        val maxNewExitTs = maxOf(previous.lastExitTimestamp, newerExits.maxOfOrNull { it.timestampMs } ?: 0L)
        val sameProcess = previous.lastPid > 0 && previous.lastPid == currentPid
        val prevExit = if (previous.lastPid > 0 && !sameProcess) {
            newerExits.filter { it.pid == previous.lastPid }.maxByOrNull { it.timestampMs }
        } else {
            null
        }

        // 終了履歴がない場合や理由が不明な場合は、安定確認前に限り従来どおり計上する。
        val shouldCountCrash = when {
            sameProcess -> false
            prevExit == null -> previous.pending
            isCrashExit(prevExit) -> true
            else -> previous.pending && !isBenignExit(prevExit)
        }
        var nextCrashCount = previous.crashCount
        var nextWindowStart = previous.windowStartMs
        var blocked = false
        if (shouldCountCrash) {
            val crashTimeMs = prevExit?.let { validTimestamp(it.timestampMs, nowMs) } ?: nowMs
            val signature = scopeSignature(hostVersion, fingerprint)
            val (_, next) = CrashGuardPolicy.evaluateBegin(
                CrashGuardState(
                    moduleVersion = moduleVersion,
                    scopeSignature = signature,
                    strikes = if (previous.windowStartMs > 0L) previous.crashCount else 0,
                    disabled = previous.blocked,
                    resetEpoch = previous.resetEpoch,
                    lastAttemptAtMs = previous.windowStartMs,
                    windowStartAtMs = previous.windowStartMs,
                ),
                moduleVersion = moduleVersion,
                scopeSignature = signature,
                resetEpoch = previous.resetEpoch,
                nowMs = crashTimeMs,
                maxStrikes = CRASH_THRESHOLD,
                strikeWindowMs = CRASH_WINDOW_MS,
            )
            nextCrashCount = next.strikes
            nextWindowStart = next.windowStartAtMs
            // 前回のクラッシュを計上するため、上限に達した今回の起動から抑止する。
            blocked = next.disabled
        } else if (previous.crashCount > 0 &&
            (nowMs < previous.windowStartMs || nowMs - previous.windowStartMs > CRASH_WINDOW_MS)
        ) {
            nextCrashCount = 0
            nextWindowStart = 0L
        }

        val nextState = GuardState(
            moduleVersion = moduleVersion,
            hostVersion = hostVersion,
            fingerprint = fingerprint,
            resetEpoch = effectiveEpoch,
            pending = !blocked,
            pendingStartMs = if (blocked) 0L else nowMs,
            crashCount = nextCrashCount,
            windowStartMs = nextWindowStart,
            blocked = blocked,
            blockedAtMs = if (blocked) nowMs else 0L,
            updatedAtMs = nowMs,
            lastPid = currentPid,
            lastExitTimestamp = maxNewExitTs,
        )
        writeStateLocked(nextState)
        LaunchDecision(
            allowed = !blocked,
            blocked = blocked,
            crashCount = nextCrashCount,
            resetEpoch = effectiveEpoch,
        )
    }

    /**
     * 起動後 15 秒間の安定動作を確認した後に呼び出し、pending 状態と連続クラッシュ計数を解除する。
     */
    fun healthy(
        nowMs: Long = System.currentTimeMillis(),
        currentPid: Int = 0,
    ): GuardState = withLock {
        val current = readStateLocked()
        if (current.blocked) return@withLock current
        if (currentPid > 0 && current.lastPid > 0 && current.lastPid != currentPid) return@withLock current
        val clean = CrashGuardPolicy.evaluateHealthy(
            current.moduleVersion,
            scopeSignature(current.hostVersion, current.fingerprint),
            current.resetEpoch,
        )
        val updated = current.copy(
            pending = false,
            pendingStartMs = 0L,
            crashCount = clean.strikes,
            windowStartMs = clean.windowStartAtMs,
            updatedAtMs = nowMs,
        )
        writeStateLocked(updated)
        updated
    }

    /** 現在の永続状態を読み取る（テスト・診断用）。 */
    fun readState(): GuardState = withLock { readStateLocked() }

    private inline fun <T> withLock(block: () -> T): T {
        if (!guardDir.exists()) guardDir.mkdirs()
        return FileChannel.open(
            lockFile.toPath(),
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.WRITE,
        ).use { channel ->
            channel.lock().use { block() }
        }
    }

    private fun readStateLocked(): GuardState {
        if (!stateFile.isFile) return GuardState()
        val props = Properties()
        runCatching {
            FileInputStream(stateFile).use { props.load(it) }
        }.onFailure {
            return GuardState()
        }
        val schema = props.getProperty(PROP_SCHEMA)?.toIntOrNull() ?: 0
        if (schema != SCHEMA_VERSION) return GuardState()
        return GuardState(
            moduleVersion = props.getProperty(PROP_MODULE_VERSION)?.toIntOrNull() ?: 0,
            hostVersion = props.getProperty(PROP_HOST_VERSION)?.toLongOrNull() ?: 0L,
            fingerprint = props.getProperty(PROP_FINGERPRINT).orEmpty(),
            resetEpoch = props.getProperty(PROP_RESET_EPOCH)?.toLongOrNull() ?: 0L,
            pending = props.getProperty(PROP_PENDING)?.toBooleanStrictOrNull() ?: false,
            pendingStartMs = props.getProperty(PROP_PENDING_START_MS)?.toLongOrNull() ?: 0L,
            crashCount = props.getProperty(PROP_CRASH_COUNT)?.toIntOrNull() ?: 0,
            windowStartMs = props.getProperty(PROP_WINDOW_START_MS)?.toLongOrNull() ?: 0L,
            blocked = props.getProperty(PROP_BLOCKED)?.toBooleanStrictOrNull() ?: false,
            blockedAtMs = props.getProperty(PROP_BLOCKED_AT_MS)?.toLongOrNull() ?: 0L,
            updatedAtMs = props.getProperty(PROP_UPDATED_AT_MS)?.toLongOrNull() ?: 0L,
            lastPid = props.getProperty(PROP_LAST_PID)?.toIntOrNull() ?: 0,
            lastExitTimestamp = props.getProperty(PROP_LAST_EXIT_TIMESTAMP)?.toLongOrNull() ?: 0L,
        )
    }

    private fun writeStateLocked(state: GuardState) {
        if (!guardDir.exists()) guardDir.mkdirs()
        val props = Properties().apply {
            setProperty(PROP_SCHEMA, SCHEMA_VERSION.toString())
            setProperty(PROP_MODULE_VERSION, state.moduleVersion.toString())
            setProperty(PROP_HOST_VERSION, state.hostVersion.toString())
            setProperty(PROP_FINGERPRINT, state.fingerprint)
            setProperty(PROP_RESET_EPOCH, state.resetEpoch.toString())
            setProperty(PROP_PENDING, state.pending.toString())
            setProperty(PROP_PENDING_START_MS, state.pendingStartMs.toString())
            setProperty(PROP_CRASH_COUNT, state.crashCount.toString())
            setProperty(PROP_WINDOW_START_MS, state.windowStartMs.toString())
            setProperty(PROP_BLOCKED, state.blocked.toString())
            setProperty(PROP_BLOCKED_AT_MS, state.blockedAtMs.toString())
            setProperty(PROP_UPDATED_AT_MS, state.updatedAtMs.toString())
            setProperty(PROP_LAST_PID, state.lastPid.toString())
            setProperty(PROP_LAST_EXIT_TIMESTAMP, state.lastExitTimestamp.toString())
        }
        FileOutputStream(tempFile).use { output ->
            props.store(output, "GalleryOneDriveBridge CrashGuard")
            output.flush()
            output.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                stateFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: UnsupportedOperationException) {
            Files.move(
                tempFile.toPath(),
                stateFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val HEALTHY_DELAY_MS = 15_000L
        const val CRASH_WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        const val CRASH_THRESHOLD = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        const val GUARD_DIR_NAME = "galleryonedrive_guard"
        const val GUARD_FILE_NAME = "guard.properties"
        const val LOCK_FILE_NAME = "guard.lock"

        private const val PROP_SCHEMA = "schemaVersion"
        private const val PROP_MODULE_VERSION = "moduleVersion"
        private const val PROP_HOST_VERSION = "hostVersion"
        private const val PROP_FINGERPRINT = "fingerprint"
        private const val PROP_RESET_EPOCH = "resetEpoch"
        private const val PROP_PENDING = "pending"
        private const val PROP_PENDING_START_MS = "pendingStartMs"
        private const val PROP_CRASH_COUNT = "crashCount"
        private const val PROP_WINDOW_START_MS = "windowStartMs"
        private const val PROP_BLOCKED = "blocked"
        private const val PROP_BLOCKED_AT_MS = "blockedAtMs"
        private const val PROP_UPDATED_AT_MS = "updatedAtMs"
        private const val PROP_LAST_PID = "lastPid"
        private const val PROP_LAST_EXIT_TIMESTAMP = "lastExitTimestamp"

        /** ホストの終了履歴を取得する。取得できない場合は履歴なしとして扱う。 */
        fun collectExitRecords(context: Context): List<ExitRecord> = runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 16).map { info ->
                ExitRecord(info.pid, info.reason, info.importance, info.timestamp)
            }
        }.getOrDefault(emptyList())

        fun isCrashExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> true
            ApplicationExitInfo.REASON_ANR ->
                record.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        fun isBenignExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
            ApplicationExitInfo.REASON_ANR ->
                record.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        private fun scopeSignature(hostVersion: Long, fingerprint: String): String = "$fingerprint|$hostVersion"

        private fun validTimestamp(timestampMs: Long, nowMs: Long): Long =
            if (timestampMs in 1L..nowMs) timestampMs else nowMs

        private fun maxExitTimestamp(exits: List<ExitRecord>, nowMs: Long): Long =
            exits.maxOfOrNull { validTimestamp(it.timestampMs, nowMs) } ?: 0L

        /** ホストの DE ストレージ専用サブディレクトリを用いたインスタンスを生成する。 */
        fun forContext(context: Context): GalleryCrashGuard {
            val deContext = context.createDeviceProtectedStorageContext()
            return GalleryCrashGuard(File(deContext.filesDir, GUARD_DIR_NAME))
        }
    }
}

/**
 * モジュール側アプリと CloudCatalogProvider 間で CrashGuard の保護状態と `resetEpoch` を管理するストア。
 * すべての永続書き込みで `commit()` を使用する。
 */
internal object GalleryGuardStore {
    private const val TAG = "OneDriveGalleryBridge"
    private const val PREFS_NAME = "gallery_crash_guard"
    private const val GALLERY_PACKAGE = "com.sec.android.gallery3d"

    const val METHOD_GET_EPOCH = "guard_get_epoch"
    const val METHOD_REPORT = "guard_report"
    const val KEY_RESET_EPOCH = "guard_reset_epoch"
    const val KEY_BLOCKED = "guard_blocked"
    const val KEY_CRASH_COUNT = "guard_crash_count"
    const val KEY_MODULE_VERSION = "guard_module_version"
    const val KEY_HOST_VERSION = "guard_host_version"
    const val KEY_FINGERPRINT = "guard_fingerprint"
    const val KEY_UPDATED_AT = "guard_updated_at"

    /** 設定アプリ UI 表示用の保護状態スナップショット。 */
    data class UiStatus(
        val blocked: Boolean,
        val crashCount: Int,
        val resetEpoch: Long,
        val updatedAtMs: Long,
    )

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 現在の手動リセット世代（resetEpoch）を読み取る。 */
    @Synchronized
    fun readResetEpoch(context: Context): Long = readResetEpoch(prefs(context))

    internal fun readResetEpoch(store: SharedPreferences): Long =
        store.getLong(KEY_RESET_EPOCH, 0L)

    /** ホストから報告された保護状態を `commit()` で保存する。 */
    @Synchronized
    fun recordReport(context: Context, extras: Bundle) {
        recordReport(
            store = prefs(context),
            blocked = extras.getBoolean(KEY_BLOCKED, false),
            crashCount = extras.getInt(KEY_CRASH_COUNT, 0),
            reportEpoch = extras.getLong(KEY_RESET_EPOCH, 0L),
            moduleVersion = extras.getInt(KEY_MODULE_VERSION, 0),
            hostVersion = extras.getLong(KEY_HOST_VERSION, 0L),
            fingerprint = extras.getString(KEY_FINGERPRINT).orEmpty(),
            updatedAtMs = extras.getLong(KEY_UPDATED_AT, System.currentTimeMillis()),
        )
    }

    internal fun recordReport(
        store: SharedPreferences,
        blocked: Boolean,
        crashCount: Int,
        reportEpoch: Long,
        moduleVersion: Int,
        hostVersion: Long,
        fingerprint: String,
        updatedAtMs: Long,
    ): Boolean {
        val currentEpoch = store.getLong(KEY_RESET_EPOCH, 0L)
        if (reportEpoch < currentEpoch) {
            // 手動リセット前の古いプロセスからの遅延報告でリセット結果を上書きしない。
            return false
        }
        return store.edit()
            .putLong(KEY_RESET_EPOCH, maxOf(currentEpoch, reportEpoch))
            .putBoolean(KEY_BLOCKED, blocked)
            .putInt(KEY_CRASH_COUNT, crashCount.coerceAtLeast(0))
            .putInt(KEY_MODULE_VERSION, moduleVersion)
            .putLong(KEY_HOST_VERSION, hostVersion)
            .putString(KEY_FINGERPRINT, fingerprint)
            .putLong(KEY_UPDATED_AT, updatedAtMs)
            .commit()
    }

    /** 設定アプリから手動リセットを実行し、`resetEpoch` を更新して `commit()` で永続化する。 */
    @Synchronized
    fun requestManualReset(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        requestManualReset(prefs(context), nowMs)

    internal fun requestManualReset(
        store: SharedPreferences,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val nextEpoch = store.getLong(KEY_RESET_EPOCH, 0L) + 1L
        return store.commitOrRestore(KEY_RESET_EPOCH, KEY_BLOCKED, KEY_CRASH_COUNT, KEY_UPDATED_AT) {
            putLong(KEY_RESET_EPOCH, nextEpoch)
            putBoolean(KEY_BLOCKED, false)
            putInt(KEY_CRASH_COUNT, 0)
            putLong(KEY_UPDATED_AT, nowMs)
        }
    }

    /** UI 表示用に現在の保護状態を取得する。バージョン・Fingerprint 更新時は自動で通常扱いとする。 */
    @Synchronized
    fun readUiStatus(context: Context): UiStatus {
        val hostVersion = runCatching {
            context.packageManager.getPackageInfo(
                GALLERY_PACKAGE,
                PackageManager.PackageInfoFlags.of(0),
            ).longVersionCode
        }.getOrDefault(0L)
        return readUiStatus(
            store = prefs(context),
            currentModuleVersion = BuildConfig.VERSION_CODE,
            currentHostVersion = hostVersion,
            currentFingerprint = Build.FINGERPRINT,
        )
    }

    internal fun readUiStatus(
        store: SharedPreferences,
        currentModuleVersion: Int,
        currentHostVersion: Long,
        currentFingerprint: String,
    ): UiStatus {
        val epoch = store.getLong(KEY_RESET_EPOCH, 0L)
        val savedModule = store.getInt(KEY_MODULE_VERSION, 0)
        val savedHost = store.getLong(KEY_HOST_VERSION, 0L)
        val savedFingerprint = store.getString(KEY_FINGERPRINT, "").orEmpty()
        val updatedAt = store.getLong(KEY_UPDATED_AT, 0L)
        val rawBlocked = store.getBoolean(KEY_BLOCKED, false)
        val rawCount = store.getInt(KEY_CRASH_COUNT, 0)

        val stale = savedModule != 0 && (
            savedModule != currentModuleVersion ||
                (currentHostVersion > 0L && savedHost > 0L && savedHost != currentHostVersion) ||
                (savedFingerprint.isNotEmpty() && savedFingerprint != currentFingerprint)
            )
        if (stale) {
            return UiStatus(blocked = false, crashCount = 0, resetEpoch = epoch, updatedAtMs = updatedAt)
        }
        return UiStatus(blocked = rawBlocked, crashCount = rawCount, resetEpoch = epoch, updatedAtMs = updatedAt)
    }

    /** ホスト側から `acquireUnstableContentProviderClient` 経由で `resetEpoch` を取得する。 */
    fun fetchRemoteResetEpoch(context: Context): Long {
        val client = runCatching {
            context.contentResolver.acquireUnstableContentProviderClient(CloudCatalogProvider.AUTHORITY)
        }.getOrNull() ?: return 0L
        return try {
            val reply = client.call(METHOD_GET_EPOCH, null, null)
            reply?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L
        } catch (error: Throwable) {
            Log.w(TAG, "CrashGuard resetEpoch fetch skipped: ${error.javaClass.simpleName}")
            0L
        } finally {
            runCatching { client.close() }
        }
    }

    /** ホスト側から `acquireUnstableContentProviderClient` 経由で保護状態を報告する。 */
    fun reportRemoteStatus(
        context: Context,
        blocked: Boolean,
        crashCount: Int,
        resetEpoch: Long,
        moduleVersion: Int,
        hostVersion: Long,
        fingerprint: String,
    ) {
        val client = runCatching {
            context.contentResolver.acquireUnstableContentProviderClient(CloudCatalogProvider.AUTHORITY)
        }.getOrNull() ?: return
        try {
            client.call(
                METHOD_REPORT,
                null,
                Bundle().apply {
                    putBoolean(KEY_BLOCKED, blocked)
                    putInt(KEY_CRASH_COUNT, crashCount)
                    putLong(KEY_RESET_EPOCH, resetEpoch)
                    putInt(KEY_MODULE_VERSION, moduleVersion)
                    putLong(KEY_HOST_VERSION, hostVersion)
                    putString(KEY_FINGERPRINT, fingerprint)
                    putLong(KEY_UPDATED_AT, System.currentTimeMillis())
                },
            )
        } catch (error: Throwable) {
            Log.w(TAG, "CrashGuard status report skipped: ${error.javaClass.simpleName}")
        } finally {
            runCatching { client.close() }
        }
    }
}
