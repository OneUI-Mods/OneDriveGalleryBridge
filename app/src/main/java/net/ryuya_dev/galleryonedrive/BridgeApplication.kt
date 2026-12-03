package net.ryuya_dev.galleryonedrive

import android.app.Application

class BridgeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SyncSettings.cancel(this)
        if (MicrosoftAccount(this).connected) CloudCatalogWorker.start(this)
    }
}
