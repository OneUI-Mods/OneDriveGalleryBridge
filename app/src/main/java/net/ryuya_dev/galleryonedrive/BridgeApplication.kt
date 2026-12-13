package net.ryuya_dev.galleryonedrive

import android.app.Application
import com.google.android.material.color.DynamicColors

class BridgeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        SyncSettings.cancel(this)
        if (MicrosoftAccount(this).connected) CloudCatalogWorker.start(this)
    }
}
