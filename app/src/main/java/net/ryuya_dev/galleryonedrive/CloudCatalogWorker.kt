package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import java.util.concurrent.TimeUnit

class CloudCatalogWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val account = MicrosoftAccount(applicationContext)
        val generation = account.generation
        if (!account.connected) return Result.success()
        val catalog = CloudCatalog.shared(applicationContext)
        val automatic = !inputData.getBoolean(MANUAL, false)
        if (automatic && !catalog.needsAutoSync()) return Result.success()
        val preferences = BridgePreferences(applicationContext)
        val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
        val selectedNetwork = network ?: connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(selectedNetwork)
        if (preferences.wifiOnly && capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            return Result.retry()
        }
        if (!preferences.roaming && capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) != true) {
            return Result.retry()
        }
        return try {
            val graph = OneDriveGraph(account.accessToken(generation)) { url ->
                (selectedNetwork?.openConnection(url) ?: url.openConnection()) as java.net.HttpURLConnection
            }
            catalog.refresh(graph, automatic) { isStopped || generation != account.generation || !account.connected }
            Result.success()
        } catch (_: SignInRequired) {
            Result.failure()
        } catch (error: GraphError) {
            if ((error.status == 404 || error.status == 410) && runAttemptCount == 0) {
                Result.retry()
            } else if (error.status == 429 || error.status in 500..599) Result.retry()
            else Result.failure()
        } catch (_: IOException) {
            if (isStopped) Result.success() else Result.retry()
        }
    }

    internal class CatalogConstraints(val periodic: Constraints, val now: Constraints)

    companion object {
        private const val MANUAL = "manual"
        internal const val NOW = "onedrive-cloud-catalog-now"
        internal const val PERIODIC = "onedrive-cloud-catalog-periodic"

        internal fun buildConstraints(network: Constraints.Builder, refreshNow: Boolean): CatalogConstraints {
            // 手動同期と同時に更新する定期ワークにも、電池残量の制約を残す。
            val periodic = network.setRequiresBatteryNotLow(true).build()
            val now = if (refreshNow) network.setRequiresBatteryNotLow(false).build() else periodic
            return CatalogConstraints(periodic, now)
        }

        fun start(context: Context, refreshNow: Boolean = false, fromStartup: Boolean = false) {
            if (!MicrosoftAccount(context).connected) return
            val prefs = BridgePreferences(context)
            val work = WorkManager.getInstance(context)
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            if (prefs.wifiOnly) request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            if (!prefs.roaming) request.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            val network = Constraints.Builder().setRequiredNetworkRequest(request.build(), NetworkType.CONNECTED)
            val constraints = buildConstraints(network, refreshNow)
            if (prefs.automatic) work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<CloudCatalogWorker>(6, TimeUnit.HOURS)
                    .setInitialDelay(6, TimeUnit.HOURS).setConstraints(constraints.periodic).build())
            else work.cancelUniqueWork(PERIODIC)
            if (!refreshNow && (!prefs.automatic || (fromStartup && !CloudCatalog.shared(context).needsAutoSync()))) return
            work.enqueueUniqueWork(NOW, if (refreshNow) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CloudCatalogWorker>().setInputData(workDataOf(MANUAL to refreshNow))
                    .setConstraints(constraints.now).build())
        }

        fun reschedule(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
            if (MicrosoftAccount(context).connected) start(context)
        }

        internal fun finishPendingCleanup(context: Context, account: MicrosoftAccount): Boolean =
            resumeCatalogCleanup(account.prefs) {
                WorkManager.getInstance(context).apply {
                    cancelUniqueWork(NOW)
                    cancelUniqueWork(PERIODIC)
                }
                CloudCatalog.shared(context).clear()
                val cleared = BridgePreferences(context).clearExcludedAlbums()
                context.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
                cleared
            }
    }
}
