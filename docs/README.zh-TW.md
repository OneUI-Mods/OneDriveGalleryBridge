# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · **繁體中文** · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive Gallery Bridge 是一款 Vector 模組，讓你可以直接透過 Samsung 媒體瀏覽器串流 OneDrive 上的照片與影片。OneDrive 中 `Galaxy Gallery` 或 `Samsung Gallery` 資料夾內的子資料夾會成為獨立相簿，若有同名的本機相簿則會合併顯示。

## 安裝與設定

僅支援執行 Android 17（API 37）以上的 `arm64-v8a` 裝置，需搭配 Samsung 媒體瀏覽器、Vector（libxposed API 102）與個人 Microsoft 帳戶。已於執行 One UI 9 的 Galaxy S26 Ultra 驗證通過。

1. 從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) 安裝已簽署的 APK。
2. 在 Vector 中啟用 OneDrive Gallery Bridge，將作用範圍設為 Samsung 媒體瀏覽器（`com.sec.android.gallery3d`）並重新啟動媒體瀏覽器。
3. 於 [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) 註冊支援個人 Microsoft 帳戶的應用程式：在**驗證**的**行動和傳統型應用程式**加入重新導向 URI `dev.ryuya.galleryonedrive://oauth2redirect`，並加入 Microsoft Graph 委派權限 `Files.Read`。
4. 點選 Bridge 的齒輪圖示開啟**OneDrive 同步設定**，輸入應用程式（用戶端）ID 並登入 Microsoft 帳戶，無須建立用戶端密碼。

### 從 v0.3.0 移轉

安裝新套件（`net.ryuya_dev.galleryonedrive`）並於 Vector 對 Samsung 媒體瀏覽器啟用，沿用原有的 Microsoft Entra 應用程式 ID 與重新導向 URI。為避免驗證回呼衝突，請先停用或解除安裝舊版再以新版登入。

## 相簿與同步

- 會於 OneDrive 根目錄及 `画像`、`Pictures` 下搜尋 `Galaxy Gallery` 或 `Samsung Gallery`，將第一個符合資料夾中的子資料夾載入為相簿。
- 同步僅讀取媒體清單，縮圖與原始檔案於檢視／播放時按需載入；不支援從 Samsung 媒體瀏覽器編輯或刪除 OneDrive 媒體。
- 可於 Samsung 媒體瀏覽器的**選單 → 設定 → 與 OneDrive 同步**選擇相簿、開啟自動更新及設定 Wi-Fi 與漫遊條件，同步畫面會即時更新已處理與已探索的總數。
- 定期背景同步加入電量充足條件，電量偏低時暫緩執行以節省電力。
- 直接連線 Microsoft Graph，不依賴 Samsung 媒體瀏覽器舊版 OneDrive 同步服務。

## 外觀與授權

- 全面採用 Material 3 Dynamic Color；主畫面 **Material You** 開關預設開啟以跟隨桌布色彩，關閉或不支援時則使用預設藍色主題。
- **開源授權**提供全螢幕搜尋清單，可檢視並複製隨附函式庫授權全文（應用程式本體項目會顯示未隨附應用程式授權文件之提示）。

## 支援語言

應用程式 UI 與注入 Samsung 媒體瀏覽器的 Hook 文字皆支援以下 10 種語言：

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Bridge 應用程式支援 Android 13 以上系統的個別應用程式語言設定（**設定 → 應用程式 → OneDrive Gallery Bridge → 語言**）；同時，注入 Samsung 媒體瀏覽器設定畫面的同步項目（「與 OneDrive 同步」等）與開啟設定失敗的提示訊息也會依裝置語系自動以 10 種語言顯示。

## 相容性與更新

Bridge 僅針對 Samsung 媒體瀏覽器主程序套用 Hook，不影響輔助程序。

`GalleryDexResolvers` 以 DexKit 依功能動態解析目標類別與方法，並透過共用執行階段（`xposed-runtime-kit`）提供當機保護與方法反最佳化。`DexFeatureCache` 會依媒體瀏覽器版本保存永久快取，並於重用時比對 Bridge 版本、OS 建置版本與媒體瀏覽器 APK 資訊。

更新使快取失效時會於背景重新掃描，相容功能持續運作，僅略過無法確認結構的功能。

### 當機保護

`GalleryCrashGuard` 會檢查 `ApplicationExitInfo` 以排除正常結束或系統記憶體回收等無害終止、避免誤判，並於偵測到 Samsung 媒體瀏覽器啟動連續當機時自動暫停 Hook。可在 **OneDrive 同步設定 → 當機保護** 檢視狀態並手動點擊**重設保護狀態**；重設後或更新 Bridge、媒體瀏覽器、OS 後重新開啟媒體瀏覽器即可恢復。

## 建置

請準備 Android SDK 37.2、Build Tools 37.0.0 與 JDK 17 以上（`compileSdk 37.2`，`minSdk` 與 `targetSdk` 皆為 37）。

APK 僅支援 `arm64-v8a` 並僅收錄支援的 10 種語言資源；release 建置以 R8 壓縮程式碼與資源，縮小體積並降低 Vector 載入 DEX 的記憶體用量。

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows 請使用 `gradlew.bat`。本機建置的 release APK 安裝前須另行簽署。

## 相關連結

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
