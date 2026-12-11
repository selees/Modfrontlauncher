# 주요 코인 시세 (`crypto-ticker`)

Upbit 공개 API(`api.upbit.com/v1/ticker`)를 카드 내부에서 직접 조회해 실시간 원화(KRW) 시세와 24시간 등락률을 표시하는 카드팩입니다. **별도의 API 키나 외부 서버가 필요 없습니다.**

## 1. 파일 구성
- `manifest.json`: 카드 ID(`crypto-ticker`), 기본 높이(`96px`), 기본 종목(`KRW-BTC,KRW-ETH,KRW-SOL`)
- `index.html`: Upbit 시세 폴링(15초 간격) 및 등락률 UI
- `README.md`: 구성 및 연동 가이드 (이 문서)

## 2. 스튜디오 슬롯 `props` 설정
웹 스튜디오에서 `markets` 프로퍼티를 수정해 원하는 업비트 원화 마켓 종목(최대 3개 권장)으로 바꿀 수 있습니다.
```json
{
  "markets": "KRW-BTC,KRW-ETH,KRW-SOL"
}
```
예시 종목 코드: `KRW-BTC`, `KRW-ETH`, `KRW-SOL`, `KRW-XRP`, `KRW-DOGE`, `KRW-ADA`

## 3. 등락 색상 연동
런처의 금융 색상 설정(`state.finance.colorStyle`)을 자동으로 따릅니다.
- `KOREA`: 상승 빨강 / 하락 파랑
- `GLOBAL`: 상승 초록 / 하락 빨강

## 4. 설치 방법
1. 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`) → **카드팩 업로드 (.zip)** 탭에 `crypto-ticker.zip`을 업로드합니다.
2. 원하는 페이지에 **주요 코인 시세** 카드를 추가합니다. (기기가 인터넷에 연결되어 있으면 즉시 시세가 표시됩니다.)
