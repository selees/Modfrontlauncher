# 그록봇 상태 카드팩 (`grokbot-status`)

APK 재빌드 없이 스튜디오에서 바로 편집·배포할 수 있는 **그록봇 치비 아바타 상태 카드팩 (`v2.0.0`)**입니다.

## 주요 기능
- **카드팩 내장 상시 WebSocket 실시간 수신 (`grok-realtime.js`)**: 런처의 범용 WS 브리지(`/api/bridge/ws`)와 범용 웹 인증(`/api/bridge/auth/grok`)을 통해 `wss://grok.com/ws/bot/`에 상시 연결하여 이벤트를 실시간 수신합니다. (구버전 APK에서는 SSE 폴백 + 로컬 완료 보정 자동 작동)
- **완료(`done`) 누락 방지**: 작업 중 상태에서 `hasUnread` 없이 바로 `idle`로 전환되거나 짧은 작업이 즉시 끝난 경우에도 완료 상태를 10초간 유지해 효과음·표정·초록 LED를 보장합니다.
- 10종 절차적 SVG 치비 아바타 + 기본 그록봇 오브 5종 + 상태별 모션/표정
- 다중 봇 동시 작업 자동 분할 스케일링 및 최근 활동 1시간 유지
- 완료/최근 봇 카드 터치 시 읽음 처리 (`POST /api/grokbot/read`)
- 백그라운드 LED 자동 연동 (`POST /api/widgets/front_led_cmd`, 목표 색·패턴이 바뀔 때만 조용히 전송)

## 스튜디오 슬롯 `props` 설정
```json
{
  "ledSync": true,
  "recentMinutes": 60,
  "bridgeMode": "auto"
}
```
- `ledSync`: 백그라운드 LED 연동 여부 (`true` / `false`)
- `recentMinutes`: 작업 완료 후 카드에 유지할 최근 활동 시간(분, 기본 60분)
- `bridgeMode`: WS 브리지 동작 모드 (`"auto"` 대시보드에서만 실시간 WS·스튜디오 미리보기는 SSE / `"client"` 항상 WS / `"passive"` SSE 전용)