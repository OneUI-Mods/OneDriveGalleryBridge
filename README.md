# OneDrive Gallery Bridge

[日本語](README.md) · [English](README.en.md)

OneDrive にある写真・動画を、Samsung ギャラリーからストリーミングできる Vector モジュールです。OneDrive の `Galaxy Gallery` または `Samsung Gallery` の中にあるフォルダが個別のアルバムになり、同じ名前のローカルアルバムがある場合は一つにまとまります。

## 導入

v0.3.11 は Android 17 以降の `arm64-v8a` 端末専用です。Samsung ギャラリー、Vector（libxposed API 102）、個人用 Microsoft アカウントが必要です。Galaxy S26 Ultra の One UI 9 で動作を確認しています。

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) から署名済み APK をインストールします。
2. Vector で OneDrive Gallery Bridge を有効にし、Samsung ギャラリー（`com.sec.android.gallery3d`）を対象にします。有効化後はギャラリーを起動し直します。
3. [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) で個人用 Microsoft アカウントに対応するアプリを登録します。「認証」の「モバイルとデスクトップ アプリケーション」に `dev.ryuya.galleryonedrive://oauth2redirect` を追加し、Microsoft Graph の委任権限に `Files.Read` を追加します。
4. Bridge の歯車アイコンから「OneDrive連携設定」を開き、アプリケーション（クライアント）ID を入力して Microsoft アカウントでサインインします。クライアントシークレットの作成は不要です。

### v0.3.0 からの移行

新しいパッケージ（`net.ryuya_dev.galleryonedrive`）をインストールし、Vector で Samsung ギャラリーを対象に有効化します。Microsoft Entra のアプリ ID とリダイレクト URI は引き続き使えます。認証後のリダイレクト先が競合しないよう、新しいアプリでサインインする前に旧版を無効化またはアンインストールしてください。

## アルバムと同期

- OneDrive の直下や `画像`、`Pictures` の下から、`Galaxy Gallery` または `Samsung Gallery` を探します。最初に見つかったフォルダの中にあるサブフォルダをアルバムとして読み込みます。
- 同期するのは一覧情報です。サムネイルや原本は表示・再生時に読み込みます。ギャラリーから OneDrive 上のメディアを編集・削除する操作には対応していません。
- Samsung ギャラリーの「メニュー → 設定 → OneDriveと同期」から、対象アルバム、自動更新、Wi-Fi とローミングの条件を設定できます。同期画面には処理したフォルダと項目を総数とあわせて表示します。総数は探索に応じて更新されます。
- Microsoft Graph に直接接続するため、Samsung ギャラリーの旧 OneDrive 同期機能は不要です。

## 外観とライセンス

- Bridge の各画面は Material 3 Dynamic Color を採用しています。メイン画面の **Material You** スイッチは初期設定でオンになり、壁紙の色に合わせてテーマカラーが変わります。オフにした場合や非対応の端末では、標準のブルーテーマを使用します。
- 「オープンソースライセンス」では、アプリ本体とオープンソースライブラリをフルスクリーンの一覧でまとめて検索できます。詳細画面では同梱のライセンス全文を閲覧し、クリップボードにコピーできます。v0.3.11 のアプリ本体の項目には、ライセンス文書が同梱されていない旨が表示されます。

## 互換性と更新

Bridge は Samsung ギャラリーのメインプロセスにのみフックを適用します。補助プロセスは対象外です。

`GalleryDexResolvers` は DexKit で機能ごとに連携先のクラスやメソッドを動的に特定します。`DexFeatureCache` は結果をギャラリーのバージョンごとに永続保存し、再利用時に Bridge のバージョン、OS ビルド、ギャラリーの APK 情報も照合します。

更新でキャッシュが無効になった機能はバックグラウンドで再解析します。必要な構造を確認できた機能は引き続き動作し、確認できなかった機能だけをスキップします。

### クラッシュ保護

`GalleryCrashGuard` は Samsung ギャラリーの起動時に連続クラッシュを検知すると、Bridge のフックを自動で一時停止します。Bridge の「OneDrive連携設定 → クラッシュ保護」で状態を確認し、「保護状態をリセット」で手動リセットできます。リセット後、または Bridge・Samsung ギャラリー・OS のいずれかを更新した後に Samsung ギャラリーを開き直すと、フックが再開します。

## ビルド

Android SDK 37.2、Build Tools 37.0.0 と JDK 17 以上を用意します。`compileSdk` は 37.2、`minSdk` と `targetSdk` はともに 37 です。

APK は `arm64-v8a` 専用で、言語リソースは英語（`en`）と日本語（`ja`）に絞っています。release ビルドでは R8 によるコード圧縮とリソース縮小で APK をさらに軽量化します。DEX も小さくなり、Vector が対象プロセスに読み込む際のメモリ使用量を抑えられます。

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows では `gradlew.bat` を使用します。ローカルで生成した release APK をインストールするには、別途署名が必要です。
