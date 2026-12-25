package net.ryuya_dev.galleryonedrive

import android.database.DatabaseUtils
import android.database.MatrixCursor
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudCatalogDeviceTest {
    @Test fun matchingCloudAlbumsKeepTheLocalAlbumAndAddTheirMedia() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val columns = arrayOf("__bucketID", "__Title", "default_cover_path", "__albumType",
            "__ishide", "album_count", "__count")
        val local = MatrixCursor(columns).apply {
            addRow(arrayOf<Any>(7, "Camera translated", "/storage/emulated/0/DCIM/Camera/1.jpg", 5, 0, 4, 4))
            addRow(arrayOf<Any>(8, "Hidden", "/storage/emulated/0/Pictures/Hidden/1.jpg", 5, 1, 1, 1))
            addRow(arrayOf<Any>(9, "Favorites", "", 3, 0, 2, 2))
        }
        val names = listOf("Camera", "Hidden", "Favorites", "Trip")
        val cloud = names.mapIndexed { index, name ->
            CloudAlbumCover(FIRST_CLOUD_ALBUM_ID + index, name, 3, 12, "cover", "image/jpeg", 20, 500)
        }
        val plan = GalleryRows.matchAlbums(local, cloud)
        assertEquals(mapOf(7 to listOf(cloud.first())), plan.bindings)
        assertEquals(names.drop(1), plan.separate.map { it.name })
        GalleryRows.albumOverlay(app, local, plan).use { merged ->
            assertEquals(6, merged.count)
            assertTrue(merged.moveToFirst())
            assertEquals(7, merged.getInt(0))
            assertEquals(7, merged.getInt(5))
            assertEquals(7L, merged.getLong(6))
            assertTrue(merged.moveToNext())
            assertEquals(1, merged.getInt(5))
        }
        assertEquals(listOf(11L, 21L, 12L), GalleryRows.combineIds(listOf(11L, 12L),
            mapOf(11L to 300L, 12L to 100L), listOf(DatedId(21, 200))))
    }

    @Test fun foldersKeepTheirOwnMediaAfterRenameAndMove() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "folder-album-test.db"
        app.deleteDatabase(database)
        fun folder(id: String, name: String, childCount: Int = 1) =
            """{"id":"$id","name":"$name","folder":{"childCount":$childCount}}"""
        fun image(id: String) = """{"id":"$id","name":"$id.jpg","file":{"mimeType":"image/jpeg"},"size":123}"""
        fun page(vararg items: String) = """{"value":[${items.joinToString(",")}]}"""
        var updated = false
        val folderRequests = CountDownLatch(2)
        val graph = OneDriveGraph("fixture") { url ->
            if (!updated && url.path in listOf("/v1.0/me/drive/items/a/children", "/v1.0/me/drive/items/b/children")) {
                folderRequests.countDown()
                check(folderRequests.await(3, TimeUnit.SECONDS)) { "Independent folder requests should overlap" }
            }
            if (url.path == "/v1.0/me/drive/items/restricted/children") {
                return@OneDriveGraph fixtureResponse(url, "", 403)
            }
            val body = when (url.path) {
                "/v1.0/me/drive/root:/%E7%94%BB%E5%83%8F/Galaxy%20Gallery" -> folder("gallery", "Galaxy Gallery", 3)
                "/v1.0/me/drive/items/gallery/children" -> page(folder("a", if (updated) "A renamed" else "A",
                    if (updated) 2 else 3),
                    folder("restricted", "Restricted"), folder("b", "B"))
                "/v1.0/me/drive/items/a/children" -> if (updated) page(folder("c", "C"), image("a-second"))
                    else page(folder("c", "C"), image("a-second"), image("a-photo"))
                "/v1.0/me/drive/items/b/children" -> if (updated) page(image("b-photo"), image("a-photo"))
                    else page(image("b-photo"))
                "/v1.0/me/drive/items/c/children" -> page(image("c-photo"))
                else -> error("Request outside the Samsung Gallery folder: ${url.path}")
            }
            fixtureResponse(url, body)
        }
        try {
            CloudCatalog(app, database).use { catalog ->
                catalog.refresh(graph)
                val byName = catalog.albums().associateBy { it.name }
                assertEquals(setOf("A", "B", "C"), byName.keys)
                val progress = catalog.progress()
                assertEquals(1, progress.foldersSkipped)
                assertEquals(8L, progress.itemsRead)
                assertEquals(8L, progress.itemsKnown)
                assertEquals(4L, progress.mediaFound)
                val a = byName.getValue("A")
                val oldPhoto = catalog.items(albumId = a.id).single { it.remoteId == "a-photo" }
                updated = true
                catalog.refresh(graph)
                val renamed = catalog.albums().single { it.id == a.id }
                assertEquals("A renamed", renamed.name)
                assertEquals(1, renamed.count)
                val moved = checkNotNull(catalog.findByStableId(oldPhoto.fileId))
                assertEquals(byName.getValue("B").id, moved.albumId)
                assertEquals(2, catalog.count(moved.albumId))
                assertEquals(setOf("c-photo"), catalog.items(albumId = byName.getValue("C").id).map { it.remoteId }.toSet())
            }
        } finally {
            app.deleteDatabase(database)
        }
    }

    @Test fun skipsFileCandidateAndRecoversFromExpiredContinuationWithoutDroppingPublishedRows() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "catalog-continuation-test.db"
        app.deleteDatabase(database)
        val graph = OneDriveGraph("fixture") { url ->
            when {
                url.path.startsWith("/v1.0/me/drive/root:/Pictures/") ->
                    fixtureResponse(url, """{"id":"gallery","name":"Galaxy Gallery","folder":{}}""")
                url.path.startsWith("/v1.0/me/drive/root:/") ->
                    fixtureResponse(url, """{"id":"regular","name":"Galaxy Gallery","file":{}}""")
                url.path.endsWith("/gallery/children") ->
                    fixtureResponse(url, """{"value":[],"@odata.nextLink":"https://graph.microsoft.com/v1.0/expired"}""")
                url.path.endsWith("/expired") -> fixtureResponse(url, "", 410)
                else -> error(url.path)
            }
        }
        try {
            CloudCatalog(app, database).use { catalog ->
                catalog.refresh(singlePhotoGraph())
                val original = catalog.items().single()
                assertEquals(410, assertThrows(GraphError::class.java) { catalog.refresh(graph) }.status)
                assertFalse(catalog.scanning())
                assertTrue(catalog.needsAutoSync())
                assertEquals(original, catalog.items().single())
                catalog.refresh(singlePhotoGraph(), automatic = true)
                assertFalse(catalog.needsAutoSync())
                catalog.fileIds(original.albumId, limit = 1).use { cursor ->
                    assertEquals(listOf("file_id"), cursor.columnNames.toList())
                    assertTrue(cursor.moveToFirst())
                    assertEquals(original.fileId, cursor.getLong(0))
                }
                catalog.fileIds(original.albumId, limit = 1, offset = 1).use { assertEquals(0, it.count) }
            }
        } finally {
            app.deleteDatabase(database)
        }
    }

    @Test fun stopBeforeBatchCommitRollsBackStagedMetadata() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "catalog-stop-before-commit-test.db"
        app.deleteDatabase(database)
        try {
            CloudCatalog(app, database).use { catalog ->
                val db = catalog.writableDatabase
                assertTrue(db.isWriteAheadLoggingEnabled)
                val error = assertThrows(IOException::class.java) {
                    catalog.refresh(singlePhotoGraph()) {
                        // 初期化は確定させ、取得した写真を反映したトランザクション内でだけ停止する。
                        db.inTransaction() && DatabaseUtils.queryNumEntries(db, "entries") == 1L
                    }
                }
                assertEquals("Catalog refresh stopped", error.message)
                assertFalse(db.inTransaction())
            }
            CloudCatalog(app, database).use { catalog ->
                for (table in listOf("entries", "pending", "folders")) {
                    assertEquals(table, 0L, DatabaseUtils.queryNumEntries(catalog.readableDatabase, table))
                }
                // 走査開始時のチェックポイントは残り、ページの進捗は巻き戻される。
                val progress = catalog.progress()
                assertTrue(progress.scanning)
                assertFalse(progress.ready)
                assertEquals(0, progress.foldersDone)
                assertEquals(0L, progress.itemsRead)
            }
        } finally {
            app.deleteDatabase(database)
        }
    }

    @Test fun clearFromAnotherInstanceWaitsForRefreshAndRemovesAllMetadata() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "catalog-concurrent-clear-test.db"
        app.deleteDatabase(database)
        val clearStarted = CountDownLatch(1)
        val clear = FutureTask<Unit> {
            CloudCatalog(app, database).use { other ->
                assertTrue(other.writableDatabase.isWriteAheadLoggingEnabled)
                clearStarted.countDown()
                other.clear()
            }
        }
        val clearThread = Thread(clear, "CatalogClear")
        try {
            val graph = singlePhotoGraph {
                // SQLite の書き込みロックがないページ取得中にも、別インスタンスの削除は待機する。
                clearThread.start()
                assertTrue(clearStarted.await(5, TimeUnit.SECONDS))
                assertThrows(TimeoutException::class.java) { clear.get(250, TimeUnit.MILLISECONDS) }
            }
            CloudCatalog(app, database).use { it.refresh(graph) }
            clear.get(5, TimeUnit.SECONDS)
            CloudCatalog(app, database).use { catalog ->
                for (table in listOf("entries", "pending", "folders", "scan_folders", "state")) {
                    assertEquals(table, 0L, DatabaseUtils.queryNumEntries(catalog.readableDatabase, table))
                }
            }
        } finally {
            clearThread.join(5_000)
            app.deleteDatabase(database)
        }
    }

    private fun singlePhotoGraph(onPageRequest: () -> Unit = {}) = OneDriveGraph("fixture") { url ->
        val body = when {
            url.path.startsWith("/v1.0/me/drive/root:/") ->
                """{"id":"gallery","name":"Galaxy Gallery","folder":{"childCount":1}}"""
            url.path == "/v1.0/me/drive/items/gallery/children" -> {
                onPageRequest()
                """{"value":[{"id":"photo","name":"photo.jpg","file":{"mimeType":"image/jpeg"},"size":123}]}"""
            }
            else -> error("Unexpected request: ${url.path}")
        }
        fixtureResponse(url, body)
    }

    private fun fixtureResponse(endpoint: URL, body: String, status: Int = 200) = object : HttpURLConnection(endpoint) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = body.byteInputStream()
    }

    @Test fun signedInGraphCanEnumerateWithoutImportingFiles() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = MicrosoftAccount(app)
        assertTrue("Microsoft sign-in must survive the full APK update", account.connected)
        val graph = OneDriveGraph(account.accessToken())
        CloudCatalog(app).use { catalog ->
            if (catalog.count() == 0 || catalog.scanning()) catalog.refresh(graph)
        }
        val count = app.contentResolver.query(CloudCatalogProvider.COUNT, arrayOf("count"),
            null, null, null)?.use { it.moveToFirst(); it.getInt(0) }
        assertTrue("At least one OneDrive photo or video is indexed", count != null && count > 0)
    }

    @Test fun galleryRowsAndOnDemandMediaWorkWithoutImportingFiles() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = CloudCatalog(app)
        val first = catalog.use { it.items(1).first() }
        val albumId = first.albumId
        val albums = CloudCatalog(app).use { it.albums() }
        assertEquals(albums.sumOf { it.count }, CloudCatalog(app).use { it.count() })
        val matchingAlbum = albums.single { it.id == albumId }
        val allIds = app.contentResolver.query(CloudCatalogProvider.forAlbum(CloudCatalogProvider.IDS, albumId), arrayOf("file_id"),
            null, null, null)?.use { cursor ->
            assertTrue(cursor.moveToFirst())
            val firstId = cursor.getLong(0)
            val total = cursor.count
            assertEquals(first.fileId, firstId)
            total
        }
        assertEquals(matchingAlbum.count, allIds)
        GalleryRows.fileRows(app, GalleryRows.allFileIds(app, albumId).take(1)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(CloudStreamProvider.mediaUri(first.remoteId).toString(),
                cursor.getString(cursor.getColumnIndexOrThrow("__absPath")))
        }
        val albumColumns = arrayOf("__Title", "__bucketID", "album_count", "cover_path",
            "cover_rect", "__absID", "__fileMediaId", "__mediaType", "__storageType", "__dateTaken")
        val album = GalleryRows.overlay(app, "mp://albums", intArrayOf(albumId), 100, 0, -1, null, -1,
            MatrixCursor(albumColumns))
        album.use {
            assertTrue(it.moveToFirst())
            assertEquals(matchingAlbum.name, it.getString(0))
            assertEquals(albumId, it.getInt(1))
            assertTrue(it.getInt(2) > 0)
            assertTrue(it.getString(3).startsWith("content://net.ryuya_dev.galleryonedrive.stream/media/"))
            assertTrue(it.getLong(5) > 0)
            assertEquals(-1, it.getInt(6))
            assertTrue(it.getInt(7) == 1 || it.getInt(7) == 3)
            assertEquals(6, it.getInt(8))
            assertTrue(it.getLong(9) > 0)
        }
        val fileColumns = arrayOf("__absID", "__fileMediaId", "__absPath", "__storageType", "__mimeType")
        val file = GalleryRows.overlay(app, "mp://albums/files", intArrayOf(albumId),
            1, 0, -1, null, -1, MatrixCursor(fileColumns))
        file.use {
            assertTrue(it.moveToFirst())
            assertEquals(-1, it.getInt(1))
            assertEquals(6, it.getInt(3))
            assertEquals(first.mime, it.getString(4))
        }
        val ids = GalleryRows.overlay(app, "mp://albums/files/fileIds_ordered",
            intArrayOf(albumId), 2, 0, -1, null, -1, MatrixCursor(arrayOf("group_concat(_id)")))
        ids.use {
            assertTrue(it.moveToFirst())
            assertEquals(minOf(2, matchingAlbum.count), it.getString(0).split(',').size)
        }
        val stableId = GalleryRows.overlay(app, "mp://albums/files/fileIds_ordered",
            intArrayOf(albumId), 1, 0, -1, null, -1, MatrixCursor(arrayOf("group_concat(_id)")))
            .use { it.moveToFirst(); it.getString(0) }
        val resolved = GalleryRows.overlay(app, "mp://file/all", intArrayOf(), 100, 0,
            -1, stableId, -1, MatrixCursor(fileColumns))
        resolved.use {
            assertTrue("On-demand Gallery item missing", it.moveToFirst())
            assertEquals(CloudStreamProvider.mediaUri(first.remoteId).toString(), it.getString(2))
        }
        val media = CloudStreamProvider.mediaUri(first.remoteId)
        app.contentResolver.openFileDescriptor(media, "r")!!.use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor.dup()).use { input ->
                val bytes = ByteArray(64)
                assertTrue("OneDrive stream returned no bytes", input.read(bytes) > 0)
                if (first.size > 128) {
                    input.channel.position(first.size / 2)
                    assertTrue("OneDrive seek returned no bytes", input.read(bytes) > 0)
                }
            }
        }
        val image = CloudCatalog(app).use { it.items(1000).firstOrNull { item -> item.mime.startsWith("image/") } }
        if (image != null) {
            app.contentResolver.openInputStream(CloudStreamProvider.thumbnailUri(image.remoteId))!!.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                assertTrue("OneDrive thumbnail is not an image", bounds.outWidth > 0)
            }
        }
    }
}
