package net.ryuya_dev.galleryonedrive

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

internal data class CatalogItem(val fileId: Long, val remoteId: String, val name: String,
    val mime: String, val size: Long, val takenMs: Long, val revision: String,
    val albumId: Int = 0, val albumName: String? = null)
internal data class CatalogDay(val day: String, val takenMs: Long, val count: Int)
internal data class CatalogAlbum(val id: Int, val name: String, val count: Int, val cover: CatalogItem)
internal data class CatalogProgress(val mediaCount: Int, val albumCount: Int, val scanning: Boolean,
    val ready: Boolean, val folderMissing: Boolean, val foldersDone: Int, val foldersFound: Int,
    val foldersSkipped: Int, val itemsRead: Long, val itemsKnown: Long, val mediaFound: Long)

internal const val CATALOG_PAGE_SIZE = 1000
private const val AUTO_SYNC_INTERVAL_MS = 15 * 60 * 1000L

internal fun needsAutoSync(lastSync: Long?, scanning: Boolean, now: Long): Boolean =
    scanning || lastSync == null || now < lastSync || now - lastSync >= AUTO_SYNC_INTERVAL_MS

/** 取得に失敗した走査と同じ世代だけを無効にし、再試行の判断はワーカーへ返す。 */
internal inline fun <T> loadScanBatch(
    generation: String,
    currentGeneration: () -> String?,
    invalidate: () -> Unit,
    load: () -> T,
): T = try {
    load()
} catch (error: GraphError) {
    if ((error.status == 404 || error.status == 410) && generation == currentGeneration()) invalidate()
    throw error
}

/** 一覧と ID 取得で同じ範囲・並び順を使い、同時刻の項目もページ間で重複させない。 */
internal const val MEDIA_ORDER = "ORDER BY e.taken_ms DESC,e.remote_id DESC"

internal fun fileIdQuery(visibleJoin: String, albumFilter: String, paged: Boolean): String =
    "SELECT e.stable_id AS file_id $visibleJoin $albumFilter $MEDIA_ORDER" +
        if (paged) " LIMIT ? OFFSET ?" else ""

internal const val FIRST_CLOUD_ALBUM_ID = 1_987_340_902
internal const val LAST_CLOUD_ALBUM_ID = 1_999_999_999

