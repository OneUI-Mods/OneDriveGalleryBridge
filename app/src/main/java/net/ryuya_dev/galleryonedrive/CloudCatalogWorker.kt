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
import java.io.IOException
import java.util.concurrent.TimeUnit

class CloudCatalogWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val account = MicrosoftAccount(applicationContext)
        if (!account.connected) return Result.success()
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
            CloudCatalog(applicationContext).use { catalog ->
                val graph = OneDriveGraph(account.accessToken()) { url ->
                    (selectedNetwork?.openConnection(url) ?: url.openConnection()) as java.net.HttpURLConnection
                }
                catalog.refresh(graph) { isStopped || !account.connected }
            }
            applicationContext.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
            Result.success()
        } catch (_: SignInRequired) {
            Result.failure()
        } catch (error: GraphError) {
            if (error.status in setOf(404, 410) && runAttemptCount == 0) {
                CloudCatalog(applicationContext).use(CloudCatalog::resetCheckpoint)
                Result.retry()
            } else if (error.status == 429 || error.status in 500..599) Result.retry()
            else Result.failure()
        } catch (_: IOException) {
            if (isStopped) Result.success() else Result.retry()
        }
    }

    companion object {
        internal const val NOW = "onedrive-cloud-catalog-now"
        internal const val PERIODIC = "onedrive-cloud-catalog-periodic"

        fun start(context: Context, refreshNow: Boolean = false) {
            val prefs = BridgePreferences(context)
            val work = WorkManager.getInstance(context)
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            if (prefs.wifiOnly) request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            if (!prefs.roaming) request.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            val constraints = Constraints.Builder().setRequiredNetworkRequest(request.build(), NetworkType.CONNECTED).build()
            if (prefs.automatic) work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<CloudCatalogWorker>(6, TimeUnit.HOURS).setConstraints(constraints).build())
            else work.cancelUniqueWork(PERIODIC)
            if (!refreshNow && !prefs.automatic) return
            work.enqueueUniqueWork(NOW, if (refreshNow) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CloudCatalogWorker>().setConstraints(constraints).build())
        }

        fun reschedule(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
            if (MicrosoftAccount(context).connected) start(context)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(NOW)
                cancelUniqueWork(PERIODIC)
            }
            CloudCatalog(context).use(CloudCatalog::clear)
            BridgePreferences(context).excludedAlbums = emptySet()
            context.contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
        }
    }
}
