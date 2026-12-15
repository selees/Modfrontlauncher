# NFC 브리지 카드팩 (`nfc-bridge`)

기기의 내장 NFC 리더에서 읽은 **카드 UID 이벤트**를 같은 네트워크(LAN 또는 Tailscale)의 Windows PC 리스너로 전달하는 선택 설치 카드팩입니다.

## 주요 기능
- 대시보드에서는 NFC 리더 및 PC 리스너 연결 상태만 깔끔하게 표시
- 카드 터치 시 카드팩 내장 상세 모달(`detail.html`)에서 활성화·PC IP·포트·공유 토큰 설정, 연결 테스트, 최근 태그 기록을 바로 확인
- PC 주소를 비워두면 **LAN UDP 자동 검색(포트 `17866`)**으로 Windows PC 리스너를 자동 탐지
- 연속 태그 중복 방지(디바운스), UID 마스킹, 전송 성공 시 기기 부저·LED 피드백 지원

## PC 측 리스너 실행
저장소의 [`tools/front-pc-companion/`](../../tools/front-pc-companion/)를 Windows PC에서 실행한 뒤, 로컬 웹 UI(`http://127.0.0.1:17867/`)에 표시된 **공유 토큰(`X-Front-Token`)**을 이 카드팩 설정에 입력하면 바로 연동됩니다.

> 결제 카드 번호(PAN), PIN, 거래 정보는 일절 수집하거나 전송하지 않으며, 식별용 카드 UID만 처리합니다.