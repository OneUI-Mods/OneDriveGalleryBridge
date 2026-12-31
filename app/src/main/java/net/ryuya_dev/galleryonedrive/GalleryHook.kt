package net.ryuya_dev.galleryonedrive

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.database.MergeCursor
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.ProcessGuards
import dev.ryuya.xposedkit.UnlockGate
import java.lang.reflect.Method
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/** Samsung Gallery 内にのみ OneDrive 連携行を追加するフック（Samsung DB への書き込みは行わない）。 */
class GalleryHook : XposedModule() {
    private var process = ""
    @Volatile private var albumBindings = emptyMap<Int, List<CloudAlbumCover>>()
    @Volatile private var deoptSession: AutoDeoptSession? = null
    private val deoptimizedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val attached = AtomicBoolean(false)
    private val installedFeatures = ConcurrentHashMap.newKeySet<String>()
    // 遅延した安定動作の報告も受け付け、すべての作業が終わったら待機スレッドを解放する。
    private val worker = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "GalleryBridgeDexWorker").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        process = param.processName
        DexFeatureCache.configureModule(moduleApplicationInfo)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!isTargetGalleryProcess(param.packageName, process, param.isFirstPackage)) {
            detach()
            return
        }
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        hook(attach).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed()
            val app = chain.thisObject as? Application
            if (app?.packageName == GALLERY && attached.compareAndSet(false, true)) {
                runCatching {
                    val loader = param.classLoader
                    UnlockGate.whenUnlocked(app) {
                        runCatching {
                            initializeGalleryBridge(app, loader)
                        }.onFailure { Log.e(TAG, "Gallery bridge initialization unavailable", it) }
                    }
                }.onFailure { Log.e(TAG, "Gallery unlock check failed", it) }
            }
            result
        }
    }

    /** CrashGuard 判定・1 回 IPC キャッシュ一括取得・ヒット分同期適用・ミス分バックグラウンド解析を実行する。 */
    private fun initializeGalleryBridge(app: Application, loader: ClassLoader) {
        val identity = DexFeatureCache.collectHostIdentity(app)
        val hostVersion = identity?.versionCode ?: runCatching {
            app.packageManager.getPackageInfo(
                GALLERY,
                PackageManager.PackageInfoFlags.of(0),
            ).longVersionCode
        }.getOrDefault(0L)
        val moduleVersion = BuildConfig.VERSION_CODE
        val fingerprint = Build.FINGERPRINT

        val guard = GalleryCrashGuard.forContext(app)
        val remoteResetEpoch = GalleryGuardStore.fetchRemoteResetEpoch(app)
        val currentPid = Process.myPid()
        val exits = GalleryCrashGuard.collectExitRecords(app)
        val decision = runCatching {
            guard.beginLaunch(
                moduleVersion, hostVersion, fingerprint, remoteResetEpoch,
                currentPid = currentPid,
                exits = exits,
            )
        }.getOrElse { error ->
            Log.w(TAG, "CrashGuard storage unavailable, continuing safely", error)
            GalleryCrashGuard.LaunchDecision(
                allowed = true,
                blocked = false,
                crashCount = 0,
                resetEpoch = remoteResetEpoch,
            )
        }

        worker.execute {
            GalleryGuardStore.reportRemoteStatus(
                context = app,
                blocked = decision.blocked,
                crashCount = decision.crashCount,
                resetEpoch = decision.resetEpoch,
                moduleVersion = moduleVersion,
                hostVersion = hostVersion,
                fingerprint = fingerprint,
            )
        }

        if (!decision.allowed) {
            Log.w(TAG, "Gallery bridge paused by CrashGuard (crashes=${decision.crashCount})")
            return
        }

        deoptSession?.retire()
        deoptimizedClasses.clear()
        val session = AutoDeoptSession(
            module = this,
            loader = loader,
            moduleInfo = runCatching { moduleApplicationInfo }.getOrNull(),
            moduleVersion = BuildConfig.VERSION_CODE,
            feature = "gallery_bridge",
            logTag = TAG,
        )
        deoptSession = session

        // 起動後 15 秒の安定動作を確認できたらメインスレッド応答確認のうえワーカーで healthy() を記録する。
        Handler(Looper.getMainLooper()).postDelayed({
            worker.execute {
                runCatching {
                    val state = guard.healthy(currentPid = currentPid)
                    GalleryGuardStore.reportRemoteStatus(
                        context = app,
                        blocked = state.blocked,
                        crashCount = state.crashCount,
                        resetEpoch = state.resetEpoch,
                        moduleVersion = moduleVersion,
                        hostVersion = hostVersion,
                        fingerprint = fingerprint,
                    )
                }.onFailure { Log.w(TAG, "CrashGuard healthy update skipped", it) }
            }
        }, GalleryCrashGuard.HEALTHY_DELAY_MS)

        // 1 回の unstable ContentProvider IPC で全 8 機能のキャッシュを一括取得する。
        val batch = DexFeatureCache.readBatch(app, identity, GalleryDexResolvers.ALL_FEATURES)
        val hitFeatures = batch.hits
        for (feature in GalleryDexResolvers.ALL_FEATURES) {
            if (feature in hitFeatures) {
                installFeature(app, loader, feature, batch)
            }
        }

        val missedFeatures = GalleryDexResolvers.ALL_FEATURES.filterNot { it in hitFeatures }
        if (missedFeatures.isEmpty()) {
            session.scheduleCallGraph(app)
            Log.i(TAG, "Gallery bridge attached synchronously from cache (${hitFeatures.size} features)")
            return
        }

        // キャッシュミス時はメインスレッドで同期スキャンせず、LazyBridge 共有のままバックグラウンドで解析する。
        worker.execute {
            runCatching {
                DexFeatureCache.withLazyBridge(app, identity?.primaryApkPath) {
                    for (feature in missedFeatures) {
                        installFeature(app, loader, feature, batch)
                    }
                }
                Log.i(TAG, "Gallery bridge background scan finished (${missedFeatures.size} features)")
            }.onFailure { Log.e(TAG, "Gallery bridge background DexKit scan failed", it) }
            session.scheduleCallGraph(app)
        }
    }

    private fun recordHook(method: Method) {
        deoptSession?.record(method)
        // 複数の機能が同じクラスをフックする場合も、第1層の最適化解除はクラスごとに一度だけ行う。
        if (deoptimizedClasses.add(method.declaringClass)) {
            deoptSession?.deoptimizeClassesSync(method.declaringClass)
        }
    }

    private fun installFeature(app: Application, loader: ClassLoader, feature: String, batch: DexFeatureCache.Batch) {
        if (!installedFeatures.add(feature)) return
        val tx = HookTransaction { error -> Log.w(TAG, "Gallery hook rollback failed ($feature)", error) }
        val hookedMethods = ArrayList<Method>()
        runCatching {
            when (feature) {
                GalleryDexResolvers.FEATURE_QUERY -> installQueryHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_THUMBNAIL -> installThumbnailHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_LOCAL_ALBUM -> installLocalAlbumHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_ALBUM_LIST -> installAlbumListHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_SECMP_FILE -> installSecMpFileHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_ALBUM_FILE_IDS -> installAlbumFileIdsHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_ONDEMAND_MEDIA -> installOnDemandMediaHook(app, loader, batch, tx, hookedMethods)
                GalleryDexResolvers.FEATURE_SETTINGS -> installGallerySettings(app, loader, batch, tx, hookedMethods)
            }
        }.onFailure {
            tx.rollback()
            installedFeatures.remove(feature)
            Log.e(TAG, "Gallery hook unavailable ($feature)", it)
            return
        }
        tx.commit()
        // 確定したフックだけを記録し、最適化解除の失敗が他の機能に波及しないようにする。
        runCatching { hookedMethods.forEach(::recordHook) }
            .onFailure { Log.w(TAG, "Gallery hook deoptimization failed ($feature)", it) }
    }

    /** どちらのクエリ入口でも、キーに応じて必要な引数だけを読み取る。 */
    private class QueryAccess(params: Class<*>) {
        private val getKey = params.getMethod("getDbKey")
        private val getAlbums = params.getMethod("getAlbumIdArray")
        private val getLimit = params.getMethod("getLimitSize")
        private val getOffset = params.getMethod("getLimitOffset")
        private val getFileId = params.getMethod("getFileId")
        private val getFileIds = params.getMethod("getFileIds")
        private val maxFileId = params.getField("maxFileId")

        fun overlay(app: Application, query: Any?, base: Cursor, includeAlbums: Boolean): Cursor {
            val key = getKey.invoke(query) as? String ?: return base
            val files = key == "mp://file/all" || key == "mp://file/allNoGroup"
            val paged = key == "mp://albums/files" || key == "mp://albums/files/fileIds" ||
                key == "mp://albums/files/fileIds_ordered"
            if (!files && !paged && !(includeAlbums && key == "mp://albums") &&
                key != "mp://albums/files/day" && key != "mp://albums/files/realratio" &&
                !(key.startsWith("mp://albums/files/") && key.endsWith("/count"))) return base

            val ids = if (files) NO_ALBUMS else getAlbums.invoke(query) as? IntArray ?: return base
            if (!files && ids.isEmpty()) return base
            if (!files && key != "mp://albums" && (ids.size != 1 || !GalleryRows.isCloudAlbumId(ids[0]))) return base
            if (BuildConfig.DEBUG && diagnosticQueries!!.getAndIncrement() < 120) {
                Log.i(TAG, "Gallery query key=$key albumIds=${ids.size} columns=${base.columnNames.joinToString(",")}")
            }
            return GalleryRows.overlay(app, key, ids,
                if (paged) (getLimit.invoke(query) as? Int)?.takeIf { it > 0 } ?: CATALOG_PAGE_SIZE else 0,
                if (paged) (getOffset.invoke(query) as? Int ?: 0).coerceAtLeast(0) else 0,
                if (files) getFileId.invoke(query) as? Long ?: -1L else -1L,
                if (files) getFileIds.invoke(query) as? String else null,
                if (key == "mp://albums/files/fileIds") maxFileId.getLong(query) else -1L, base)
        }
    }

    private fun installQueryHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveQuery(app, batch)
        val params = loader.loadDalClass(dex?.queryParams, DalClass.QUERY_PARAMS)
        val method = loader.withDalClass(dex?.queryOwner, DalClass.PROVIDER_MAP, DalClass.DB_COMPAT) {
            it.getDeclaredMethod("query", params)
        }
        val access = QueryAccess(params)
        val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed() as? Cursor ?: return@intercept null
            try {
                access.overlay(app, chain.args[0], result, includeAlbums = true)
            } catch (error: Throwable) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Gallery bridge row skipped", error)
                result
            }
        }
        tx.addHook(handle)
        hookedMethods.add(method)
        Log.i(TAG, "Gallery query bridge attached")
    }

    private fun installGallerySettings(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveSettings(app, batch)
        val owner = Class.forName(dex?.settingFragment ?: "com.samsung.android.gallery.settings.ui.SettingFragment", false, loader)
        val preference = Class.forName("androidx.preference.Preference", false, loader)
        val group = Class.forName("androidx.preference.PreferenceGroup", false, loader)
        val listener = Class.forName("androidx.preference.Preference\$OnPreferenceClickListener", false, loader)
        val builder = runCatching {
            Class.forName(dex?.basePreference ?: "com.samsung.android.gallery.settings.widget.BasePreference", false, loader)
                .getConstructor(Context::class.java)
        }.getOrElse { preference.getConstructor(Context::class.java) }
        val getScreen = owner.getMethod("getPreferenceScreen")
        val getActivity = owner.getMethod("getActivity")
        val find = group.getMethod("findPreference", CharSequence::class.java)
        val add = group.getMethod("addPreference", preference)
        val getParent = preference.getMethod("getParent")
        val getOrder = preference.getMethod("getOrder")
        val setOrder = preference.getMethod("setOrder", Int::class.javaPrimitiveType)
        val setKey = preference.getMethod("setKey", String::class.java)
        val setTitle = preference.getMethod("setTitle", CharSequence::class.java)
        val setSummary = preference.getMethod("setSummary", CharSequence::class.java)
        val setPersistent = preference.getMethod("setPersistent", Boolean::class.javaPrimitiveType)
        val onClick = preference.getMethod("setOnPreferenceClickListener", listener)
        val loadPref = owner.getDeclaredMethod("loadPreference")
        val handle = hook(loadPref).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                runCatching {
                    val fragment = chain.thisObject
                    val activity = getActivity.invoke(fragment) as? android.app.Activity ?: return@runCatching
                    val screen = getScreen.invoke(fragment) ?: return@runCatching
                    val key = "gallery_bridge_onedrive"
                    if (find.invoke(screen, key) != null) return@runCatching
                    val row = builder.newInstance(activity)
                    setKey.invoke(row, key)
                    setPersistent.invoke(row, false)
                    val title = localizedSyncTitle(activity.resources.configuration.locales[0])
                    setTitle.invoke(row, title)
                    setSummary.invoke(row, "Gallery Bridge")
                    val anchor = sequenceOf("cloud_sync", "google_cloud_sync", "samsung_cloud_sync")
                        .mapNotNull { find.invoke(screen, it) }.firstOrNull()
                    val parent = anchor?.let { getParent.invoke(it) }?.takeIf(group::isInstance) ?: screen
                    setOrder.invoke(row, (anchor?.let { getOrder.invoke(it) } as? Int) ?: -100)
                    onClick.invoke(row, java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(listener)) { proxy, method, args ->
                        when (method.name) {
                            "onPreferenceClick" -> {
                                openBridgeSettings(activity)
                                true
                            }
                            "hashCode" -> System.identityHashCode(proxy)
                            "equals" -> proxy === args?.firstOrNull()
                            "toString" -> "Gallery Bridge settings"
                            else -> null
                        }
                    })
                    add.invoke(parent, row)
                    if (BuildConfig.DEBUG) Log.i(TAG, "OneDrive settings entry attached")
                }.onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "OneDrive settings entry skipped", it) }
                result
            }
        tx.addHook(handle)
        hookedMethods.add(loadPref)
    }

    private fun openBridgeSettings(activity: android.app.Activity) {
        runCatching {
            val client = checkNotNull(
                activity.contentResolver.acquireUnstableContentProviderClient(CloudCatalogProvider.AUTHORITY)
            )
            val bundle = try {
                client.call(CloudCatalogProvider.OPEN_SETTINGS, null, null)
            } finally {
                runCatching { client.close() }
            }
            val ticket = checkNotNull(bundle?.getParcelable(CloudCatalogProvider.SETTINGS_TICKET,
                android.app.PendingIntent::class.java))
            val options = android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            )
            activity.startIntentSenderForResult(ticket.intentSender, -1, null, 0, 0, 0, options.toBundle())
        }.onFailure {
            Log.w(TAG, "OneDrive settings did not open", it)
            val message = localizedSettingsOpenError(activity.resources.configuration.locales[0])
            android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun installOnDemandMediaHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveOnDemandMedia(app, batch)
        val owner = Class.forName(dex?.timeline ?: "com.samsung.android.gallery.module.dataset.MediaDataTimeline2", false, loader)
        val blackboard = Class.forName(dex?.blackboard ?: "com.samsung.android.gallery.support.blackboard.Blackboard", false, loader)
        val method = owner.getDeclaredMethod("buildTempDataMapInternal", String::class.java,
            java.util.function.BooleanSupplier::class.java, blackboard, String::class.java)
        val mediaItem = Class.forName(dex?.mediaItem ?: "com.samsung.android.gallery.module.data.MediaItem", false, loader)
        val itemLoader = Class.forName(dex?.mediaItemLoader ?: "com.samsung.android.gallery.module.data.MediaItemLoader", false, loader)
            .getMethod("load", Cursor::class.java)
        val getFileId = mediaItem.getMethod("getFileId")
        val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val original = chain.proceed()
            try {
                @Suppress("UNCHECKED_CAST")
                val map = original as? HashMap<Long, Any> ?: return@intercept original
                val ids = (chain.args[0] as? String).orEmpty().split(',')
                    .mapNotNull(String::toLongOrNull).filter(GalleryRows::isCloudFileId)
                if (ids.isEmpty()) return@intercept original
                GalleryRows.fileRows(app, ids).use { cursor ->
                    while (cursor.moveToNext()) {
                        val item = itemLoader.invoke(null, cursor) ?: continue
                        map[getFileId.invoke(item) as Long] = item
                    }
                }
                if (BuildConfig.DEBUG) Log.i(TAG, "OneDrive on-demand items supplied: ${ids.size}")
            } catch (error: Throwable) {
                if (BuildConfig.DEBUG) Log.w(TAG, "OneDrive on-demand item unavailable", error)
            }
            original
        }
        tx.addHook(handle)
        hookedMethods.add(method)
    }

    private fun installAlbumFileIdsHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveAlbumFileIds(app, batch)
        val owner = Class.forName(dex?.timeline ?: "com.samsung.android.gallery.module.dataset.MediaDataTimeline2", false, loader)
        val candidates = Class.forName(dex?.candidates ?: "com.samsung.android.gallery.module.dataset.MediaDataEntire\$Candidates", false, loader)
        val method = owner.getDeclaredMethod("preprocessCursors", Array<Cursor>::class.java, candidates)
        val getLocation = owner.getMethod("getLocationReference")
        val collection = Class.forName(dex?.collectionCursor ?: "com.samsung.android.gallery.support.utils.CollectionCursor", false, loader)
        val constructor = collection.getConstructor(String::class.java, java.util.Collection::class.java)
        val setExtras = collection.getMethod("setExtras", Bundle::class.java)
        val params = loader.loadDalClass(dex?.queryParams, DalClass.QUERY_PARAMS)
        val newQuery = params.getConstructor(String::class.java)
        val addAlbum = params.getMethod("addAlbumId", Int::class.javaPrimitiveType)
        val dbQuery = loader.withDalClass(dex?.dbCompat, DalClass.DB_COMPAT) {
            it.getMethod("query", params)
        }
        val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            runCatching {
                val location = getLocation.invoke(chain.thisObject) as? String
                val uri = location?.let(Uri::parse)
                val albumId = uri?.getQueryParameter("id")?.toIntOrNull()
                val scopeId = uri?.getQueryParameter("mergedAlbumId")?.toIntOrNull()
                    ?.takeUnless { it == -1 } ?: albumId
                if (uri?.authority == "albums" && uri.path == "/fileList" && scopeId != null) {
                    val cloudOnly = GalleryRows.isCloudAlbumId(scopeId)
                    val linked = albumBindings[scopeId].orEmpty()
                    @Suppress("UNCHECKED_CAST")
                    val cursors = chain.args[0] as Array<Cursor?>
                    val localCursor = cursors.getOrNull(5)
                    if (cursors.size > 5 && (cloudOnly || (localCursor != null && linked.isNotEmpty()))) {
                        val ids = if (cloudOnly) {
                            GalleryRows.allFileIds(app, scopeId)
                        } else {
                            val cloudIds = linked.flatMap { GalleryRows.allDatedIds(app, it.id) }
                            if (cloudIds.isEmpty()) return@runCatching
                            val localIds = GalleryRows.readIds(checkNotNull(localCursor))
                            val query = newQuery.newInstance("mp://albums/files")
                            addAlbum.invoke(query, scopeId)
                            val localDates = runCatching {
                                (dbQuery.invoke(null, query) as? Cursor)?.use(GalleryRows::readDates).orEmpty()
                            }.getOrDefault(emptyMap())
                            GalleryRows.combineIds(localIds, localDates, cloudIds)
                        }
                        val cursor = constructor.newInstance("__absID", ids) as Cursor
                        setExtras.invoke(cursor, Bundle().apply {
                            putString("dataHash", "${ids.hashCode()}_${ids.size}")
                        })
                        cursors[5] = cursor
                        runCatching { localCursor?.close() }
                        if (!cloudOnly) {
                            // 既存の日付別・縦横比別のテーブルにはローカルの行しか含まれない。
                            for (index in 1..3 step 2) {
                                val old = cursors[index]
                                cursors[index] = null
                                runCatching { old?.close() }
                            }
                        }
                        if (BuildConfig.DEBUG) Log.i(TAG, "Album file IDs supplied: ${ids.size}, linked folders=${linked.size}")
                    }
                }
            }.onFailure { error ->
                if (BuildConfig.DEBUG) Log.w(TAG, "OneDrive album file IDs unavailable", error)
            }
            chain.proceed()
        }
        tx.addHook(handle)
        hookedMethods.add(method)
    }

    private fun installSecMpFileHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveSecMpFile(app, batch)
        val owner = loader.loadDalClass(dex?.secMpCompat, DalClass.SEC_MP_COMPAT)
        val params = owner.getDeclaredField("mQueryParams").apply { isAccessible = true }
        val access = QueryAccess(params.type)
        val method = owner.getDeclaredMethod("query")
        val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed() as? Cursor ?: return@intercept null
            try {
                access.overlay(app, params.get(chain.thisObject), result, includeAlbums = false)
            } catch (error: Throwable) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Gallery media bridge query skipped", error)
                result
            }
        }
        tx.addHook(handle)
        hookedMethods.add(method)
    }

    private fun installAlbumListHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveAlbumList(app, batch)
        val owner = Class.forName(dex?.mediaDataNested ?: "com.samsung.android.gallery.module.dataset.MediaDataNested", false, loader)
        val full = owner.getDeclaredMethod("createFullList", Array<Cursor>::class.java, ArrayList::class.java)
        val id = if (BuildConfig.DEBUG) {
            Class.forName(dex?.mediaItem ?: "com.samsung.android.gallery.module.data.MediaItem", false, loader)
                .getMethod("getAlbumID")
        } else null
        val methods = if (BuildConfig.DEBUG) {
            listOf(full, owner.getDeclaredMethod("createFakeList", Cursor::class.java,
                ArrayList::class.java, Boolean::class.javaPrimitiveType))
        } else listOf(full)
        for (method in methods) {
            val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                if (method == full) {
                    runCatching {
                        @Suppress("UNCHECKED_CAST")
                        val cursors = chain.args[0] as Array<Cursor?>
                        val base = cursors[0]
                        if (base != null) {
                            val plan = GalleryRows.albumPlan(cursors.getOrNull(1))
                            cursors[0] = GalleryRows.albumOverlay(app, base, plan)
                            if (plan != null) albumBindings = plan.bindings
                        }
                    }.onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "Full album bridge row skipped", it) }
                }
                val result = chain.proceed()
                if (BuildConfig.DEBUG && id != null && result is List<*>) {
                    val found = result.count { element ->
                        (id.invoke(element) as? Int)?.let(GalleryRows::isCloudAlbumId) == true
                    }
                    Log.i(TAG, "Album ${method.name}: size=${result.size} OneDrive folders=$found")
                }
                result
            }
            tx.addHook(handle)
            hookedMethods.add(method)
        }
    }

    private fun installLocalAlbumHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveLocalAlbum(app, batch)
        val owner = loader.loadDalClass(dex?.localAlbumsApi, DalClass.LOCAL_ALBUMS_API)
        val method = owner.getDeclaredMethod("getAlbumCursor", Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType)
        val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed() as? Cursor ?: return@intercept null
            val flags = chain.args
            if (flags[0] != flags[1] || flags[2] != false || flags[3] != false) return@intercept result
            try {
                val merged = GalleryRows.localAlbumOverlay(app, result)
                GalleryRows.albumPlan(merged)?.let { albumBindings = it.bindings }
                if (BuildConfig.DEBUG) Log.i(TAG, "Local album list: original=${result.count} merged=${merged.count}")
                merged
            } catch (error: Throwable) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Local album bridge row skipped", error)
                result
            }
        }
        tx.addHook(handle)
        hookedMethods.add(method)
    }

    private fun installThumbnailHook(
        app: Application,
        loader: ClassLoader,
        batch: DexFeatureCache.Batch,
        tx: HookTransaction,
        hookedMethods: MutableList<Method>,
    ) {
        val dex = GalleryDexResolvers.resolveThumbnail(app, batch)
        val request = Class.forName(dex?.reqInfo ?: "com.samsung.android.gallery.module.thumbnail.type.ReqInfo", false, loader)
        val owner = Class.forName(dex?.loader ?: "com.samsung.android.gallery.module.thumbnail.logic.UriThumbnailLoaderImpl", false, loader)
        val path = request.getField("path")
        val size = request.getField("targetSize")
        for (name in listOf("getImageThumbnail", "getVideoThumbnail")) {
            val method = owner.getDeclaredMethod(name, request)
            val handle = hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val req = chain.args[0]
                val uri = (path.get(req) as? String)?.let(Uri::parse)
                if (uri?.authority != CloudStreamProvider.AUTHORITY ||
                    uri.pathSegments.size != 2 || uri.pathSegments[0] != "media" ||
                    (size.getInt(req) > 1024)) {
                    return@intercept chain.proceed()
                }
                val thumb = CloudStreamProvider.thumbnailUri(uri.pathSegments[1])
                runCatching {
                    app.contentResolver.openInputStream(thumb)?.use(BitmapFactory::decodeStream)
                }.onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "OneDrive thumbnail unavailable: ${it.javaClass.simpleName}") }
                    .getOrNull()
            }
            tx.addHook(handle)
            hookedMethods.add(method)
        }
    }

    companion object {
        private const val TAG = "OneDriveGalleryBridge"
        private const val GALLERY = "com.sec.android.gallery3d"
        private val NO_ALBUMS = IntArray(0)
        private val diagnosticQueries = if (BuildConfig.DEBUG) AtomicInteger() else null

        internal fun isTargetGalleryProcess(
            packageName: String,
            processName: String?,
            isFirstPackage: Boolean,
            isolated: Boolean = ProcessGuards.isIsolatedProcess(),
        ): Boolean = packageName == GALLERY && ProcessGuards.isEligibleAppProcess(
            packageName = packageName,
            processName = processName,
            isFirstPackage = isFirstPackage,
            requireMainProcess = true,
            isolated = isolated,
        )
    }
}

