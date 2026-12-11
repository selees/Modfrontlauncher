# 홈서버 · NAS 모니터링 (`homeserver-monitor`)

리눅스 홈서버 / NAS(OMV, Synology, Proxmox 등)의 CPU·RAM 사용률, CPU 온도, 최대 3개 디스크 용량, 가동 시간(Uptime), 실행 중인 주요 서비스 상태를 한눈에 모니터링하는 카드팩입니다.

## 1. 파일 구성
- `manifest.json`: 카드 ID(`homeserver-monitor`), 기본 높이(`188px`), 기본 `widgetKey: "homeserver"`
- `index.html`: CPU/RAM 게이지, 최대 3디스크 멀티바, 서비스 상태 배지(최대 6개) UI
- `README.md`: 구성 및 연동 가이드 (이 문서)

## 2. 스튜디오 슬롯 `props` 설정
```json
{
  "widgetKey": "homeserver",
  "diskUsageEntity": "sensor.server_disk_usage",
  "diskFreeEntity": "sensor.server_disk_free"
}
```
- `widgetKey`: 푸시 API 키 (기본 `"homeserver"`)
- `diskUsageEntity` / `diskFreeEntity`: (선택) 푸시 데이터가 없을 때 Home Assistant 센서에서 대체 표시할 디스크 사용률(%)·여유 공간 엔티티 ID

## 3. 데이터 연동 방법 (`POST /api/widgets/homeserver`)
홈서버/NAS에서 `systemd` 타이머나 크론잡(예: 3~10초 간격)으로 아래 JSON을 푸시하면 실시간으로 표시됩니다.

### JSON 스키마
| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `host` | String | 상단 호스트 배지 이름 (예: `"NAS · OMV"`) |
| `cpuPct` | Number | CPU 사용률 (`0~100`) |
| `cpuTempC` | Number | CPU 온도 (`°C`, 선택) |
| `loadAvg` | String | `cpuTempC` 대신 표시할 Load Average (선택) |
| `ramPct` | Number | RAM 사용률 (`0~100`) |
| `ramUsedGb` / `ramTotalGb` | Number | RAM 사용량/전체 GB (선택) |
| `uptime` | String | 가동 시간 표시 문자열 (예: `"up 14d 3h"`) |
| `disks` | Array (최대 3개) | `{ "name": "md0", "label": "RAID5", "pct": 62, "freeText": "여유 2.1 TiB" }` |
| `services` | Array (최대 6개) | `{ "name": "docker", "up": true }` |

### `curl` 예시
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/homeserver \
  -H "Content-Type: application/json" \
  -d '{
    "host": "Home NAS",
    "cpuPct": 18,
    "cpuTempC": 44,
    "ramPct": 52,
    "ramUsedGb": 8.3,
    "ramTotalGb": 16,
    "uptime": "up 12d 4h",
    "disks": [
      { "name": "md0", "label": "RAID5 데이터", "pct": 62, "freeText": "여유 2.1 TiB" },
      { "name": "md1", "label": "RAID1 백업",   "pct": 48, "freeText": "여유 420 GiB" },
      { "name": "SSD", "label": "시스템",       "pct": 35, "freeText": "여유 150 GiB" }
    ],
    "services": [
      { "name": "HA",     "up": true },
      { "name": "docker", "up": true },
      { "name": "samba",  "up": true },
      { "name": "plex",   "up": true }
    ]
  }'
```

## 4. 설치 방법
1. 웹 스튜디오(`http://<DEVICE_IP>:8080/studio`) → **카드팩 업로드 (.zip)** 탭에 `homeserver-monitor.zip`을 업로드합니다.
2. 원하는 페이지에 **홈서버 · NAS 모니터링** 카드를 추가합니다.
