# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · **Türkçe** · [Español](README.es.md)

OneDrive Gallery Bridge, OneDrive’daki fotoğraf ve videoları doğrudan Samsung Galeri üzerinden akışla görüntülemenizi sağlayan bir Vector modülüdür. OneDrive’daki `Galaxy Gallery` veya `Samsung Gallery` klasörünün alt klasörleri ayrı albümler olur ve aynı adlı yerel albümlerle birleştirilir.

## Kurulum

Yalnızca Android 17 (API 37) veya üzeri `arm64-v8a` cihazları destekler. Samsung Galeri, libxposed API 102 destekli Vector ve kişisel Microsoft hesabı gerekir. One UI 9 çalıştıran Galaxy S26 Ultra üzerinde doğrulanmıştır.

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) üzerinden imzalı APK’yı kurun.
2. Vector’da OneDrive Gallery Bridge’i etkinleştirin, kapsam olarak Samsung Galeri’yi (`com.sec.android.gallery3d`) seçin ve Galeri’yi yeniden başlatın.
3. Kişisel Microsoft hesaplarını destekleyen bir uygulamayı [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) üzerinden kaydedin. **Kimlik doğrulama** altında **Mobil ve masaüstü uygulamaları** bölümüne `dev.ryuya.galleryonedrive://oauth2redirect` yönlendirme URI’sini, Microsoft Graph yetkilerine ise `Files.Read` iznini ekleyin.
4. Bridge’deki dişli simgesinden **OneDrive ayarları** ekranını açın, uygulama (istemci) kimliğini girin ve Microsoft hesabınızla oturum açın. İstemci gizli dizisi gerekmez.

### v0.3.0 sürümünden geçiş

Yeni paketi (`net.ryuya_dev.galleryonedrive`) kurup Vector’da Samsung Galeri için etkinleştirin; mevcut Microsoft Entra uygulama kimliği ve yönlendirme URI’si aynen kullanılabilir. Geri çağırma çakışmasını önlemek için oturum açmadan önce eski uygulamayı devre dışı bırakın veya kaldırın.

## Albümler ve eşitleme

- OneDrive kök dizininde ve `画像`, `Pictures` klasörlerinde `Galaxy Gallery` ya da `Samsung Gallery` arar; ilk eşleşmenin alt klasörleri albüm olarak yüklenir.
- Eşitleme yalnızca medya dizinini okur; küçük resimler ve asıllar gerektiğinde yüklenir. Samsung Galeri’den OneDrive medyasını düzenleme veya silme desteklenmez.
- Samsung Galeri’de **Menü → Ayarlar → OneDrive ile eşitle** üzerinden albümleri seçebilir, otomatik yenilemeyi ve Wi-Fi/dolaşım koşullarını ayarlayabilirsiniz; eşitleme ekranı işlenen ve keşfedilen toplam klasör/öğe sayısını gösterir.
- Periyodik arka plan eşitlemesi, pil düşükken güç tasarrufu sağlamak için düşük olmayan pil kısıtını uygular.
- Doğrudan Microsoft Graph’a bağlanır; Samsung Galeri’nin eski OneDrive eşitleme hizmetine ihtiyaç duymaz.

## Görünüm ve lisanslar

- Uygulama genelinde Material 3 Dynamic Color kullanılır; ana ekrandaki **Material You** anahtarı varsayılan olarak açıktır ve duvar kağıdına uyum sağlar, kapalıyken standart mavi tema uygulanır.
- **Açık kaynak lisansları** ekranı uygulama ve kitaplık lisanslarını tam ekran aranabilir listede sunar ve metin kopyalamayı destekler (uygulamanın kendi girdisinde uygulama lisans belgesinin pakete dahil edilmediği belirtilir).

## Desteklenen diller

Hem uygulama arayüzü hem de Samsung Galeri içine enjekte edilen metinler şu 10 dili destekler:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Bridge uygulaması Android 13+ uygulama bazlı dil ayarlarını (**Ayarlar → Uygulamalar → OneDrive Gallery Bridge → Dil**) destekler. Ayrıca Samsung Galeri ayarlarına eklenen eşitleme öğesi (“OneDrive ile eşitle” vb.) ve ayar açma hata bildirimi de cihaz diline göre 10 dilin tamamında otomatik yerelleştirilir.

## Uyumluluk ve güncellemeler

Bridge yalnızca Samsung Galeri’nin ana işlemine kanca uygular; yardımcı işlemlere dokunmaz.

`GalleryDexResolvers` her özellik için sınıf ve yöntemleri DexKit ile dinamik olarak bulur; `xposed-runtime-kit` çökme koruması ve deoptimizasyon sağlar. `DexFeatureCache` sonuçları Galeri sürümüne göre önbellekte saklar ve yeniden kullanmadan önce Bridge sürümü, OS derlemesi ve Galeri APK bilgilerini doğrular.

Güncelleme sonrası geçersiz kalan önbellek arka planda yeniden taranır; uyumlu özellikler çalışmaya devam eder, yalnızca yapısı doğrulanamayanlar atlanır.

### Çökme koruması

`GalleryCrashGuard`, normal kapanış veya bellek boşaltma gibi zararsız çıkışlardan kaynaklı yanlış tetiklemeleri önlemek için `ApplicationExitInfo` verisini inceler ve Samsung Galeri açılışında ardışık çökme algılarsa kancaları otomatik duraklatır. **OneDrive ayarları → Çökme koruması** üzerinden durumu görüp **Koruma durumunu sıfırla** ile sıfırlayabilirsiniz; sıfırlama veya Bridge, Galeri ya da OS güncellemesi sonrasında Galeri yeniden açıldığında kancalar devreye girer.

## Derleme

Android SDK 37.2, Build Tools 37.0.0 ve JDK 17+ gerekir (`compileSdk 37.2`, `minSdk` ve `targetSdk` 37).

APK yalnızca `arm64-v8a` hedefler ve yalnızca desteklenen 10 dil kaynağını içerir. Sürüm derlemesi R8 ile APK boyutunu ve Vector yüklemesindeki DEX bellek kullanımını azaltır.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows’ta `gradlew.bat` kullanın. Yerel olarak derlenen sürüm APK’sını kurmadan önce imzalayın.

## Bağlantılar

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
