# 오늘의 브리핑 (`bot-briefing`)

여러 봇이나 자동화 스크립트가 중요 알림·일정·요약을 최대 3줄로 올려주는 카드팩입니다. 각 줄마다 캐릭터 아바타와 중요도(`info` / `warn`) 배지를 표시합니다.

## 1. 파일 구성
- `manifest.json`: 카드 ID(`bot-briefing`), 기본 높이(`166px`), 기본 `widgetKey: "briefing"`
- `index.html`: 카드 UI 및 `FrontCard.onState` 렌더링 스크립트
- `README.md`: 구성 및 연동 가이드 (이 문서)

## 2. 스튜디오 슬롯 `props` 설정
웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)에서 카드를 배치한 뒤 슬롯 `props`로 위젯 키를 변경할 수 있습니다.
```json
{
  "widgetKey": "briefing"
}
```

## 3. 데이터 연동 방법 (`POST /api/widgets/briefing`)
내부망의 서버, 크론잡, Home Assistant, 봇 등에서 아래 JSON 형식으로 `POST` 요청을 보내면 디스크에 영구 저장되고 즉시 화면에 반영됩니다. (12시간 이상 갱신이 없으면 `갱신 오래됨` 배지가 표시됩니다.)

### JSON 스키마
| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `items` | Array (최대 3개) | 브리핑 항목 목록 |
| `items[].character` | String | 캐릭터 키 (`rio`, `himari`, `hibiki`, `yuzu`, `yuuka`, `hare`, `momoi`, `noa`, `ayane`, `mika`) |
| `items[].level` | String | `"info"` (일반) 또는 `"warn"` (주의 강조) |
| `items[].text` | String | 표시할 브리핑 문구 |
| `updatedAt` | String (ISO 8601) | 선택 — 생략 시 서버 수신 시각(`receivedAt`) 자동 사용 |

### `curl` 예시
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/briefing \
  -H "Content-Type: application/json" \
  -d '{
    "items": [
      { "character": "hare", "level": "warn", "text": "오후 3시 정기 회의 예정" },
      { "character": "rio",  "level": "info", "text": "택배 1건 배송 완료" },
      { "character": "yuuka","level": "info", "text": "오늘 강수 확률 10%, 우산 불필요" }
    ]
  }'
```

## 4. 설치 방법
1. 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`) → **카드팩 업로드 (.zip)** 탭에 `bot-briefing.zip`을 드래그&드롭합니다.
2. 원하는 페이지에 **오늘의 브리핑 (그록봇)** 카드를 추가합니다.
