# 커스텀 카드팩 모음 (`card-pack-samples`)

웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)의 **`카드팩 업로드 (.zip)`** 탭에 그대로 드래그&드롭해서 바로 설치할 수 있는 카드팩 `.zip` 모음(17종)입니다.

모든 `.zip` 파일에는 `manifest.json`, `index.html`과 함께 **카드별 구성·연동 가이드(`README.md`)**가 포함되어 있습니다.

> **APK 기본 포함 안내 (`v1.0.3`)**: `clock-weather`(시스템 기본) 외 6종(`room-climate`, `ev-vehicle`, `spotify-player`, `market-stocks`, `exchange-rate`, `crypto-ticker`)은 APK 첫 설치 시 자동 배치됩니다. 삭제 후 재설치하거나 개별 업데이트할 때도 아래 `.zip`을 사용할 수 있습니다.

## APK 기본 포함 카드팩 (6종, `clock-weather` 제외)

| 파일명 | 카드 이름 | 연동 방식 | 설명 |
| --- | --- | --- | --- |
| `room-climate.zip` | 실내 온습도 | Home Assistant 센서 | 실내 온도 · 습도 및 쾌적도 스트립 (1칸 50px) |
| `ev-vehicle.zip` | 전기차 배터리 | Home Assistant 센서 | 배터리 잔량 · 주행가능거리 · 충전상태 · 목표충전량 · 커스텀 차량 이미지 |
| `spotify-player.zip` | Spotify 플레이어 | Spotify OAuth / HA `media_player` | 앨범 아트 · 긴 제목 자동 스크롤 · 와이드 컨트롤러 바 |
| `market-stocks.zip` | 주요 주식 · 지수 | Naver Finance 공개 시세 | 국내/미국 지수 · 종목 · ETF 시세 (카드별 `symbols` 변수 & 별칭 지원) |
| `exchange-rate.zip` | 주요 환율 | Naver Finance 공개 시세 | USD · JPY · EUR · CNY 등 실시간 하나은행 고시 환율 |
| `crypto-ticker.zip` | 주요 코인 시세 | Upbit 공개 API (키 불필요) | BTC · ETH · SOL 등 원화 시세 및 24시간 등락률 |

## 선택 설치 카드팩 (11종)

| 파일명 | 카드 이름 | 데이터 연동 방식 | 설명 |
| --- | --- | --- | --- |
| `card-usage.zip` | 카드별 사용 현황 (`v1.1.0`) | `POST /api/widgets/card_usage` (`budget` 폴백) | 카드별 한도 대비 할부(주황 스트라이프·비중%) + 일시불 스택 바 · 한도 설정 모달 |
| `printer-3d.zip` | 3D 프린터 (`v2.1.0`) | Home Assistant 센서/카메라 | 출력 진행률 · 노즐/베드 온도 · 소비전력 · 카드팩 내장 카메라/조명 모달 |
| `grokbot-status.zip` | 그록봇 상태 (`v2.0.0`) | 범용 WS 브리지 + 웹 인증 / 푸시 | 카드팩 내장 실시간 WS 수신 · 멀티 봇 치비 아바타 · 효과음 · LED 연동 |
| `nfc-bridge.zip` | NFC 브리지 (`v1.1.0`) | 기기 NFC 리더 → PC 리스너 | NFC·PC 연결 상태 표시 및 터치 시 설정·테스트·태그 기록 모달 열기 |
| `network-bar.zip` | 상단 네트워크바 | 런처 기본 상태 + HA 속도 센서 | Wi-Fi SSID · 공유기 표시명 · 다운로드/업로드 속도 |
| `server-monitor.zip` | 서버 · NAS 모니터링 (`v2.0.0`) | `POST /api/widgets/homeserver` + 선택 HA | CPU·RAM·온도·최대 3개 디스크·가동시간·서비스 상태 |
| `power-usage.zip` | 실시간 전력 · 전기요금 체크 | Home Assistant 센서 + 선택 푸시(`power`) | 스마트플러그 소비전력(W) 합계 및 누진제 예상 전기요금 |
| `bot-briefing.zip` | 오늘의 브리핑 | `POST /api/widgets/briefing` | 봇·자동화 스크립트 핵심 알림 최대 3줄 + 캐릭터 아바타 |
| `chibi-duty.zip` | 오늘의 당번 치비 학생 | 런처 기본 상태 + 선택 푸시(`duty`) | 날씨·온습도·충전·프린터 상태에 맞춘 치비 대사 (터치 교대) |
| `monthly-budget.zip` | 이번 달 지출 예산 | `POST /api/widgets/budget` | 월간 지출 예산 진행률 · 페이스 · 카테고리별 집계 |
| `shop-sales.zip` | 스토어 판매 현황 | `POST /api/widgets/sales` | 온라인 스토어 주문수 · 매출 · 원화 환산 · 최근 주문 요약 |

## 빠른 설치 방법

### 1. 웹 스튜디오에서 설치 (권장)
1. 브라우저에서 `http://<DEVICE_IP>:8080/studio` 접속
2. **`카드팩 업로드 (.zip)`** 탭 열기
3. 원하는 `.zip` 파일을 드래그&드롭하여 업로드
4. 페이지 편집 탭에서 카드 추가 후, 필요 시 **`카드팩 기능 설정`** 탭 또는 슬롯 `props`에서 환경에 맞게 설정

### 2. CLI(`curl`)로 설치
```bash
curl -X POST -F "file=@card-pack-samples/printer-3d.zip" http://<DEVICE_IP>:8080/api/cards/upload
```

카드팩 직접 개발 및 오디오 · 저장소 SDK 사용법은 루트의 [CARD_PACK_GUIDE.md](../CARD_PACK_GUIDE.md)를 참고하세요.
