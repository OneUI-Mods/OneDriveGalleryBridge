package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.pm.ApplicationInfo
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
    const val METHOD_READ = "dexkit_cache_read"
    const val METHOD_WRITE = "dexkit_cache_write"
    const val KEY_CACHE_KEY = "dexkit_cache_key"
    const val KEY_HIT = "dexkit_hit"
    const val KEY_STATE = "dexkit_state"
    const val KEY_KEYS = "dexkit_keys"
    const val KEY_VALUES = "dexkit_values"

    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val PREFS_NAME = "dexkit_feature_cache"
    private const val MAX_STORED_ENTRIES = 64

    private data class CachedEntry(val state: String, val bindings: Map<String, String>)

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

    internal fun buildKey(feature: String, apkPath: String, lastModified: Long, length: Long, moduleVersion: Int): String =
        "$feature|$moduleVersion|$length|$lastModified|$apkPath"

    /** 機能単位で DexKit 解析を実行またはキャッシュから復元する。 */
    fun resolve(
        context: Context?,
        apkPath: String?,
        feature: String,
        scan: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val apk = apkPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isFile && it.canRead() }
            ?: return null
        val key = buildKey(feature, apk.path, apk.lastModified(), apk.length(), BuildConfig.VERSION_CODE)

        memory[key]?.let { cached ->
            return cached.bindings.takeIf { cached.state == STATE_READY }
        }
        val persisted = context?.let { readRemote(it, key) }
        if (persisted != null) {
            memory[key] = persisted
            return persisted.bindings.takeIf { persisted.state == STATE_READY }
        }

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
            if (found != null && found.isNotEmpty()) {
                Log.i(TAG, "DEXKIT_RESOLVED feature=$feature bindings=${found.size}")
                CachedEntry(STATE_READY, found)
            } else {
                Log.w(TAG, "DEXKIT_UNMATCHED feature=$feature apk=${apk.name}")
                CachedEntry(STATE_MISSING, emptyMap())
            }
        }.onFailure { error ->
            Log.w(TAG, "DEXKIT_FAILED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
        }.getOrNull() ?: return null

        memory[key] = entry
        context?.let { writeRemote(it, key, entry) }
        return entry.bindings.takeIf { entry.state == STATE_READY }
    }

    private fun readRemote(context: Context, key: String): CachedEntry? {
        val reply = runCatching {
            context.contentResolver.call(
                CloudCatalogProvider.ALBUMS,
                METHOD_READ,
                null,
                Bundle().apply { putString(KEY_CACHE_KEY, key) },
            )
        }.getOrNull() ?: return null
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
        runCatching {
            val keys = ArrayList<String>(entry.bindings.size)
            val values = ArrayList<String>(entry.bindings.size)
            for ((k, v) in entry.bindings) {
                keys.add(k)
                values.add(v)
            }
            context.contentResolver.call(
                CloudCatalogProvider.ALBUMS,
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
        val raw = prefs.getString(key, null) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        val decoded = decode(raw) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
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
    fun writeToStore(context: Context, key: String, state: String, keys: List<String>, values: List<String>) {
        if (keys.size != values.size) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        val featurePrefix = key.substringBefore('|') + "|"
        for (existing in prefs.all.keys) {
            if (existing != key && existing.startsWith(featurePrefix)) edit.remove(existing)
        }
        if (prefs.all.size >= MAX_STORED_ENTRIES) edit.clear()
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) map[keys[i]] = values[i]
        edit.putString(key, encode(CachedEntry(state, map))).apply()
    }

    private fun encode(entry: CachedEntry): String = buildString {
        append(entry.state)
        for ((k, v) in entry.bindings) append('\n').append(k).append('=').append(v)
    }

    private fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val state = lines.firstOrNull()?.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val bindings = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(state, bindings)
    }
}
