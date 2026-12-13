package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as Material
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import java.util.UUID
import kotlin.math.roundToInt

internal class BridgeScreen(private val activity: AppCompatActivity, title: Int, back: Boolean = false) {
    val toolbar = MaterialToolbar(activity).apply {
        setTitle(title)
        setTitleTextColor(activity.themeColor(Material.attr.colorOnSurface))
        if (back) {
            setNavigationIcon(R.drawable.bridge_arrow_back)
            navigationIcon?.setTint(activity.themeColor(Material.attr.colorOnSurface))
            setNavigationContentDescription(R.string.bridge_back)
            setNavigationOnClickListener { activity.finish() }
        }
    }
    val body = activity.column()

    init {
        val root = activity.column().apply { setBackgroundColor(activity.themeColor(Material.attr.colorSurface)) }
        root.addView(toolbar, MATCH_PARENT, activity.dp(56))
        val content = FrameLayout(activity)
        content.addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            marginStart = activity.dp(16)
            marginEnd = activity.dp(16)
        })
        content.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                val width = (right - left - activity.dp(32)).coerceAtLeast(0).coerceAtMost(activity.dp(560))
                if (body.layoutParams.width != width) {
                    body.layoutParams = body.layoutParams.apply { this.width = width }
                }
            }
        }
        body.setPadding(0, activity.dp(12), 0, activity.dp(32))
        root.addView(ScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        activity.setContentView(root)
    }
}

internal fun Context.themeColor(@AttrRes attr: Int) = MaterialColors.getColor(this, attr, "GalleryBridge")

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun LinearLayout.addBlock(view: View, top: Int = 0) {
    addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(top) })
}

internal fun Context.text(style: Int, value: Int? = null, @AttrRes colorAttr: Int = Material.attr.colorOnSurface) =
    MaterialTextView(this).apply {
        setTextAppearance(style)
        setTextColor(themeColor(colorAttr))
        if (value != null) setText(value)
    }

internal fun Context.card(child: View, @AttrRes colorAttr: Int = Material.attr.colorSurfaceContainer, radius: Int = 26) =
    MaterialCardView(this).apply {
        setCardBackgroundColor(themeColor(colorAttr))
        this.radius = dp(radius).toFloat()
        cardElevation = 0f
        strokeWidth = 0
        addView(child, MATCH_PARENT, WRAP_CONTENT)
    }

internal fun Context.icon(drawable: Int, @AttrRes colorAttr: Int = androidx.appcompat.R.attr.colorPrimary) = ImageView(this).apply {
    setImageResource(drawable)
    imageTintList = ColorStateList.valueOf(themeColor(colorAttr))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.pill(@AttrRes colorAttr: Int, radius: Int) = GradientDrawable().apply {
    setColor(themeColor(colorAttr))
    cornerRadius = dp(radius).toFloat()
}

internal fun Context.button(label: Int, icon: Int? = null, style: Int = Material.attr.materialButtonStyle,
    action: () -> Unit) = MaterialButton(this, null, style).apply {
    setText(label)
    if (icon != null) {
        setIconResource(icon)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconPadding = dp(8)
    }
    minHeight = dp(52)
    isAllCaps = false
    setOnClickListener { action() }
}

internal fun Context.catalogStatus(snapshot: CatalogProgress, running: Boolean, queued: Boolean, failed: Boolean): String =
    buildList {
        add(getString(when {
            failed -> R.string.sync_failed
            snapshot.scanning && running -> R.string.bridge_scan_active
            snapshot.scanning -> R.string.bridge_scan_paused
            running -> R.string.sync_running
            queued -> R.string.sync_queued
            snapshot.folderMissing -> R.string.stream_folder_missing
            snapshot.ready -> R.string.bridge_scan_complete
            else -> R.string.stream_waiting
        }))
        if (snapshot.foldersFound > 0) {
            add(getString(R.string.bridge_folder_counts, snapshot.foldersDone, snapshot.foldersFound))
        }
        if (snapshot.itemsKnown > 0 || snapshot.scanning) {
            add(getString(R.string.bridge_item_counts, snapshot.itemsRead, snapshot.itemsKnown))
        }
        if (snapshot.scanning) add(getString(R.string.bridge_scanned_media, snapshot.mediaFound))
        if (snapshot.foldersSkipped > 0) {
            add(resources.getQuantityString(R.plurals.stream_skipped, snapshot.foldersSkipped, snapshot.foldersSkipped))
        }
    }.joinToString("\n")

internal fun AppCompatActivity.editClientId(initial: String, saved: (String) -> Unit) {
    val container = column().apply { setPadding(dp(24), dp(4), dp(24), 0) }
    container.addBlock(text(Material.style.TextAppearance_Material3_BodyMedium,
        R.string.bridge_client_instructions, Material.attr.colorOnSurfaceVariant))
    val field = TextInputLayout(this, null, Material.attr.textInputOutlinedStyle).apply {
        hint = getString(R.string.microsoft_client_id)
    }
    val input = TextInputEditText(field.context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        maxLines = 1
        typeface = Typeface.MONOSPACE
        setText(initial)
    }
    field.addView(input)
    container.addBlock(field, 16)
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.bridge_client_title)
        .setView(container)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.bridge_save, null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text?.toString()?.trim().orEmpty()
            val uuid = runCatching { UUID.fromString(value).toString() }.getOrNull()
            if (uuid == null || !uuid.equals(value, ignoreCase = true)) {
                field.error = getString(R.string.microsoft_client_id_error)
            } else {
                dialog.dismiss()
                saved(uuid)
            }
        }
    }
    dialog.show()
}
