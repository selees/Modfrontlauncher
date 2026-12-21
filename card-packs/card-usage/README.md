# 카드별 사용 현황 (`card-usage`)

카드마다 설정한 **사용한도** 대비 **할부(앞쪽 주황색 + 총 사용액 대비 비중 %)**와 **일시불(하늘색 → 100% 빨간색 그라데이션)**을 한눈에 보여주는 ModFrontLauncher 카드팩입니다.

## 주요 기능

- **카드별 듀얼 스택 바**:
  - **앞쪽(좌측) 주황색 스트라이프**: 해당 카드의 할부 사용액 (텍스트에 `할부 금액(점유율%)` 함께 표시)
  - **뒤쪽(우측) 하늘색 → 빨간색 바**: 일시불 사용액 (카드 사용률이 0%에서 100%에 가까워질수록 하늘색에서 빨간색으로 연속 변화)
- **상단 요약 스트립**: 전체 카드 합계 / 전체 한도, 할부 합계(비중 %), 일시불 합계 표시 (스튜디오 설정에서 켜고 끄기 가능)
- **상세 모달 (`detail.html`)**: 대시보드에서 카드를 터치하면 카드별 잔여/초과 한도 확인, **카드별 한도 직접 지정(서버 영구 저장)**, 샘플 테스트 데이터 전송이 가능합니다.
- **기존 `budget` 위젯 자동 폴백**: `card_usage` 데이터가 아직 없을 때는 기존 `POST /api/widgets/budget`의 `byCard` 데이터를 자동으로 읽어 표시합니다.

## 설치 방법

1. [`card-pack-samples/card-usage.zip`](../../card-pack-samples/card-usage.zip)을 웹 스튜디오(`/studio`)의 **카드팩 업로드**에서 업로드합니다.
2. 원하는 대시보드 페이지에 **`카드별 사용 현황`** 카드를 추가합니다.

## 데이터 전송 API (`POST /api/widgets/card_usage`)

```json
{
  "month": "2026-12",
  "updatedAt": "2026-12-18T12:00:00+09:00",
  "cards": [
    { "name": "현대카드", "limitWon": 1000000, "spentWon": 364257, "installmentWon": 280000 },
    { "name": "토스뱅크", "limitWon": 500000,  "spentWon": 188322, "installmentWon": 0 },
    { "name": "KB국민",   "limitWon": 600000,  "spentWon": 95550,  "installmentWon": 103208 },
    { "name": "신한카드", "limitWon": 500000,  "spentWon": 320000, "installmentWon": 210000 }
  ]
}
```

### 필드 설명

| 필드 | 필수 | 설명 |
| --- | --- | --- |
| `month` | 선택 | 기준 월 (`YYYY-MM`, 예: `2026-12`) |
| `updatedAt` | 선택 | 갱신 시각 (ISO 8601 문자열, 12시간 경과 시 `오래됨` 배지 표시) |
| `spentIncludesInstallment` | 선택 | `true`면 `spentWon` 안에 `installmentWon`이 이미 포함된 것으로 간주해 일시불을 자동 분리 (기본 `false`) |
| `cards[].name` | 필수 | 카드 이름 (`byCard` 배열 키도 호환) |
| `cards[].limitWon` | 선택 | 카드별 사용한도(원). 미지정 시 상세 모달에서 저장한 한도 또는 기본 한도(`defaultLimitWon`) 사용 |
| `cards[].spentWon` | 필수 | 일시불 사용금액(원) (`lumpSumWon` / `won` / `usedWon` 별칭 지원) |
| `cards[].installmentWon` | 선택 | 할부 사용금액(원) (`instWon` 별칭 지원, 기본 `0`) |
