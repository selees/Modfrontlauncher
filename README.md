# ModFrontLauncher (`v1.0.3`)

안드로이드 데스크톱/키오스크 단말(7인치 800×1280 @ 280dpi 등)을 위한 **스마트홈 대시보드 런처 + 내장 Rust Axum 웹 스튜디오 + 테마 스튜디오 + 모듈형 커스텀 카드팩 플랫폼**입니다.

---

## 스크린샷

### 기기 대시보드 (800×1280 · 클린 설치 기본 2페이지)
| 메인 대시보드 (Page 1) | 주요 시세 (Page 2) |
| :---: | :---: |
| <img src="./docs/screenshots/dashboard-main.png" width="320" alt="메인 대시보드" /> | <img src="./docs/screenshots/dashboard-grokbot-finance.png" width="320" alt="주요 시세 대시보드" /> |

### 내장 웹 스튜디오 (`http://<DEVICE_IP>:8080/studio`)
**페이지 · 카드 레이아웃 편집 (50px 1칸 단위 프리셋 & 실시간 미리보기)**
![웹 스튜디오 레이아웃 편집](./docs/screenshots/studio-layout.png)

**테마 스튜디오 (8종 내장 프리셋 · 테마팩 `.zip` · 월페이퍼 · 카드 테두리 일괄 제어)**
![웹 스튜디오 테마 스튜디오](./docs/screenshots/studio-theme.png)

**카드팩 기능별 설정 허브 (주요 주식 · 환율 독립 설정 & 종목 심볼 찾기 가이드)**
![웹 스튜디오 카드팩 기능 설정](./docs/screenshots/studio-cards.png)

---

## 주요 기능

> **`v1.0.3` 주요 업데이트**: 대시보드 & 웹 스튜디오 실시간 테마 동기화(8종 프리셋 · 테마팩 `.zip` · 동영상/라이브 웹 월페이퍼 라이브러리 · 전체 백업/복원), 기본 카드팩 7종 APK 내장 + 기본 2페이지 레이아웃 자동 세팅, 전체/반쪽 명시적 듀얼 레이아웃(`data-card-span`), 50px 1칸 단위 높이 프리셋, 모든 카드 기본 테두리 ON + 테마 탭 일괄 켜기/끄기, 주요 주식·환율 독립 설정 및 종목 심볼 찾기 가이드/별칭 지원, NFC 기능 v1.0.4 재설계 대비 비활성화 — 전체 내역은 [CHANGELOG.md](./CHANGELOG.md) 참고.

- **내장 Rust Axum 서버 (`:8080`) + 테마 연동 웹 스튜디오 (`/studio`)**
  - 안드로이드 앱 내부에서 JNI(`libfrontserver.so`)로 직접 Rust HTTP/SSE 서버를 구동합니다.
  - PC/모바일 브라우저에서 `http://<DEVICE_IP>:8080/studio`에 접속해 멀티 페이지 레이아웃, 50px 단위(`1칸~4칸`) 카드 높이, 전체(1열)/반쪽(2열) 레이아웃, 테마, 취침 화면, 알람, Home Assistant 연결을 실시간으로 편집하고 미리볼 수 있습니다.
  - 선택한 대시보드 테마(다크/라이트·배경·강조색)에 맞춰 **웹 스튜디오 UI 자체도 실시간으로 색상과 모드가 동기화**됩니다.
  - **전체 백업 / 복원 (`.zip`)**: 레이아웃·설정·설치된 카드팩·오버라이드·테마팩·월페이퍼를 한 번에 백업하고 복원할 수 있습니다.
- **테마 스튜디오 & 월페이퍼 라이브러리**
  - 8종 내장 프리셋(`Seamless Dark`, `Pure OLED`, `Frosted Glass`, `Clean Light`, `Warm Paper`, `Cyber Neon`, `Nord Slate`, `Sunset Warm`) + 커스텀 테마 저장 + `.zip` 테마팩 내보내기/설치
  - 이미지·MP4 동영상·라이브 HTML 월페이퍼(해상도/FPS 제한 및 MP4 변환 지원) + 시간대/조도 기반 주간·야간 테마 자동 전환
  - **카드 테두리 일괄 켜기/끄기**: 기본으로 모든 카드 테두리가 켜져 있으며, 테마 탭에서 전체 카드 테두리를 한 번에 켜거나 끌 수 있습니다.
