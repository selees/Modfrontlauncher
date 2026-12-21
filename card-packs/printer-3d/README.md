# 3D 프린터 (`printer-3d` v2.1.0)

Home Assistant에 연동된 3D 프린터의 상태, 출력 진행률(%), 소비전력(W), 노즐·베드 온도를 표시합니다. 카드를 탭하면 카드팩 내장 상세 모달(`detail.html`)로 실시간 카메라(WebRTC / go2rtc / MJPEG / 스냅샷)와 조명 제어가 열립니다.

## 주요 기능
- 프린터 이름 커스텀 지정 (슬롯 `props.name` 우선, 비어 있으면 카드팩 설정 `printerName`)
- 커스텀 프린터 이미지 URL 지원 (`props.imageUrl`)
- 노즐/베드 온도, 출력 진행률, 소비전력(W), 작업명 및 남은 시간 표시

## 설정 방법
웹 스튜디오의 **카드팩 · 기능별 설정** 탭에서 HA 센서 및 카메라 엔티티를 설정합니다.
- `printerName`: 프린터 기본 표시명 (기본값: `3D 프린터`)
- `printerStatusEntity`, `printerProgressEntity`, `printerRemainTimeEntity`, `printerTaskNameEntity`
- `printerNozzleTempEntity`, `printerBedTempEntity`, `printerPowerEntity`
- `printerCameraEntity`, `printerCameraMode` (`AUTO` / `HA_WEBRTC` / `WEB_URL` / `HA_SNAPSHOT`), `printerCameraStreamUrl`, `printerLightEntity`
