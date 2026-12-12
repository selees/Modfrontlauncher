# 실내 온습도 (`room-climate`)

Home Assistant의 실내 온도·습도 센서를 연동해 현재 실내 온습도와 쾌적도 상태를 한 줄 스트립 카드로 표시합니다.

## 설정 방법
웹 스튜디오의 **카드팩 · 기능별 설정** 탭(또는 런처 설정 → 카드팩 설정)에서 엔티티를 지정합니다.
- `roomTempEntity`: 실내 온도 센서 엔티티 (`sensor.*`)
- `roomHumidityEntity`: 실내 습도 센서 엔티티 (`sensor.*`)
