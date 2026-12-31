# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · **Русский** · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive Gallery Bridge — модуль Vector, позволяющий просматривать фото и видео из OneDrive в потоковом режиме прямо в Samsung Gallery. Папки внутри `Galaxy Gallery` или `Samsung Gallery` в OneDrive отображаются как отдельные альбомы, а при совпадении имени с локальным альбомом объединяются с ним.

## Установка и настройка

Поддерживаются только устройства `arm64-v8a` на Android 17 (API 37) или выше. Требуются Samsung Gallery, Vector с libxposed API 102 и личная учётная запись Microsoft. Проверено на Galaxy S26 Ultra с One UI 9.

1. Установите подписанный APK через [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) или [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Включите OneDrive Gallery Bridge в Vector, выберите Samsung Gallery (`com.sec.android.gallery3d`) в области действия и перезапустите Галерею.
3. [Зарегистрируйте приложение в Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) с поддержкой личных учётных записей Microsoft. В разделе **Аутентификация** добавьте `dev.ryuya.galleryonedrive://oauth2redirect` в **Мобильные и настольные приложения** и выдайте делегированное разрешение Microsoft Graph `Files.Read`.
4. Нажмите значок шестерёнки в Bridge, откройте **Настройки OneDrive**, введите идентификатор приложения (клиента) и войдите в учётную запись Microsoft. Секрет клиента не требуется.

### Переход с v0.3.0

Установите новый пакет `net.ryuya_dev.galleryonedrive` и включите его для Samsung Gallery в Vector, используя прежние ID приложения и URI перенаправления. Перед входом отключите или удалите старую версию, чтобы избежать конфликта обратного вызова.

## Альбомы и синхронизация

- Модуль ищет `Galaxy Gallery` или `Samsung Gallery` в корне OneDrive, а также в папках `画像` и `Pictures`, загружая подпапки первого совпадения как альбомы.
- Синхронизируется только индекс медиафайлов; миниатюры и оригиналы загружаются по требованию. Редактирование и удаление файлов OneDrive из Samsung Gallery не поддерживаются.
- В Samsung Gallery в разделе **Меню → Настройки → Синхронизация с OneDrive** можно выбрать альбомы, включить автообновление и задать условия Wi-Fi и роуминга. Экран синхронизации показывает обработанные и найденные папки и элементы.
- Периодическая фоновая синхронизация учитывает ограничение «достаточный заряд батареи» для снижения энергопотребления.
- Bridge подключается напрямую к Microsoft Graph и не зависит от старой синхронизации OneDrive в Samsung Gallery.

## Оформление и лицензии

- Используется Material 3 Dynamic Color; переключатель **Material You** на главном экране включён по умолчанию и подбирает цвета из обоев, а при отключении применяется стандартная синяя тема.
- Экран **Лицензии открытого ПО** позволяет искать приложение и библиотеки в полноэкранном списке и копировать полный текст лицензий (для самого приложения отображается уведомление об отсутствии встроенного файла лицензии).

## Поддерживаемые языки

Интерфейс приложения и встроенные в Samsung Gallery строки хука поддерживают 10 языков:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Приложение Bridge поддерживает настройку языка для отдельных приложений Android 13+ (**Настройки → Приложения → OneDrive Gallery Bridge → Язык**). Кроме того, пункт меню синхронизации, добавляемый в настройки Samsung Gallery («Синхронизация с OneDrive» и т. п.), и всплывающее уведомление об ошибке локализуются на все 10 языков в соответствии с языком устройства.

## Совместимость и обновления

Bridge внедряется только в основной процесс Samsung Gallery, не затрагивая вспомогательные процессы.

`GalleryDexResolvers` использует DexKit для динамического поиска классов и методов каждой функции, а `xposed-runtime-kit` обеспечивает защиту от сбоев и деоптимизацию. `DexFeatureCache` сохраняет кэш по версиям Галереи и сверяет версию Bridge, сборку ОС и метаданные APK Галереи.

При сбросе кэша после обновления несовпавшие функции пересканируются в фоне; совместимые функции продолжают работать, а неподтверждённые пропускаются.

### Защита от сбоев

`GalleryCrashGuard` анализирует `ApplicationExitInfo`, чтобы не реагировать ложно на штатные завершения или выгрузку из памяти, и автоматически приостанавливает хуки при повторных сбоях запуска Samsung Gallery. Состояние можно проверить и сбросить вручную в **Настройки OneDrive → Защита от сбоев → Сбросить состояние защиты**; хуки возобновятся при повторном открытии Галереи после сброса либо после обновления Bridge, Галереи или ОС.

## Сборка

Требуются Android SDK 37.2, Build Tools 37.0.0 и JDK 17+ (`compileSdk 37.2`, `minSdk` и `targetSdk` — 37).

APK собран только под `arm64-v8a` и включает языковые ресурсы только 10 поддерживаемых языков. Релизная сборка применяет сжатие кода и ресурсов R8, уменьшая APK и расход памяти DEX при загрузке через Vector.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

В Windows используйте `gradlew.bat`. Локально собранный релизный APK необходимо подписать перед установкой.

## Ссылки

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Поддержать разработку

Если этот проект вам полезен, вы можете поддержать мою работу через [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Поддержать разработку](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
