# 전기차 배터리 (`ev-vehicle`)

Home Assistant와 연동된 전기차의 배터리 잔량(%), 주행가능거리(km), 충전 상태, 목표 충전량, 충전 남은 시간을 표시합니다.

## 주요 기능
- 충전 중 실시간 애니메이션 및 목표 충전량 게이지 표시
- 차량 이름 커스텀 지정 (슬롯 `props.name` 또는 카드팩 설정 `ev6Name`)
- 커스텀 차량 이미지 URL 지원 (`props.imageUrl` 또는 런처 설정 업로드 이미지)

## 설정 방법
웹 스튜디오의 **카드팩 · 기능별 설정** 탭에서 아래 항목을 지정합니다.
- `ev6Name`: 차량 기본 표시명 (기본값: `전기차`)
- `ev6BatteryEntity`: 배터리 잔량(%) 엔티티
- `ev6RangeEntity`: 주행가능거리(km) 엔티티
- `ev6ChargingEntity`: 충전 상태 엔티티
- `ev6TargetSocEntity`: 목표 충전량(%) 엔티티
- `ev6RemainTimeEntity`: 충전 남은 시간 엔티티
