# OneDrive Gallery Bridge

[日本語](README.md) · **English** · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

OneDrive Gallery Bridge is a Vector module that lets you stream photos and videos from OneDrive in Samsung Gallery. Folders inside the `Galaxy Gallery` or `Samsung Gallery` folder become individual albums. When a cloud folder and a local album share a name, they appear together in one album.

## Setup

OneDrive Gallery Bridge supports only `arm64-v8a` devices running Android 17 (API 37) or later. You need Samsung Gallery, Vector with libxposed API 102, and a personal Microsoft account. Tested on the Galaxy S26 Ultra running One UI 9.

1. Install the signed APK from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Enable OneDrive Gallery Bridge in Vector, select Samsung Gallery (`com.sec.android.gallery3d`) as its scope, and restart Gallery.
3. [Register an application in Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) that supports personal Microsoft accounts. Under **Authentication**, add `dev.ryuya.galleryonedrive://oauth2redirect` as a **Mobile and desktop applications** redirect URI. Add the Microsoft Graph delegated permission `Files.Read`.
4. Tap the gear icon in Bridge to open **OneDrive settings**, enter the application (client) ID, and sign in to your Microsoft account. You don't need a client secret.

### Updating from v0.3.0

Install the new package, `net.ryuya_dev.galleryonedrive`, and enable it for Samsung Gallery in Vector. Reuse your existing Microsoft Entra application ID and redirect URI. Disable or uninstall the old app before signing in to avoid both apps handling the same callback.

## Albums and sync

- Bridge searches the OneDrive root and the `画像` and `Pictures` folders for `Galaxy Gallery` or `Samsung Gallery`. The subfolders of the first match appear as albums.
- Sync reads the media index. Thumbnails and originals load on demand. OneDrive editing and deletion from Samsung Gallery are unavailable.
- Under **Menu → Settings → Sync with OneDrive** in Samsung Gallery, you can choose albums, enable automatic refresh, and set Wi-Fi and roaming preferences. The sync screen shows processed and known totals for folders and items. Totals update as folders are discovered.
- Periodic background sync enforces a battery-not-low constraint to reduce power consumption when battery is low.
- Bridge connects directly to Microsoft Graph and works independently of Samsung Gallery's former OneDrive sync service.

## Appearance and licenses

- Bridge uses Material 3 Dynamic Color throughout the app. The **Material You** switch on the main screen is on by default and matches the app's colors to your wallpaper. Bridge uses the default blue theme when the switch is off or your device doesn't support dynamic color.
- Open **Open-source licenses** to browse and search the app and its open-source libraries in one full-screen list. Select an entry to read the full text of a bundled license and copy it to the clipboard (the app's own entry displays a notice that no app license document is bundled).

## Supported languages

Both the app UI and the hooked strings shown inside Samsung Gallery support 10 languages:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

The Bridge app supports Android 13+ per-app language settings (**Settings → Apps → OneDrive Gallery Bridge → Language**). In addition, the sync menu entry injected into Samsung Gallery settings (such as “Sync with OneDrive”) and its fallback toast message localize automatically across all 10 languages according to the device locale.

## Compatibility and updates

Bridge hooks only the main Samsung Gallery process. It leaves auxiliary processes untouched.

`GalleryDexResolvers` uses DexKit to dynamically identify the classes and methods each feature needs, while shared runtime utilities (`xposed-runtime-kit`) provide crash protection and deoptimization. `DexFeatureCache` maintains a persistent cache by Gallery version and also checks the Bridge version, OS build, and Gallery APK metadata before reusing results.

When an update invalidates cached results, Bridge rescans the affected features in the background. Compatible features keep working. Bridge skips only the features whose required structure it cannot verify.

### Crash protection

`GalleryCrashGuard` inspects `ApplicationExitInfo` to avoid false triggers from benign exits (such as normal termination or memory reclamation) and automatically pauses Bridge's hooks if it detects repeated crashes during Samsung Gallery startup. In Bridge, open **OneDrive settings → Crash protection** to check the status and tap **Reset protection state** to reset it manually. Hooks resume when you reopen Samsung Gallery after a reset or an update to Bridge, Samsung Gallery, or the OS.

## Build

Use Android SDK 37.2, Build Tools 37.0.0, and JDK 17 or later. The project uses `compileSdk` 37.2 and sets both `minSdk` and `targetSdk` to 37.

The APK targets only `arm64-v8a` and includes language resources only for the 10 supported languages. Release builds further reduce APK size with R8 code shrinking and resource shrinking. The smaller DEX files also reduce memory use when Vector loads them into the target process.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Use `gradlew.bat` on Windows. Sign the locally built release APK before installing it.

## Links

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
