# 이번 달 지출 예산 (`monthly-budget`)

월간 지출 예산 진행률 게이지, 날짜 대비 지출 페이스, 일 권장 사용액, 카테고리/카드별 소계, 할부 금액을 한눈에 표시합니다.

## 데이터 푸시 예시 (`POST /api/widgets/budget`)
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/budget \
  -H "Content-Type: application/json" \
  -d '{
    "budgetWon": 500000,
    "spentWon": 215000,
    "installmentWon": 45000,
    "categories": [
      { "name": "식비", "amount": 120000 },
      { "name": "교통", "amount": 45000 },
      { "name": "생활", "amount": 50000 }
    ]
  }'
```

## 슬롯 `props` 옵션
```json
{
  "widgetKey": "budget",
  "title": "이번 달 지출 예산",
  "budgetWon": 500000
}
```
