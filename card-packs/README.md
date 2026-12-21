# ModFrontLauncher 카드팩 원본 소스 (`card-packs`)

이 폴더에는 ModFrontLauncher에서 사용하는 모든 카드팩(18종)의 원본 소스(`manifest.json`, `index.html`, `README.md`)가 들어 있습니다.

> 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)에 바로 드래그&드롭해 설치할 수 있는 `.zip` 번들은 [../card-pack-samples/](../card-pack-samples/)에 정리되어 있습니다.

## 1. APK 기본 포함 카드팩 (7종, 클린 설치 시 자동 배치)
Rust 서버(`launcher-app/rust-server/src/lib.rs`)가 빌드 시 직접 내장하여 첫 설치 시 기본 2페이지 레이아웃과 함께 자동 설치합니다. `clock-weather`는 시스템 필수 카드(삭제 불가)이며, 나머지 6종은 스튜디오에서 자유롭게 수정·삭제할 수 있습니다.

| ID | 이름 | 기본 높이 | 주요 연동 |
| --- | --- | :---: | --- |
| [`clock-weather`](./clock-weather/) | 시계 · 날씨 · 미세먼지 *(시스템 기본)* | 150px (3칸) | 기상청/Google/HA 날씨 · 미세먼지 |
| [`room-climate`](./room-climate/) | 실내 온습도 | 50px (1칸) | Home Assistant 센서 |
| [`ev-vehicle`](./ev-vehicle/) | 전기차 배터리 | 150px (3칸) | Home Assistant 센서 + 커스텀 이미지 |
| [`spotify-player`](./spotify-player/) | Spotify 플레이어 | 150px (3칸) | Spotify OAuth PKCE / HA `media_player` |
| [`market-stocks`](./market-stocks/) | 주요 주식 · 지수 | 200px (4칸) | Naver Finance 공개 시세 (종목·별칭 지정) |
| [`exchange-rate`](./exchange-rate/) | 주요 환율 | 100px (2칸) | Naver Finance 하나은행 고시 환율 |
| [`crypto-ticker`](./crypto-ticker/) | 주요 코인 시세 | 100px (2칸) | Upbit 공개 API |

## 2. 선택 설치 카드팩 (11종)
필요한 기능만 골라 [../card-pack-samples/](../card-pack-samples/)의 `.zip`으로 업로드하면 런처 설정과 웹 스튜디오의 **카드팩 기능 설정** 탭에 해당 설정 UI가 자동으로 나타납니다.

| ID | 이름 | 기본 높이 | 주요 연동 |
| --- | --- | :---: | --- |
| [`card-usage`](./card-usage/) | 카드별 사용 현황 (`v1.1.0`) | 235px | `POST /api/widgets/card_usage` (`budget` 폴백) · 할부/일시불 듀얼 바 · 한도 설정 모달 |
| [`printer-3d`](./printer-3d/) | 3D 프린터 (`v2.1.0`) | 150px (3칸) | Home Assistant 센서 · 카드팩 내장 상세 모달(WebRTC/카메라·조명) |
| [`grokbot-status`](./grokbot-status/) | 그록봇 상태 (`v2.0.0`) | 200px (4칸) | 카드팩 내장 실시간 WS(`ws_bridge`) + 웹 인증 / 위젯 푸시 + LED/효과음 |
| [`nfc-bridge`](./nfc-bridge/) | NFC 브리지 (`v1.1.0`) | 100px (2칸) | 기기 내장 NFC 리더 → Windows PC 리스너(LAN 자동 검색 · Tailscale) |
| [`network-bar`](./network-bar/) | 상단 네트워크바 | 32px | Wi-Fi SSID · 공유기 이름 · 실시간 다운로드/업로드 속도 |
| [`server-monitor`](./server-monitor/) | 서버 · NAS 모니터링 (`v2.0.0`) | 200px (4칸) | `POST /api/widgets/homeserver` + 선택 HA 센서 |
| [`power-usage`](./power-usage/) | 실시간 전력 · 전기요금 체크 | 150px (3칸) | Home Assistant 전력 센서 + 선택 푸시(`power`) |
| [`bot-briefing`](./bot-briefing/) | 오늘의 브리핑 | 150px (3칸) | `POST /api/widgets/briefing` |
| [`chibi-duty`](./chibi-duty/) | 오늘의 당번 치비 학생 | 100px (2칸) | 런처 기본 상태 + 선택 푸시(`duty`) |
| [`monthly-budget`](./monthly-budget/) | 이번 달 지출 예산 | 200px (4칸) | `POST /api/widgets/budget` |
| [`shop-sales`](./shop-sales/) | 스토어 판매 현황 | 200px (4칸) | `POST /api/widgets/sales` |
