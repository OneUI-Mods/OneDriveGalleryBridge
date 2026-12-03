package net.ryuya_dev.galleryonedrive

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.min

internal class MediaImporter(context: Context, private val path: String = ALBUM_PATH) : AutoCloseable {
    private val resolver = context.contentResolver
    private val history = History(context.applicationContext)

    fun add(source: MediaSource): Boolean = add(source.id, source.name, source.mime, source.size, source.modified) {
        resolver.openInputStream(source.uri) ?: throw IOException("Source unavailable")
    }

    fun add(id: String, name: String, mime: String, size: Long, modified: Long, open: () -> InputStream): Boolean {
        val key = fingerprint(if (path == ALBUM_PATH) id else "$path:$id", size, modified)
        val previous = history.find(key)
        if (previous != null) {
            // Rows from interrupted copies remain pending. Nothing else is removed.
            when (queryPending(previous)) {
                false -> return false
                true -> resolver.delete(previous, null, null)
                null -> Unit
            }
            history.remove(key)
        }

        val isImage = mime.startsWith("image/")
        val collection = if (isImage) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName(name))
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Could not create media")

        try {
            history.record(key, pending)
            val count = open().use { input ->
                (resolver.openOutputStream(pending, "w") ?: throw IOException("Destination unavailable")).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw IOException("Import cancelled")
                        val length = input.read(buffer)
                        if (length < 0) break
                        bytes += length
                        if (size > 0 && bytes > size) throw IOException("Source size changed")
                        output.write(buffer, 0, length)
                    }
                    bytes
                }
            }
            if (count == 0L || (size > 0 && count != size)) throw IOException("Incomplete file")
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(pending, publish, null, null) != 1) throw IOException("Could not publish media")
            return true
        } catch (failure: Exception) {
            // Only this import's newly allocated row is eligible for rollback.
            if (runCatching { queryPending(pending) }.getOrNull() == true) {
                runCatching { resolver.delete(pending, null, null) }
            }
            throw failure
        }
    }

    private fun queryPending(uri: Uri): Boolean? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use {
            if (it.moveToFirst()) it.getInt(0) != 0 else null
        }

    override fun close() = history.close()

    private class History(context: Context) : SQLiteOpenHelper(context, "imports.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) =
            db.execSQL("CREATE TABLE imports (fingerprint TEXT PRIMARY KEY, media_uri TEXT NOT NULL)")

        override fun onUpgrade(db: SQLiteDatabase, before: Int, after: Int) = Unit

        fun find(key: String): Uri? =
            readableDatabase.query("imports", arrayOf("media_uri"), "fingerprint = ?",
                arrayOf(key), null, null, null).use { if (it.moveToFirst()) Uri.parse(it.getString(0)) else null }

        fun remove(key: String) {
            writableDatabase.delete("imports", "fingerprint = ?", arrayOf(key))
        }

        fun record(key: String, uri: Uri) {
            writableDatabase.insertOrThrow("imports", null, ContentValues().apply {
                put("fingerprint", key)
                put("media_uri", uri.toString())
            })
        }
    }

    companion object {
        private val invalid = Regex("[\\\\/\\p{C}:*?\"<>|]")

        internal fun cleanName(name: String): String =
            name.replace(invalid, "_").trim().trimStart('.').trimEnd('.').ifBlank { "OneDrive" }
                .let {
                    if (it.length <= 80) it else {
                        val suffix = it.substringAfterLast('.', "").takeLast(10)
                        if (suffix.isNotEmpty()) it.take(min(69, it.length)) + "." + suffix else it.take(80)
                    }
                }

        const val ALBUM_PATH = "Pictures/OneDrive Albums/"

        internal fun fingerprint(id: String, size: Long, modified: Long): String =
            MessageDigest.getInstance("SHA-256")
                .digest("${id.length}:$id:$size:$modified".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
