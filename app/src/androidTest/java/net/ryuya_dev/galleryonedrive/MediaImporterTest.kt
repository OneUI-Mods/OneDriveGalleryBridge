package net.ryuya_dev.galleryonedrive

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaImporterTest {
    @Test
    fun publishesOriginalBytesSkipsDuplicateAndRollsBackIncompleteCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val album = "Test-" + UUID.randomUUID()
        val path = "${MediaImporter.ALBUM_PATH}$album/"
        val fixture = File.createTempFile("photo", ".png", context.cacheDir)
        val videoFixture = File.createTempFile("clip", ".mp4", context.cacheDir)
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun rows(collection: Uri): List<Pair<Uri, Int>> {
            val options = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "relative_path = ?")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(path))
            }
            return resolver.query(collection, arrayOf("_id", "is_pending"), options, null)!!.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(0)) to cursor.getInt(1))
                }
            }
        }
        try {
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.CYAN)
                fixture.outputStream().use { out -> assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
            } finally {
                bitmap.recycle()
            }
            val original = fixture.readBytes()
            val video = InstrumentationRegistry.getInstrumentation().context.assets.open("silent-sample.mp4")
                .use { it.readBytes() }
            videoFixture.writeBytes(video)
            val source = MediaSource(Uri.fromFile(fixture), album, "image.png", "image/png", fixture.length(), 1)
            val videoSource = MediaSource(Uri.fromFile(videoFixture), "$album-video", "clip.mp4", "video/mp4",
                videoFixture.length(), 1)
            MediaImporter(context, path).use { importer ->
                assertTrue(importer.add(source))
                assertFalse(importer.add(source))
                assertTrue(importer.add(videoSource))
                assertFalse(importer.add(videoSource))
                assertThrows(IOException::class.java) {
                    importer.add(source.copy(id = "$album-short", name = "incomplete.png", size = source.size + 1))
                }
            }
            for ((collection, expected) in listOf(images to original, videos to video)) {
                val (imported, pending) = rows(collection).single()
                assertEquals(0, pending)
                assertArrayEquals(expected, resolver.openInputStream(imported)!!.use { it.readBytes() })
            }
            assertArrayEquals(original, fixture.readBytes())
            assertArrayEquals(video, videoFixture.readBytes())
        } finally {
            (rows(images) + rows(videos)).forEach { (uri, _) -> resolver.delete(uri, null, null) }
            fixture.delete()
            videoFixture.delete()
        }
    }
}
