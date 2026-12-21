# ModFrontLauncher (`v1.0.4`)

7인치(800×1280) 안드로이드 데스크톱·키오스크 단말용 **스마트홈 대시보드 런처 + 내장 웹 스튜디오 + 커스텀 카드팩 플랫폼**입니다.

---

## 스크린샷

### 기기 대시보드 (800×1280 · 기본 2페이지)
| 메인 (Page 1) | 주요 시세 (Page 2) |
| :---: | :---: |
| <img src="./docs/screenshots/dashboard-main.png" width="320" alt="메인 대시보드" /> | <img src="./docs/screenshots/dashboard-grokbot-finance.png" width="320" alt="주요 시세 대시보드" /> |

### 내장 웹 스튜디오 (`http://<DEVICE_IP>:8080/studio`)
**페이지 · 카드 레이아웃 편집 (50px 1칸 단위 프리셋)**
![웹 스튜디오 레이아웃 편집](./docs/screenshots/studio-layout.png)

**테마 스튜디오 (프리셋 · 테마팩 · 월페이퍼 · 카드 테두리 일괄 제어)**
![웹 스튜디오 테마 스튜디오](./docs/screenshots/studio-theme.png)

**카드팩 기능 설정 (주식 · 환율 독립 설정 및 종목 가이드)**
![웹 스튜디오 카드팩 기능 설정](./docs/screenshots/studio-cards.png)

---

## 주요 기능

- **PC 전용 대시보드 모드 (`:8080/pc`)**
  - 와이드 모니터 및 Wallpaper Engine 웹 배경화면에 맞춰 대시보드 페이지 **1–4개를 가로 칼럼으로 동시 표시** (`16:9`, `16:10`, 자동 창 맞춤 · Fit/Cover 스케일링)
  - 기기 화면과 분리된 독립 설정(`pc_config.json`)으로 PC 전용 테마·배경·페이지 구성을 관리하고, 브라우저 새로고침 없이 대시보드만 재연결 가능
  - PC 전용 배경(이미지·동영상·Wallpaper Engine `.zip`)을 **최대 1 GB 스트리밍 업로드**로 지원하며, 우측 상단 시계 2연타로 배경 어둡기(90%)·블러(24px)를 빠르게 토글
- **내장 웹 스튜디오 (`:8080/studio`)**
  - PC/모바일 브라우저에서 멀티 페이지 구성, 50px 단위(`1칸–4칸`) 카드 높이, 전체/반쪽 레이아웃, 알람, 취침 화면, HA 연동을 실시간 편집
  - 대시보드 테마에 맞춰 **웹 스튜디오 UI(다크/라이트·배경·강조색)도 실시간 동기화**
  - 레이아웃·설정·카드팩·테마·월페이퍼 **원클릭 전체 백업 및 복원 (`.zip`)**
- **테마 스튜디오 & 월페이퍼**
  - 다크/라이트 8종 내장 프리셋 + 커스텀 테마 저장 + `.zip` 테마팩 공유/설치
  - 이미지·MP4 동영상·라이브 HTML 월페이퍼(고정프레임 MP4 변환 및 변환 전 가로 위치·확대·블러·미리보기) + 주간/야간 자동 전환
  - 모든 카드 기본 테두리 ON 및 테마 탭 **카드 테두리 일괄 켜기/끄기**
- **기본 내장 카드팩 7종 + 확장 카드팩 (`.zip`)**
  - **APK 기본 포함 (첫 설치 시 자동 배치)**: 시계·날씨(`clock-weather`), 실내 온습도(`room-climate`), 전기차(`ev-vehicle`), Spotify(`spotify-player`), 주요 주식·지수(`market-stocks`), 주요 환율(`exchange-rate`), 주요 코인(`crypto-ticker`)
  - **선택 설치 11종 ([card-pack-samples/](./card-pack-samples/))**: 카드별 사용 현황(`card-usage`), 3D 프린터(내장 상세 모달), 그록봇 상태(내장 실시간 WS), NFC 브리지, 상단 네트워크바, 서버·NAS 모니터링, 전력·전기요금, 브리핑, 당번 치비, 월간 예산, 스토어 판매
  - APK 재빌드 없이 `.zip` 업로드만으로 카드 추가 가능 · **범용 WebSocket/웹 인증 브리지 및 카드 상세 모달(`FrontCard SDK v1.7`)** 지원 ([개발 가이드](./CARD_PACK_GUIDE.md) · [그록봇 가이드](./GROKBOT_AND_CHIBI_GUIDE.md))
- **키오스크 · 하드웨어 · PC 연동 기능**
  - 전면 카메라 조도 자동 밝기 + 야간 Extra Dim
  - 취침 모드 (지정 시간대 수면 화면 · 마지막 터치 기준 복귀 · 반복 요일 알람)
  - 키오스크 잠금(내비게이션 바 자동 숨김) + 오프라인 QR 스캐너 + 상태 LED 브리지
  - **NFC 브리지 & Windows PC 리스너 ([tools/front-pc-companion/](./tools/front-pc-companion/))**: 기기 NFC 태그 UID를 LAN 자동 검색(UDP `17866`) 또는 Tailscale로 Windows PC 트레이 앱에 전달해 동작 실행

---

## 프로젝트 구조

```text
.
├── launcher-app/               # Android 앱 (Kotlin/Compose) + 내장 Rust Axum 서버(`/`, `/pc`, `/studio`) + NFC 리더 C 소스
├── card-packs/                 # 공식 · 확장 카드팩 18종 원본 소스
├── card-pack-samples/          # 스튜디오 바로 업로드용 카드팩 .zip 17종
├── tools/front-pc-companion/   # Windows NFC PC 리스너 (시스템 트레이 + 로컬 웹 UI)
├── CHANGELOG.md                # 버전별 변경 내역
├── CARD_PACK_GUIDE.md          # 커스텀 카드팩 개발 · SDK 가이드
└── GROKBOT_AND_CHIBI_GUIDE.md  # 그록봇 카드 · 치비 아바타 가이드
```

---

## 빌드 및 설치

**사전 요구사항**: JDK 17 · Android SDK/NDK (`ANDROID_HOME`, `ANDROID_NDK_HOME`) · Rust (`aarch64-linux-android`, `x86_64-linux-android`)

```powershell
# 1. 내장 Rust 서버 빌드
cd launcher-app
.\build-rust-android.ps1

# 2. Release APK 빌드 (version.properties 기반 1.0.4-<hash>)
gradle assembleRelease

# 3. 기기 설치 (기존 설정 유지)
adb install -r -g app/build/outputs/apk/release/app-release.apk
```

---

## 보안 및 라이선스

- 본 저장소에는 개인 토큰, API 키, 내부 IP, 키스토어가 포함되어 있지 않습니다. 모든 연동 정보는 설치 후 런처 설정 또는 웹 스튜디오에서 직접 입력합니다.
- 원본 소스코드는 **GNU GPL v3.0 ([LICENSE](./LICENSE))** 라이선스를 따릅니다. 사용자가 별도 제작·업로드하는 외부 카드팩에는 독립 라이선스를 적용할 수 있습니다.
