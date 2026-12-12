# ModFrontLauncher (`v1.0.2`)

안드로이드 데스크톱/키오스크 단말(7인치 800×1280 @ 280dpi 등)을 위한 **스마트홈 대시보드 런처 + 내장 Rust Axum 웹 스튜디오 + 모듈형 커스텀 카드팩 플랫폼**입니다.

---

## 스크린샷

### 기기 대시보드 (800×1280)
| 메인 대시보드 (Page 1) | 그록봇 · 환율 · 주식 (Page 2) |
| :---: | :---: |
| <img src="./docs/screenshots/dashboard-main.png" width="320" alt="메인 대시보드" /> | <img src="./docs/screenshots/dashboard-grokbot-finance.png" width="320" alt="그록봇 및 금융 대시보드" /> |

### 내장 웹 스튜디오 (`http://<DEVICE_IP>:8080/studio`)
**페이지 · 카드 레이아웃 편집 및 실시간 미리보기**
![웹 스튜디오 레이아웃 편집](./docs/screenshots/studio-layout.png)

**커스텀 카드팩 (`.zip`) 업로드 및 SDK 가이드**
![웹 스튜디오 카드팩 업로드](./docs/screenshots/studio-cards.png)

---

## 주요 기능

> **`v1.0.2` 주요 업데이트**: 시스템 내장 카드(`clock-weather`, `network-bar`) + 편집 오버라이드/기본값 복원, `manifest.json` 기반 카드팩별 설정 분리, 카드 테두리·간격 조절, 웹 스튜디오 알람 반복 요일(`매일/평일/주말`), 설정/취침 전환 무새로고침, 취침 마지막 터치 기준 타이머, 키오스크 내비게이션 바 숨김, Spotify 429 백오프 및 그록봇 `done` 효과음 중복 방지 — 전체 내역은 [CHANGELOG.md](./CHANGELOG.md) 참고.

- **내장 Rust Axum 서버 (`:8080`) + 웹 스튜디오 (`/studio`)**
  - 안드로이드 앱 내부에서 JNI(`libfrontserver.so`)로 직접 Rust HTTP/SSE 서버를 구동합니다.
  - PC/모바일 브라우저에서 `http://<DEVICE_IP>:8080/studio`에 접속해 멀티 페이지 레이아웃, 카드별 테두리·간격·정렬, 카드 스타일, 취침 화면, 알람(반복 요일 + 매일/평일/주말 프리셋), Home Assistant 연결 등을 실시간으로 편집하고 미리볼 수 있습니다.
  - 설정 화면이나 취침 화면 진입/복귀 시 대시보드 WebView를 재로딩하지 않고 유지합니다.
- **시스템 내장 카드 + 모듈형 카드팩 아키텍처**
  - **시스템 내장 카드 (삭제 불가, 코드/스타일 편집 및 기본값 복원 지원)**: `시계 · 날씨 · 미세먼지(clock-weather)`, `상단 네트워크바(network-bar)`
  - **설치형 카드팩 (`card-pack-samples/`)**: 실내 온습도(`room-climate`), 전기차 배터리(`ev-vehicle`), 3D 프린터(`printer-3d`), Spotify 플레이어(`spotify-player`), 그록봇 상태(`grokbot-status`), 환율(`exchange-rate`), 주식(`market-stocks`), NFC PC 연결(`nfc-pc-bridge`) 등
  - 카드팩 `manifest.json`의 `settingsSchema` / `capabilities`에 따라 **런처 설정의 카드팩 탭**과 **웹 스튜디오의 카드팩 · 기능별 설정 탭**이 자동으로 구성됩니다.
  - 카드팩 코드를 웹 스튜디오에서 수정하면 원본 파일과 분리된 오버라이드 폴더(`card_overrides/<id>/`)에 저장되어 언제든 **기본으로 되돌리기**가 가능합니다.
- **하드웨어 편의 기능**
  - 전면 카메라 기반 조도 추정 자동 밝기 + 야간 Extra Dim
  - 취침 모드 (지정 시간대 수면 화면 + 마지막 터치 이후 유지시간 경과 시 자동 진입 + 알람)
  - 시스템 하단 알람·취침 복귀 HUD 및 Device Owner 키오스크 잠금(몰입형 내비게이션 바 자동 숨김) + 오프라인 QR 스캐너
  - 그록봇 상태 LED / NFC UID 리더 하드웨어 브리지 지원 (`launcher-app/hardware/`)
