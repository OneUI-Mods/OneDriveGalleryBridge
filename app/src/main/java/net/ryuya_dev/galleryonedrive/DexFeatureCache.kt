package net.ryuya_dev.galleryonedrive

import android.content.ContentProviderClient
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 機能ごとに独立した DexKit 解析結果を永続キャッシュするヘルパー。
 * APK 世代キーが一致した場合は libdexkit.so をロードせずキャッシュから即座に復元する。
 */
internal object DexFeatureCache {
    private const val TAG = "OneDriveGalleryBridge"
    const val SCHEMA_VERSION = 2
    const val METHOD_READ = "dexkit_cache_read"
    const val METHOD_READ_BATCH = "dexkit_cache_read_batch"
    const val METHOD_WRITE = "dexkit_cache_write"
    const val KEY_CACHE_KEY = "dexkit_cache_key"
    const val KEY_CACHE_KEYS = "dexkit_cache_keys"
    const val KEY_ENTRIES = "dexkit_entries"
    const val KEY_HIT = "dexkit_hit"
    const val KEY_STATE = "dexkit_state"
    const val KEY_KEYS = "dexkit_keys"
    const val KEY_VALUES = "dexkit_values"

    internal const val STATE_READY = "ready"
    internal const val STATE_MISSING = "missing"
    private const val PREFS_NAME = "dexkit_feature_cache"
    internal const val MAX_STORED_ENTRIES = 64

    /** 個々の APK ファイルの識別情報。 */
    internal data class ApkFileIdentity(
        val path: String,
        val length: Long,
        val lastModified: Long,
    )

    /** ホストパッケージの世代識別情報（バージョン・更新時刻・全 APK）。 */
    internal data class HostIdentity(
        val versionCode: Long,
        val lastUpdateTime: Long,
        val apks: List<ApkFileIdentity>,
        val primaryApkPath: String,
    )

    internal data class CachedEntry(
        val state: String,
        val bindings: Map<String, String>,
        val updatedAtMs: Long = 0L,
    )

    private class LazyBridge(val apkPath: String, val context: Context?) : AutoCloseable {
        private var bridge: DexKitBridge? = null

        fun obtain(): DexKitBridge {
            bridge?.let { return it }
            loadNative(context)
            return DexKitBridge.create(apkPath).apply {
                setThreadNum(2)
                bridge = this
            }
        }

        override fun close() {
            bridge?.close()
            bridge = null
        }
    }

    private val memory = ConcurrentHashMap<String, CachedEntry>()
    private val activeBridge = ThreadLocal<LazyBridge>()
    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var nativeLoaded = false

    /** モジュール APK 情報を登録し、Samsung Gallery プロセス内でも libdexkit.so をロード可能にする。 */
    fun configureModule(info: ApplicationInfo) {
        moduleInfo = info
    }

