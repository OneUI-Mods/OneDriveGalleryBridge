package net.ryuya_dev.galleryonedrive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryHookGuardTest {
    private val gallery = "com.sec.android.gallery3d"

    @Test fun acceptsGalleryMainProcess() {
        assertTrue(GalleryHook.isTargetGalleryProcess(gallery, gallery, isFirstPackage = true, isolated = false))
    }

    @Test fun rejectsOtherPackagesEvenInTheirMainProcess() {
        val other = "com.example.other"
        assertFalse(GalleryHook.isTargetGalleryProcess(other, other, isFirstPackage = true, isolated = false))
    }

    @Test fun rejectsSecondarySystemAndUnknownProcesses() {
        for (process in listOf("$gallery:service", "system", "system_server", null)) {
            assertFalse(process, GalleryHook.isTargetGalleryProcess(gallery, process, isFirstPackage = true, isolated = false))
        }
    }

    @Test fun rejectsIsolatedProcessesAndNonFirstPackages() {
        assertFalse(GalleryHook.isTargetGalleryProcess(gallery, gallery, isFirstPackage = true, isolated = true))
        assertFalse(GalleryHook.isTargetGalleryProcess(gallery, gallery, isFirstPackage = false, isolated = false))
    }
}
