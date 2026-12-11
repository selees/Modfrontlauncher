# 커스텀 카드팩 샘플 모음 (`card-pack-samples`)

웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)의 **`카드팩 업로드 (.zip)`** 탭에 그대로 드래그&드롭해서 바로 설치할 수 있는 샘플 카드팩 `.zip` 모음입니다.

각 `.zip` 파일 안에는 `manifest.json`, `index.html`과 함께 **카드별 구성·연동 가이드(`README.md`)**가 포함되어 있습니다.

| 파일명 | 카드 이름 | 데이터 연동 방식 | 설명 |
| --- | --- | --- | --- |
| `bot-briefing.zip` | 오늘의 브리핑 | `POST /api/widgets/briefing` | 봇·자동화 스크립트 핵심 알림 최대 3줄 + 캐릭터 아바타 |
| `chibi-duty.zip` | 오늘의 당번 치비 학생 | 런처 기본 상태 + 선택 푸시(`duty`) | 날씨·온습도·충전·프린터 상태에 맞춘 치비 대사 (터치 교대) |
| `crypto-ticker.zip` | 주요 코인 시세 | Upbit 공개 API (키 불필요) | BTC · ETH · SOL 등 원화 시세 및 24시간 등락률 |
| `homeserver-monitor.zip` | 홈서버 · NAS 모니터링 | `POST /api/widgets/homeserver` | CPU·RAM·온도·최대 3개 디스크·가동시간·서비스 상태 |
| `power-usage.zip` | 실시간 전력 · 전기요금 체크 | Home Assistant 센서 + 선택 푸시(`power`) | 스마트플러그 소비전력(W) 합계 및 누진제 예상 전기요금 |

## 빠른 설치 방법

### 1. 웹 스튜디오에서 설치 (권장)
1. 브라우저에서 `http://<DEVICE_IP>:8080/studio` 접속
2. **`카드팩 업로드 (.zip)`** 탭 열기
3. 원하는 `.zip` 파일을 드래그&드롭하여 업로드
4. 페이지 편집 탭에서 카드 추가 후, 필요 시 슬롯 `props` 수정

### 2. CLI(`curl`)로 설치
```bash
curl -X POST -F "file=@card-pack-samples/crypto-ticker.zip" http://<DEVICE_IP>:8080/api/cards/upload
```

카드팩 직접 개발 및 오디오 SDK 사용법은 루트의 [CARD_PACK_GUIDE.md](../CARD_PACK_GUIDE.md)를 참고하세요.
