package net.ryuya_dev.galleryonedrive

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.database.ContentObserver
import android.text.format.Formatter
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.R as Material
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BridgeSettingsActivity : AppCompatActivity() {
    private lateinit var account: MicrosoftAccount
    private lateinit var prefs: BridgePreferences
    private lateinit var syncStatus: TextView
    private lateinit var syncNow: MaterialButton
    private lateinit var guardStatus: TextView
    private lateinit var guardReset: MaterialButton
    private var statusJob: Job? = null
    private var manualState: WorkInfo.State? = null
    private var periodicState: WorkInfo.State? = null
    private val openSignIn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (account.connected) recreate()
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = updateProgress()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        account = MicrosoftAccount(this)
        prefs = BridgePreferences(this)
        val screen = BridgeScreen(this, R.string.bridge_settings, back = true)
        val body = screen.body
        val generation = account.generation
        val connected = account.connected

        val accountCard = insetColumn()
        accountCard.addBlock(text(Material.style.TextAppearance_Material3_TitleLarge, R.string.bridge_account, Material.attr.colorOnPrimaryContainer))
        accountCard.addBlock(text(Material.style.TextAppearance_Material3_BodyMedium,
            if (connected) R.string.bridge_connected else R.string.bridge_not_connected, Material.attr.colorOnPrimaryContainer), 5)
        if (!connected) accountCard.addBlock(button(R.string.microsoft_sign_in) {
            openSignIn.launch(Intent(this, MainActivity::class.java))
        }, 10)
        accountCard.addBlock(button(R.string.bridge_client_title, style = R.attr.bridgeTextButtonStyle) {
            editClientId(prefs.clientId.ifBlank { account.clientId }) { prefs.clientId = it }
        }, 8)
        if (connected) accountCard.addBlock(button(R.string.bridge_disconnect, style = R.attr.bridgeTextButtonStyle) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.bridge_disconnect)
                .setMessage(R.string.bridge_disconnect_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.bridge_disconnect) { _, _ ->
                    val saved = (application as BridgeApplication).disconnectAccount(generation)
                    lifecycleScope.launch {
                        if (!saved.await()) {
                            Toast.makeText(this@BridgeSettingsActivity, R.string.bridge_disconnect_failed, Toast.LENGTH_LONG).show()
                            return@launch
                        }
                        if (account.cleanupPending) {
                            Toast.makeText(applicationContext, R.string.bridge_cleanup_pending, Toast.LENGTH_LONG).show()
                        }
                        finish()
                    }
                }.show()
        })
        body.addBlock(card(accountCard, Material.attr.colorPrimaryContainer))

        val scopeCard = insetColumn()
        scopeCard.addBlock(text(Material.style.TextAppearance_Material3_TitleMedium, R.string.bridge_sync_content))
        syncStatus = text(Material.style.TextAppearance_Material3_BodyMedium,
            if (connected) R.string.stream_waiting else R.string.bridge_not_connected, Material.attr.colorOnSurfaceVariant)
        scopeCard.addBlock(syncStatus, 6)
        syncNow = button(R.string.bridge_sync_now, R.drawable.bridge_refresh) {
            CloudCatalogWorker.start(this, refreshNow = true)
        }.apply { isEnabled = connected }
        scopeCard.addBlock(syncNow, 12)
        scopeCard.addBlock(button(R.string.bridge_sync_albums, R.drawable.bridge_folder,
            Material.attr.materialButtonOutlinedStyle) { chooseAlbums() }.apply { isEnabled = connected }, 6)
        scopeCard.addBlock(button(R.string.bridge_storage, style = R.attr.bridgeTextButtonStyle) {
            lifecycleScope.launch {
                val quota = withContext(Dispatchers.IO) { runCatching { OneDriveGraph(account.accessToken()).quota() }.getOrNull() }
                if (isFinishing || isDestroyed) return@launch
                val message = if (quota == null || quota.total <= 0) getString(R.string.bridge_storage_unavailable)
                else getString(R.string.bridge_storage_value, Formatter.formatFileSize(this@BridgeSettingsActivity, quota.used),
                    Formatter.formatFileSize(this@BridgeSettingsActivity, quota.total))
                MaterialAlertDialogBuilder(this@BridgeSettingsActivity)
                    .setTitle(R.string.bridge_storage).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                    .findViewById<android.widget.TextView>(android.R.id.message)
                    ?.apply {
                        setLineSpacing(4 * resources.displayMetrics.density, 1f)
                        setTextIsSelectable(true)
                    }
            }
        }.apply { isEnabled = connected }, 2)
        body.addBlock(card(scopeCard), 16)

        val networkCard = insetColumn()
        networkCard.addBlock(text(Material.style.TextAppearance_Material3_TitleMedium, R.string.bridge_sync_schedule))
        networkCard.addBlock(switchRow(R.string.bridge_auto, prefs.automatic) {
            prefs.automatic = it
            CloudCatalogWorker.reschedule(this)
        }, 8)
        val network = button(networkLabel(), style = Material.attr.materialButtonOutlinedStyle) {}
        network.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.bridge_network)
                .setSingleChoiceItems(arrayOf(getString(R.string.bridge_wifi), getString(R.string.bridge_wifi_cell)),
                    if (prefs.wifiOnly) 0 else 1) { dialog, which ->
                    prefs.wifiOnly = which == 0
                    network.setText(networkLabel())
                    CloudCatalogWorker.reschedule(this)
                    dialog.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        networkCard.addBlock(text(Material.style.TextAppearance_Material3_LabelLarge,
            R.string.bridge_network, Material.attr.colorOnSurfaceVariant), 6)
        networkCard.addBlock(network, 4)
        networkCard.addBlock(switchRow(R.string.bridge_roaming, prefs.roaming) {
            prefs.roaming = it
            CloudCatalogWorker.reschedule(this)
        }, 4)
        body.addBlock(card(networkCard), 16)

        val guardCard = insetColumn()
        guardCard.addBlock(text(Material.style.TextAppearance_Material3_TitleMedium, R.string.bridge_guard_title))
        guardStatus = text(Material.style.TextAppearance_Material3_BodyMedium,
            R.string.bridge_guard_active, Material.attr.colorOnSurfaceVariant)
        guardCard.addBlock(guardStatus, 6)
        guardReset = button(R.string.bridge_guard_reset, style = Material.attr.materialButtonOutlinedStyle) {
            guardReset.isEnabled = false
            lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { GalleryGuardStore.requestManualReset(applicationContext) }.getOrDefault(false)
                }
                guardReset.isEnabled = true
                if (saved) updateGuardStatus(resetNotice = true)
                else guardStatus.setText(R.string.bridge_guard_reset_failed)
            }
        }
        guardCard.addBlock(guardReset, 12)
        body.addBlock(card(guardCard), 16)
        updateGuardStatus()
        if (connected) WorkManager.getInstance(this).apply {
            getWorkInfosForUniqueWorkLiveData(CloudCatalogWorker.NOW).observe(this@BridgeSettingsActivity) { infos ->
                manualState = infos.firstOrNull { !it.state.isFinished }?.state ?: infos.lastOrNull()?.state
                updateProgress()
            }
            getWorkInfosForUniqueWorkLiveData(CloudCatalogWorker.PERIODIC).observe(this@BridgeSettingsActivity) { infos ->
                periodicState = infos.firstOrNull { !it.state.isFinished }?.state
                updateProgress()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(CloudCatalogProvider.ITEMS, true, observer)
        updateProgress()
        updateGuardStatus()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(observer)
        statusJob?.cancel()
        super.onStop()
    }

    private fun updateProgress() {
        if (!account.connected) return
        statusJob?.cancel()
        statusJob = lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { CloudCatalog.shared(applicationContext).progress() }
            val running = manualState == WorkInfo.State.RUNNING || periodicState == WorkInfo.State.RUNNING
            syncStatus.text = catalogStatus(snapshot, running,
                manualState == WorkInfo.State.ENQUEUED || manualState == WorkInfo.State.BLOCKED,
                manualState == WorkInfo.State.FAILED)
            syncNow.isEnabled = !running
        }
    }

    private fun updateGuardStatus(resetNotice: Boolean = false) {
        val state = GalleryGuardStore.readUiStatus(this)
        guardStatus.text = when {
            resetNotice -> getString(R.string.bridge_guard_reset_done)
            state.blocked -> getString(R.string.bridge_guard_blocked, state.crashCount)
            state.crashCount > 0 -> getString(R.string.bridge_guard_warning, state.crashCount)
            else -> getString(R.string.bridge_guard_active)
        }
    }

    private fun insetColumn() = column().apply { setPadding(dp(20), dp(16), dp(20), dp(12)) }

    private fun networkLabel() = if (prefs.wifiOnly) R.string.bridge_wifi else R.string.bridge_wifi_cell

    private fun switchRow(label: Int, checked: Boolean, change: (Boolean) -> Unit): MaterialSwitch =
        MaterialSwitch(this).apply {
            setText(label)
            setTextAppearance(Material.style.TextAppearance_Material3_BodyLarge)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(54)
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        }

    private fun chooseAlbums() = lifecycleScope.launch {
        val albums = withContext(Dispatchers.IO) { CloudCatalog.shared(applicationContext).albums(includeExcluded = true) }
        if (isFinishing || isDestroyed) return@launch
        if (albums.isEmpty()) {
            MaterialAlertDialogBuilder(this@BridgeSettingsActivity).setTitle(R.string.bridge_sync_albums)
                .setMessage(R.string.bridge_no_albums).setPositiveButton(android.R.string.ok, null).show()
            return@launch
        }
        val excluded = prefs.excludedAlbums.toMutableSet()
        MaterialAlertDialogBuilder(this@BridgeSettingsActivity)
            .setTitle(R.string.bridge_sync_albums)
            .setMultiChoiceItems(albums.map { it.name }.toTypedArray(),
                BooleanArray(albums.size) { albums[it].id !in excluded }) { _, which, checked ->
                if (checked) excluded.remove(albums[which].id) else excluded.add(albums[which].id)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.bridge_save) { _, _ ->
                prefs.excludedAlbums = excluded
                contentResolver.notifyChange(CloudCatalogProvider.ITEMS, null)
            }.show()
    }
}
