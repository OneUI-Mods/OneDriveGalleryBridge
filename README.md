# OneDrive Gallery Bridge

[English](README.en.md)

OneDrive にある写真・動画を、Samsung ギャラリーからストリーミングできる Vector モジュールです。OneDrive の `Galaxy Gallery` または `Samsung Gallery` の中にあるフォルダが個別のアルバムになり、同じ名前のローカルアルバムがある場合は一つにまとまります。

## 導入

Android 17 以上が必要です。Galaxy S26 Ultra の One UI 9 で動作を確認しています。Samsung ギャラリー、Vector（libxposed API 102）、個人用 Microsoft アカウントを使用します。

1. [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) から署名済み APK をインストールします。
2. Vector で OneDrive Gallery Bridge を有効にし、Samsung ギャラリー（`com.sec.android.gallery3d`）を対象にします。有効化後はギャラリーを起動し直します。
3. [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) で個人用 Microsoft アカウントに対応するアプリを登録します。「認証」の「モバイルとデスクトップ アプリケーション」に `dev.ryuya.galleryonedrive://oauth2redirect` を追加し、Microsoft Graph の委任権限に `Files.Read` を追加します。
4. Bridge の「OneDrive連携設定」にアプリケーション（クライアント）IDを入力し、Microsoft アカウントでサインインします。クライアントシークレットの作成は不要です。

### v0.3.0 からの移行

新しいパッケージ名は `net.ryuya_dev.galleryonedrive` です。新しいアプリをインストールし、Vector の対象を付け替えます。同じ Microsoft Entra アプリIDとリダイレクトURIを使えます。新しいアプリでサインインする前に、旧版を無効化またはアンインストールしてください。

## アルバムと同期

- OneDrive の直下、または「画像」「Pictures」の下から、`Galaxy Gallery` または `Samsung Gallery` を探します。その中のフォルダをアルバムとして読み込みます。
- 同期するのは一覧情報です。サムネイルや原本は表示・再生時に読み込みます。ギャラリーから OneDrive 上のメディアを編集・削除する操作には対応していません。
- Samsung ギャラリーの「メニュー → 設定 → OneDriveと同期」から、対象アルバム、自動更新、Wi-Fi とローミングの条件を設定できます。同期画面には処理したフォルダと項目を総数とあわせて表示します。総数は探索に応じて更新されます。
- Microsoft Graph に直接接続するため、Samsung ギャラリーの旧 OneDrive 同期機能は不要です。

## 互換性と更新

Samsung ギャラリー側の連携対象は機能ごとに DexKit で動的解決し、結果をギャラリーのバージョンごとにキャッシュして再利用します。ギャラリーの更新後も対応構造を確認できた機能はそのまま動作し、一致しない機能は安全に適用をスキップします。Samsung ギャラリーのメインプロセスのみを対象とし、補助プロセスには適用しません。

## ビルド

Android SDK 37.2、Build Tools 37.0.0 と JDK 17 以上を用意します。

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows では `gradlew.bat` を使用します。ローカルで生成した release APK をインストールするには、別途署名が必要です。