/** メタデータだけを保存し、原本やサムネイルはデータベースに書き込まない。 */
internal class CloudCatalog(private val context: Context, name: String = "cloud-catalog.db") :
    SQLiteOpenHelper(context, name, null, 4) {
    private val preferences = BridgePreferences(context)
    private val account = MicrosoftAccount(context)

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entries (file_id INTEGER PRIMARY KEY AUTOINCREMENT, remote_id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, taken_ms INTEGER NOT NULL, revision TEXT NOT NULL)")
        db.execSQL("CREATE INDEX entries_date ON entries(taken_ms DESC)")
        db.execSQL("CREATE TABLE pending (remote_id TEXT PRIMARY KEY, name TEXT, mime TEXT, size INTEGER, taken_ms INTEGER, revision TEXT, deleted INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        addFolderSchema(db)
        createScanQueue(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..3 && newVersion == 4)
        if (oldVersion == 3) {
            db.execSQL("ALTER TABLE scan_folders ADD COLUMN expected_count INTEGER")
            db.execSQL("ALTER TABLE scan_folders ADD COLUMN listed_count INTEGER NOT NULL DEFAULT 0")
            if (db.rawQuery("SELECT 1 FROM state WHERE key='scan_cursor'", null).use { it.moveToFirst() }) {
                // 旧版には取得件数の記録がないため、公開済みのカタログを残して走査をやり直す。
                db.delete("state", "key IN ('scan_cursor','scan_partial')", null)
                db.delete("scan_folders", null, null)
                db.delete("pending", null, null)
            }
            return
        }
        if (oldVersion == 1) addFolderSchema(db)
        createScanQueue(db)
        db.delete("entries", null, null)
        db.delete("pending", null, null)
        db.delete("folders", null, null)
        db.delete("state", null, null)
    }

    private fun createScanQueue(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE scan_folders (
                remote_id TEXT PRIMARY KEY, next_page TEXT, done INTEGER NOT NULL DEFAULT 0,
                expected_count INTEGER, listed_count INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
    }

    private fun addFolderSchema(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT, remote_id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, parent_id TEXT, active INTEGER NOT NULL)")
        db.execSQL("ALTER TABLE entries ADD COLUMN parent_id TEXT")
        db.execSQL("ALTER TABLE entries ADD COLUMN stable_id INTEGER")
        db.execSQL("ALTER TABLE pending ADD COLUMN parent_id TEXT")
        db.execSQL("ALTER TABLE pending ADD COLUMN folder INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX entries_folder_date ON entries(parent_id,taken_ms DESC,remote_id DESC)")
        db.execSQL("CREATE INDEX entries_stable_id ON entries(stable_id)")
    }

    fun needsAutoSync(): Boolean = needsAutoSync(
        state("last_sync_ms")?.toLongOrNull(), scanning(), System.currentTimeMillis(),
    )

    fun refresh(graph: OneDriveGraph, automatic: Boolean = false, shouldStop: () -> Boolean = { false }) = synchronized(LOCK) {
        if (shouldStop()) throw IOException("Catalog refresh stopped")
        if (automatic && !needsAutoSync()) return@synchronized
        val db = writableDatabase
        val checkpoint = state("scan_cursor")
        // 同じフォルダーを再走査しても前回と異なる世代になる。旧版の保存値でも再開できる。
        val generation = checkpoint ?: UUID.randomUUID().toString()
        if (checkpoint == null) {
            val folder = graph.galleryFolder()
            if (shouldStop()) throw IOException("Catalog refresh stopped")
            if (folder == null) {
                clear()
                if (shouldStop()) throw IOException("Catalog refresh stopped")
                putState("scope_state", "missing")
                putState("last_sync_ms", System.currentTimeMillis().toString())
                context.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
                return@synchronized
            }
            db.beginTransaction()
            try {
                val changedRoot = state("root_id") != folder.id
                if (changedRoot) {
                    db.delete("entries", null, null)
                    db.execSQL("UPDATE folders SET active=0")
                }
                db.delete("scan_folders", null, null)
                db.delete("pending", null, null)
                putState("root_id", folder.id)
                putState("root_name", folder.name)
                val hasPublishedItems = db.rawQuery("SELECT 1 FROM entries LIMIT 1", null).use { it.moveToFirst() }
                putState("scan_partial", if (!hasPublishedItems) "1" else "0")
                putState("scan_cursor", generation)
                queueFolder(db, folder.id, folder.childCount)
                if (shouldStop()) throw IOException("Catalog refresh stopped")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            context.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
        }
        val root = GalleryFolder(checkNotNull(state("root_id")), checkNotNull(state("root_name")))
        val partial = state("scan_partial") == "1"
        repeat(10_000) { batchIndex ->
            if (shouldStop()) throw IOException("Catalog refresh stopped")
            val queue = nextFolders(db)
            check(queue.isNotEmpty()) { "Folder scan checkpoint is empty" }
            val pages = loadScanBatch(generation,
                currentGeneration = { if (shouldStop()) null else state("scan_cursor") },
                invalidate = { resetCheckpoint(db) },
            ) {
                runBlocking {
                    queue.map { (parent, link) ->
                        async(Dispatchers.IO) {
                            try {
                                FolderPage(parent, graph.galleryChildren(parent, link), false)
                            } catch (error: GraphError) {
                                // 子フォルダー自体が見つからない場合と、継続ページの失効を区別する。
                                if (parent == root.id || (error.status != 403 && !(error.status == 404 && link == null))) throw error
                                FolderPage(parent, GalleryPage(emptyList(), null), true)
                            }
                        }
                    }.awaitAll()
                }
            }
            if (shouldStop()) throw IOException("Catalog refresh stopped")
            var complete: Boolean
            var publish: Boolean
            db.beginTransaction()
            try {
                pages.forEach { stagePage(db, it) }
                complete = nextFolders(db).isEmpty()
                publish = complete || (partial && batchIndex % 2 == 0)
                if (publish) applyPending(db, complete && !partial, root, prune = complete)
                if (complete) {
                    putState("scope_state", "ready")
                    putState("last_sync_ms", System.currentTimeMillis().toString())
                    db.delete("state", "key IN ('scan_cursor','scan_partial')", null)
                }
                if (shouldStop()) throw IOException("Catalog refresh stopped")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            if (publish || batchIndex % 2 == 0) context.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
            if (complete) return@synchronized
        }
        throw IOException("Samsung Gallery scan has too many pages")
    }

    private fun queueFolder(db: SQLiteDatabase, id: String, childCount: Int?) {
        db.insertWithOnConflict("scan_folders", null, ContentValues().apply {
            put("remote_id", id)
            put("expected_count", childCount)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private data class FolderPage(val parent: String, val page: GalleryPage, val skipped: Boolean)

    private fun nextFolders(db: SQLiteDatabase): List<Pair<String, String?>> = db.rawQuery(
        "SELECT remote_id,next_page FROM scan_folders WHERE done=0 ORDER BY rowid LIMIT 4", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) } }

    private fun stagePage(db: SQLiteDatabase, result: FolderPage) {
        val (parent, page, skipped) = result
        for (item in page.items) {
            if (!item.folder && (item.mime == null || item.size < 0)) continue
            val values = ContentValues().apply {
                put("remote_id", item.id)
                put("name", item.name)
                put("mime", item.mime)
                put("size", item.size)
                put("taken_ms", parseTime(item.taken?.takeIf(String::isNotBlank) ?: item.modified))
                put("revision", item.revision)
                put("parent_id", parent)
                put("folder", if (item.folder) 1 else 0)
                put("deleted", 0)
            }
            check(db.insertWithOnConflict("pending", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
            if (item.folder) queueFolder(db, item.id, item.childCount)
        }
        db.update("scan_folders", ContentValues().apply {
            put("next_page", page.next)
            put("done", if (skipped) 2 else if (page.next == null) 1 else 0)
        }, "remote_id=?", arrayOf(parent))
        db.execSQL("UPDATE scan_folders SET listed_count=listed_count+? WHERE remote_id=?",
            arrayOf<Any>(page.listedCount, parent))
    }

    private fun applyPending(db: SQLiteDatabase, full: Boolean, root: GalleryFolder, prune: Boolean) {
        if (full) {
            db.delete("entries", null, null)
            db.execSQL("UPDATE folders SET active=0")
        }
        db.rawQuery("SELECT remote_id,name,parent_id FROM pending WHERE folder=1 AND remote_id<>?", arrayOf(root.id)).use { rows ->
            while (rows.moveToNext()) saveFolder(db, rows.getString(0), rows.getString(1), rows.getString(2))
        }
        db.execSQL("UPDATE folders SET active=0 WHERE remote_id IN (SELECT remote_id FROM scan_folders WHERE done=2)")
        saveFolder(db, root.id, root.name, null)
        db.rawQuery("SELECT remote_id,name,mime,size,taken_ms,revision,deleted,parent_id FROM pending WHERE folder=0", null).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                if (rows.getInt(6) != 0) {
                    db.delete("entries", "remote_id=?", arrayOf(id))
                    continue
                }
                val values = ContentValues().apply {
                    put("name", rows.getString(1))
                    put("mime", rows.getString(2))
                    put("size", rows.getLong(3))
                    put("taken_ms", rows.getLong(4))
                    put("revision", rows.getString(5))
                    if (!rows.isNull(7)) put("parent_id", rows.getString(7))
                    put("stable_id", stableId(id))
                }
                if (db.update("entries", values, "remote_id=?", arrayOf(id)) == 0) {
                    values.put("remote_id", id)
                    db.insertOrThrow("entries", null, values)
                }
            }
        }
        // 移動を反映してから、現在の階層に属さなくなったフォルダーを非表示にする。
        if (prune) db.execSQL("""
            WITH RECURSIVE reachable(remote_id) AS (
                SELECT ?
                UNION
                SELECT f.remote_id FROM folders f JOIN reachable r ON f.parent_id=r.remote_id WHERE f.active=1
            )
            UPDATE folders SET active=0 WHERE active=1 AND remote_id NOT IN (SELECT remote_id FROM reachable)
        """.trimIndent(), arrayOf(root.id))
        db.delete("pending", null, null)
    }

    private fun saveFolder(db: SQLiteDatabase, remoteId: String, name: String, parent: String?) {
        val values = ContentValues().apply {
            if (name.isNotBlank()) put("name", name)
            if (parent != null) put("parent_id", parent)
            put("active", 1)
        }
        if (db.update("folders", values, "remote_id=?", arrayOf(remoteId)) == 0 && name.isNotBlank()) {
            values.put("remote_id", remoteId)
            check(db.insertOrThrow("folders", null, values) + FIRST_CLOUD_ALBUM_ID - 1 <= LAST_CLOUD_ALBUM_ID)
        }
    }

    fun albums(includeExcluded: Boolean = false): List<CatalogAlbum> = readableDatabase.rawQuery("""
        SELECT $ITEM_COLUMNS, totals.media_count
        FROM (SELECT parent_id, count(*) AS media_count FROM entries GROUP BY parent_id) totals
        JOIN folders f ON f.remote_id=totals.parent_id AND f.active=1
        JOIN entries e ON e.remote_id=(
            SELECT remote_id FROM entries WHERE parent_id=f.remote_id
            ORDER BY taken_ms DESC,remote_id DESC LIMIT 1
        )
        ${if (includeExcluded) "" else "WHERE 1=1 ${excludedFilter()}"}
        ORDER BY f.name COLLATE NOCASE, f.id
    """.trimIndent(), null).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val cover = readItem(rows)
                add(CatalogAlbum(cover.albumId, checkNotNull(cover.albumName), rows.getInt(9), cover))
            }
        }
    }

    fun items(limit: Int = CATALOG_PAGE_SIZE, offset: Int = 0, albumId: Int? = null): List<CatalogItem> =
        readableDatabase.rawQuery("SELECT $ITEM_COLUMNS $visibleJoin ${albumFilter(albumId)} $MEDIA_ORDER LIMIT ? OFFSET ?",
            pageArgs(albumId, limit, offset))
            .use { rows -> buildList { while (rows.moveToNext()) add(readItem(rows)) } }

    private fun pageArgs(albumId: Int?, limit: Int, offset: Int) =
        albumArgs(albumId) + arrayOf(limit.coerceIn(1, CATALOG_PAGE_SIZE).toString(), offset.coerceAtLeast(0).toString())

    /** 所有権は呼び出し元へ移し、プロバイダーで ID ごとの中間オブジェクトを作らない。 */
    fun fileIds(albumId: Int?, limit: Int? = null, offset: Int = 0): Cursor = readableDatabase.rawQuery(
        fileIdQuery(visibleJoin, albumFilter(albumId), limit != null),
        if (limit == null) albumArgs(albumId) else pageArgs(albumId, limit, offset),
    )

    fun datedIds(albumId: Int? = null): List<DatedId> = readableDatabase.rawQuery(
        "SELECT e.stable_id,e.taken_ms $visibleJoin ${albumFilter(albumId)} $MEDIA_ORDER", albumArgs(albumId)
    ).use { rows -> buildList(rows.count) { while (rows.moveToNext()) add(DatedId(rows.getLong(0), rows.getLong(1))) } }

    fun count(albumId: Int? = null): Int = readableDatabase.rawQuery(
        "SELECT count(*) $visibleJoin ${albumFilter(albumId)}", albumArgs(albumId)
    ).use { rows -> rows.moveToFirst(); rows.getInt(0) }

    fun days(albumId: Int? = null): List<CatalogDay> =
        readableDatabase.rawQuery("""
            SELECT date(taken_ms/1000,'unixepoch','localtime') AS day, max(taken_ms), count(*)
            $visibleJoin ${albumFilter(albumId)} GROUP BY day ORDER BY max(taken_ms) DESC
        """.trimIndent(), albumArgs(albumId))
            .use { rows -> buildList {
                while (rows.moveToNext()) add(CatalogDay(rows.getString(0) ?: "1970-01-01", rows.getLong(1), rows.getInt(2)))
            } }

    fun findByStableId(fileId: Long): CatalogItem? = findByStableIds(setOf(fileId)).firstOrNull()

    fun findByRemoteId(remoteId: String): CatalogItem? = readableDatabase.rawQuery(
        "SELECT $ITEM_COLUMNS $visibleJoin WHERE e.remote_id=?", arrayOf(remoteId)
    ).use { if (it.moveToFirst()) readItem(it) else null }

    fun findByStableIds(fileIds: Set<Long>): List<CatalogItem> {
        if (fileIds.isEmpty()) return emptyList()
        val placeholders = fileIds.joinToString(",") { "?" }
        return readableDatabase.rawQuery("SELECT $ITEM_COLUMNS $visibleJoin WHERE e.stable_id IN ($placeholders)",
            fileIds.map(Long::toString).toTypedArray()).use { rows ->
                buildList { while (rows.moveToNext()) add(readItem(rows)) }
            }
    }

    private fun readItem(rows: android.database.Cursor) = CatalogItem(
        rows.getLong(0), rows.getString(1), rows.getString(2), rows.getString(3),
        rows.getLong(4), rows.getLong(5), rows.getString(6), rows.getInt(7) + FIRST_CLOUD_ALBUM_ID - 1,
        rows.getString(8)
    )

    private fun albumFilter(albumId: Int?) = if (albumId == null) "" else "WHERE f.id=?"

    private val visibleJoin: String get() = MEDIA_JOIN + excludedFilter()

    private fun excludedFilter(): String {
        // 解除直後や起動時に削除待ちのメタデータをギャラリーへ公開しない。
        if (account.cleanupPending) return " AND 0"
        val ids = preferences.excludedAlbums.filter { it in FIRST_CLOUD_ALBUM_ID..LAST_CLOUD_ALBUM_ID }
        return if (ids.isEmpty()) "" else " AND f.id NOT IN (${ids.joinToString(",") { (it - FIRST_CLOUD_ALBUM_ID + 1).toString() }})"
    }

    private fun albumArgs(albumId: Int?): Array<String> =
        if (albumId == null) emptyArray() else arrayOf((albumId.toLong() - FIRST_CLOUD_ALBUM_ID + 1).toString())

    fun scanning(): Boolean = state("scan_cursor") != null

    fun progress(): CatalogProgress = readableDatabase.rawQuery("""
        SELECT count(*), count(DISTINCT f.id),
            EXISTS(SELECT 1 FROM state WHERE key='scan_cursor'),
            EXISTS(SELECT 1 FROM state WHERE key='scope_state' AND value='ready'),
            EXISTS(SELECT 1 FROM state WHERE key='scope_state' AND value='missing'),
            (SELECT count(*) FROM scan_folders WHERE done<>0),
            (SELECT count(*) FROM scan_folders),
            (SELECT count(*) FROM scan_folders WHERE done=2),
            (SELECT coalesce(sum(listed_count),0) FROM scan_folders),
            (SELECT coalesce(sum(CASE WHEN done=0 THEN max(listed_count, coalesce(expected_count,0))
                ELSE listed_count END),0) FROM scan_folders),
            (SELECT count(*) FROM pending WHERE folder=0) +
                CASE WHEN EXISTS(SELECT 1 FROM state WHERE key='scan_partial' AND value='0')
                    THEN 0 ELSE (SELECT count(*) $MEDIA_JOIN) END
        $visibleJoin
    """.trimIndent(), null).use { rows ->
        rows.moveToFirst()
        CatalogProgress(rows.getInt(0), rows.getInt(1), rows.getInt(2) == 1, rows.getInt(3) == 1,
            rows.getInt(4) == 1, rows.getInt(5), rows.getInt(6), rows.getInt(7), rows.getLong(8),
            rows.getLong(9), rows.getLong(10))
    }

    private fun resetCheckpoint(db: SQLiteDatabase) {
        db.beginTransaction()
        try {
            db.delete("state", "key IN ('scan_cursor','scan_partial','last_sync_ms')", null)
            db.delete("scan_folders", null, null)
            db.delete("pending", null, null)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun clear() = synchronized(LOCK) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("entries", null, null)
            db.delete("pending", null, null)
            db.delete("folders", null, null)
            db.delete("scan_folders", null, null)
            db.delete("state", null, null)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun state(key: String): String? = readableDatabase.rawQuery(
        "SELECT value FROM state WHERE key=?", arrayOf(key)).use { rows ->
        if (rows.moveToFirst()) rows.getString(0) else null
    }

    private fun putState(key: String, value: String) {
        writableDatabase.insertWithOnConflict("state", null, ContentValues().apply {
            put("key", key); put("value", value)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun parseTime(value: String?): Long = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

    companion object {
        private const val ITEM_COLUMNS = "e.stable_id,e.remote_id,e.name,e.mime,e.size,e.taken_ms,e.revision,f.id,f.name"
        private const val MEDIA_JOIN = "FROM entries e JOIN folders f ON f.remote_id=e.parent_id AND f.active=1"
        private val LOCK = Any()
        @Volatile private var instance: CloudCatalog? = null

        fun shared(context: Context): CloudCatalog = instance ?: synchronized(this) {
            instance ?: CloudCatalog(context.applicationContext).also { instance = it }
        }

        private fun stableId(remoteId: String): Long {
            val hash = MessageDigest.getInstance("SHA-256").digest(remoteId.toByteArray(Charsets.UTF_8))
            var value = 0L
            for (index in 0 until 8) value = (value shl 8) or (hash[index].toLong() and 255)
            return value and 0x1fff_ffff_ffff_ffffL
        }
    }
}
