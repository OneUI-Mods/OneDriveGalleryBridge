package net.ryuya_dev.galleryonedrive

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.database.ContentObserver
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.R as Material
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationService
import java.text.NumberFormat

class MainActivity : AppCompatActivity() {
    private lateinit var account: MicrosoftAccount
    private lateinit var auth: AuthorizationService
    private lateinit var connectivityLabel: TextView
    private lateinit var albumCount: TextView
    private lateinit var mediaCount: TextView
    private lateinit var scanCard: View
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var connect: MaterialButton
    private lateinit var refresh: MaterialButton
    private lateinit var gallery: MaterialButton
    private var manualWork: WorkInfo.State? = null
    private var periodicWork: WorkInfo.State? = null
    private var signingIn = false
    private var statusJob: Job? = null
    private val catalogObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (::status.isInitialized) showState() }
    }

    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) {
            signingIn = false
            showState()
        } else account.complete(auth, data) { success ->
            runOnUiThread {
                signingIn = false
                if (success) CloudCatalogWorker.start(this, refreshNow = true)
                showState(if (success) null else getString(R.string.microsoft_login_failed))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        account = MicrosoftAccount(applicationContext)
        auth = AuthorizationService(applicationContext)
        val screen = BridgeScreen(this, R.string.bridge_brand)
        screen.toolbar.menu.add(R.string.bridge_settings).apply {
            setIcon(R.drawable.bridge_gear)
            icon?.setTint(themeColor(Material.attr.colorOnSurface))
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener {
                startActivity(Intent(this@MainActivity, BridgeSettingsActivity::class.java))
                true
            }
        }
        screen.body.addBlock(buildHero())
        screen.body.addBlock(buildLibrary(), 16)
        scanCard = buildScanCard()
        screen.body.addBlock(scanCard, 16)
        layoutInflater.inflate(R.layout.material_you, screen.body, true)
        bindMaterialYou(screen.body)
        screen.body.addBlock(LicenseDocuments.button(this), 12)
        WorkManager.getInstance(this).apply {
            getWorkInfosForUniqueWorkLiveData(CloudCatalogWorker.NOW).observe(this@MainActivity) { infos ->
                manualWork = infos.firstOrNull { !it.state.isFinished }?.state ?: infos.lastOrNull()?.state
                showState()
            }
            getWorkInfosForUniqueWorkLiveData(CloudCatalogWorker.PERIODIC).observe(this@MainActivity) { infos ->
                periodicWork = infos.firstOrNull { !it.state.isFinished }?.state
                showState()
            }
        }
        showState()
        if (savedInstanceState == null && callingActivity?.className == BridgeSettingsActivity::class.java.name &&
            callingActivity?.packageName == packageName && !account.connected) signIn()
    }

    private fun buildHero(): View {
        val hero = column().apply { setPadding(dp(20), dp(20), dp(20), dp(20)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val emblem = icon(R.drawable.bridge_cloud_gallery).apply {
            background = pill(Material.attr.colorSurface, 16)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        top.addView(emblem, dp(48), dp(48))
        top.addView(android.widget.Space(this), LinearLayout.LayoutParams(0, 0, 1f))
        connectivityLabel = text(Material.style.TextAppearance_Material3_LabelLarge,
            R.string.bridge_not_connected, Material.attr.colorOnSurface).apply {
            maxLines = 2
            gravity = Gravity.CENTER
            minHeight = dp(32)
            background = pill(Material.attr.colorSurface, 16)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        top.addView(connectivityLabel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = dp(12)
        })
        hero.addBlock(top)
        hero.addBlock(text(Material.style.TextAppearance_Material3_HeadlineSmall,
            R.string.bridge_library, Material.attr.colorOnPrimaryContainer).apply { isAccessibilityHeading = true }, 16)
        hero.addBlock(text(Material.style.TextAppearance_Material3_BodyMedium,
            R.string.bridge_intro, Material.attr.colorOnPrimaryContainer), 6)
        connect = button(R.string.microsoft_sign_in) { signIn() }
        hero.addBlock(connect, 20)
        gallery = button(R.string.bridge_open_gallery, R.drawable.bridge_arrow_open) {
            val intent = packageManager.getLaunchIntentForPackage(GALLERY_PACKAGE)
                ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(GALLERY_PACKAGE)
            runCatching { startActivity(intent) }.onFailure { showState(getString(R.string.bridge_gallery_missing)) }
        }
        hero.addBlock(gallery, 20)
        return card(hero, Material.attr.colorPrimaryContainer, 28)
    }

    private fun buildLibrary(): View {
        val largeFont = resources.configuration.fontScale >= 1.35f
        val row = LinearLayout(this).apply { orientation = if (largeFont) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        fun metric(label: Int, drawable: Int, second: Boolean): TextView {
            val column = column().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
            column.addView(icon(drawable), dp(24), dp(24))
            val number = text(Material.style.TextAppearance_Material3_HeadlineSmall, R.string.bridge_no_count)
            column.addBlock(number, 8)
            column.addBlock(text(Material.style.TextAppearance_Material3_BodyMedium, label, Material.attr.colorOnSurfaceVariant), 2)
            val tile = card(column, radius = 20)
            if (largeFont) row.addBlock(tile, if (second) 10 else 0)
            else row.addView(tile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                if (second) marginStart = dp(10)
            })
            return number
        }
        albumCount = metric(R.string.bridge_albums, R.drawable.bridge_folder, false)
        mediaCount = metric(R.string.bridge_media, R.drawable.bridge_media, true)
        return row
    }

    private fun buildScanCard(): View {
        val content = column().apply { setPadding(dp(20), dp(16), dp(20), dp(16)) }
        content.addBlock(text(Material.style.TextAppearance_Material3_TitleMedium, R.string.bridge_sync_status).apply { isAccessibilityHeading = true }
            .apply { isAccessibilityHeading = true })
        status = text(Material.style.TextAppearance_Material3_BodyMedium, R.string.stream_waiting, Material.attr.colorOnSurfaceVariant).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            .apply {
                setLineSpacing(dp(2).toFloat(), 1f)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        content.addBlock(status, 8)
        progress = LinearProgressIndicator(this).apply {
            isIndeterminate = true
            trackThickness = dp(4)
            trackCornerRadius = dp(2)
            visibility = View.GONE
        }
        content.addBlock(progress, 12)
        refresh = button(R.string.bridge_sync_now, R.drawable.bridge_refresh, Material.attr.materialButtonOutlinedStyle) {
            CloudCatalogWorker.start(this, refreshNow = true)
        }
        content.addBlock(refresh, 16)
        return card(content, radius = 20)
    }

    private fun signIn() {
        val prefs = BridgePreferences(this)
        val client = prefs.clientId.ifBlank { account.clientId }
        if (client.isBlank()) editClientId("") { prefs.clientId = it; launchSignIn(it) }
        else launchSignIn(client)
    }

    private fun launchSignIn(client: String) {
        val request = runCatching { account.authorization(auth, client) }.getOrElse {
            showState(getString(R.string.microsoft_login_failed))
            return
        }
        signingIn = true
        showState()
        login.launch(request)
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) showState()
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(CloudCatalogProvider.ITEMS, true, catalogObserver)
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(catalogObserver)
        super.onStop()
    }

    override fun onDestroy() {
        auth.dispose()
        super.onDestroy()
    }

    private fun showState(error: String? = null) {
        val signedIn = account.connected
        connectivityLabel.setText(if (signedIn) R.string.bridge_connected else R.string.bridge_not_connected)
        statusJob?.cancel()
        if (error != null || !signedIn) {
            status.text = error ?: getString(R.string.microsoft_disconnected)
            progress.visibility = View.GONE
            if (!signedIn) {
                albumCount.setText(R.string.bridge_no_count)
                mediaCount.setText(R.string.bridge_no_count)
            }
        } else statusJob = lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { CloudCatalog(applicationContext).use { it.progress() } }
            val format = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
            albumCount.text = format.format(snapshot.albumCount)
            mediaCount.text = format.format(snapshot.mediaCount)
            val running = manualWork == WorkInfo.State.RUNNING || periodicWork == WorkInfo.State.RUNNING
            status.text = catalogStatus(snapshot, running,
                manualWork == WorkInfo.State.ENQUEUED || manualWork == WorkInfo.State.BLOCKED,
                manualWork == WorkInfo.State.FAILED)
            progress.visibility = if (running) View.VISIBLE else View.GONE
            refresh.isEnabled = !running
        }
        connect.visibility = if (signedIn) View.GONE else View.VISIBLE
        connect.isEnabled = !signingIn
        gallery.visibility = if (signedIn) View.VISIBLE else View.GONE
        scanCard.visibility = if (signedIn || error != null) View.VISIBLE else View.GONE
        refresh.visibility = if (signedIn) View.VISIBLE else View.GONE
    }

    companion object {
        private const val GALLERY_PACKAGE = "com.sec.android.gallery3d"
    }
}
