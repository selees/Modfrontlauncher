# 그록봇 상태 카드 & 서버 치비 아바타 시스템 가이드

ModFrontLauncher의 **그록봇 상태 카드팩(`grokbot-status` v2.0.0)**, **범용 WebSocket·웹 인증 브리지(`/api/bridge/*`)**, **내장 Rust 서버 API(`/api/grokbot/*`)**, 그리고 **절차적(Procedural) SVG 치비 아바타·모션 시스템**의 구조와 사용법을 정리한 문서입니다.

---

## 1. 전체 아키텍처 개요

```text
[1] 카드팩 내장 실시간 WS 수신 (기본 권장, v1.0.4+)
    BridgeAuthWebViewOverlay (범용 WebView 로그인 → /api/bridge/auth/grok)
      └─ 내부 저장소에 세션 쿠키 보관 (외부 노출/수동 입력 없음)
      └─ grok-realtime.js ──(/api/bridge/ws → wss://grok.com/ws/bot/)──▶ 실시간 상태 동기화
                                                           │
[2] 외부 봇 서버 / 스크립트 HTTP 푸시 (선택)                  │
    외부 서버 ──(POST /api/grokbot/status)─────────────────┤
                                                           ▼
                                          내장 Rust Axum 서버 (:8080)
                                      ├─ grokbot_status.json 영구 저장
                                      ├─ 상태 변화 감지 → GrokBotSoundPlayer (네이티브 효과음)
                                      └─ SSE (event: grokbot) 즉시 브로드캐스트
                                                           │
                                                           ▼
                              card-packs/grokbot-status/index.html (SVG 치비 모션)
```

### 두 가지 연동 방식
1. **카드팩 내장 실시간 연결 (기본 권장)**
   - 대시보드 카드의 **`Grok 로그인`** 버튼 또는 **런처 설정 → 그록봇 연동**에서 범용 WebView(`BridgeAuthWebViewOverlay`)로 로그인합니다.
   - 세션 쿠키는 기기 내부에만 저장되며, 토큰 수동 입력이나 외부 노출을 허용하지 않습니다.
   - `card-packs/grokbot-status/grok-realtime.js`가 런처의 범용 WS 브리지(`/api/bridge/ws`)를 통해 `wss://grok.com/ws/bot/`에 상시 연결하여 봇 로스터와 실시간 활동 상태를 수신하고 내장 서버로 동기화합니다.
2. **외부 서버 HTTP 푸시**
   - 내부망(LAN / Tailscale)의 별도 봇 서버나 자동화 스크립트가 `POST http://<DEVICE_IP>:8080/api/grokbot/status`로 상태를 직접 밀어 넣을 수 있습니다.
   - 웹 스튜디오(`http://<DEVICE_IP>:8080/studio` → **`카드팩 기능 설정`** 탭)에서 실시간 테스트 푸시 및 효과음 미리듣기도 가능합니다.

---

## 2. 카드 표시 · 자동 스케일링 · 1시간 유지 규칙

`card-packs/grokbot-status/index.html`의 표시 로직이 아래 우선순위로 표시 대상과 레이아웃을 자동 결정합니다.

| 조건 | 레이아웃 | 동작 설명 |
| --- | --- | --- |
| 활동 중/미읽음 완료/최근 1시간 봇이 **2명 이상** | **멀티 그리드 (자동 분할)** | 봇 수에 맞춰 카드 크기와 아바타 크기를 자동 축소해 동시 표시 |
| 활동 중/미읽음 완료/최근 1시간 봇이 **1명** | **단일 히어로 뷰** | 해당 봇 1명을 크게 표시 |
| 해당되는 봇이 **0명** | **최근 활동 봇 (대기)** | 가장 마지막으로 활동한 봇(`lastActiveBotId`) 1명을 `idle` 상태로 크게 표시 |

