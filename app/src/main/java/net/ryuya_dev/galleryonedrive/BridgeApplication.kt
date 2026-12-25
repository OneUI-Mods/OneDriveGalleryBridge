package net.ryuya_dev.galleryonedrive

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BridgeApplication : Application() {
    private val accountChanges = Mutex()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 画面が破棄されても連携解除の保存とカタログ削除を継続する。 */
    internal fun disconnectAccount(generation: Long): Deferred<Boolean> = applicationScope.async {
        accountChanges.withLock {
            val account = MicrosoftAccount(this@BridgeApplication)
            val saved = runCatching { account.disconnect(generation) }.getOrDefault(false)
            if (saved) CloudCatalogWorker.finishPendingCleanup(this@BridgeApplication, account)
            saved
        }
    }

    override fun onCreate() {
        super.onCreate()
        val options = DynamicColorsOptions.Builder()
            .setPrecondition { _, _ -> isMaterialYouEnabled(this) }
            .build()
        DynamicColors.applyToActivitiesIfAvailable(this, options)
        SyncSettings.cancel(this)
        applicationScope.launch {
            accountChanges.withLock {
                val account = MicrosoftAccount(this@BridgeApplication)
                if (account.cleanupPending) {
                    CloudCatalogWorker.finishPendingCleanup(this@BridgeApplication, account)
                } else if (account.connected) {
                    CloudCatalogWorker.start(this@BridgeApplication, fromStartup = true)
                }
            }
        }
    }
}