/** 解決済み名、database.dal、module.dal の順で、同じクラスは一度だけ試す。 */
internal fun dalClassCandidates(resolvedName: String?, vararg targets: DalClass): List<String> =
    (listOfNotNull(resolvedName) + targets.flatMap { it.names }).distinct()

internal fun ClassLoader.loadDalClass(resolvedName: String?, target: DalClass): Class<*> =
    withDalClass(resolvedName, target) { it }

/** クラスがない場合や、引数型に合うメソッドがない場合は次の候補を調べる。 */
internal inline fun <T> ClassLoader.withDalClass(
    resolvedName: String?,
    vararg targets: DalClass,
    lookup: (Class<*>) -> T,
): T {
    var failure: ReflectiveOperationException? = null
    for (name in dalClassCandidates(resolvedName, *targets)) {
        try {
            return lookup(loadClass(name))
        } catch (error: ReflectiveOperationException) {
            failure = error
        }
    }
    throw checkNotNull(failure)
}

internal data class CloudAlbumCover(val id: Int, val name: String, val count: Int,
    val coverId: Long, val remoteId: String, val mime: String, val size: Long, val takenMs: Long)
internal data class AlbumMergePlan(val separate: List<CloudAlbumCover>, val bindings: Map<Int, List<CloudAlbumCover>>)
internal data class DatedId(val id: Long, val takenMs: Long)

