# 상단 네트워크바 (`network-bar`)

> **시스템 내장 카드**: ModFrontLauncher APK에 기본 내장되어 부팅 시 자동 설치됩니다. 삭제할 수 없으며, 웹 스튜디오에서 코드/스타일을 편집하고 언제든 기본값으로 되돌릴 수 있습니다.

## 주요 표시 항목
- 연결된 Wi-Fi SSID
- 공유기 표시명 (`routerLabel`)
- 실시간 다운로드 / 업로드 속도 (Home Assistant 센서 연동)

## 설정 방법
웹 스튜디오의 **카드팩 · 기능별 설정** 탭 또는 슬롯 `props`에서 설정합니다.
- `routerLabel`: 공유기 표시 이름 (예: `RT-AX57`)
- `routerDownloadEntity`: 다운로드 속도 HA 센서 엔티티
- `routerUploadEntity`: 업로드 속도 HA 센서 엔티티
- 슬롯 `props`: `{ "routerLabel": "", "showWifi": true, "showSpeed": true }`
