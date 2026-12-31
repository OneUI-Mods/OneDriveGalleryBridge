# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · **한국어** · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive에 저장된 사진과 동영상을 Samsung 갤러리에서 스트리밍할 수 있게 해 주는 Vector 모듈입니다. OneDrive의 `Galaxy Gallery` 또는 `Samsung Gallery` 폴더 안의 하위 폴더가 개별 앨범으로 표시되며, 같은 이름의 로컬 앨범이 있으면 하나로 합쳐집니다.

## 설치

Android 17(API 37) 이상 `arm64-v8a` 기기 전용입니다. Samsung 갤러리, Vector(libxposed API 102), 개인용 Microsoft 계정이 필요하며 Galaxy S26 Ultra(One UI 9)에서 동작을 확인했습니다.

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest)에서 서명된 APK를 설치합니다.
2. Vector에서 OneDrive Gallery Bridge를 활성화하고 Samsung 갤러리(`com.sec.android.gallery3d`)를 대상으로 지정한 뒤 갤러리를 다시 시작합니다.
3. [Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2)에서 개인용 Microsoft 계정을 지원하는 앱을 등록합니다. **인증**의 **모바일 및 데스크톱 애플리케이션**에 `dev.ryuya.galleryonedrive://oauth2redirect`를 추가하고, Microsoft Graph 위임 권한으로 `Files.Read`를 추가합니다.
4. Bridge의 톱니바퀴 아이콘에서 **OneDrive 연동 설정**을 열고 애플리케이션(클라이언트) ID를 입력한 뒤 Microsoft 계정으로 로그인합니다. 클라이언트 시크릿은 필요하지 않습니다.

### v0.3.0에서 이전

새 패키지(`net.ryuya_dev.galleryonedrive`)를 설치하고 Vector에서 Samsung 갤러리를 대상으로 활성화하세요. 기존 Microsoft Entra 앱 ID와 리디렉션 URI를 그대로 사용할 수 있습니다. 콜백 충돌을 방지하려면 새 앱으로 로그인하기 전에 구버전을 비활성화하거나 제거하세요.

## 앨범 및 동기화

- OneDrive 루트와 `画像`, `Pictures` 폴더 아래에서 `Galaxy Gallery` 또는 `Samsung Gallery`를 탐색해 가장 먼저 찾은 폴더의 하위 폴더를 앨범으로 불러옵니다.
- 목록 정보만 동기화하며 썸네일과 원본은 표시·재생 시 온디맨드로 불러옵니다. Samsung 갤러리에서 OneDrive 미디어를 편집·삭제하는 기능은 지원하지 않습니다.
- Samsung 갤러리의 **메뉴 → 설정 → OneDrive와 동기화**에서 대상 앨범, 자동 새로고침, Wi-Fi 및 로밍 조건을 설정할 수 있으며 처리된 폴더·항목 수와 탐색된 총수가 함께 표시됩니다.
- 정기 백그라운드 동기화는 배터리 부족 시 실행을 제한하는 절전 조건을 적용합니다.
- Microsoft Graph에 직접 연결하므로 Samsung 갤러리의 구 OneDrive 동기화 기능은 필요하지 않습니다.

## 외관 및 라이선스

- Bridge 전체 화면은 Material 3 Dynamic Color를 사용합니다. 메인 화면의 **Material You** 스위치는 기본 활성화되어 배경화면 색상에 맞추며, 끄거나 미지원 기기에서는 기본 블루 테마를 사용합니다.
- **오픈소스 라이선스**에서 앱과 오픈소스 라이브러리를 전체 화면 목록으로 검색하고 동봉된 라이선스 전문을 열람·복사할 수 있습니다(앱 본체 항목에는 별도 라이선스 문서가 동봉되지 않았다는 안내가 표시됩니다).

## 지원 언어

앱 UI와 Samsung 갤러리 내부 후킹 표시 문구 모두 다음 10개 언어를 지원합니다.

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Bridge 앱은 Android 13 이상 OS의 앱별 언어 설정(**설정 → 애플리케이션 → OneDrive Gallery Bridge → 언어**)을 지원합니다. 또한 Samsung 갤러리 설정 화면에 추가되는 동기화 항목(“OneDrive와 동기화” 등)과 설정 열기 오류 토스트 문구도 기기 로캘에 맞춰 10개 언어로 표시됩니다.

## 호환성 및 업데이트

Bridge는 Samsung 갤러리의 메인 프로세스에만 훅을 적용하고 보조 프로세스는 건드리지 않습니다.

`GalleryDexResolvers`는 DexKit으로 기능별 클래스와 메서드를 동적 식별하며, 공용 런타임(`xposed-runtime-kit`)으로 크래시 보호와 디옵티마이즈를 처리합니다. `DexFeatureCache`는 갤러리 버전별 캐시를 영구 저장하고 Bridge 버전, OS 빌드, 갤러리 APK 메타데이터를 함께 검증합니다.

업데이트로 캐시가 무효화되면 백그라운드에서 재분석하며, 필요한 구조가 확인된 기능은 계속 동작하고 확인되지 않은 기능만 건너뜁니다.

### 크래시 보호

`GalleryCrashGuard`는 `ApplicationExitInfo`를 확인해 정상 종료나 메모리 회수 같은 무해한 종료를 오탐하지 않으며, Samsung 갤러리 시작 시 연속 크래시를 감지하면 훅을 자동으로 일시 중지합니다. **OneDrive 연동 설정 → 크래시 보호**에서 상태를 확인하고 **보호 상태 초기화**로 수동 해제할 수 있으며, 초기화나 Bridge·갤러리·OS 업데이트 후 갤러리를 다시 열면 훅이 재개됩니다.

## 빌드

Android SDK 37.2, Build Tools 37.0.0, JDK 17 이상이 필요합니다(`compileSdk 37.2`, `minSdk 37`, `targetSdk 37`).

APK는 `arm64-v8a` 전용이며 지원되는 10개 언어 리소스만 포함합니다. 릴리스 빌드는 R8 코드·리소스 축소로 APK 크기와 Vector 로드 시 DEX 메모리 사용량을 줄입니다.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

Windows에서는 `gradlew.bat`을 사용합니다. 로컬에서 빌드한 릴리스 APK는 설치 전 별도 서명이 필요합니다.

## 관련 링크

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
