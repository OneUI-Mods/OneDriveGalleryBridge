package net.ryuya_dev.galleryonedrive

import androidx.work.Constraints
import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncConstraintsTest {
    @Test fun automaticCatalogSyncRequiresBatteryNotLowForPeriodicAndImmediateWork() {
        val constraints = CloudCatalogWorker.buildConstraints(Constraints.Builder(), refreshNow = false)

        assertTrue(constraints.periodic.requiresBatteryNotLow())
        assertTrue(constraints.now.requiresBatteryNotLow())
    }

    @Test fun manualCatalogRefreshRelaxesOnlyTheImmediateBatteryConstraint() {
        val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
        val constraints = CloudCatalogWorker.buildConstraints(network, refreshNow = true)

        assertTrue(constraints.periodic.requiresBatteryNotLow())
        assertFalse(constraints.now.requiresBatteryNotLow())
        assertEquals(NetworkType.CONNECTED, constraints.periodic.requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, constraints.now.requiredNetworkType)
    }

    @Test fun onlyPeriodicAlbumSyncRequiresBatteryNotLow() {
        assertTrue(SyncSettings.periodicNetwork.requiresBatteryNotLow())
        assertFalse(SyncSettings.manualNetwork.requiresBatteryNotLow())
        assertEquals(NetworkType.UNMETERED, SyncSettings.periodicNetwork.requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, SyncSettings.manualNetwork.requiredNetworkType)
    }
}
