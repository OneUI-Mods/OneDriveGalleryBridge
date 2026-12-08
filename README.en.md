# OneDrive Gallery Bridge

[日本語](README.md)

Stream photos and videos from OneDrive in Samsung Gallery. Folders inside the `Galaxy Gallery` or `Samsung Gallery` folder become individual albums. When a cloud folder and a local album share a name, they appear together in one album.

## Set up

Requires Android 17 or later, Samsung Gallery, Vector with libxposed API 102, and a personal Microsoft account. Tested on the Galaxy S26 Ultra running One UI 9.

1. Install the signed APK from [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Enable OneDrive Gallery Bridge in Vector, select Samsung Gallery (`com.sec.android.gallery3d`) as its scope, and restart Gallery.
3. [Register an application in Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) that supports personal Microsoft accounts. Under **Authentication**, add `dev.ryuya.galleryonedrive://oauth2redirect` as a **Mobile and desktop applications** redirect URI. Add the Microsoft Graph delegated permission `Files.Read`.
4. Enter the application (client) ID in Bridge's OneDrive settings, then sign in to your Microsoft account. A client secret is unnecessary.

### Update from v0.3.0

Install the new package, `net.ryuya_dev.galleryonedrive`, and enable it for Samsung Gallery in Vector. Reuse your existing Microsoft Entra application ID and redirect URI. Disable or uninstall the old app before signing in to avoid both apps handling the same callback.

## Albums and sync

- Bridge looks in the OneDrive root and in `Pictures` for the `Galaxy Gallery` or `Samsung Gallery` folder. Its subfolders appear as albums.
- Sync reads the media index. Thumbnails and originals load on demand. OneDrive editing and deletion from Samsung Gallery are unavailable.
- Under **Menu → Settings → Sync with OneDrive** in Samsung Gallery, you can choose albums, enable automatic refresh, and set Wi-Fi and roaming preferences. The sync screen shows processed and known totals for folders and items. Totals update as folders are discovered.
- Bridge connects directly to Microsoft Graph and works independently of Samsung Gallery's former OneDrive sync service.

## Compatibility and updates

Samsung Gallery integration targets are resolved dynamically per feature via DexKit and cached persistently per Gallery version. After Samsung Gallery updates, features whose expected structure still matches continue working automatically, while unmatched features safely skip applying. Only the main Samsung Gallery process is hooked; auxiliary processes are detached.

## Build

Use Android SDK 37.2, Build Tools 37.0.0, and JDK 17 or later.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Use `gradlew.bat` on Windows. Sign the locally built release APK before installing it.
