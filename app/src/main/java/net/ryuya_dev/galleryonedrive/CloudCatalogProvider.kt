package net.ryuya_dev.galleryonedrive

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle

/** Exposes metadata, never OAuth credentials or Graph download URLs, to Samsung Gallery. */
class CloudCatalogProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = requireNotNull(context)
        if (method == DexFeatureCache.METHOD_READ_BATCH) {
            requireGalleryCaller(app)
            val cacheKeys = extras?.getStringArrayList(DexFeatureCache.KEY_CACHE_KEYS).orEmpty()
            return DexFeatureCache.readBatchFromStore(app, cacheKeys)
        }
        if (method == DexFeatureCache.METHOD_READ || method == DexFeatureCache.METHOD_WRITE) {
            requireGalleryCaller(app)
            val cacheKey = extras?.getString(DexFeatureCache.KEY_CACHE_KEY)?.takeIf { it.isNotEmpty() }
                ?: return Bundle.EMPTY
            return when (method) {
                DexFeatureCache.METHOD_READ -> DexFeatureCache.readFromStore(app, cacheKey)
                DexFeatureCache.METHOD_WRITE -> {
                    val state = extras.getString(DexFeatureCache.KEY_STATE) ?: return Bundle.EMPTY
                    val keys = extras.getStringArrayList(DexFeatureCache.KEY_KEYS).orEmpty()
                    val values = extras.getStringArrayList(DexFeatureCache.KEY_VALUES).orEmpty()
                    DexFeatureCache.writeToStore(app, cacheKey, state, keys, values)
                    Bundle.EMPTY
                }
                else -> Bundle.EMPTY
            }
        }
        if (method == GalleryGuardStore.METHOD_GET_EPOCH) {
            requireGalleryCaller(app)
            return Bundle().apply {
                putLong(GalleryGuardStore.KEY_RESET_EPOCH, GalleryGuardStore.readResetEpoch(app))
            }
        }
        if (method == GalleryGuardStore.METHOD_REPORT) {
            requireGalleryCaller(app)
            if (extras != null) GalleryGuardStore.recordReport(app, extras)
            return Bundle.EMPTY
        }
        if (method != OPEN_SETTINGS) return super.call(method, arg, extras)
        requireGalleryCaller(app)
        val target = Intent(app, BridgeSettingsActivity::class.java)
        val ticket = PendingIntent.getActivity(app, 0, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        return Bundle().apply { putParcelable(SETTINGS_TICKET, ticket) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val app = requireNotNull(context)
        requireGalleryCaller(app)
        val catalog = CloudCatalog(app)
        try {
            val albumId = uri.getQueryParameter("album_id")?.let {
                it.toInt().also { id -> require(id in FIRST_CLOUD_ALBUM_ID..LAST_CLOUD_ALBUM_ID) }
            }
            if (uri.pathSegments == listOf("albums")) {
                require(projection == null)
                return MatrixCursor(ALBUM_COLUMNS).apply {
                    catalog.albums().forEach { album ->
                        val cover = album.cover
                        addRow(arrayOf<Any>(album.id, album.name, album.count, cover.fileId,
                            cover.remoteId, cover.mime, cover.size, cover.takenMs))
                    }
                }
            }
            val columns = projection?.map { it }?.toTypedArray() ?:
                when (uri.pathSegments.firstOrNull()) {
                    "count" -> arrayOf("count")
                    "days" -> DAY_COLUMNS
                    else -> COLUMNS
                }
            require(columns.all { it in COLUMNS || it in DAY_COLUMNS })
            if (uri.pathSegments == listOf("count")) {
                require(columns.contentEquals(arrayOf("count")))
                return MatrixCursor(columns).apply { addRow(arrayOf(catalog.count(albumId))) }
            }
            if (uri.pathSegments == listOf("days")) {
                require(columns.all { it in DAY_COLUMNS })
                return MatrixCursor(columns).apply { catalog.days(albumId).forEach { day ->
                    addRow(columns.map { column -> when (column) {
                        "day" -> day.day
                        "taken_ms" -> day.takenMs
                        "count" -> day.count
                        else -> null
                    } })
                } }
            }
            if (uri.pathSegments == listOf("ids")) {
                require(columns.all { it == "file_id" || it == "taken_ms" })
                return MatrixCursor(columns).apply {
                    catalog.datedIds(albumId).forEach { item ->
                        addRow(Array(columns.size) { if (columns[it] == "file_id") item.id else item.takenMs })
                    }
                }
            }
            val rows: List<CatalogItem> = when (uri.pathSegments) {
                listOf("items") -> catalog.items(uri.getQueryParameter("limit")?.toIntOrNull() ?: 1000,
                    uri.getQueryParameter("offset")?.toIntOrNull() ?: 0, albumId)
                listOf("find") -> {
                    val ids = uri.getQueryParameter("ids").orEmpty().split(',')
                    require(ids.size <= 500)
                    catalog.findByStableIds(ids.mapNotNull(String::toLongOrNull).toSet())
                }
                else -> if (uri.pathSegments.size == 2 && uri.pathSegments[0] == "find") {
                    catalog.findByStableId(uri.pathSegments[1].toLongOrNull() ?: -1L)?.let { listOf(it) }.orEmpty()
                } else throw IllegalArgumentException("Unknown catalog URI")
            }
            return MatrixCursor(columns).apply {
                rows.forEach { item ->
                    addRow(columns.map { column -> when (column) {
                        "file_id" -> item.fileId
                        "remote_id" -> item.remoteId
                        "name" -> item.name
                        "mime" -> item.mime
                        "size" -> item.size
                        "taken_ms" -> item.takenMs
                        "revision" -> item.revision
                        "album_id" -> item.albumId
                        "album_name" -> item.albumName
                        else -> null
                    } })
                }
            }
        } finally { catalog.close() }
    }

    override fun getType(uri: Uri): String? {
        requireGalleryCaller(requireNotNull(context))
        return if (uri.pathSegments == listOf("items")) "vnd.android.cursor.dir/vnd.galleryonedrive.media"
            else "vnd.android.cursor.item/vnd.galleryonedrive.media"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        const val AUTHORITY = "net.ryuya_dev.galleryonedrive.catalog"
        internal const val OPEN_SETTINGS = "open_gallery_bridge_settings"
        internal const val SETTINGS_TICKET = "settings_ticket"
        private val COLUMNS = arrayOf("file_id", "remote_id", "name", "mime", "size", "taken_ms", "revision", "album_id", "album_name")
        private val ALBUM_COLUMNS = arrayOf("album_id", "album_name", "count", "file_id", "remote_id", "mime", "size", "taken_ms")
        private val DAY_COLUMNS = arrayOf("day", "taken_ms", "count")
        val ITEMS: Uri = Uri.parse("content://$AUTHORITY/items")
        val ALBUMS: Uri = Uri.parse("content://$AUTHORITY/albums")
        val COUNT: Uri = Uri.parse("content://$AUTHORITY/count")
        val IDS: Uri = Uri.parse("content://$AUTHORITY/ids")
        val DAYS: Uri = Uri.parse("content://$AUTHORITY/days")
        fun forAlbum(uri: Uri, albumId: Int): Uri =
            uri.buildUpon().appendQueryParameter("album_id", albumId.toString()).build()
        fun find(fileId: Long): Uri = Uri.parse("content://$AUTHORITY/find/$fileId")
        fun find(fileIds: List<Long>): Uri = Uri.parse("content://$AUTHORITY/find")
            .buildUpon().appendQueryParameter("ids", fileIds.joinToString(",")).build()
    }
}
