# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · **简体中文** · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive Gallery Bridge 是一款 Vector 模块，可让你在 Samsung 相册中直接流式浏览 OneDrive 上的照片与视频。OneDrive 中 `Galaxy Gallery` 或 `Samsung Gallery` 文件夹内的子文件夹会显示为独立相册；若存在同名本地相册，则会合并显示。

## 安装与配置

仅支持运行 Android 17（API 37）及以上的 `arm64-v8a` 设备，需要 Samsung 相册、Vector（libxposed API 102）和个人 Microsoft 账户。已在运行 One UI 9 的 Galaxy S26 Ultra 上验证。

1. 从 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) 安装已签名的 APK。
2. 在 Vector 中启用 OneDrive Gallery Bridge，将作用域设为 Samsung 相册（`com.sec.android.gallery3d`）并重启相册。
3. 在 [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) 中注册支持个人 Microsoft 账户的应用：在**身份验证**的**移动和桌面应用程序**中添加重定向 URI `dev.ryuya.galleryonedrive://oauth2redirect`，并添加 Microsoft Graph 委托权限 `Files.Read`。
4. 点击 Bridge 中的齿轮图标打开**OneDrive 联动设置**，输入应用程序（客户端）ID 并登录 Microsoft 账户，无需创建客户端密钥。

### 从 v0.3.0 迁移

安装新包名（`net.ryuya_dev.galleryonedrive`）并在 Vector 中为 Samsung 相册启用，继续使用原有的 Microsoft Entra 应用 ID 与重定向 URI。为避免回调冲突，请在新应用登录前禁用或卸载旧版。

## 相册与同步

- 会在 OneDrive 根目录以及 `画像`、`Pictures` 下查找 `Galaxy Gallery` 或 `Samsung Gallery`，将首个匹配文件夹内的子文件夹作为相册加载。
- 同步仅读取索引列表，缩略图与原图/原视频按需加载；不支持从 Samsung 相册编辑或删除 OneDrive 媒体。
- 在 Samsung 相册的**菜单 → 设置 → 与 OneDrive 同步**中可选择相册、开启自动刷新以及设置 Wi-Fi 和漫游条件，同步界面会实时更新已处理和已发现的总数。
- 定期后台同步增加了非低电量约束，低电量时暂缓同步以节省电量。
- 直接连接 Microsoft Graph，不依赖 Samsung 相册旧版 OneDrive 同步服务。

## 外观与许可协议

- 全面采用 Material 3 Dynamic Color；主界面的 **Material You** 开关默认开启并跟随壁纸配色，关闭或不支持时使用默认蓝色主题。
- **开源许可**全屏列表可搜索应用本体与开源库并查看、复制随附许可全文（应用本体条目会提示未随附独立应用许可文档）。

## 支持语言

应用界面与注入 Samsung 相册的 Hook 文本均支持以下 10 种语言：

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Bridge 应用支持 Android 13 及以上系统的应用独立语言设置（**设置 → 应用程序 → OneDrive Gallery Bridge → 语言**）；同时，注入 Samsung 相册设置页的同步菜单项（如“与 OneDrive 同步”）及打开设置失败的提示文本也会根据设备语言自动适配全部 10 种语言。

## 兼容性与更新

Bridge 仅 Hook Samsung 相册主进程，不影响辅助进程。

`GalleryDexResolvers` 使用 DexKit 按功能动态解析目标类与方法，并借助公共运行时（`xposed-runtime-kit`）提供崩溃保护与方法去优化。`DexFeatureCache` 按相册版本持久化缓存，复用时会核对 Bridge 版本、系统构建与相册 APK 信息。

更新导致缓存失效时会在后台重新分析，结构兼容的功能继续运行，仅跳过无法确认结构的功能。

### 崩溃保护

`GalleryCrashGuard` 会检查 `ApplicationExitInfo` 以排除正常退出或系统回收内存等无害退出，防止误触发；若检测到 Samsung 相册启动阶段连续崩溃则自动暂停 Hook。可在 **OneDrive 联动设置 → 崩溃保护** 中查看状态并手动点击**重置保护状态**；重置后或更新 Bridge、Samsung 相册、系统后重新打开相册即可恢复。

## 构建

需要 Android SDK 37.2、Build Tools 37.0.0 与 JDK 17 及以上（`compileSdk 37.2`，`minSdk` 与 `targetSdk` 均为 37）。

APK 仅包含 `arm64-v8a` 和支持的 10 种语言资源；release 构建通过 R8 代码与资源压缩进一步缩小体积并降低 Vector 加载 DEX 时的内存占用。

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows 请使用 `gradlew.bat`。本地构建的 release APK 安装前需自行签名。

## 相关链接

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