### 세부 규칙
- **실시간 활동 유지 (`15분`)**: `thinking`, `working`, `needs_you` 상태의 봇은 마지막 갱신 후 15분(`LIVE_STALE_MS`)이 지나면 자동으로 `idle`로 전환됩니다. (외부 브리지 푸시 시 작업 중인 봇은 30초~수 분 간격 하트비트 권장)
- **최근 활동 1시간 유지 (`RECENT_WINDOW_MS = 60분`)**: 작업이 끝나 `done` 또는 `idle`로 바뀐 봇도 **1시간 동안은 목록에 함께 유지**됩니다.
- **터치 시 읽음 처리**: 현재 실시간 작업 중이 아닌 봇(`done` 또는 최근 1시간 유지 봇)의 카드를 터치하면 `POST /api/grokbot/read`가 호출되어 `readAtMs`가 기록되고, 짧은 확인 팝 효과음(`read`)과 함께 목록에서 즉시 정리됩니다. (`replaceAll: true` 동기화가 와도 `readAtMs`는 보존되어 새 활동이 생기기 전까지 다시 뜨지 않습니다.)

---

## 3. 내장 Rust 서버 API (`/api/grokbot/*`)

모든 상태는 기기 내부 `grokbot_status.json`에 영구 저장되며, 변경 즉시 SSE(`/api/events`, 이벤트명 `grokbot`)로 대시보드와 스튜디오에 푸시됩니다.

### 엔드포인트 요약
| 메서드 & 경로 | 설명 |
| --- | --- |
| `GET /api/grokbot/status` | 현재 저장된 전체 봇 상태(`GrokBotStore`) 조회 |
| `POST /api/grokbot/status` | 단일 봇 또는 다중 봇(`bots[]`) 상태 갱신 / 삭제 / 초기화 |
| `POST /api/grokbot/read` | 특정 봇(`botId`) 또는 전체(`all: true`) 읽음 처리 |
| `DELETE /api/grokbot/status` | 전체 봇 상태를 기본값(`rio` 대기 상태)으로 초기화 |

### `POST /api/grokbot/status` 요청 필드
단일 봇 객체를 루트에 그대로 보내거나, `bots` 배열로 여러 봇을 한 번에 보낼 수 있습니다.

#### 봇 항목 필드
| 필드 (별칭) | 필수 | 설명 |
| --- | --- | --- |
| `botId` (`bot_id`, `id`, `character`) | 예 | 영문 소문자·숫자·`-`·`_` 고유 ID |
| `character` (`avatar`) | 아니오 | 치비 캐릭터 키 (`rio`, `himari` 등 10종) 또는 `"default"`. 생략 시 `botId`/한글 이름에서 자동 추론 |
| `name` | 아니오 | 카드에 표시할 이름 (생략 시 캐릭터 기본 한글명 사용) |
| `state` (`status`) | 아니오 | `idle`, `thinking`, `working`, `needs_you`, `sleeping`, `done`, `offline` (아래 별칭 자동 정규화) |
| `message` (`text`, `task`) | 아니오 | 상태 메시지 (최대 120자로 자동 절단) |
| `shape` | 아니오 | `character`가 `"default"`(오브)일 때 외형: `circle`(기본), `squircle`, `pebble`, `capsule`, `hexagon` |
| `color` | 아니오 | 포인트/오라 색상 HEX (예: `"#38BDF8"`, 생략 시 캐릭터 기본색) |
| `avatarUrl` (`avatar_url`) | 아니오 | 선택적 커스텀 아바타 URL 메타데이터 |
| `lastActivityMs` (`last_activity_ms`) | 아니오 | 마지막 활동 Unix epoch(ms). 생략 시 활성 상태/상태 변경 시점의 서버 시각 자동 기록 |

#### 최상위 제어 옵션
| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `bots` | Array | 여러 봇을 한 번에 갱신할 때 사용 |
| `replaceAll` | Boolean | `true`면 `bots` 배열에 없는 기존 봇 제거 (단, 기존 `readAtMs` 읽음 시각은 유지) |
| `clearAll` | Boolean | `true`면 전체 저장소를 기본값으로 초기화 |
| `removeBotId` (`remove_bot_id`) | String | 지정한 `botId` 1개 제거 |
| `silent` | Boolean | `true`면 상태가 바뀌어도 효과음 재생 안 함 |
| `playSfx` | Boolean | `true`면 상태 변경 여부·`replaceAll`과 무관하게 효과음 강제 재생 |

