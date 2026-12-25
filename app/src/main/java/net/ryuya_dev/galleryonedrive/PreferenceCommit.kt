package net.ryuya_dev.galleryonedrive

import android.content.SharedPreferences

/** commit が失敗してもメモリ上の値は変わり得るため、同じロック内で変更対象だけを戻す。 */
internal fun SharedPreferences.commitOrRestore(
    vararg keys: String,
    update: SharedPreferences.Editor.() -> Unit,
): Boolean {
    val before = all
    if (runCatching { edit().apply(update).commit() }.getOrDefault(false)) return true
    runCatching {
        val restore = edit()
        for (key in keys) {
            when (val value = before[key]) {
                null -> restore.remove(key)
                is String -> restore.putString(key, value)
                is Long -> restore.putLong(key, value)
                is Int -> restore.putInt(key, value)
                is Boolean -> restore.putBoolean(key, value)
            }
        }
        restore.commit()
    }
    return false
}
