# 서버 · NAS 모니터링 (`server-monitor` v2.0.0)

> 기존 `homeserver-monitor` v1.0.0이 `server-monitor` v2.0.0으로 통합되었습니다. 동일한 위젯 키(`homeserver`)를 그대로 호환합니다.

리눅스 홈서버 / NAS(OMV, Synology, Proxmox 등)의 CPU · RAM 사용률, CPU 온도, 최대 3개 디스크 용량, 가동 시간(Uptime), 실행 중인 주요 서비스 상태(최대 6개)를 모니터링합니다.

## 데이터 푸시 예시 (`POST /api/widgets/homeserver`)
```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/homeserver \
  -H "Content-Type: application/json" \
  -d '{
    "host": "Home NAS",
    "online": true,
    "cpuPct": 18,
    "ramPct": 46,
    "tempC": 41,
    "uptime": "14d 6h",
    "disks": [
      { "name": "NVMe", "usedPct": 52, "freeText": "480GB free" },
      { "name": "RAID", "usedPct": 68, "freeText": "2.4TB free" }
    ],
    "services": [
      { "name": "Docker", "ok": true },
      { "name": "HA", "ok": true },
      { "name": "SMB", "ok": true }
    ]
  }'
```

## 슬롯 `props` 옵션
```json
{
  "widgetKey": "homeserver",
  "hostName": "Home Server",
  "diskUsageEntity": "",
  "diskFreeEntity": ""
}
```
푸시 데이터가 없는 경우 `diskUsageEntity` / `diskFreeEntity` Home Assistant 센서로 기본 디스크 상태를 보완할 수 있습니다.
