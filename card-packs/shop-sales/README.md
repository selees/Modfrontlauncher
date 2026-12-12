# 스토어 판매 현황 (`shop-sales`)

온라인 스토어(BOOTH · 스마트스토어 · Etsy 등)의 월 주문 수, 매출, 원화 환산 금액, 최근 주문 최대 3건, 미확인 메시지를 표시합니다.

## 데이터 푸시 예시 (`POST /api/widgets/sales`)
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/sales \
  -H "Content-Type: application/json" \
  -d '{
    "shopName": "내 스토어",
    "monthOrders": 28,
    "monthRevenue": 42000,
    "currency": "JPY",
    "unreadMessages": 1,
    "recentOrders": [
      { "title": "디지털 에셋 A", "amount": 1500, "time": "10분 전" }
    ]
  }'
```

## 슬롯 `props` 옵션
```json
{
  "widgetKey": "sales",
  "shopName": "내 스토어",
  "currency": "JPY",
  "showKrw": true
}
```
