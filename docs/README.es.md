# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · **Español**

OneDrive Gallery Bridge es un módulo de Vector que permite reproducir en streaming fotos y vídeos de OneDrive directamente desde Galería de Samsung. Las carpetas dentro de `Galaxy Gallery` o `Samsung Gallery` en OneDrive aparecen como álbumes individuales y se combinan si existe un álbum local con el mismo nombre.

## Configuración

Compatible únicamente con dispositivos `arm64-v8a` con Android 17 (API 37) o posterior. Requiere Galería de Samsung, Vector con libxposed API 102 y una cuenta personal de Microsoft. Probado en Galaxy S26 Ultra con One UI 9.

1. Instala el APK firmado desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Activa OneDrive Gallery Bridge en Vector, selecciona Galería de Samsung (`com.sec.android.gallery3d`) como ámbito y reinicia la Galería.
3. [Registra una aplicación en Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) compatible con cuentas personales de Microsoft. En **Autenticación**, agrega `dev.ryuya.galleryonedrive://oauth2redirect` en **Aplicaciones móviles y de escritorio** y añade el permiso delegado `Files.Read` de Microsoft Graph.
4. Toca el icono de engranaje en Bridge para abrir **Ajustes de OneDrive**, introduce el ID de aplicación (cliente) e inicia sesión con tu cuenta de Microsoft. No hace falta crear un secreto de cliente.

### Actualización desde v0.3.0

Instala el nuevo paquete `net.ryuya_dev.galleryonedrive` y actívalo para Galería de Samsung en Vector reutilizando tu ID de aplicación y URI de redirección anteriores. Desactiva o desinstala la app antigua antes de iniciar sesión para evitar conflictos en la devolución de llamada.

## Álbumes y sincronización

- Bridge busca `Galaxy Gallery` o `Samsung Gallery` en la raíz de OneDrive y en las carpetas `画像` y `Pictures`; las subcarpetas de la primera coincidencia se cargan como álbumes.
- La sincronización lee solo el índice; las miniaturas y los originales se cargan bajo demanda. No admite editar ni eliminar elementos de OneDrive desde Galería de Samsung.
- En **Menú → Ajustes → Sincronizar con OneDrive** dentro de Galería de Samsung puedes elegir álbumes, activar la actualización automática y definir condiciones de Wi-Fi y roaming. La pantalla muestra carpetas y elementos procesados junto a los totales descubiertos.
- La sincronización periódica en segundo plano aplica una restricción de batería no baja para ahorrar energía.
- Se conecta directamente a Microsoft Graph sin depender del antiguo servicio de sincronización con OneDrive de Galería de Samsung.

## Apariencia y licencias

- Emplea Material 3 Dynamic Color en toda la app; el interruptor **Material You** viene activado por defecto para seguir el fondo de pantalla y usa el tema azul estándar cuando se desactiva o no es compatible.
- **Licencias de código abierto** ofrece una lista a pantalla completa con búsqueda para consultar y copiar el texto completo de las licencias incluidas (la entrada de la propia app indica que no se incluye un archivo de licencia de la app).

## Idiomas compatibles

Tanto la interfaz de la app como los textos inyectados en Galería de Samsung son compatibles con 10 idiomas:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

La app Bridge es compatible con los ajustes de idioma por aplicación de Android 13+ (**Ajustes → Aplicaciones → OneDrive Gallery Bridge → Idioma**). Además, la opción de sincronización añadida en los ajustes de Galería de Samsung (“Sincronizar con OneDrive”, etc.) y el mensaje de error al abrir ajustes se muestran automáticamente en los 10 idiomas según la configuración regional del dispositivo.

## Compatibilidad y actualizaciones

Bridge solo engancha el proceso principal de Galería de Samsung y no interfiere con procesos auxiliares.

`GalleryDexResolvers` utiliza DexKit para localizar dinámicamente las clases y métodos de cada función, junto con `xposed-runtime-kit` para protección contra fallos y desoptimización. `DexFeatureCache` guarda caché persistente por versión de Galería y verifica la versión de Bridge, la compilación del SO y los metadatos del APK de Galería antes de reutilizarla.

Si una actualización invalida la caché, las funciones afectadas se vuelven a analizar en segundo plano; las compatibles siguen funcionando y solo se omiten aquellas cuya estructura no pueda verificarse.

### Protección contra fallos

`GalleryCrashGuard` inspecciona `ApplicationExitInfo` para evitar falsos bloqueos ante cierres normales o liberación de memoria y pausa automáticamente los hooks si detecta fallos repetidos al iniciar Galería de Samsung. Puedes revisar el estado y restablecerlo manualmente en **Ajustes de OneDrive → Protección contra fallos → Restablecer estado de protección**; los hooks se reanudan al volver a abrir la Galería tras restablecer o tras actualizar Bridge, la Galería o el SO.

## Compilación

Utiliza Android SDK 37.2, Build Tools 37.0.0 y JDK 17+ (`compileSdk 37.2`, `minSdk` y `targetSdk` en 37).

El APK apunta únicamente a `arm64-v8a` e incluye recursos solo para los 10 idiomas compatibles. Las compilaciones de lanzamiento usan R8 para reducir el tamaño del APK y el uso de memoria DEX en Vector.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

En Windows usa `gradlew.bat`. Firma el APK de lanzamiento compilado localmente antes de instalarlo.

## Enlaces

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
