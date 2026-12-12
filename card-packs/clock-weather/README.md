# 시계 · 날씨 · 미세먼지 (`clock-weather`)

> **시스템 내장 카드**: ModFrontLauncher APK에 기본 내장되어 부팅 시 자동 설치됩니다. 삭제할 수 없으며, 웹 스튜디오에서 코드/스타일을 편집하고 언제든 기본값으로 되돌릴 수 있습니다.

## 주요 표시 항목
- 대형 디지털 시계 및 날짜 표시
- 현재 기온 · 최저/최고 기온 · 날씨 상태 아이콘
- 미세먼지(PM10) · 초미세먼지(PM2.5) 수치 및 등급 표시

## 설정 방법
런처 설정의 **카드팩 설정** 탭 또는 웹 스튜디오의 **카드팩 · 기능별 설정** 탭에서 아래 항목을 설정할 수 있습니다.
- `weatherMode`: 국내 기상청 모델(무료) / Google Maps / 공공데이터포털 / Home Assistant
- `regionName`, `airKoreaStation`
- `haWeatherEntity`, `haPm10Entity`, `haPm25Entity` (HA 모드 사용 시)