/** 代替行の生成に失敗した場合は、呼び出し元が元のカーソルをそのまま利用できる。 */
internal inline fun <T : AutoCloseable> replaceAfterSuccess(base: T, create: () -> T): T {
    val replacement = create()
    runCatching { base.close() }
    return replacement
}

/** データベースの取得上限ごとに読み進め、最後のページでは残り件数だけを要求する。 */
internal inline fun forEachCatalogPage(limit: Int, offset: Int, read: (Int, Int) -> Int) {
    var consumed = 0
    while (consumed < limit) {
        val size = minOf(CATALOG_PAGE_SIZE, limit - consumed)
        val received = read(size, Math.addExact(offset, consumed))
        if (received < size) break
        consumed += size
    }
}

internal object GalleryRows {
    private const val FILE_BASE = 4_000_000_000_000_000_000L
    private const val STREAM = "content://net.ryuya_dev.galleryonedrive.stream/media/"
    private val FILE_COLUMNS = arrayOf("__absID", "__fileMediaId", "__mediaType", "__absPath",
        "__size", "__dateTaken", "__creationTime", "__dateModified", "__dateAdded",
        "__storageType", "__bucketID", "__albumID", "__albumName", "__count",
        "__mimeType", "__Title", "__displayName", "__width", "__height")