#### 상태 문자열 자동 정규화 (`normalize_bot_state`)
| 입력값 (대소문자 무관) | 정규화 결과 |
| --- | --- |
| `thinking`, `think`, `reasoning`, `planning` | `thinking` |
| `working`, `work`, `running`, `busy`, `coding`, `active`, `executing` | `working` |
| `needs_you`, `needs-you`, `attention`, `waiting`, `approval`, `alert`, `question` | `needs_you` |
| `sleeping`, `sleep`, `zzz`, `nap` | `sleeping` |
| `done`, `completed`, `success`, `happy` | `done` |
| `offline`, `disconnected`, `down` | `offline` |
| 그 외 모든 값 | `idle` |

### `curl` 호출 예시

```bash
# 1) 단일 봇 상태 업데이트
curl -X POST http://<DEVICE_IP>:8080/api/grokbot/status \
  -H "Content-Type: application/json" \
  -d '{
    "botId": "rio",
    "character": "rio",
    "name": "리오",
    "state": "working",
    "message": "코드 리뷰 및 배포 점검 중"
  }'

# 2) 다중 봇 동시 업데이트
curl -X POST http://<DEVICE_IP>:8080/api/grokbot/status \
  -H "Content-Type: application/json" \
  -d '{
    "bots": [
      { "botId": "rio", "character": "rio", "state": "working", "message": "빌드 로그 확인 중" },
      { "botId": "himari", "character": "himari", "state": "needs_you", "message": "승인이 필요합니다" }
    ],
    "replaceAll": false
  }'

# 3) 특정 봇 읽음 처리 / 전체 읽음 처리
curl -X POST http://<DEVICE_IP>:8080/api/grokbot/read \
  -H "Content-Type: application/json" \
  -d '{"botId": "rio"}'

curl -X POST http://<DEVICE_IP>:8080/api/grokbot/read \
  -H "Content-Type: application/json" \
  -d '{"all": true}'
```

---

## 4. 상태별 네이티브 효과음 (`GrokBotSoundPlayer`)

상태가 바뀌면 Rust 서버가 안드로이드 앱으로 `grokbot_sfx` 명령을 보내고, `GrokBotSoundPlayer`가 네이티브 `AudioTrack`(44.1kHz 사인파 합성)으로 부드러운 차임을 재생합니다.

- **우선순위** (동시에 여러 봇 상태가 바뀐 경우 가장 높은 1개만 재생): `needs_you (5)` > `done (4)` > `working (3)` > `thinking (2)` > `sleeping (1)`
- **보호 장치**: 동일 효과음 2.2초 디바운스, 취침 모드 중 자동 음소거(설정으로 ON/OFF), 볼륨 5~100% 조절 가능

| 상태 | 멜로디 구성 | 느낌 |
| --- | --- | --- |
| `working` | `C5 → G5` (2음) | 가벼운 상승 작업 시작 블립 |
| `thinking` | `D5 → A5` (2음) | 잔잔한 생각 중 마림바 톤 |
| `needs_you` | `A5 → C6` × 2회 (4음) | 또렷한 확인 요청 차임 |
| `done` | `C5 → E5 → G5 → C6` (4음) | 밝은 완료 아르페지오 |
| `sleeping` | `G5 → D5` (2음) | 낮은 하강 자장가 톤 |
| `read` | `F5 → A#5` (2음) | 짧은 터치·읽음 확인 팝 |

---

## 5. 치비 아바타 · 프로시저럴 모션 시스템

외부 이미지 파일이나 GIF에 의존하지 않고, `card-packs/grokbot-status/index.html`이 **`viewBox="0 0 120 120"` 인라인 SVG + CSS 키프레임**으로 치비 아바타를 60fps로 실시간 렌더링합니다.

