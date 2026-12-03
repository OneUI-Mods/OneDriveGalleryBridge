package net.ryuya_dev.galleryonedrive

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OneDriveProviderTest {
    @Test
    fun discoversInstalledMicrosoftDocumentProviderAndRejectsOtherProviders() {
        val registry = InstrumentationRegistry.getInstrumentation()
        val authority = InstrumentationRegistry.getArguments().getString("onedriveAuthority")
        assumeNotNull(authority)
        val documents = OneDriveDocuments(registry.targetContext)
        // Provider discovery uses package metadata and needs no OneDrive account or URI grant.
        documents.requireOneDrive(Uri.parse("content://$authority/document/unused"))
        assertThrows(DifferentProvider::class.java) {
            documents.requireOneDrive(Uri.parse("content://media/external/images/media/1"))
        }
    }
}
