# ModFrontLauncher (`v1.0.0`)

안드로이드 데스크톱/키오스크 단말(7인치 800×1280 @ 280dpi 등)을 위한 **스마트홈 대시보드 런처 + 내장 Rust Axum 웹 스튜디오 + 커스텀 카드팩 플랫폼**입니다.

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

- **내장 Rust Axum 서버 (`:8080`) + 웹 스튜디오 (`/studio`)**
  - 안드로이드 앱 내부에서 JNI(`libfrontserver.so`)로 직접 Rust HTTP/SSE 서버를 구동합니다.
  - PC/모바일 브라우저에서 `http://<DEVICE_IP>:8080/studio`에 접속해 멀티 페이지 레이아웃, 카드 스타일, 취침 화면, 알람, Home Assistant 연동 등을 실시간으로 편집하고 미리볼 수 있습니다.
- **내장 위젯 카드**
  - 시계·날짜, 국내 날씨·미세먼지(기상청/에어코리아/Google Maps/HA), Wi-Fi & 공유기 트래픽, 실내 온습도
  - **현대기아 전기차** 상태 및 충전 애니메이션 (Home Assistant 연동)
  - 3D 프린터 상태·소비전력 및 실시간 카메라(HA WebRTC / go2rtc / MJPEG) + 조명 제어
  - Spotify 플레이어 (OAuth PKCE 직접 로그인 & HA `media_player` 연동)
  - 실시간 환율 & 주요 주식 시세 (Naver Finance 연동)
  - Grok Bot 상태 카드 (앱 내 WebView 로그인 + WebSocket 직접 연결, 치비 아바타, 상태별 네이티브 효과음 — 상세: [GROKBOT_AND_CHIBI_GUIDE.md](./GROKBOT_AND_CHIBI_GUIDE.md))
- **하드웨어 편의 기능**
  - 전면 카메라 기반 조도 추정 자동 밝기 + 야간 Extra Dim
  - 취침 모드 (지정 시간대 수면 화면 + 터치 깨우기 + 알람)
  - Device Owner 기반 키오스크 잠금 & 오프라인 QR 스캐너
- **확장 가능한 커스텀 카드팩 (`.zip`) & 외부 데이터 푸시 API**
  - APK 재빌드 없이 `.zip` 업로드만으로 새 위젯 추가 (`FrontCard SDK v1.2`)
  - `POST /api/widgets/{key}`로 외부 서버/NAS/봇에서 실시간 JSON 푸시 및 디스크 영구 저장
  - 카드팩 내 네이티브 스피커 효과음/멜로디/오디오 파일 재생 지원 (`playSound`, `playMelody`, `playAudio`)
  - 바로 설치 가능한 샘플 `.zip` 모음은 [card-pack-samples/](./card-pack-samples/), 직접 개발 가이드는 [CARD_PACK_GUIDE.md](./CARD_PACK_GUIDE.md)를 참고하세요.

---

## 프로젝트 구조

```text
.
├── launcher-app/               # Android 앱 (Kotlin + Jetpack Compose) & 내장 Rust 서버
│   ├── app/                    # Android 앱 모듈 (빌드 시 1.0.0-<random> 자동 버전 부여)
│   ├── rust-server/            # JNI 내장 Rust Axum HTTP/SSE 서버 + 웹 스튜디오/대시보드
│   └── build-rust-android.ps1  # Android용 libfrontserver.so 크로스 컴파일 스크립트
├── card-packs/                 # 커스텀 카드팩 원본 소스 5종 (각 폴더에 README.md 포함)
│   ├── bot-briefing/           # 오늘의 브리핑 카드
│   ├── chibi-duty/             # 오늘의 당번 치비 학생 카드
│   ├── crypto-ticker/          # 주요 코인 실시간 시세 (Upbit 공개 API)
│   ├── homeserver-monitor/     # 홈서버·NAS CPU/RAM/디스크/서비스 모니터링
│   └── power-usage/            # Home Assistant 실시간 전력·예상 전기요금
├── card-pack-samples/          # 스튜디오에 바로 업로드 가능한 샘플 카드팩 .zip 5종 (내부 문서 포함)
├── CARD_PACK_GUIDE.md          # 커스텀 카드팩 개발 · 오디오 · 위젯 푸시 API 가이드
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

### 2. Android APK 빌드 (`1.0.0-<random>`)
`launcher-app/local.properties`에 Android SDK 경로를 지정한 뒤 Gradle로 빌드합니다.
매 빌드마다 `1.0.0-<6자리 랜덤 해시>` 형식의 `versionName`이 자동 생성됩니다. (특정 태그를 지정하려면 `-PbuildTag=custom` 옵션 사용)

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
- 커스텀 카드팩의 샘플 엔티티 ID 등은 스튜디오의 슬롯 `props`에서 본인 환경에 맞게 변경할 수 있습니다.

---

## 라이선스

- 본 프로젝트의 원본 소스코드는 **GNU General Public License v3.0 ([GPL-3.0](./LICENSE))** 하에 배포됩니다.
- **커스텀 카드팩 안내**: 사용자가 별도로 제작해 `.zip`으로 업로드하는 외부 카드팩은 독립된 저작물로, 제작자가 원하는 라이선스로 자유롭게 배포할 수 있습니다.
- **제3자 자산 면책**: 이 라이선스는 본 저장소의 원본 소스코드에만 적용되며, 예시 이미지·브랜드명·캐릭터 디자인 및 상표권은 각 원저작자에게 귀속됩니다.