### 5-1. SVG 레이어 구조 (`buildProceduralAvatarSvg`)
```text
<svg class="gb-svg state-{state}" viewBox="0 0 120 120">
  1. 배경 오라 (.gb-aura)           ← 캐릭터 포인트 컬러 방사형 글로우
  2. <g class="gb-body-grp">       ← 상태별 바디 모션(호흡/바운스/흔들림/점프)
       ├─ ch.backHair              ← 뒷머리 · 귀(엘프귀/강아지귀)
       ├─ 크림색 원형 얼굴 (#FFF2EB) + 좌우 분홍 홍조 (#F9A8B8)
       ├─ <g class="gb-eyes-grp">  ← 상태별 세로 타원 눈 / 웃는 눈 / 감은 눈 / 깜빡임
       └─ ch.frontHair             ← 앞머리 + 고유 장식(머리핀/고글/헤드폰/안경/꽃 등)
  3. <g class="gb-halo-grp">       ← 우상단 캐릭터 고유 헤일로 (독립 부유 + 글로우)
  4. State FX Layer                ← 상태별 이펙트 (궤도 링 / 생각 점 / ! 배지 / Zzz / 반짝임)
</svg>
```

### 5-2. 내장 치비 캐릭터 프리셋 10종
`botId`, `character`, 또는 한글 이름이 아래 키워드를 포함하면 서버(`infer_character_defaults`)와 대시보드(`CHIBI_CHARACTERS`)가 자동으로 매칭합니다.

| `character` 키 | 자동 매핑 이름 | 포인트 컬러 | 헤어 · 장식 · 헤일로 특징 |
| --- | --- | --- | --- |
| `rio` | 리오 | `#F43F5E` | 긴 흑발, 우측 밀레니엄 실버 핀, 붉은 이중 타원+십자선 헤일로 |
| `himari` | 히마리 | `#C4B5FD` | 긴 백은발, 엘프 귀, 어두운 머리띠+흰 꽃 장식, 보라 십자 다이아 헤일로 |
| `hibiki` | 히비키 | `#FACC15` | 흑발 트윈·강아지 귀, 이마 엔지니어 고글, 노란 이중 타원 헤일로 |
| `yuzu` | 유즈 | `#FB923C` | 붉은 장발, 정수리 아호게(바보털), 주황 전원 버튼형 헤일로 |
| `yuuka` | 유우카 | `#60A5FA` | 남색 트윈테일 + 사각 헤어핀, 푸른 이중 타원 헤일로 |
| `hare` | 하레 | `#A3E635` | 은발 사이드 포니테일, 라임색 헤어핀, 연두 무한대(∞) 헤일로 |
| `momoi` | 모모이 | `#F472B6` | 금발 단발, 고양이 귀 게이밍 헤드폰, 핑크 원+코어 헤일로 |
| `noa` | 노아 | `#7DD3FC` | 긴 은백발 스트레이트, 하늘색 이중 타원 헤일로 |
| `ayane` | 아야네 | `#F87171` | 흑발 단발, 엘프 귀, 붉은 사각 안경, 붉은 조준선형 헤일로 |
| `mika` | 미카 | `#F9A8D4` | 긴 핑크발, 좌측 파랑·보라·흰 꽃+리본 장식, 보라·핑크 별 헤일로 |

### 5-3. 기본 그록봇 오브 (`character: "default"`)
위 10종에 해당하지 않는 커스텀 봇(예: 모니터링 봇, 일반 에이전트)은 공식 그록봇 스타일의 **블랙 오브 + 회색 테두리 + 기울어진 흰색 타원 눈**으로 자동 렌더링됩니다. `shape` 필드로 5가지 도형을 고를 수 있습니다.
- `circle` (기본 원형) · `squircle` (둥근 사각형) · `pebble` (조약돌형) · `capsule` (가로 캡슐형) · `hexagon` (육각형)