    /** 初回キャッシュミス時のみ DexKitBridge を遅延共有して APK 解析回数を 1 回に抑える。 */
    fun <T> withLazyBridge(context: Context?, apkPath: String?, block: () -> T): T {
        val file = apkPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isFile && it.canRead() }
            ?: return block()
        val previous = activeBridge.get()
        if (previous != null && previous.apkPath == file.path) return block()
        val current = LazyBridge(file.path, context)
        activeBridge.set(current)
        return try {
            block()
        } finally {
            if (previous == null) activeBridge.remove() else activeBridge.set(previous)
            runCatching { current.close() }
        }
    }

    /** 既存呼び出し向けのオーバーロード。 */
    fun <T> withLazyBridge(apkPath: String?, block: () -> T): T = withLazyBridge(null, apkPath, block)

    private fun resolveActiveModuleInfo(context: Context?): ApplicationInfo? {
        val cached = moduleInfo
        if (cached != null) {
            val nativeOk = cached.nativeLibraryDir?.let { File(it, "libdexkit.so").isFile } == true
            val apkOk = cached.sourceDir?.let { File(it).isFile } == true
            if (nativeOk || apkOk) return cached
        }
        val refreshed = runCatching {
            context?.packageManager?.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)
        }.getOrNull()
        if (refreshed != null) {
            moduleInfo = refreshed
            return refreshed
        }
        return cached
    }

    @Synchronized
    private fun loadNative(context: Context?) {
        if (nativeLoaded) return
        val info = resolveActiveModuleInfo(context)
        if (info == null) {
            System.loadLibrary("dexkit")
        } else {
            val extracted = File(info.nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                System.load(extracted.absolutePath)
            } else {
                val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
                val entry = ZipFile(info.sourceDir).use { zip ->
                    abis.map { "lib/$it/libdexkit.so" }.firstOrNull { name ->
                        zip.getEntry(name)?.method == ZipEntry.STORED
                    }
                }
                if (entry != null) System.load("${info.sourceDir}!/$entry")
                else System.loadLibrary("dexkit")
            }
        }
        nativeLoaded = true
    }

    /**
     * スキーマ版・モジュール版・SDK_INT・Build.FINGERPRINT・ホスト longVersionCode・
     * ホスト lastUpdateTime・全 APK (sourceDir + splitSourceDirs) を含めた世代キャッシュキーを構築する。
     */
    internal fun buildKey(
        feature: String,
        schemaVersion: Int,
        moduleVersion: Int,
        sdkInt: Int,
        fingerprint: String,
        hostVersionCode: Long,
        hostLastUpdateTime: Long,
        apks: List<ApkFileIdentity>,
    ): String {
        val apkPart = apks
            .sortedBy { it.path }
            .joinToString(";") { "${it.path}:${it.length}:${it.lastModified}" }
        return "$feature|s$schemaVersion|m$moduleVersion|sdk$sdkInt|$fingerprint|hv$hostVersionCode|hu$hostLastUpdateTime|$apkPart"
    }

    private fun collectHostIdentity(context: Context?, fallbackApkPath: String?): HostIdentity? {
        val appInfo = context?.applicationInfo
        val paths = LinkedHashSet<String>()
        appInfo?.sourceDir?.takeIf { it.isNotEmpty() }?.let(paths::add)
        appInfo?.splitSourceDirs?.forEach { split ->
            if (!split.isNullOrEmpty()) paths.add(split)
        }
        fallbackApkPath?.takeIf { it.isNotEmpty() }?.let(paths::add)

        val apks = paths.mapNotNull { path ->
            val file = File(path)
            if (file.isFile && file.canRead()) {
                ApkFileIdentity(file.path, file.length(), file.lastModified())
            } else {
                null
            }
        }
        if (apks.isEmpty()) return null
        val primary = fallbackApkPath?.takeIf { path -> apks.any { it.path == path } }
            ?: appInfo?.sourceDir?.takeIf { path -> apks.any { it.path == path } }
            ?: apks.first().path

        val packageInfo = runCatching {
            context?.packageManager?.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
        }.getOrNull()

        return HostIdentity(
            versionCode = packageInfo?.longVersionCode ?: 0L,
            lastUpdateTime = packageInfo?.lastUpdateTime ?: 0L,
            apks = apks,
            primaryApkPath = primary,
        )
    }

    private fun currentKey(feature: String, identity: HostIdentity): String = buildKey(
        feature = feature,
        schemaVersion = SCHEMA_VERSION,
        moduleVersion = BuildConfig.VERSION_CODE,
        sdkInt = Build.VERSION.SDK_INT,
        fingerprint = Build.FINGERPRINT,
        hostVersionCode = identity.versionCode,
        hostLastUpdateTime = identity.lastUpdateTime,
        apks = identity.apks,
    )

    /**
     * 複数機能のキャッシュを 1 回の unstable ContentProvider IPC でまとめて読み出し、
     * メモリキャッシュへ展開した上でヒットした機能名セットを返す。
     */
    fun readBatch(context: Context, features: List<String>): Set<String> {
        if (features.isEmpty()) return emptySet()
        val identity = collectHostIdentity(context, context.applicationInfo.sourceDir) ?: return emptySet()
        val hits = LinkedHashSet<String>()
        val missingKeys = ArrayList<String>()
        val keyToFeature = LinkedHashMap<String, String>()

        for (feature in features) {
            val key = currentKey(feature, identity)
            if (memory.containsKey(key)) {
                hits.add(feature)
            } else {
                missingKeys.add(key)
                keyToFeature[key] = feature
            }
        }
        if (missingKeys.isEmpty()) return hits

        val remote = readBatchRemote(context, missingKeys)
        for ((key, entry) in remote) {
            memory[key] = entry
            keyToFeature[key]?.let(hits::add)
        }
        return hits
    }

    /**
     * 機能単位で DexKit 解析を実行またはキャッシュから復元する。
     * `allowScan = false` の場合はキャッシュヒット時のみ結果を返し、スキャンは一切行わない。
     */
    fun resolve(
        context: Context?,
        apkPath: String?,
        feature: String,
        allowScan: Boolean = true,
        scan: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val identity = collectHostIdentity(context, apkPath) ?: return null
        val key = currentKey(feature, identity)

        memory[key]?.let { cached ->
            return cached.bindings.takeIf { cached.state == STATE_READY }
        }
        if (!allowScan) return null

        val persisted = context?.let { readRemote(it, key) }
        if (persisted != null) {
            memory[key] = persisted
            return persisted.bindings.takeIf { persisted.state == STATE_READY }
        }

        val apk = File(identity.primaryApkPath)
        val entry = runCatching {
            val shared = activeBridge.get()?.takeIf { it.apkPath == apk.path }
            val found = if (shared != null) {
                scan(shared.obtain())
            } else {
                loadNative(context)
                DexKitBridge.create(apk.path).use { bridge ->
                    bridge.setThreadNum(2)
                    scan(bridge)
                }
            }
            val now = System.currentTimeMillis()
            if (found != null && found.isNotEmpty()) {
                Log.i(TAG, "DEXKIT_RESOLVED feature=$feature bindings=${found.size}")
                CachedEntry(STATE_READY, found, now)
            } else {
                Log.w(TAG, "DEXKIT_UNMATCHED feature=$feature apk=${apk.name}")
                CachedEntry(STATE_MISSING, emptyMap(), now)
            }
        }.onFailure { error ->
            Log.w(TAG, "DEXKIT_FAILED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
        }.getOrNull() ?: return null

        memory[key] = entry
        context?.let { writeRemote(it, key, entry) }
        return entry.bindings.takeIf { entry.state == STATE_READY }
    }

    private inline fun <T> withUnstableProvider(
        context: Context,
        block: (ContentProviderClient) -> T,
    ): T? {
        val client = runCatching {
            context.contentResolver.acquireUnstableContentProviderClient(CloudCatalogProvider.AUTHORITY)
        }.getOrNull() ?: return null
        return try {
            block(client)
        } catch (error: Throwable) {
            Log.w(TAG, "DexKit cache IPC skipped: ${error.javaClass.simpleName}")
            null
        } finally {
            runCatching { client.close() }
        }
    }

    private fun readRemote(context: Context, key: String): CachedEntry? {
        val reply = withUnstableProvider(context) { client ->
            client.call(
                METHOD_READ,
                null,
                Bundle().apply { putString(KEY_CACHE_KEY, key) },
            )
        } ?: return null
        return parseReplyBundle(reply)
    }

    private fun readBatchRemote(context: Context, keys: List<String>): Map<String, CachedEntry> {
        val reply = withUnstableProvider(context) { client ->
            client.call(
                METHOD_READ_BATCH,
                null,
                Bundle().apply { putStringArrayList(KEY_CACHE_KEYS, ArrayList(keys)) },
            )
        } ?: return emptyMap()
        val entriesBundle = reply.getBundle(KEY_ENTRIES) ?: return emptyMap()
        val result = LinkedHashMap<String, CachedEntry>()
        for (key in keys) {
            val itemBundle = entriesBundle.getBundle(key) ?: continue
            val parsed = parseReplyBundle(itemBundle) ?: continue
            result[key] = parsed
        }
        return result
    }

    private fun parseReplyBundle(reply: Bundle): CachedEntry? {
        if (!reply.getBoolean(KEY_HIT, false)) return null
        val state = reply.getString(KEY_STATE) ?: return null
        val keys = reply.getStringArrayList(KEY_KEYS).orEmpty()
        val values = reply.getStringArrayList(KEY_VALUES).orEmpty()
        if (keys.size != values.size) return null
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) map[keys[i]] = values[i]
        return CachedEntry(state, map)
    }

    private fun writeRemote(context: Context, key: String, entry: CachedEntry) {
        val keys = ArrayList<String>(entry.bindings.size)
        val values = ArrayList<String>(entry.bindings.size)
        for ((k, v) in entry.bindings) {
            keys.add(k)
            values.add(v)
        }
        withUnstableProvider(context) { client ->
            client.call(
                METHOD_WRITE,
                null,
                Bundle().apply {
                    putString(KEY_CACHE_KEY, key)
                    putString(KEY_STATE, entry.state)
                    putStringArrayList(KEY_KEYS, keys)
                    putStringArrayList(KEY_VALUES, values)
                },
            )
        }
    }

    @Synchronized
    fun readFromStore(context: Context, key: String): Bundle {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val decoded = readFromPreferences(prefs, key)
            ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        return encodeReplyBundle(decoded)
    }

    /** 複数キーのキャッシュを 1 回のストア参照でまとめて返す。 */
    @Synchronized
    fun readBatchFromStore(context: Context, keys: List<String>): Bundle {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = Bundle()
        for (key in keys) {
            if (key.isEmpty()) continue
            val decoded = readFromPreferences(prefs, key) ?: continue
            entries.putBundle(key, encodeReplyBundle(decoded))
        }
        return Bundle().apply {
            putBundle(KEY_ENTRIES, entries)
        }
    }

    private fun encodeReplyBundle(decoded: CachedEntry): Bundle {
        val keys = ArrayList<String>(decoded.bindings.size)
        val values = ArrayList<String>(decoded.bindings.size)
        for ((k, v) in decoded.bindings) {
            keys.add(k)
            values.add(v)
        }
        return Bundle().apply {
            putBoolean(KEY_HIT, true)
            putString(KEY_STATE, decoded.state)
            putStringArrayList(KEY_KEYS, keys)
            putStringArrayList(KEY_VALUES, values)
        }
    }

    @Synchronized
    fun writeToStore(
        context: Context,
        key: String,
        state: String,
        keys: List<String>,
        values: List<String>,
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        writeToPreferences(prefs, key, state, keys, values, System.currentTimeMillis())
    }

    internal fun readFromPreferences(prefs: SharedPreferences, key: String): CachedEntry? {
        val raw = prefs.getString(key, null) ?: return null
        return decode(raw)
    }

    /**
     * 同一機能の古い世代エントリを削除し、上限（64 件）超過時は全消去ではなく
     * 最も古いエントリのみを削除して `commit()` で同期永続化する。
     */
    internal fun writeToPreferences(
        prefs: SharedPreferences,
        key: String,
        state: String,
        keys: List<String>,
        values: List<String>,
        nowMs: Long = System.currentTimeMillis(),
        maxEntries: Int = MAX_STORED_ENTRIES,
    ): Boolean {
        if (keys.size != values.size || key.isEmpty()) return false
        val edit = prefs.edit()
        val featurePrefix = key.substringBefore('|') + "|"
        val snapshot = prefs.all
        val remaining = ArrayList<Pair<String, Long>>()

        for ((existingKey, rawValue) in snapshot) {
            if (existingKey == key) continue
            if (existingKey.startsWith(featurePrefix)) {
                edit.remove(existingKey)
            } else {
                val ts = (rawValue as? String)?.let(::decode)?.updatedAtMs ?: 0L
                remaining.add(existingKey to ts)
            }
        }

        val allowedExisting = (maxEntries - 1).coerceAtLeast(0)
        if (remaining.size > allowedExisting) {
            val evictCount = remaining.size - allowedExisting
            remaining
                .sortedWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
                .take(evictCount)
                .forEach { (evictKey, _) -> edit.remove(evictKey) }
        }

        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) map[keys[i]] = values[i]
        edit.putString(key, encode(CachedEntry(state, map, nowMs)))
        return edit.commit()
    }

    internal fun encode(entry: CachedEntry): String = buildString {
        append(entry.state)
        if (entry.updatedAtMs > 0L) append('|').append(entry.updatedAtMs)
        for ((k, v) in entry.bindings) append('\n').append(k).append('=').append(v)
    }

    internal fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val header = lines.firstOrNull() ?: return null
        val sepIndex = header.indexOf('|')
        val state = if (sepIndex >= 0) header.substring(0, sepIndex) else header
        if (state != STATE_READY && state != STATE_MISSING) return null
        val updatedAt = if (sepIndex >= 0) header.substring(sepIndex + 1).toLongOrNull() ?: 0L else 0L
        val bindings = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(state, bindings, updatedAt)
    }
}
