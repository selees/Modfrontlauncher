# 그록봇 상태 카드팩 (`grokbot-status`)

APK 재빌드 없이 스튜디오에서 바로 편집·배포할 수 있는 **그록봇 치비 아바타 상태 카드팩**입니다.

## 주요 기능
- 10종 치비 아바타 + 기본 그록봇 오브 5종 + 상태별 프로시저럴 SVG 모션
- 다중 봇 동시 작업 자동 분할 스케일링 및 최근 활동 1시간 유지
- 완료/최근 봇 카드 터치 시 읽음 처리 (`POST /api/grokbot/read`)
- 백그라운드 LED 자동 연동 (`POST /api/widgets/front_led_cmd`, 목표 색·패턴이 바뀔 때만 조용히 전송)

## 스튜디오 슬롯 `props` 설정
```json
{
  "ledSync": true,
  "recentMinutes": 60
}
```
- `ledSync`: 백그라운드 LED 연동 여부 (`true` / `false`)
- `recentMinutes`: 작업 완료 후 카드에 유지할 최근 활동 시간(분, 기본 60분)
