package net.ryuya_dev.galleryonedrive

import android.content.Context
import org.luckypray.dexkit.query.FindClass

private val DAL_PACKAGES = arrayOf(
    "com.samsung.android.gallery.database.dal",
    "com.samsung.android.gallery.module.dal",
)
private val DAL_MP_PACKAGES = arrayOf(
    "com.samsung.android.gallery.database.dal.mp",
    "com.samsung.android.gallery.module.dal.mp",
)

/** DexKit の完全名照合とフック登録時の読み込みで同じ候補を使う。 */
internal enum class DalClass(private val relativeName: String) {
    QUERY_PARAMS("abstraction.query.QueryParams"),
    PROVIDER_MAP("ProviderMap"),
    DB_COMPAT("DbCompat"),
    LOCAL_ALBUMS_API("local.LocalAlbumsApi"),
    SEC_MP_COMPAT("mp.SecMpCompat");

    val names = DAL_PACKAGES.map { "$it.$relativeName" }

    fun forQueryParams(params: String): String? =
        DAL_PACKAGES.singleOrNull { params.startsWith("$it.") }?.let { "$it.$relativeName" }
}

/**
 * Samsung Gallery (com.sec.android.gallery3d) 向けの機能別 DexKit リゾルバー群。
 * 各フック機能ごとに独立したキャッシュエントリでクラス・メソッド構造を解決する。
 */
internal object GalleryDexResolvers {
    const val FEATURE_QUERY = "gallery_query"
    const val FEATURE_THUMBNAIL = "gallery_thumbnail"
    const val FEATURE_LOCAL_ALBUM = "gallery_local_album"
    const val FEATURE_ALBUM_LIST = "gallery_album_list"
    const val FEATURE_SECMP_FILE = "gallery_secmp_file"
    const val FEATURE_ALBUM_FILE_IDS = "gallery_album_file_ids"
    const val FEATURE_ONDEMAND_MEDIA = "gallery_ondemand_media"
    const val FEATURE_SETTINGS = "gallery_settings"

    /** 起動時に一括読み出し・バックグラウンド解決する全機能キー一覧。 */
    val ALL_FEATURES: List<String> = listOf(
        FEATURE_QUERY,
        FEATURE_THUMBNAIL,
        FEATURE_LOCAL_ALBUM,
        FEATURE_ALBUM_LIST,
        FEATURE_SECMP_FILE,
        FEATURE_ALBUM_FILE_IDS,
        FEATURE_ONDEMAND_MEDIA,
        FEATURE_SETTINGS,
    )

    data class QueryBindings(val queryParams: String, val queryOwner: String)
    data class ThumbnailBindings(val reqInfo: String, val loader: String)
    data class LocalAlbumBindings(val localAlbumsApi: String)
    data class AlbumListBindings(val mediaDataNested: String, val mediaItem: String?)
    data class SecMpFileBindings(val secMpCompat: String)
    data class AlbumFileIdsBindings(
        val timeline: String,
        val candidates: String,
        val collectionCursor: String,
        val queryParams: String,
        val dbCompat: String,
    )
    data class OnDemandMediaBindings(
        val timeline: String,
        val blackboard: String,
        val mediaItem: String,
        val mediaItemLoader: String,
    )
    data class SettingsBindings(val settingFragment: String, val basePreference: String?)

    /** 同じ query を持つ別クラスを除外するため、完全修飾名と引数型を併せて指定する。 */
    internal fun dalQueryOwnerSearch(target: DalClass, params: String): FindClass =
        FindClass.create().apply {
            searchPackages(*DAL_PACKAGES)
            matcher {
                anyOf {
                    for (candidate in target.names) add { className = candidate }
                }
                methods { add { name = "query"; paramTypes(params) } }
            }
        }

