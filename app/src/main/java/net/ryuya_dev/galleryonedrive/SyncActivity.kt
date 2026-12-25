package net.ryuya_dev.galleryonedrive

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import net.openid.appauth.AuthorizationService

class SyncActivity : AppCompatActivity() {
    private lateinit var account: MicrosoftAccount
    private lateinit var settings: SyncSettings
    private lateinit var auth: AuthorizationService
    private lateinit var accountStatus: TextView
    private lateinit var status: TextView
    private lateinit var folderLabel: TextView
    private lateinit var clientId: EditText
    private lateinit var remote: EditText
    private lateinit var connect: MaterialButton
    private lateinit var disconnect: MaterialButton
    private lateinit var folder: MaterialButton
    private lateinit var save: MaterialButton
    private lateinit var now: MaterialButton
    private lateinit var automatic: MaterialSwitch
    private var selectedTree: Uri? = null
    private var grants = 0
    private var authenticating = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { if (!isDestroyed && !isFinishing) refresh() }
    }

    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) {
            authenticating = false
            refresh()
        } else {
            account.complete(auth, data) { success ->
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) {
                        authenticating = false
                        if (!success) message(R.string.microsoft_login_failed)
                        refresh()
                    }
                }
            }
        }
    }

    private val albumPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val tree = data?.data
        if (result.resultCode == RESULT_OK && tree != null) {
            if (runCatching { LocalAlbum.relativePath(tree) }.isSuccess) {
                selectedTree = tree
                grants = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                refresh()
            } else message(R.string.sync_local_error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        account = MicrosoftAccount(applicationContext)
        settings = SyncSettings(applicationContext)
        auth = AuthorizationService(applicationContext)
        selectedTree = savedInstanceState?.getString("tree")?.let(Uri::parse) ?: settings.local
        grants = savedInstanceState?.getInt("grants") ?: 0

        val root = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content, MATCH_PARENT, WRAP_CONTENT)
        setContentView(root)
        val padding = (24 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + padding, bars.top + padding, bars.right + padding, bars.bottom + padding)
            insets
        }

        fun label(text: Int? = null, size: Float = 16f) = TextView(this).apply {
            textSize = size
            text?.let(::setText)
            setPadding(0, padding / 3, 0, padding / 3)
            content.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
        fun entry(hint: Int, initial: String) = EditText(this).apply {
            setHint(hint)
            setSingleLine()
            setText(initial)
            content.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
        fun button(text: Int, action: () -> Unit) = MaterialButton(this).apply {
            setText(text)
            setOnClickListener { action() }
            content.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }

        label(R.string.album_sync, 27f)
        label(R.string.sync_intro)
        accountStatus = label()
        clientId = entry(R.string.microsoft_client_id,
            savedInstanceState?.getString("client") ?: account.clientId)
        connect = button(R.string.microsoft_sign_in) {
            val request = runCatching { account.authorization(auth, clientId.text.toString()) }.getOrElse {
                message(if (it is IllegalArgumentException) R.string.microsoft_client_id_error else R.string.microsoft_login_failed)
                return@button
            }
            authenticating = true
            refresh()
            login.launch(request)
        }
        disconnect = button(R.string.microsoft_disconnect, ::disconnect)
        folder = button(R.string.sync_select_local) {
            try {
                albumPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            } catch (_: android.content.ActivityNotFoundException) {
                message(R.string.picker_unavailable)
            }
        }
        folderLabel = label()
        remote = entry(R.string.sync_remote_folder, savedInstanceState?.getString("remote") ?: settings.remote)
        automatic = MaterialSwitch(this).apply {
            setText(R.string.sync_automatic)
            isChecked = savedInstanceState?.getBoolean("automatic") ?: settings.automatic
            content.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
        save = button(R.string.sync_save, ::save)
        now = button(R.string.sync_now) {
            settings.report(AlbumSyncWorker.QUEUED)
            SyncSettings.runNow(this)
        }
        status = label()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        settings.prefs.registerOnSharedPreferenceChangeListener(listener)
        account.prefs.registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }

    override fun onStop() {
        settings.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        account.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("tree", selectedTree?.toString())
        outState.putInt("grants", grants)
        outState.putString("client", clientId.text.toString())
        outState.putString("remote", remote.text.toString())
        outState.putBoolean("automatic", automatic.isChecked)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        auth.dispose()
        super.onDestroy()
    }

    private fun save() {
        val tree = selectedTree ?: return message(R.string.sync_local_error)
        val path = remote.text.toString().trim().trim('/')
        if (path.length > 400 || path.split('/').any { !LocalAlbum.validPathPart(it) }) {
            return message(R.string.sync_folder_error)
        }
        val previous = settings.local
        val persisted = contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
        try {
            if (!persisted) {
                if (grants != Intent.FLAG_GRANT_READ_URI_PERMISSION) throw SecurityException()
                contentResolver.takePersistableUriPermission(tree, grants)
            }
            settings.configure(tree, path, automatic.isChecked)
        } catch (_: Exception) {
            if (!persisted) release(tree)
            return message(R.string.sync_local_error)
        }
        if (previous != null && previous != tree) release(previous)
        SyncSettings.schedule(this, automatic.isChecked)
        message(R.string.sync_saved)
        refresh()
    }

    private fun disconnect() {
        val previous = settings.local
        val saved = (application as BridgeApplication).disconnectAccount(account.generation)
        lifecycleScope.launch {
            if (!saved.await()) {
                message(R.string.bridge_disconnect_failed)
                return@launch
            }
            val cleared = withContext(Dispatchers.IO) { runCatching { settings.clear() }.isSuccess }
            if (!cleared) {
                message(R.string.sync_failed)
                return@launch
            }
            SyncSettings.cancel(this@SyncActivity)
            previous?.let(::release)
            selectedTree = null
            grants = 0
            remote.text.clear()
            automatic.isChecked = false
            refresh()
        }
    }

    private fun release(uri: Uri) {
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private fun refresh() {
        val signedIn = account.connected
        accountStatus.setText(if (signedIn) R.string.microsoft_connected else R.string.microsoft_disconnected)
        connect.visibility = if (signedIn) View.GONE else View.VISIBLE
        clientId.visibility = connect.visibility
        connect.isEnabled = !authenticating
        clientId.isEnabled = !authenticating
        disconnect.visibility = if (signedIn) View.VISIBLE else View.GONE
        folder.isEnabled = signedIn
        folderLabel.text = selectedTree?.let(LocalAlbum::relativePath) ?: getString(R.string.sync_no_folder)
        remote.isEnabled = signedIn
        save.isEnabled = signedIn && selectedTree != null
        automatic.isEnabled = signedIn
        now.isEnabled = signedIn && settings.local != null
        val current = settings.status
        val labels = when (current) {
            AlbumSyncWorker.DONE -> R.string.sync_complete
            AlbumSyncWorker.SYNCING -> R.string.sync_running
            AlbumSyncWorker.QUEUED -> R.string.sync_queued
            AlbumSyncWorker.SIGN_IN -> R.string.sync_sign_in_again
            AlbumSyncWorker.FOLDER -> R.string.sync_folder_error
            AlbumSyncWorker.LOCAL -> R.string.sync_local_error
            AlbumSyncWorker.FAILED -> R.string.sync_failed
            else -> null
        }
        status.text = when {
            labels == null -> ""
            current == AlbumSyncWorker.DONE -> getString(labels, *settings.counts().toTypedArray())
            else -> getString(labels)
        }
    }

    private fun message(id: Int) = Toast.makeText(this, id, Toast.LENGTH_LONG).show()
}
