# ==============================================================================
# GalleryOneDriveBridge R8 最適化ルール
# ==============================================================================

# 積極的なインライン化・アクセス最適化・内部パッケージ集約を有効化
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'o'

# Vector (libxposed API 102) のエントリーポイントとライフサイクルメソッドを保持
-keep class net.ryuya_dev.galleryonedrive.GalleryHook {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# AndroidManifest 登録コンポーネント
-keep class net.ryuya_dev.galleryonedrive.BridgeApplication { *; }
-keep class net.ryuya_dev.galleryonedrive.CloudStreamProvider { *; }
-keep class net.ryuya_dev.galleryonedrive.CloudCatalogProvider { *; }
-keep class net.ryuya_dev.galleryonedrive.MainActivity { *; }
-keep class net.ryuya_dev.galleryonedrive.BridgeSettingsActivity { *; }
-keep class net.ryuya_dev.galleryonedrive.LicenseDocumentsActivity { *; }

# WorkManager がリフレクションで生成する Worker クラスを保持
-keep class net.ryuya_dev.galleryonedrive.CloudCatalogWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class net.ryuya_dev.galleryonedrive.AlbumSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# DexKit JNI (libdexkit.so) から直接参照される native メソッドを保持
-keep class org.luckypray.dexkit.** {
    native <methods>;
}

# compileOnly / 外部ライブラリ依存に対する警告抑止
-dontwarn io.github.libxposed.**
-dontwarn org.luckypray.dexkit.**
-dontwarn net.openid.appauth.**
