package net.ryuya_dev.galleryonedrive

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.io.FileNotFoundException
import java.io.IOException
import android.content.ContentProvider.PipeDataWriter

/** 必要な範囲だけを取得してシークに対応し、原本は端末に保存しない。 */
class CloudStreamProvider : ContentProvider() {
    private val thread = HandlerThread("OneDrive range reads")

    override fun onCreate(): Boolean {
        thread.start()
        return true
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = context ?: throw FileNotFoundException("Provider unavailable")
        requireGalleryCaller(app)
        if (mode != "r") throw FileNotFoundException("Read only")
        val account = MicrosoftAccount(app)
        val generation = account.generation
        if (uri.pathSegments.firstOrNull() == "thumb") {
            val id = indexedItem(app, uri, "thumb").remoteId
            return openPipeHelper(uri, "image/jpeg", null, id, PipeDataWriter<String> { output, _, _, _, remoteId ->
                runCatching {
                    val graph = OneDriveGraph(account.accessToken(generation))
                    ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
                        graph.readThumbnail(graph.thumbnailUrl(checkNotNull(remoteId)), stream)
                    }
                }
            })
        }
        val id = indexedItem(app, uri).remoteId
        var graph = try { OneDriveGraph(account.accessToken(generation)) }
            catch (_: Exception) { throw FileNotFoundException("Sign in to OneDrive") }
        var media = try { graph.stream(id) }
            catch (error: Exception) { throw FileNotFoundException("OneDrive item unavailable").apply { initCause(error) } }
        val storage = app.getSystemService(StorageManager::class.java)
            ?: throw FileNotFoundException("Storage service unavailable")
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
            object : ProxyFileDescriptorCallback() {
                private val window = RangeWindow()
                override fun onGetSize(): Long = media.size

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                    if (account.generation != generation) throw SignInRequired()
                    val read = readWithRetry(offset, size, data)
                    if (account.generation != generation) throw SignInRequired()
                    read
                } catch (error: Exception) {
                    throw ErrnoException("read", OsConstants.EIO, error)
                }

                private fun readWithRetry(offset: Long, size: Int, data: ByteArray): Int {
                    try {
                        return window.read(offset, data, size, media.size) { from, buffer, count ->
                            graph.readRange(media, from, buffer, count)
                        }
                    } catch (error: GraphError) {
                        if (error.status != 401 && error.status != 403) throw error
                        val refreshedGraph = OneDriveGraph(account.accessToken(generation))
                        val fresh = refreshedGraph.stream(id)
                        if (fresh.revision.isBlank() || fresh.size != media.size || fresh.id != media.id ||
                            fresh.revision != media.revision) {
                            throw IOException("OneDrive item changed during playback")
                        }
                        media = fresh
                        graph = refreshedGraph
                        window.clear()
                        return window.read(offset, data, size, media.size) { from, buffer, count ->
                            graph.readRange(media, from, buffer, count)
                        }
                    }
                }

                override fun onRelease() = window.clear()
            }, Handler(thread.looper))
    }

    override fun getType(uri: Uri): String? {
        val app = context ?: return null
        requireGalleryCaller(app)
        return runCatching {
            if (uri.pathSegments.firstOrNull() == "thumb") {
                indexedItem(app, uri, "thumb")
                "image/jpeg"
            } else indexedItem(app, uri).mime
        }.getOrNull()
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val app = context ?: throw FileNotFoundException("Provider unavailable")
        requireGalleryCaller(app)
        val media = indexedItem(app, uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { column -> when (column) {
                OpenableColumns.DISPLAY_NAME -> media.name
                OpenableColumns.SIZE -> media.size
                else -> null
            } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    override fun shutdown() {
        thread.quitSafely()
        super.shutdown()
    }

    private fun itemId(uri: Uri, kind: String = "media"): String {
        if (uri.authority != AUTHORITY || uri.pathSegments.size != 2 || uri.pathSegments[0] != kind) {
            throw FileNotFoundException("Invalid media URI")
        }
        return uri.pathSegments[1].takeIf { it.isNotBlank() && it.length <= 300 }
            ?: throw FileNotFoundException("Invalid media ID")
    }

    private fun indexedItem(app: android.content.Context, uri: Uri, kind: String = "media"): CatalogItem =
        CloudCatalog.shared(app).findByRemoteId(itemId(uri, kind))
            ?: throw FileNotFoundException("Media is outside the Samsung Gallery catalog")

    companion object {
        const val AUTHORITY = "net.ryuya_dev.galleryonedrive.stream"
        fun mediaUri(id: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY)
            .appendPath("media").appendPath(id).build()
        fun thumbnailUri(id: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY)
            .appendPath("thumb").appendPath(id).build()
    }
}
