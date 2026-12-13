package net.ryuya_dev.galleryonedrive

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

class BridgeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val options = DynamicColorsOptions.Builder()
            .setPrecondition { _, _ -> isMaterialYouEnabled(this) }
            .build()
        DynamicColors.applyToActivitiesIfAvailable(this, options)
        SyncSettings.cancel(this)
        if (MicrosoftAccount(this).connected) CloudCatalogWorker.start(this)
    }
}
