# ModFront NFC PC 리스너 (`front-pc-companion`)

ModFrontLauncher 기기의 **NFC 브리지(`nfc-bridge`) 카드팩**에서 전송하는 카드 UID 이벤트를 Windows PC에서 수신해, 등록된 작업(앱 실행·URL 열기·단축키·Windows 테마/배경화면 전환 등)을 실행하는 경량 리스너입니다.

## 주요 기능
- **시스템 트레이 상주 + 로컬 웹 관리 UI (`http://127.0.0.1:17867/`)**: 카드 등록, 동작 편집, 실시간 태그 이벤트 로그, Windows 시작 프로그램 등록을 브라우저에서 바로 관리
- **LAN 자동 검색 (UDP `17866`) + Tailscale 지원**: 같은 공유기 내에서는 기기가 PC IP를 자동 탐색하며, 외부망/Tailscale 환경에서는 PC IP를 직접 지정해 연동 가능
- **보안 기본값**: 최초 실행 시 랜덤 공유 토큰(`X-Front-Token`)을 자동 생성하고, 기본적으로 사설망(LAN/Tailscale) 요청만 허용 (결제 카드 정보·PIN·거래 데이터 미수집)

## 실행 방법

### 1. 트레이 모드로 실행 (권장)
```powershell
powershell -ExecutionPolicy Bypass -File .\start-companion.ps1 -OpenUi
```

### 2. 포그라운드 터미널 실행
```powershell
python .\front_pc_companion.py
```

### 3. CLI 카드 등록 / 시뮬레이션
```powershell
python .\front_pc_companion.py --register 04AABBCC --name 책상 --theme dark --wallpaper C:\path\wall.jpg
python .\front_pc_companion.py --simulate 04AABBCC
```

## 연결 및 방화벽 안내
1. 실행 후 `http://127.0.0.1:17867/`에서 표시되는 **공유 토큰**을 ModFrontLauncher의 **`NFC 브리지` 카드팩 설정**에 입력합니다.
2. Windows 방화벽에서 Python(또는 빌드한 `ModFrontNfcListener.exe`)의 개인 네트워크 인바운드(TCP `17865`, UDP `17866`)를 허용해야 기기 요청이 수신됩니다.
3. 설정 파일(`config.json`)과 로그 파일은 실행 시 같은 폴더에 자동 생성되며, 저장소에는 예시 파일(`config.example.json`)만 포함됩니다.