    fun isCloudFileId(id: Long): Boolean = id in FILE_BASE..(FILE_BASE + 0x1fff_ffff_ffff_ffffL)
    fun isCloudAlbumId(id: Int): Boolean = id in FIRST_CLOUD_ALBUM_ID..LAST_CLOUD_ALBUM_ID

    fun fileRows(context: Context, ids: List<Long>): Cursor = MatrixCursor(FILE_COLUMNS).apply {
        find(context, ids.map { it - FILE_BASE }).forEach { item ->
            addRow(rowValues(FILE_COLUMNS, fileValues(item)))
        }
    }

    fun allFileIds(context: Context, albumId: Int): ArrayList<Long> = ArrayList<Long>().apply {
        context.contentResolver.query(CloudCatalogProvider.forAlbum(CloudCatalogProvider.IDS, albumId), arrayOf("file_id"),
            null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) add(FILE_BASE + cursor.getLong(0))
        }
    }

    fun allDatedIds(context: Context, albumId: Int): List<DatedId> =
        context.contentResolver.query(CloudCatalogProvider.forAlbum(CloudCatalogProvider.IDS, albumId),
            arrayOf("file_id", "taken_ms"), null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(DatedId(FILE_BASE + cursor.getLong(0), cursor.getLong(1))) }
        }.orEmpty()

    fun readIds(cursor: Cursor): List<Long> {
        val position = cursor.position
        return try {
            buildList(cursor.count) {
                cursor.moveToPosition(-1)
                while (cursor.moveToNext()) add(cursor.getLong(0))
            }
        } finally {
            cursor.moveToPosition(position)
        }
    }

    fun readDates(cursor: Cursor): Map<Long, Long> {
        val id = cursor.getColumnIndex("__absID")
        val date = cursor.getColumnIndex("__dateTaken")
        if (id < 0 || date < 0) return emptyMap()
        return buildMap {
            while (cursor.moveToNext()) if (!cursor.isNull(date)) put(cursor.getLong(id), cursor.getLong(date))
        }
    }

    fun combineIds(local: List<Long>, dates: Map<Long, Long>, cloud: List<DatedId>): ArrayList<Long> {
        val localDates = local.mapNotNull(dates::get)
        val chronological = localDates.size == local.size
        val descending = chronological && (1 until localDates.size).all { localDates[it - 1] >= localDates[it] }
        val ascending = chronological && !descending && (1 until localDates.size).all { localDates[it - 1] <= localDates[it] }
        if (!descending && !ascending) return ArrayList((local + cloud.map { it.id }).distinct())
        val combined = (local.zip(localDates, ::DatedId) + cloud).distinctBy { it.id }
        val ordered = if (ascending) combined.sortedBy { it.takenMs } else combined.sortedByDescending { it.takenMs }
        return ordered.mapTo(ArrayList(ordered.size)) { it.id }
    }

    fun albumPlan(cursor: Cursor?): AlbumMergePlan? = (cursor as? AlbumMergeCursor)?.plan

    fun localAlbumOverlay(context: Context, base: Cursor): Cursor =
        albumOverlay(context, base, matchAlbums(base, cloudAlbums(context)))

    fun matchAlbums(base: Cursor, cloud: List<CloudAlbumCover>): AlbumMergePlan {
        val id = base.getColumnIndex("__bucketID")
        val title = base.getColumnIndex("__Title")
        val path = base.getColumnIndex("default_cover_path")
        val hidden = base.getColumnIndex("__ishide")
        val type = base.getColumnIndex("__albumType")
        if (id < 0 || cloud.isEmpty()) return AlbumMergePlan(cloud, emptyMap())
        val pathIds = HashMap<String, Int>()
        val titleIds = HashMap<String, Int>()
        val position = base.position
        try {
            base.moveToPosition(-1)
            while (base.moveToNext()) {
                if (hidden >= 0 && base.getInt(hidden) == 1) continue
                if (type >= 0) {
                    val albumType = base.getInt(type)
                    if (albumType != -1 && albumType != 0 && albumType != 5) continue
                }
                val localId = base.getInt(id)
                if (localId == 0 || isCloudAlbumId(localId)) continue
                val coverPath = if (path < 0) null else base.getString(path)
                if (coverPath?.startsWith('/') == true) {
                    val folder = coverPath.substringBeforeLast('/').substringAfterLast('/')
                    if (folder.isNotBlank()) pathIds.putIfAbsent(nameKey(folder), localId)
                }
                if (title >= 0) base.getString(title)?.takeIf(String::isNotBlank)?.let {
                    titleIds.putIfAbsent(nameKey(it), localId)
                }
            }
        } finally {
            base.moveToPosition(position)
        }
        val separate = ArrayList<CloudAlbumCover>()
        val bindings = LinkedHashMap<Int, MutableList<CloudAlbumCover>>()
        for (album in cloud) {
            val key = nameKey(album.name)
            val localId = pathIds[key] ?: titleIds[key]
            if (localId == null) separate.add(album)
            else bindings.getOrPut(localId) { ArrayList() }.add(album)
        }
        return AlbumMergePlan(separate, bindings)
    }

    private fun nameKey(name: String) = Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    private fun cloudAlbums(context: Context): List<CloudAlbumCover> =
        context.contentResolver.query(CloudCatalogProvider.ALBUMS, null, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(CloudAlbumCover(cursor.getInt(0), cursor.getString(1),
                    cursor.getInt(2), cursor.getLong(3), cursor.getString(4), cursor.getString(5),
                    cursor.getLong(6), cursor.getLong(7)))
            }
        }.orEmpty()

    fun albumOverlay(context: Context, base: Cursor, plan: AlbumMergePlan?): Cursor {
        if (base is AlbumMergeCursor) return base
        val layout = plan ?: AlbumMergePlan(cloudAlbums(context), emptyMap())
        val columns = base.columnNames
        val rows = MatrixCursor(columns)
        for (album in layout.separate) {
            val fileId = FILE_BASE + album.coverId
            val cover = STREAM + Uri.encode(album.remoteId)
            val mediaType = mediaType(album.mime)
            rows.addRow(rowValues(columns, mapOf(
                "__Title" to album.name, "__albumName" to album.name, "__albumID" to album.id, "__bucketID" to album.id,
                "__count" to album.count, "album_count" to album.count, "__absID" to fileId, "__fileMediaId" to -1,
                "__mediaType" to mediaType, "__storageType" to 6, "__mimeType" to album.mime,
                "__size" to album.size, "__dateTaken" to album.takenMs, "__dateModified" to album.takenMs / 1000,
                "__orientation" to 0, "__width" to 0, "__height" to 0, "__ishide" to -1,
                "__albumType" to 5, "__albumLevel" to 1, "album_order" to -1, "album_sync_status" to 0,
                "cover_path" to cover, "default_cover_path" to cover, "__absPath" to cover,
                "cover_rect" to "0,0,0,0;$fileId;0;6;$mediaType"
            )))
        }
        return AlbumMergeCursor(base, rows, layout)
    }

    fun overlay(context: Context, key: String, albumIds: IntArray, limit: Int, offset: Int,
        requestedFileId: Long, requestedFileIds: String?, maxFileId: Long, base: Cursor): Cursor {
        if (key == "mp://albums" && (albumIds.isEmpty() || albumIds.any(::isCloudAlbumId))) {
            val cloud = cloudAlbums(context).filter { albumIds.isEmpty() || it.id in albumIds }
            return albumOverlay(context, base, AlbumMergePlan(cloud, emptyMap()))
        }
        val albumId = albumIds.singleOrNull()
        if (key.startsWith("mp://albums/files") && albumId != null && isCloudAlbumId(albumId)) {
            val columns = base.columnNames
            return replaceAfterSuccess(base) {
                when {
                    key.endsWith("/count") -> row(columns, mapOf("__count" to count(context, albumId)))
                    key == "mp://albums/files/day" -> MatrixCursor(columns).apply {
                        days(context, albumId).forEach { day -> addRow(rowValues(columns, mapOf(
                            "__day" to day.day, "__dateTaken" to day.takenMs,
                            "__dateModified" to day.takenMs / 1000, "__count" to day.count))) }
                    }
                    key == "mp://albums/files/fileIds_ordered" || key == "mp://albums/files/fileIds" -> {
                        val ordered = key.endsWith("fileIds_ordered")
                        val ids = StringBuilder()
                        readPages(context, albumId, limit, offset, idsOnly = true) { cursor ->
                            val value = FILE_BASE + cursor.getLong(0)
                            if (ordered || maxFileId < 0 || value < maxFileId) {
                                if (ids.isNotEmpty()) ids.append(',')
                                ids.append(value)
                            }
                        }
                        MatrixCursor(columns).apply {
                            addRow(Array<Any?>(columns.size) { if (it == 0 && ids.isNotEmpty()) ids.toString() else null })
                        }
                    }
                    key == "mp://albums/files/realratio" -> {
                        val total = count(context, albumId)
                        val widths = buildString {
                            repeat(total) { index ->
                                if (index != 0) append(',')
                                append('1')
                            }
                        }
                        row(columns, mapOf("__count" to total, "__widthList" to widths))
                    }
                    key == "mp://albums/files" -> MatrixCursor(columns).apply {
                        readPages(context, albumId, limit, offset, idsOnly = false) { cursor ->
                            addRow(rowValues(columns, fileValues(readItem(cursor))))
                        }
                    }
                    else -> return base
                }
            }
        }
        if (key == "mp://file/all" || key == "mp://file/allNoGroup") {
            val targets = requestedFileIds.orEmpty().split(',').mapNotNull(String::toLongOrNull)
                .plus(requestedFileId).filter(::isCloudFileId).map { it - FILE_BASE }.distinct()
            if (targets.isEmpty()) return base
            val rows = MatrixCursor(base.columnNames)
            find(context, targets).forEach { rows.addRow(rowValues(base.columnNames, fileValues(it))) }
            if (base.count == 0) return replaceAfterSuccess(base) { rows }
            return MergeCursor(arrayOf(base, rows))
        }
        return base
    }

    private fun fileValues(item: CatalogItem): Map<String, Any?> {
        val path = STREAM + Uri.encode(item.remoteId)
        return mapOf("__absID" to FILE_BASE + item.fileId, "__fileMediaId" to -1,
            "__mediaType" to mediaType(item.mime),
            "__absPath" to path, "__data" to path, "__size" to item.size,
            "__dateTaken" to item.takenMs, "__creationTime" to item.takenMs,
            "__dateModified" to item.takenMs / 1000, "__dateAdded" to item.takenMs / 1000,
            "__storageType" to 6, "__bucketID" to item.albumId, "__albumID" to item.albumId,
            "__albumName" to item.albumName, "__count" to 1,
            "__mimeType" to item.mime, "__Title" to item.name, "__displayName" to item.name,
            "__width" to 0, "__height" to 0)
    }

    private class AlbumMergeCursor(private val base: Cursor, extra: Cursor, val plan: AlbumMergePlan) :
        MergeCursor(arrayOf(base, extra)) {
        private val id = base.getColumnIndex("__bucketID").takeIf { it >= 0 }
            ?: base.getColumnIndex("__albumID")
        private val countIndex = base.getColumnIndex("__count")
        private val localCountIndex = base.getColumnIndex("album_count")
        private val addedCounts = plan.bindings.mapValues { (_, albums) -> albums.sumOf { it.count } }

        private fun extraCount(column: Int): Int {
            if (id < 0 || (column != countIndex && column != localCountIndex) ||
                position !in 0 until base.count) return 0
            return addedCounts[super.getInt(id)] ?: 0
        }

        override fun getInt(columnIndex: Int): Int = super.getInt(columnIndex) + extraCount(columnIndex)
        override fun getLong(columnIndex: Int): Long = super.getLong(columnIndex) + extraCount(columnIndex)
    }

    private fun mediaType(mime: String): Int = if (mime.startsWith("video/")) 3 else 1

    private fun row(columns: Array<String>, values: Map<String, Any?>): Cursor =
        MatrixCursor(columns).apply { addRow(rowValues(columns, values)) }

    private fun rowValues(columns: Array<String>, values: Map<String, Any?>): Array<Any?> =
        Array(columns.size) { values[columns[it]] }

    private fun count(context: Context, albumId: Int): Int = checkNotNull(context.contentResolver.query(
        CloudCatalogProvider.forAlbum(CloudCatalogProvider.COUNT, albumId),
        arrayOf("count"), null, null, null)).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private inline fun readPages(context: Context, albumId: Int, limit: Int, offset: Int,
        idsOnly: Boolean, consume: (Cursor) -> Unit) {
        val endpoint = if (idsOnly) CloudCatalogProvider.IDS else CloudCatalogProvider.ITEMS
        val album = CloudCatalogProvider.forAlbum(endpoint, albumId)
        val projection = if (idsOnly) arrayOf("file_id") else null
        forEachCatalogPage(limit, offset) { size, start ->
            val uri = album.buildUpon().appendQueryParameter("limit", size.toString())
                .appendQueryParameter("offset", start.toString()).build()
            checkNotNull(context.contentResolver.query(uri, projection, null, null, null)).use { cursor ->
                var received = 0
                while (cursor.moveToNext()) {
                    consume(cursor)
                    received++
                }
                received
            }
        }
    }

    private fun days(context: Context, albumId: Int): List<CatalogDay> =
        context.contentResolver.query(CloudCatalogProvider.forAlbum(CloudCatalogProvider.DAYS, albumId), null, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(CatalogDay(cursor.getString(0), cursor.getLong(1), cursor.getInt(2))) }
        }.orEmpty()

    private fun readItem(cursor: Cursor) = CatalogItem(cursor.getLong(0), cursor.getString(1),
        cursor.getString(2), cursor.getString(3), cursor.getLong(4), cursor.getLong(5),
        cursor.getString(6), cursor.getInt(7), cursor.getString(8))

    private fun find(context: Context, fileIds: List<Long>): List<CatalogItem> = fileIds.chunked(500).flatMap { batch ->
        context.contentResolver.query(CloudCatalogProvider.find(batch), null, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(readItem(cursor)) }
        }.orEmpty()
    }
}

