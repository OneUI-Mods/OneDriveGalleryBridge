package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.IOException
import java.util.Locale

internal data class MediaSource(
    val uri: Uri,
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val modified: Long,
)

internal class SelectionTooLarge : IOException()
internal class DifferentProvider : IOException()

internal class OneDriveDocuments(private val context: Context) {
    private val resolver = context.contentResolver

    fun requireOneDrive(uri: Uri) {
        val authority = uri.authority ?: throw DifferentProvider()
        if (uri.scheme != "content") throw DifferentProvider()
        val packageManager = context.packageManager
        val provider = packageManager.resolveContentProvider(authority, 0)
        if (provider?.packageName != PACKAGE) throw DifferentProvider()
        val documentProviders = packageManager.queryIntentContentProviders(
            Intent(DocumentsContract.PROVIDER_INTERFACE).setPackage(PACKAGE), 0)
        if (documentProviders.none { it.providerInfo.name == provider.name }) throw DifferentProvider()
    }

    fun files(selected: List<Uri>, oneDriveOnly: Boolean): List<MediaSource> {
        if (selected.size > LIMIT) throw SelectionTooLarge()
        if (oneDriveOnly) selected.distinctBy { it.scheme to it.authority }.forEach(::requireOneDrive)
        return selected.distinct().map { doc ->
            require(doc.scheme == "content" && doc.authority != null)
            query(doc) { cursor ->
                if (!cursor.moveToFirst()) throw IOException("Empty document")
                val id = cursor.string(Document.COLUMN_DOCUMENT_ID).ifBlank { doc.toString() }
                media(cursor, doc, "${doc.authority}:$id")
            }
        }
    }

    private fun <T> query(uri: Uri, body: (Cursor) -> T): T =
        (resolver.query(uri, COLUMNS, null, null, null) ?: throw IOException("Provider unavailable")).use {
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                it.extras.getString(DocumentsContract.EXTRA_ERROR) != null) {
                throw IOException("Documents not fully available")
            }
            body(it)
        }

    private fun media(cursor: Cursor, uri: Uri, id: String): MediaSource {
        val name = cursor.string(Document.COLUMN_DISPLAY_NAME).ifBlank { "OneDrive media" }
        val supplied = cursor.string(Document.COLUMN_MIME_TYPE)
        val mime = (if (supplied.isEmpty() || supplied == "application/octet-stream") {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension).orEmpty()
        } else supplied).lowercase(Locale.ROOT)
        if (!MIME.matches(mime)) throw IOException("Selected item is not a photo or video")
        return MediaSource(uri, id, name, mime, cursor.long(Document.COLUMN_SIZE),
            cursor.long(Document.COLUMN_LAST_MODIFIED))
    }

    private fun Cursor.string(column: String): String =
        getColumnIndex(column).takeIf { it >= 0 }?.let { getString(it) }.orEmpty()

    private fun Cursor.long(column: String): Long =
        getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) } ?: -1

    companion object {
        private const val PACKAGE = "com.microsoft.skydrive"
        private const val LIMIT = 1500
        private val MIME = Regex("(image|video)/[a-z0-9][a-z0-9.+-]{0,60}")
        private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
