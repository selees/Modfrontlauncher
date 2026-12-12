# ModFrontLauncher 카드팩 원본 소스 (`card-packs`)

이 폴더에는 ModFrontLauncher에서 사용하는 모든 카드팩의 원본 소스(`manifest.json`, `index.html`, `README.md`)가 들어 있습니다.

> 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)에 바로 드래그&드롭해 설치할 수 있는 `.zip` 번들은 [../card-pack-samples/](../card-pack-samples/)에 정리되어 있습니다.

## 1. 시스템 내장 카드 (2종, APK 자동 포함)
Rust 서버(`launcher-app/rust-server/src/lib.rs`)가 빌드 시 직접 내장하여 부팅 시 자동 설치합니다. 삭제는 불가능하지만 웹 스튜디오에서 코드·스타일 편집 및 기본값 복원을 지원합니다.

| ID | 이름 | 설명 |
| --- | --- | --- |
| [`clock-weather`](./clock-weather/) | 시계 · 날씨 · 미세먼지 | 대형 시계, 날짜, 날씨 및 미세먼지(PM10/PM2.5) |
| [`network-bar`](./network-bar/) | 상단 네트워크바 | Wi-Fi SSID, 공유기 이름, 실시간 다운로드/업로드 속도 |

## 2. 공식 기본 카드팩 (8종, 선택 설치)
필요한 기능만 골라 `.zip`으로 업로드하면 런처 설정과 웹 스튜디오의 **카드팩 · 기능별 설정** 탭에 해당 설정 UI가 자동으로 나타납니다.

| ID | 이름 | 주요 연동 |
| --- | --- | --- |
| [`room-climate`](./room-climate/) | 실내 온습도 | Home Assistant 센서 |
| [`ev-vehicle`](./ev-vehicle/) | 전기차 배터리 | Home Assistant 센서 + 커스텀 이미지 |
| [`printer-3d`](./printer-3d/) | 3D 프린터 | Home Assistant 센서 · WebRTC/go2rtc 카메라 · 조명 |
| [`spotify-player`](./spotify-player/) | Spotify 플레이어 | Spotify OAuth PKCE / HA `media_player` |
| [`grokbot-status`](./grokbot-status/) | 그록봇 상태 (치비 모션) | 내장 로그인 + WebSocket / 위젯 푸시 + LED/효과음 |
| [`exchange-rate`](./exchange-rate/) | 주요 환율 | Naver Finance 공개 시세 |
| [`market-stocks`](./market-stocks/) | 주요 주식 · 지수 | Naver Finance 공개 시세 |
| [`nfc-pc-bridge`](./nfc-pc-bridge/) | NFC 카드 PC 연결 | 기기 NFC UID 브리지 → PC 동반 앱 전달 |

## 3. 확장 샘플 카드팩 (7종, 선택 설치)
외부 서버/봇 푸시 API(`POST /api/widgets/{key}`)나 공개 API를 활용하는 확장 위젯 샘플입니다.

| ID | 이름 | 주요 연동 |
| --- | --- | --- |
| [`bot-briefing`](./bot-briefing/) | 오늘의 브리핑 | `POST /api/widgets/briefing` |
| [`chibi-duty`](./chibi-duty/) | 오늘의 당번 치비 학생 | 런처 기본 상태 + 선택 푸시(`duty`) |
| [`crypto-ticker`](./crypto-ticker/) | 주요 코인 시세 | Upbit 공개 API |
| [`server-monitor`](./server-monitor/) | 서버 · NAS 모니터링 (`v2.0.0`) | `POST /api/widgets/homeserver` + 선택 HA 센서 |
| [`power-usage`](./power-usage/) | 실시간 전력 · 전기요금 체크 | Home Assistant 전력 센서 + 선택 푸시(`power`) |
| [`monthly-budget`](./monthly-budget/) | 이번 달 지출 예산 | `POST /api/widgets/budget` |
| [`shop-sales`](./shop-sales/) | 스토어 판매 현황 | `POST /api/widgets/sales` |