- **APK 기본 내장 카드팩 (7종) + 선택형 카드팩 아키텍처**
  - **APK 기본 포함 (첫 설치 시 2페이지 기본 레이아웃과 함께 자동 설치)**: `clock-weather`(시스템 기본), `room-climate`, `ev-vehicle`, `spotify-player`, `market-stocks`, `exchange-rate`, `crypto-ticker`
  - **선택형 카드팩 ([card-pack-samples/](./card-pack-samples/))**: `printer-3d`, `grokbot-status`, `network-bar`, `server-monitor`, `power-usage`, `bot-briefing`, `chibi-duty`, `monthly-budget`, `shop-sales` 등 총 15종 `.zip` 제공
  - `data-card-span="full|half"` 기반으로 기기 DPI에 무관하게 전체/반쪽 전용 레이아웃을 정확히 렌더링합니다.
  - 카드팩 코드를 웹 스튜디오에서 수정하면 원본과 분리된 `card_overrides/<id>/`에 저장되어 언제든 **기본으로 되돌리기**가 가능합니다.
- **하드웨어 편의 기능**
  - 전면 카메라 기반 조도 추정 자동 밝기 + 야간 Extra Dim
  - 취침 모드 (지정 시간대 수면 화면 + 마지막 터치 이후 유지시간 경과 시 자동 진입 + 알람)
  - 시스템 하단 알람·취침 복귀 HUD 및 Device Owner 키오스크 잠금(몰입형 내비게이션 바 자동 숨김) + 오프라인 QR 스캐너
  - 그록봇 상태 LED 하드웨어 브리지 지원 (`launcher-app/hardware/`) *(NFC PC 리스너 연동 기능은 `v1.0.4`에서 시스템 내장 기능으로 재설계 예정, `v1.0.3`에서는 비활성화)*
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
│   ├── app/                    # Android 앱 모듈 (version.properties 기반 1.0.3-<hash> 버전 부여)
│   ├── rust-server/            # JNI 내장 Rust Axum HTTP/SSE 서버 + 웹 스튜디오/대시보드 (기본 카드 7종 내장)
│   ├── hardware/               # (선택) 루트 LED/하드웨어 헬퍼 소스
│   ├── version.properties      # 단일 버전 소스 (versionBase / versionCode)
│   └── build-rust-android.ps1  # Android용 libfrontserver.so 크로스 컴파일 스크립트
├── card-packs/                 # 공식 · 확장 카드팩 16종 원본 소스 (개별 README 포함)
├── card-pack-samples/          # 스튜디오에 바로 업로드 가능한 카드팩 .zip 15종 (개별 가이드 포함)
├── CHANGELOG.md                # 버전별 업데이트 내역 (v1.0.0 ~ v1.0.3)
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

### 2. Android APK 빌드 (`1.0.3-<hash>`)
`launcher-app/local.properties`에 Android SDK 경로를 지정한 뒤 Gradle로 빌드합니다.
`launcher-app/version.properties`의 `versionBase`와 `versionCode`를 사용하며, 매 빌드마다 `1.0.3-<6자리 랜덤 해시>` 형식의 `versionName`이 생성됩니다. (지정 시 `-PbuildHash=<tag>`, `-PversionCode=<n>` 사용 가능)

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
- 커스텀 카드팩의 엔티티 ID 및 옵션은 스튜디오의 **카드팩 기능 설정** 탭 또는 슬롯 `props`에서 본인 환경에 맞게 변경할 수 있습니다.

---

## 라이선스

- 본 프로젝트의 원본 소스코드는 **GNU General Public License v3.0 ([GPL-3.0](./LICENSE))** 하에 배포됩니다.
- **커스텀 카드팩 안내**: 사용자가 별도로 제작해 `.zip`으로 업로드하는 외부 카드팩은 독립된 저작물로, 제작자가 원하는 라이선스로 자유롭게 배포할 수 있습니다.
- **제3자 자산 면책**: 이 라이선스는 본 저장소의 원본 소스코드에만 적용되며, 예시 이미지·브랜드명·캐릭터 디자인 및 상표권은 각 원저작자에게 귀속됩니다.
