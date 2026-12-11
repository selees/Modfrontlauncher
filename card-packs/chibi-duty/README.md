# 오늘의 당번 치비 학생 (`chibi-duty`)

매일 자동으로 바뀌는 치비 당번 캐릭터가 현재 시각·날씨·실내 온습도·전기차 충전·3D 프린터 상태에 맞춰 한마디를 건네는 인터랙티브 카드팩입니다. 카드를 터치하면 즉시 다른 당번으로 교대할 수 있습니다.

## 1. 파일 구성
- `manifest.json`: 카드 ID(`chibi-duty`), 기본 높이(`100px`), 기본 `widgetKey: "duty"`
- `index.html`: SVG 치비 아바타, 상태 기반 대사 생성기, 터치 당번 교대 로직
- `README.md`: 구성 및 연동 가이드 (이 문서)

## 2. 동작 방식
- **자동 모드 (별도 서버 불필요)**: 런처가 기본 제공하는 `state.weather`, `state.roomTempText`, `state.ev6IsCharging`, `state.printer.isPrinting` 등을 읽어 상황에 맞는 멘트를 자동 생성합니다.
- **외부 커스텀 멘트 덮어쓰기 (선택)**: `POST /api/widgets/duty`로 원하는 캐릭터와 대사를 직접 보낼 수도 있습니다.

## 3. 스튜디오 슬롯 `props` 설정
```json
{
  "widgetKey": "duty"
}
```

## 4. 외부 대사 지정 예시 (선택)
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/duty \
  -H "Content-Type: application/json" \
  -d '{
    "character": "rio",
    "message": "오늘 할 일을 모두 점검해 두었습니다. 좋은 하루 되세요."
  }'
```
지원 캐릭터 키: `rio`, `himari`, `hibiki`, `yuzu`, `yuuka`, `hare`, `momoi`, `noa`, `ayane`, `mika`

## 5. 설치 방법
1. 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`) → **카드팩 업로드 (.zip)** 탭에 `chibi-duty.zip`을 업로드합니다.
2. 원하는 페이지에 **오늘의 당번 치비 학생** 카드를 추가합니다.
