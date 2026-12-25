package net.ryuya_dev.galleryonedrive

import android.content.Context

internal class BridgePreferences(context: Context) {
    private val store = context.getSharedPreferences("bridge-settings", Context.MODE_PRIVATE)

    var automatic: Boolean
        get() = store.getBoolean("automatic", true)
        set(value) { store.edit().putBoolean("automatic", value).apply() }

    var wifiOnly: Boolean
        get() = store.getBoolean("wifi_only", false)
        set(value) { store.edit().putBoolean("wifi_only", value).apply() }

    var roaming: Boolean
        get() = store.getBoolean("roaming", false)
        set(value) { store.edit().putBoolean("roaming", value).apply() }

    var clientId: String
        get() = store.getString("oauth_client", "").orEmpty()
        set(value) { store.edit().putString("oauth_client", value).apply() }

    fun clearExcludedAlbums(): Boolean = store.edit().remove("excluded_albums").commit()

    var excludedAlbums: Set<Int>
        get() = store.getStringSet("excluded_albums", emptySet()).orEmpty()
            .mapNotNull(String::toIntOrNull).toSet()
        set(value) { store.edit().putStringSet("excluded_albums", value.map(Int::toString).toSet()).apply() }
}
