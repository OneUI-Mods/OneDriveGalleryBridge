package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Binder

internal fun requireGalleryCaller(context: Context) {
    val uid = Binder.getCallingUid()
    if (uid == android.os.Process.myUid()) return
    val gallery = try {
        context.packageManager.getApplicationInfo("com.sec.android.gallery3d", PackageManager.ApplicationInfoFlags.of(0))
    } catch (_: PackageManager.NameNotFoundException) {
        throw SecurityException("Samsung Gallery only")
    }
    val systemAppFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    if (gallery.uid == uid && gallery.flags and systemAppFlags != 0) return
    throw SecurityException("Samsung Gallery only")
}