/**
 * 繁体字中国語ロケールかどうかを判定する。
 */
internal fun isTraditionalChinese(locale: Locale): Boolean {
    if (locale.language != "zh") return false
    val script = locale.script
    if (script.equals("Hant", ignoreCase = true)) return true
    if (script.equals("Hans", ignoreCase = true)) return false
    return locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO")
}

/**
 * Samsung Gallery 設定画面に追加する OneDrive 同期項目のタイトルを 10 ロケールで返す。
 */
internal fun localizedSyncTitle(locale: Locale): String = when (locale.language) {
    "ja" -> "OneDriveと同期"
    "ko" -> "OneDrive와 동기화"
    "zh" -> if (isTraditionalChinese(locale)) "與 OneDrive 同步" else "与 OneDrive 同步"
    "ru" -> "Синхронизация с OneDrive"
    "pt" -> "Sincronizar com o OneDrive"
    "id", "in" -> "Sinkronkan dengan OneDrive"
    "tr" -> "OneDrive ile eşitle"
    "es" -> "Sincronizar con OneDrive"
    else -> "Sync with OneDrive"
}

/**
 * OneDrive 連携設定を開けなかった際のトーストメッセージを 10 ロケールで返す。
 */
internal fun localizedSettingsOpenError(locale: Locale): String = when (locale.language) {
    "ja" -> "OneDriveの連携設定を開けませんでした"
    "ko" -> "OneDrive 연동 설정을 열 수 없습니다"
    "zh" -> if (isTraditionalChinese(locale)) "無法開啟 OneDrive 同步設定" else "无法打开 OneDrive 同步设置"
    "ru" -> "Не удалось открыть настройки синхронизации OneDrive"
    "pt" -> "Não foi possível abrir as configurações do OneDrive"
    "id", "in" -> "Tidak dapat membuka pengaturan OneDrive"
    "tr" -> "OneDrive ayarları açılamadı"
    "es" -> "No se pudo abrir la configuración de OneDrive"
    else -> "Could not open OneDrive settings"
}
