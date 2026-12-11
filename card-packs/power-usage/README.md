# 실시간 전력 · 전기요금 체크 (`power-usage`)

Home Assistant에 연결된 스마트플러그·가전 전력 센서(W)들을 자동 합산해 총 소비전력, 부하 단계(여유/보통/고부하), 기기별 실시간 소비전력(상위 6개), 한국전력 주택용 누진제 기준 월 예상 전기요금을 표시하는 카드팩입니다.

## 1. 파일 구성
- `manifest.json`: 카드 ID(`power-usage`), 기본 높이(`162px`), 기본 `devices` 엔티티 목록
- `index.html`: Home Assistant 센서 합산, 누진제 계산, 부하 게이지 UI
- `README.md`: 구성 및 연동 가이드 (이 문서)

## 2. 스튜디오 슬롯 `props` 설정 (필수)
설치 후 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`)에서 이 카드의 **슬롯 `props`**를 열어 본인 Home Assistant의 실제 스마트플러그 엔티티 ID로 수정해 주세요.

```json
{
  "widgetKey": "power",
  "maxWatt": 2000,
  "voltageEntity": "sensor.smart_plug_voltage",
  "devices": [
    { "name": "메인 PC",    "entityId": "sensor.pc_power" },
    { "name": "냉장고",     "entityId": "sensor.fridge_power" },
    { "name": "김치냉장고", "entityId": "sensor.kimchi_fridge_power" },
    { "name": "3D프린터",   "entityId": "sensor.printer_power" },
    { "name": "에어컨",     "entityId": "sensor.ac_power" },
    { "name": "거실 TV",    "entityId": "sensor.tv_power" }
  ]
}
```
- `maxWatt`: 부하 게이지 100% 기준 와트(W)
- `voltageEntity`: 우측 상단에 표시할 전압(V) 센서 엔티티 (선택)
- `devices`: 실시간 소비전력(W)을 합산할 HA 센서 목록 (최대 6개 표시, 소비전력 높은 순 정렬)

## 3. 외부 월간 누적 전력(kWh) 푸시 연동 (선택)
스마트 미터나 월간 누적 kWh 데이터를 별도로 계산하고 있다면 `POST /api/widgets/power`로 보내 정확한 월 예상 요금을 표시할 수 있습니다. (보내지 않으면 현재 실시간 부하 기준으로 자동 환산됩니다.)

```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/power \
  -H "Content-Type: application/json" \
  -d '{
    "monthKwh": 285.4
  }'
```
*(선택 필드: `totalWatt`, `monthKwh`, `estimatedWon`)*

## 4. 설치 방법
1. 런처 설정에서 Home Assistant 주소와 장기 액세스 토큰을 먼저 연동합니다.
2. 웹 스튜디오 → **카드팩 업로드 (.zip)** 탭에 `power-usage.zip`을 업로드합니다.
3. 페이지에 카드를 추가한 뒤 슬롯 `props`에서 `devices` 엔티티 ID를 본인 환경에 맞게 수정합니다.
