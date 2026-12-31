# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · **Bahasa Indonesia** · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive Gallery Bridge adalah modul Vector yang memungkinkan Anda melakukan streaming foto dan video dari OneDrive langsung di Galeri Samsung. Folder di dalam `Galaxy Gallery` atau `Samsung Gallery` di OneDrive tampil sebagai album terpisah dan digabungkan bila ada album lokal bernama sama.

## Penyiapan

Hanya mendukung perangkat `arm64-v8a` dengan Android 17 (API 37) atau lebih baru. Memerlukan Galeri Samsung, Vector dengan libxposed API 102, dan akun Microsoft pribadi. Diuji pada Galaxy S26 Ultra dengan One UI 9.

1. Instal APK bertanda tangan dari [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Aktifkan OneDrive Gallery Bridge di Vector, pilih Galeri Samsung (`com.sec.android.gallery3d`) sebagai cakupan, lalu mulai ulang Galeri.
3. [Daftarkan aplikasi di Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) yang mendukung akun Microsoft pribadi. Di **Autentikasi**, tambahkan `dev.ryuya.galleryonedrive://oauth2redirect` pada **Aplikasi seluler dan desktop**, serta tambahkan izin delegasi Microsoft Graph `Files.Read`.
4. Ketuk ikon roda gigi di Bridge untuk membuka **Pengaturan OneDrive**, masukkan ID aplikasi (klien), lalu masuk dengan akun Microsoft Anda. Rahasia klien tidak diperlukan.

### Pembaruan dari v0.3.0

Instal paket baru `net.ryuya_dev.galleryonedrive` dan aktifkan untuk Galeri Samsung di Vector dengan ID aplikasi serta URI pengalihan yang sama. Nonaktifkan atau hapus aplikasi lama sebelum masuk agar callback tidak bentrok.

## Album dan sinkronisasi

- Bridge mencari `Galaxy Gallery` atau `Samsung Gallery` di root OneDrive serta folder `画像` dan `Pictures`, lalu memuat subfolder dari kecocokan pertama sebagai album.
- Sinkronisasi hanya membaca indeks media; thumbnail dan berkas asli dimuat sesuai permintaan. Pengeditan dan penghapusan media OneDrive dari Galeri Samsung tidak tersedia.
- Di Galeri Samsung melalui **Menu → Pengaturan → Sinkronkan dengan OneDrive**, Anda dapat memilih album, mengaktifkan pembaruan otomatis, serta mengatur opsi Wi-Fi dan roaming. Layar sinkronisasi menampilkan jumlah folder dan item yang diproses beserta total yang ditemukan.
- Sinkronisasi latar belakang berkala menerapkan batasan baterai tidak rendah untuk menghemat daya.
- Terhubung langsung ke Microsoft Graph tanpa memerlukan layanan sinkronisasi OneDrive lama milik Galeri Samsung.

## Tampilan dan lisensi

- Menggunakan Material 3 Dynamic Color di seluruh aplikasi; sakelar **Material You** aktif secara default mengikuti wallpaper dan memakai tema biru standar saat nonaktif atau tidak didukung.
- **Lisensi sumber terbuka** menyediakan daftar layar penuh yang dapat dicari untuk membaca dan menyalin teks lisensi pustaka (entri aplikasi sendiri menampilkan pemberitahuan bahwa dokumen lisensi aplikasi tidak disertakan).

## Bahasa yang didukung

Antarmuka aplikasi maupun teks hook yang ditampilkan di dalam Galeri Samsung mendukung 10 bahasa:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Aplikasi Bridge mendukung pengaturan bahasa per aplikasi Android 13+ (**Pengaturan → Aplikasi → OneDrive Gallery Bridge → Bahasa**). Selain itu, menu sinkronisasi yang disisipkan ke pengaturan Galeri Samsung (“Sinkronkan dengan OneDrive”, dll.) serta pesan toast kesalahan pembukaan pengaturan otomatis dilokalkan ke seluruh 10 bahasa mengikuti lokal perangkat.

## Kompatibilitas dan pembaruan

Bridge hanya menerapkan hook pada proses utama Galeri Samsung tanpa menyentuh proses bantu.

`GalleryDexResolvers` memakai DexKit untuk mendeteksi kelas dan metode secara dinamis per fitur, bersama `xposed-runtime-kit` untuk perlindungan crash dan deoptimisasi. `DexFeatureCache` menyimpan cache permanen menurut versi Galeri serta mencocokkan versi Bridge, build OS, dan metadata APK Galeri sebelum digunakan kembali.

Saat pembaruan membuat cache tidak valid, fitur terkait dipindai ulang di latar belakang; fitur yang kompatibel tetap berjalan dan hanya fitur yang strukturnya tidak dapat diverifikasi yang dilewati.

### Perlindungan crash

`GalleryCrashGuard` memeriksa `ApplicationExitInfo` guna mencegah pemblokiran palsu akibat penutupan normal atau pembersihan memori, serta menjeda hook secara otomatis jika mendeteksi crash berulang saat Galeri Samsung dimulai. Periksa status atau reset manual di **Pengaturan OneDrive → Perlindungan crash → Reset status perlindungan**; hook aktif kembali saat Galeri dibuka ulang setelah reset atau pembaruan Bridge, Galeri, maupun OS.

## Build

Gunakan Android SDK 37.2, Build Tools 37.0.0, dan JDK 17+ (`compileSdk 37.2`, `minSdk` dan `targetSdk` adalah 37).

APK hanya menargetkan `arm64-v8a` dan hanya menyertakan sumber daya 10 bahasa yang didukung. Build rilis memakai R8 untuk mengecilkan APK serta menekan pemakaian memori DEX saat dimuat Vector.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Di Windows, gunakan `gradlew.bat`. Tanda tangani APK rilis hasil build lokal sebelum memasangnya.

## Tautan

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