### 5-4. 상태별 표정 · 모션 · 이펙트 매핑
| 상태 | 배지 라벨 / 색상 | 눈 표정 (`renderBotEyesSvg`) | 바디/헤일로 모션 (CSS) | SVG 상태 FX (`renderBotStateFxSvg`) |
| --- | --- | --- | --- | --- |
| `idle` | 대기 중 (`#94A3B8`) | 기본 세로 타원 + 5.4초 주기 깜빡임 | 잔잔한 호흡 (`gbBreath` 4.2s) | 없음 |
| `thinking` | 생각 중 (`#C084FC`) | 시선 우상단 이동 (`+2.5, -2`) | 좌우 사색 흔들림 (`gbThinkSway` 2.4s) | 우상단 3단 말풍선 점 (`gb-tdot-1..3`) |
| `working` | 작업 중 (`#38BDF8`) | 세로 확장 + 흰색 하이라이트 점 | 활기찬 바운스 (`gbWorkBounce` 1.25s) + 헤일로 글로우 | 회전 궤도 아크 링 (`gbOrbitSpin` 3.2s) |
| `needs_you` | 확인 필요 (`#FBBF24`) | 크게 뜬 눈 + 흰색 하이라이트 점 | 통통 뛰는 주목 모션 (`gbNeedsHop` 1.5s) + 빠른 헤일로 글로우 | 황금 펄스 링 + 좌상단 **`!`** 경고 배지 |
| `sleeping` | 취침 중 (`#818CF8`) | 부드러운 U자 곡선 감은 눈 | 느린 수면 호흡 (`gbSleepBreath` 4.6s) + 헤일로 감광 | 우상단으로 떠오르는 `z z Z` (`gbZzzRise`) |
| `done` | 완료! (`#34D399`) | 행복한 `^ ^` 반달 웃는 눈 | 기쁨 점프 (`gbDoneJump` 1.6s) | 좌상단 초록·우하단 노랑 반짝임 별 (`gbSparkle`) |
| `offline` | 오프라인 (`#64748B`) | 수평 일자(`- -`) 눈 | 모션 정지 + 투명도 45% + 채도 감소 | 없음 |

---

## 6. 새 치비 캐릭터 추가 방법

새 캐릭터를 추가하려면 카드팩 파일과(선택적으로) 서버 기본 매핑에 아래 항목을 추가하면 됩니다. 카드팩만 수정한 경우 APK 재빌드 없이 `.zip` 업로드만으로 바로 적용됩니다.

1. **`card-packs/grokbot-status/index.html`** — `CHIBI_CHARACTERS` 객체에 SVG 파츠(`backHair`, `frontHair`, `halo`) 추가:
   ```js
   aris: {
     name: "아리스", accent: "#38BDF8", hair: "#1E2235", hairHi: "#3A4266",
     backHair: `<path d="..." fill="#1E2235"/>`,
     frontHair: `<path d="..." fill="#1E2235"/>`,
     halo: `<g transform="translate(86,15) rotate(14)">...</g>`
   }
   ```
2. **`card-packs/grokbot-status/grok-realtime.js`** — `CHARACTER_MAP`에 `"아리스": "aris"` 매핑 추가
3. **`launcher-app/rust-server/src/lib.rs`** *(선택 · 외부 HTTP 푸시 자동 추론용)* — `infer_character_defaults()`에 키·이름·기본 포인트 컬러 추가 후 `build-rust-android.ps1` 및 APK 재빌드:
   ```rust
   } else if key.contains("aris") || key.contains("아리스") {
       ("aris", "아리스", "#38BDF8")
   ```

> **팁**: APK 재빌드 없이 커스텀 카드팩(`.zip`) 안에서 그록봇 상태를 활용하고 싶다면, 카드팩에서 `GET /api/grokbot/status`를 조회하거나 `FrontCard.onState`로 `state.grokLoggedIn` / `state.grokBotCount`를 바로 읽을 수 있습니다. 자세한 카드팩 개발법은 [CARD_PACK_GUIDE.md](./CARD_PACK_GUIDE.md)를 참고하세요.
