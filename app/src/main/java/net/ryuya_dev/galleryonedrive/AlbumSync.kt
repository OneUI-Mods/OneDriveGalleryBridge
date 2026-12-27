package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.FilterInputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

internal data class LocalMedia(val uri: Uri, val name: String, val size: Long)

internal class LocalAlbum(private val context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver
    private val id = DocumentsContract.getTreeDocumentId(tree)
    val relativePath: String = relativePath(tree)

    fun media(): List<LocalMedia> {
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) throw SecurityException()
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        return (resolver.query(uri, columns, null, null, null) ?: throw IOException("Local album unavailable")).use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                cursor.extras.getString(DocumentsContract.EXTRA_ERROR) != null) throw IOException("Local album unavailable")
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1).orEmpty()
                    if (mediaMime(cursor.getString(2).orEmpty(), name) != null) {
                        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                        add(LocalMedia(doc, name, if (cursor.isNull(3)) -1 else cursor.getLong(3)))
                    }
                }
            }
        }
    }

    companion object {
        fun relativePath(tree: Uri): String {
            require(tree.scheme == "content" && tree.authority == "com.android.externalstorage.documents")
            val id = DocumentsContract.getTreeDocumentId(tree)
            require(id.startsWith("primary:"))
            val parts = id.removePrefix("primary:").split('/')
            require(parts.size >= 2 && parts.first() in setOf("DCIM", "Pictures") && parts.all(::validPathPart))
            return parts.joinToString("/", postfix = "/")
        }

        fun validPathPart(part: String) = part.isNotBlank() && part !in setOf(".", "..") &&
            part.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
    }
}

internal class SyncSettings(context: Context) {
    val prefs = context.getSharedPreferences("album-sync", Context.MODE_PRIVATE)
    val local: Uri? get() = prefs.getString("local", null)?.let(Uri::parse)
    val remote: String get() = prefs.getString("remote", "").orEmpty()
    val automatic: Boolean get() = prefs.getBoolean("automatic", false)
    val revision: Long get() = prefs.getLong("revision", 0)
    val status: Int get() = prefs.getInt("status", 0)
    fun counts() = listOf("received", "sent", "skipped").map { prefs.getInt(it, 0) }

    fun configure(tree: Uri, folder: String, automatic: Boolean) {
        check(prefs.edit().putString("local", tree.toString()).putString("remote", folder)
            .putBoolean("automatic", automatic).putLong("revision", revision + 1).remove("status").commit())
    }

    fun clear() {
        check(prefs.edit().clear().putLong("revision", revision + 1).commit())
    }

    fun report(status: Int, received: Int = 0, sent: Int = 0, skipped: Int = 0) {
        prefs.edit().putInt("status", status).putInt("received", received).putInt("sent", sent)
            .putInt("skipped", skipped).apply()
    }

    companion object {
        internal val periodicNetwork = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        internal val manualNetwork = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(false)
            .build()
        private const val PERIODIC = "onedrive-album-periodic"
        private const val IMMEDIATE = "onedrive-album-now"

        fun schedule(context: Context, automatic: Boolean) {
            val work = WorkManager.getInstance(context)
            if (automatic) work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AlbumSyncWorker>(1, TimeUnit.HOURS).setConstraints(periodicNetwork).build())
            else work.cancelUniqueWork(PERIODIC)
        }

        fun runNow(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE,
            ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<AlbumSyncWorker>().setConstraints(manualNetwork).build())

        fun cancel(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(PERIODIC)
                cancelUniqueWork(IMMEDIATE)
            }
        }
    }
}

class AlbumSyncWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        if (!LEGACY_COPY_ENABLED) return Result.success()
        if (!syncLock.tryLock()) return Result.retry()
        val settings = SyncSettings(applicationContext)
        val revision = settings.revision
        val account = MicrosoftAccount(applicationContext)
        try {
            val tree = settings.local ?: return Result.success()
            fun checkActive() {
                if (isStopped || settings.revision != revision || !account.connected) throw SyncStopped()
            }
            checkActive()
            settings.report(SYNCING)
            val album = LocalAlbum(applicationContext, tree)
            val graph = OneDriveGraph(account.accessToken())
            val drive = graph.driveId()
            val folder = graph.folder(settings.remote)
            val cloud = graph.children(folder)
            val local = album.media()
            val pair = MediaImporter.fingerprint("$drive/$folder/${album.relativePath}", 0, 0)
            var received = 0
            var sent = 0
            var skipped = 0
            val start = SystemClock.elapsedRealtime()
            SyncHistory(applicationContext).use { history ->
                MediaImporter(applicationContext, album.relativePath).use { importer ->
                    for (item in syncPlan(local, cloud, history.names(pair))) {
                        checkActive()
                        if (SystemClock.elapsedRealtime() - start >= 360_000L) {
                            settings.report(SYNCING, received, sent, skipped)
                            return Result.retry()
                        }
                        when (item) {
                            is SyncItem.Download -> {
                                val file = item.media
                                val id = "graph:$drive:${file.id}:${file.revision}"
                                if (importer.add(id, file.name, requireNotNull(file.mime), file.size, 0) {
                                        object : FilterInputStream(graph.open(file)) {
                                            override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                                                checkActive()
                                                return super.read(buffer, offset, count)
                                            }
                                        }
                                    }) received++
                                history.remember(pair, syncName(file.name))
                            }
                            is SyncItem.Upload -> {
                                val file = item.media
                                val input = applicationContext.contentResolver.openInputStream(file.uri)
                                    ?: throw IOException("Local file unavailable")
                                try {
                                    input.use { graph.upload(folder, file, it, ::checkActive) }
                                    sent++
                                    history.remember(pair, syncName(file.name))
                                } catch (error: GraphError) {
                                    if (error.status == 409) skipped++ else throw error
                                }
                            }
                            is SyncItem.Present -> history.remember(pair, item.key)
                            SyncItem.Skip -> skipped++
                        }
                    }
                }
            }
            checkActive()
            settings.report(DONE, received, sent, skipped)
            return Result.success()
        } catch (_: SyncStopped) {
            return Result.success()
        } catch (_: SignInRequired) {
            if (settings.revision == revision) settings.report(SIGN_IN)
            return Result.failure()
        } catch (error: GraphError) {
            if (settings.revision != revision) return Result.success()
            val status = when (error.status) { 401, 403 -> SIGN_IN; 404 -> FOLDER; else -> FAILED }
            settings.report(status)
            return if (error.status == 429 || error.status in 500..599) retry() else Result.failure()
        } catch (_: SecurityException) {
            if (settings.revision == revision) settings.report(LOCAL)
            return Result.failure()
        } catch (_: IOException) {
            if (settings.revision == revision) settings.report(FAILED)
            return retry()
        } catch (_: Exception) {
            if (settings.revision == revision) settings.report(FAILED)
            return Result.failure()
        } finally {
            syncLock.unlock()
        }
    }

    private fun retry() = if (runAttemptCount < 4) Result.retry() else Result.failure()
    private class SyncStopped : IOException()

    companion object {
        private const val LEGACY_COPY_ENABLED = false
        const val SYNCING = 1
        const val DONE = 2
        const val SIGN_IN = 3
        const val FOLDER = 4
        const val LOCAL = 5
        const val FAILED = 6
        const val QUEUED = 7
        private val syncLock = ReentrantLock()
    }
}

internal sealed interface SyncItem {
    data class Download(val media: CloudMedia) : SyncItem
    data class Upload(val media: LocalMedia) : SyncItem
    data class Present(val key: String) : SyncItem
    data object Skip : SyncItem
}

internal fun syncName(name: String) = name.lowercase(Locale.ROOT)

internal fun syncPlan(local: List<LocalMedia>, cloud: List<CloudMedia>, seen: Set<String>): List<SyncItem> {
    val localNames = local.groupBy { syncName(it.name) }
    val cloudNames = cloud.groupBy { syncName(it.name) }
    return (cloudNames.keys + localNames.keys).map { name ->
        val localGroup = localNames[name].orEmpty()
        val cloudGroup = cloudNames[name].orEmpty()
        val file = localGroup.singleOrNull()
        val remote = cloudGroup.singleOrNull()
        when {
            localGroup.size > 1 || cloudGroup.size > 1 -> SyncItem.Skip
            file != null && remote != null -> {
                if (remote.mime != null && file.size > 0 && file.size == remote.size) {
                    if (name in seen) null else SyncItem.Present(name)
                }
                else SyncItem.Skip
            }
            name in seen -> SyncItem.Skip
            remote != null && remote.mime != null && remote.size > 0 &&
                MediaImporter.cleanName(remote.name) == remote.name -> SyncItem.Download(remote)
            file != null && file.size > 0 && LocalAlbum.validPathPart(file.name) -> SyncItem.Upload(file)
            remote != null && remote.mime == null -> null
            else -> SyncItem.Skip
        }
    }.filterNotNull()
}

private class SyncHistory(context: Context) : SQLiteOpenHelper(context, "album-sync.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE synced (pair TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(pair, name))")
    override fun onUpgrade(db: SQLiteDatabase, before: Int, after: Int) = Unit

    fun names(pair: String): Set<String> = readableDatabase.rawQuery("SELECT name FROM synced WHERE pair = ?", arrayOf(pair))
        .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    fun remember(pair: String, name: String) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO synced (pair, name) VALUES (?, ?)", arrayOf(pair, name))
    }
}