    /** 機能: gallery_query */
    fun resolveQuery(context: Context, batch: DexFeatureCache.Batch): QueryBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_QUERY,
        ) { bridge ->
            val params = bridge.findClass {
                searchPackages(*DAL_PACKAGES)
                matcher {
                    fields { add { name = "maxFileId"; type = "long" } }
                    methods {
                        add { name = "getDbKey"; returnType = "java.lang.String" }
                        add { name = "getAlbumIdArray"; returnType = "int[]" }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val owner = bridge.findClass(dalQueryOwnerSearch(DalClass.PROVIDER_MAP, params)).singleOrNull()?.name
                ?: bridge.findClass(dalQueryOwnerSearch(DalClass.DB_COMPAT, params)).singleOrNull()?.name
                ?: return@resolve null

            mapOf("params" to params, "owner" to owner)
        } ?: return null
        return QueryBindings(raw["params"] ?: return null, raw["owner"] ?: return null)
    }

    /** 機能: gallery_thumbnail */
    fun resolveThumbnail(context: Context, batch: DexFeatureCache.Batch): ThumbnailBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_THUMBNAIL,
        ) { bridge ->
            val req = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.thumbnail")
                matcher {
                    fields {
                        add { name = "path"; type = "java.lang.String" }
                        add { name = "targetSize"; type = "int" }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val loader = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.thumbnail.logic")
                matcher {
                    superClass = "com.samsung.android.gallery.module.thumbnail.logic.LocalThumbnailLoaderImpl"
                    methods {
                        add { name = "getImageThumbnail"; paramTypes(req) }
                        add { name = "getVideoThumbnail"; paramTypes(req) }
                        add { name = "decodeImageThumbnail"; paramTypes(req, "java.io.InputStream") }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf("req" to req, "loader" to loader)
        } ?: return null
        return ThumbnailBindings(raw["req"] ?: return null, raw["loader"] ?: return null)
    }

    /** 機能: gallery_local_album */
    fun resolveLocalAlbum(context: Context, batch: DexFeatureCache.Batch): LocalAlbumBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_LOCAL_ALBUM,
        ) { bridge ->
            val api = bridge.findClass {
                searchPackages(*DAL_PACKAGES)
                matcher {
                    methods {
                        add {
                            name = "getAlbumCursor"
                            paramTypes("boolean", "boolean", "boolean", "boolean")
                            returnType = "android.database.Cursor"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null
            mapOf("api" to api)
        } ?: return null
        return LocalAlbumBindings(raw["api"] ?: return null)
    }

    /** 機能: gallery_album_list */
    fun resolveAlbumList(context: Context, batch: DexFeatureCache.Batch): AlbumListBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_ALBUM_LIST,
        ) { bridge ->
            val nested = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.dataset")
                matcher {
                    superClass = "com.samsung.android.gallery.module.dataset.MediaDataAlbum"
                    methods {
                        if (BuildConfig.DEBUG) add { name = "createFakeList"; paramTypes("android.database.Cursor", "java.util.ArrayList", "boolean") }
                        add { name = "createFullList"; paramTypes("android.database.Cursor[]", "java.util.ArrayList") }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            if (!BuildConfig.DEBUG) return@resolve mapOf("nested" to nested)
            val item = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.data")
                matcher {
                    superClass = "com.samsung.android.gallery.module.data.MediaUnit"
                    methods {
                        add { name = "getAlbumID"; returnType = "int"; paramCount = 0 }
                        add { name = "getFileId"; returnType = "long"; paramCount = 0 }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf("nested" to nested, "item" to item)
        } ?: return null
        return AlbumListBindings(raw["nested"] ?: return null, raw["item"])
    }

    /** 機能: gallery_secmp_file */
    fun resolveSecMpFile(context: Context, batch: DexFeatureCache.Batch): SecMpFileBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_SECMP_FILE,
        ) { bridge ->
            val compat = bridge.findClass {
                searchPackages(*DAL_MP_PACKAGES)
                matcher {
                    fields { add { name = "mQueryParams" } }
                    methods { add { name = "query"; paramCount = 0; returnType = "android.database.Cursor" } }
                }
            }.singleOrNull()?.name ?: return@resolve null
            mapOf("compat" to compat)
        } ?: return null
        return SecMpFileBindings(raw["compat"] ?: return null)
    }

    /** 機能: gallery_album_file_ids */
    fun resolveAlbumFileIds(context: Context, batch: DexFeatureCache.Batch): AlbumFileIdsBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_ALBUM_FILE_IDS,
        ) { bridge ->
            val preprocess = bridge.findMethod {
                searchPackages("com.samsung.android.gallery.module.dataset")
                matcher {
                    declaredClass {
                        superClass = "com.samsung.android.gallery.module.dataset.MediaDataTimeline"
                    }
                    name = "preprocessCursors"
                    paramCount = 2
                }
            }.singleOrNull() ?: return@resolve null

            val candidates = preprocess.paramTypeNames.getOrNull(1) ?: return@resolve null
            val cursor = bridge.findClass {
                searchPackages("com.samsung.android.gallery.support.utils")
                matcher {
                    superClass = "android.database.AbstractCursor"
                    methods {
                        add { name = "<init>"; paramTypes("java.lang.String", "java.util.Collection") }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val params = bridge.findClass {
                searchPackages(*DAL_PACKAGES)
                matcher {
                    fields { add { name = "maxFileId"; type = "long" } }
                    methods { add { name = "addAlbumId"; paramTypes("int") } }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val dbCompat = bridge.findClass(dalQueryOwnerSearch(DalClass.DB_COMPAT, params)).singleOrNull()?.name
                ?: DalClass.DB_COMPAT.forQueryParams(params)
                ?: return@resolve null

            mapOf(
                "timeline" to preprocess.declaredClassName,
                "candidates" to candidates,
                "cursor" to cursor,
                "params" to params,
                "dbCompat" to dbCompat,
            )
        } ?: return null
        return AlbumFileIdsBindings(
            timeline = raw["timeline"] ?: return null,
            candidates = raw["candidates"] ?: return null,
            collectionCursor = raw["cursor"] ?: return null,
            queryParams = raw["params"] ?: return null,
            dbCompat = raw["dbCompat"] ?: return null,
        )
    }

    /** 機能: gallery_ondemand_media */
    fun resolveOnDemandMedia(context: Context, batch: DexFeatureCache.Batch): OnDemandMediaBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_ONDEMAND_MEDIA,
        ) { bridge ->
            val build = bridge.findMethod {
                searchPackages("com.samsung.android.gallery.module.dataset")
                matcher {
                    declaredClass {
                        superClass = "com.samsung.android.gallery.module.dataset.MediaDataTimeline"
                    }
                    name = "buildTempDataMapInternal"
                    paramCount = 4
                }
            }.singleOrNull() ?: return@resolve null
            val blackboard = build.paramTypeNames.getOrNull(2) ?: return@resolve null

            val item = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.data")
                matcher {
                    superClass = "com.samsung.android.gallery.module.data.MediaUnit"
                    methods {
                        add { name = "getAlbumID"; returnType = "int"; paramCount = 0 }
                        add { name = "getFileId"; returnType = "long"; paramCount = 0 }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val loader = bridge.findClass {
                searchPackages("com.samsung.android.gallery.module.data")
                matcher {
                    methods {
                        add { name = "load"; paramTypes("android.database.Cursor"); returnType = item }
                        add { name = "load"; paramTypes("android.database.Cursor", "int"); returnType = item }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf(
                "timeline" to build.declaredClassName,
                "blackboard" to blackboard,
                "item" to item,
                "loader" to loader,
            )
        } ?: return null
        return OnDemandMediaBindings(
            timeline = raw["timeline"] ?: return null,
            blackboard = raw["blackboard"] ?: return null,
            mediaItem = raw["item"] ?: return null,
            mediaItemLoader = raw["loader"] ?: return null,
        )
    }

    /** 機能: gallery_settings */
    fun resolveSettings(context: Context, batch: DexFeatureCache.Batch): SettingsBindings? {
        val raw = DexFeatureCache.resolve(
            context = context,
            batch = batch,
            feature = FEATURE_SETTINGS,
        ) { bridge ->
            val fragment = bridge.findClass {
                searchPackages("com.samsung.android.gallery.settings.ui")
                matcher {
                    className = "com.samsung.android.gallery.settings.ui.SettingFragment"
                    methods { add { name = "loadPreference"; paramCount = 0 } }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val basePref = bridge.findClass {
                searchPackages("com.samsung.android.gallery.settings.widget")
                matcher {
                    className = "com.samsung.android.gallery.settings.widget.BasePreference"
                    methods { add { name = "<init>"; paramTypes("android.content.Context") } }
                }
            }.singleOrNull()?.name

            buildMap {
                put("fragment", fragment)
                if (basePref != null) put("basePref", basePref)
            }
        } ?: return null
        return SettingsBindings(
            settingFragment = raw["fragment"] ?: return null,
            basePreference = raw["basePref"],
        )
    }
}