- **확장 가능한 커스텀 카드팩 (`.zip`) & 외부 데이터 푸시 API**
  - APK 재빌드 없이 `.zip` 업로드만으로 새 위젯 추가 (`FrontCard SDK v1.4`)
  - 카드팩 전용 영구 저장소 `FrontCard.storage` (`GET/PUT/DELETE /api/cards/{id}/storage`)
  - `POST /api/widgets/{key}`로 외부 서버/NAS/봇에서 실시간 JSON 푸시 및 디스크 영구 저장
  - 카드팩 내 네이티브 스피커 효과음/멜로디/오디오 파일 재생 지원 (`playSound`, `playMelody`, `playAudio`) 및 소리 호출 기록 로그 조회
  - 바로 설치 가능한 카드팩 `.zip` 모음은 [card-pack-samples/](./card-pack-samples/), 직접 개발 가이드는 [CARD_PACK_GUIDE.md](./CARD_PACK_GUIDE.md), 그록봇 가이드는 [GROKBOT_AND_CHIBI_GUIDE.md](./GROKBOT_AND_CHIBI_GUIDE.md)를 참고하세요.

---

## 프로젝트 구조

```text
.
├── launcher-app/               # Android 앱 (Kotlin + Jetpack Compose) & 내장 Rust 서버
│   ├── app/                    # Android 앱 모듈 (version.properties 기반 1.0.2-<hash> 버전 부여)
│   ├── rust-server/            # JNI 내장 Rust Axum HTTP/SSE 서버 + 웹 스튜디오/대시보드
│   ├── hardware/               # (선택) 루트 LED/NFC UID 하드웨어 헬퍼 소스
│   ├── version.properties      # 단일 버전 소스 (versionBase / versionCode)
│   └── build-rust-android.ps1  # Android용 libfrontserver.so 크로스 컴파일 스크립트
├── card-packs/                 # 시스템 내장 카드 2종 + 공식 8종 + 확장 샘플 7종 원본 소스 (README 포함)
├── card-pack-samples/          # 스튜디오에 바로 업로드 가능한 카드팩 .zip 15종 (개별 가이드 포함)
├── CHANGELOG.md                # 버전별 업데이트 내역 (v1.0.0 ~ v1.0.2)
├── CARD_PACK_GUIDE.md          # 커스텀 카드팩 개발 · SDK v1.4 · 오디오 · 위젯 푸시 API 가이드
└── GROKBOT_AND_CHIBI_GUIDE.md  # 그록봇 상태 카드 · 서버 API · 치비 아바타 모션 시스템 가이드
```

---

## 빌드 방법

### 사전 요구사항
- JDK 17
- Android SDK (API 35, Build Tools) & Android NDK (`ANDROID_HOME` / `ANDROID_NDK_HOME` 환경변수 설정)
- Rust 툴체인 + Android 타깃:
  ```bash
  rustup target add aarch64-linux-android x86_64-linux-android
  ```

### 1. Rust 내장 서버 라이브러리 빌드
```powershell
cd launcher-app
.\build-rust-android.ps1
```
빌드 결과물 `libfrontserver.so`가 `launcher-app/app/src/main/jniLibs/{arm64-v8a,x86_64}/`에 복사됩니다.

### 2. Android APK 빌드 (`1.0.2-<hash>`)
`launcher-app/local.properties`에 Android SDK 경로를 지정한 뒤 Gradle로 빌드합니다.
`launcher-app/version.properties`의 `versionBase`와 `versionCode`를 사용하며, 매 빌드마다 `1.0.2-<6자리 랜덤 해시>` 형식의 `versionName`이 생성됩니다. (지정 시 `-PbuildHash=<tag>`, `-PversionCode=<n>` 사용 가능)

```powershell
cd launcher-app
gradle assembleRelease
```

*(선택: 릴리스 서명 키가 있다면 `launcher-app/keystore.properties`에 `storeFile`, `storePassword`, `keyAlias`, `keyPassword`를 작성하면 자동 적용되며, 없으면 기본 debug 키로 서명됩니다.)*

### 3. 기기 설치
```bash
adb install -r -g app/build/outputs/apk/release/app-release.apk
```

---

## 설정 및 보안 안내

- 이 저장소에는 개인 토큰, API 키, 쿠키, 내부 IP, 키스토어가 포함되어 있지 않습니다.
- Home Assistant URL/토큰, Spotify Client ID, 날씨 API 키, Grok 로그인 세션 등은 모두 기기 설치 후 **런처 설정** 또는 **웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)**에서 직접 입력·로그인하여 기기 내부에만 저장됩니다.
- 커스텀 카드팩의 엔티티 ID 및 옵션은 스튜디오의 **카드팩 · 기능별 설정** 탭 또는 슬롯 `props`에서 본인 환경에 맞게 변경할 수 있습니다.

---

## 라이선스

- 본 프로젝트의 원본 소스코드는 **GNU General Public License v3.0 ([GPL-3.0](./LICENSE))** 하에 배포됩니다.
- **커스텀 카드팩 안내**: 사용자가 별도로 제작해 `.zip`으로 업로드하는 외부 카드팩은 독립된 저작물로, 제작자가 원하는 라이선스로 자유롭게 배포할 수 있습니다.
- **제3자 자산 면책**: 이 라이선스는 본 저장소의 원본 소스코드에만 적용되며, 예시 이미지·브랜드명·캐릭터 디자인 및 상표권은 각 원저작자에게 귀속됩니다.
