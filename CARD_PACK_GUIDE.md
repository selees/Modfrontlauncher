# FrontLauncher 커스텀 카드팩 개발 가이드 (`v1.0.0` / SDK `v1.2`)

FrontLauncher(Toss Front 1.5, 800×1280 @ 280dpi, 내장 Rust Axum 서버 `:8080`)는 **APK 재빌드 없이 `.zip` 카드팩 업로드만으로** 새 위젯 카드를 추가하고 실시간 데이터·Home Assistant·오디오까지 연동할 수 있습니다.

---

## 1. 카드팩 구조 (`.zip`)

최상위(또는 단일 하위 폴더)에 `manifest.json`과 진입 HTML(`index.html`)을 포함해 `.zip`으로 압축합니다. (최대 업로드 16MB / 압축 해제 25MB)

```text
my-card.zip
├── manifest.json       # 필수: 카드 메타데이터
├── index.html          # 필수: 카드 UI 및 스크립트
├── style.css           # 선택: 추가 CSS / JS / 이미지
└── sfx/
    └── ding.mp3        # 선택: 내장 오디오 파일 (mp3, wav, ogg, m4a, aac, flac, webm)
```

### `manifest.json` 스펙

```json
{
  "id": "my-awesome-card",
  "name": "내 커스텀 카드",
  "description": "카드 설명",
  "version": "1.0.0",
  "author": "Author",
  "defaultSpan": "full",
  "defaultHeightPx": 180,
  "entry": "index.html",
  "defaultProps": {
    "widgetKey": "my-widget"
  }
}
```

| 필드 | 필수 | 설명 |
| --- | --- | --- |
| `id` | 예 | 영문 소문자·숫자·`-`·`_` (최대 48자, 동일 `id` 재업로드 시 덮어쓰기) |
| `name` | 예 | 스튜디오 카드 목록 표시 이름 |
| `defaultSpan` | 아니오 | `"full"`(1열 전체, 약 413 CSS px) 또는 `"half"`(2열 반폭, 약 200 CSS px) |
| `defaultHeightPx` | 아니오 | 카드 높이 px (`80` ~ `720`, 기본 `220`) |
| `entry` | 아니오 | 진입 HTML 파일명 (기본 `"index.html"`) |
| `defaultProps` | 아니오 | 스튜디오에서 슬롯별로 수정 가능한 기본 JSON 프로퍼티 |

---

## 2. `FrontCard` SDK (`v1.2`) 레퍼런스

`index.html`의 `<head>`에 `<script src="/front-card-sdk.js"></script>`를 넣으면 `window.FrontCard`가 활성화됩니다.

### 2-1. 실시간 상태 수신

```js
window.FrontCard.onState((state, props, cardId, style) => {
  // state: 런처 실시간 상태 객체 (초당/이벤트별 자동 푸시)
  // props: manifest.defaultProps + 스튜디오에서 지정한 슬롯 props
  // style: 스튜디오에서 지정한 카드 스타일 오버라이드
});
```

> **성능 팁**: `state.timeText`가 매초 바뀌므로 `onState`는 1초마다 호출됩니다. 애니메이션이 있거나 DOM을 자주 그리는 카드는 관심 데이터만 직렬화해 이전 값과 같으면 `return` 하세요.

#### 주요 `state` 필드
| 경로 | 설명 |
| --- | --- |
| `state.timeText`, `state.dateText` | 현재 시각(`"01:55"`), 날짜(`"12월 11일 금요일"`) |
| `state.wifiName`, `state.routerLabel`, `state.downloadSpeedText`, `state.uploadSpeedText` | 네트워크 정보 |
| `state.weather` | `locationName`, `tempC`, `minTempC`, `maxTempC`, `conditionText`, `kind`(`CLEAR`/`CLOUDY`/`RAIN`/`SNOW`/`STORM`), `pm10`, `pm25`, `pm10Grade`, `pm25Grade` |
| `state.roomTempText`, `state.roomHumidityText`, `state.roomComfortText` | 실내 온습도 |
| `state.ev6BatteryPct`, `state.ev6IsCharging`, `state.ev6RangeKm`, `state.ev6TargetSocPct` | 현대기아 전기차 상태 |
| `state.printer` | Bambu Lab A1 상태 (`statusText`, `isPrinting`, `progressPct`, `nozzleTempC`, `bedTempC`, `powerText`) |
| `state.spotify` | `active`, `isPlaying`, `trackTitle`, `artistName`, `albumArtUrl`, `progressMs`, `durationMs` |
| `state.finance` | `colorStyle`(`"KOREA"`/`"GLOBAL"`), `exchangeRates[]`(`code`, `priceText`, `ratioText`, `direction`), `stocks[]` |
| `state.haConnected`, `state.haEntities[entityId]` | Home Assistant 모든 엔티티 `{ state, unit, friendlyName }` |
| `state.widgets[key]` | `POST /api/widgets/{key}`로 외부에서 밀어 넣은 JSON 데이터 (`receivedAt`, `receivedAtMs` 포함) |
| `state.grokLoggedIn`, `state.grokBotCount` | 그록봇 내장 로그인 상태 |

### 2-2. Home Assistant 제어 및 런처 액션

```js
// HA 서비스 호출 (조명/스위치/씬/스크립트 등)
window.FrontCard.callHaService("light", "toggle", "light.room_main");
window.FrontCard.callHaService("scene", "turn_on", "scene.sleep_mode");

// 일반 런처 액션 호출
window.FrontCard.action("refresh_all");
window.FrontCard.action("refresh_finance");
```

---

## 3. 오디오 지원 (네이티브 스피커 + HTML5 오디오)

FrontLauncher `v1.0.0`부터 카드팩에서 **사용자 터치 없이도** 기기 스피커로 소리를 낼 수 있습니다.

### 3-1. 내장 효과음 프리셋 재생 (`FrontCard.playSound`)
안드로이드 네이티브 `AudioTrack`으로 합성한 부드러운 차임/효과음을 재생합니다. (오디오 파일 불필요)

```js
// 기본 재생 (취침 화면 중에는 설정에 따라 자동 음소거)
window.FrontCard.playSound("chime");

// 볼륨(5~100) 및 취침 음소거 무시 옵션
window.FrontCard.playSound("timer", { volume: 85, respectSleep: false });
```

| 프리셋 | 용도 / 톤 |
| --- | --- |
| `"chime"` | 은은한 2음 알림 벨 (`E5 → B5`) |
| `"pop"` / `"read"` | 짧은 터치·확인 팝 (`F5 → A#5`) |
| `"success"` / `"done"` | 밝은 4음 완료 아르페지오 (`C5 → E5 → G5 → C6`) |
| `"alert"` / `"needs_you"` | 또렷한 2회 주의 차임 (`A5 → C6 ×2`) |
| `"timer"` | 타이머 종료 3음 링 (`C6 → C6 → E6`) |
| `"error"` | 부드러운 하강 오류음 (`G4 → D4`) |
| `"working"` | 상승 2음 테크 블립 (`C5 → G5`) |
| `"thinking"` | 잔잔한 마림바 2음 (`D5 → A5`) |
| `"sleeping"` | 낮은 하강 자장가 톤 (`G5 → D5`) |

### 3-2. 커스텀 멜로디 합성 (`FrontCard.playMelody`)
음표 배열(최대 16음, `freq`: 110~4400Hz, `ms`: 20~1200ms)로 원하는 효과음을 직접 만듭니다.

```js
window.FrontCard.playMelody([
  { freq: 523.25, ms: 80, gap: 15, gain: 0.8 }, // C5
  { freq: 659.25, ms: 80, gap: 15, gain: 0.85 }, // E5
  { freq: 783.99, ms: 160, gap: 0, gain: 0.95 }  // G5
], { volume: 75, respectSleep: true });
```

### 3-3. 카드팩 내장 오디오 파일 / URL 재생 (`FrontCard.playAudio` / `stopAudio`)
`.zip` 안에 `mp3`, `wav`, `ogg`, `m4a`, `aac`, `flac`, `webm` 파일을 넣고 상대 경로로 재생합니다. 안드로이드 네이티브 `MediaPlayer`가 기기 내부 루프백으로 직접 재생하므로 자동재생 차단이 전혀 없습니다.

```js
// 카드팩 안의 sfx/ding.mp3 재생
window.FrontCard.playAudio("sfx/ding.mp3", { volume: 80 });

// 외부 HTTPS 오디오 파일 재생
window.FrontCard.playAudio("https://example.com/alert.mp3", { volume: 70, respectSleep: false });

// 재생 중인 오디오 즉시 중지
window.FrontCard.stopAudio();
```

### 3-4. HTML5 `<audio>` / Web Audio API
런처 WebView에 `mediaPlaybackRequiresUserGesture = false`가 적용되어 있고, Rust 서버가 모든 오디오 MIME 타입을 제공하므로 표준 `<audio src="sfx/ding.mp3">` 및 `AudioContext`도 카드 안에서 그대로 동작합니다. *(단, 페이지가 보이지 않거나 취침 음소거 연동을 원할 때는 `FrontCard.playSound`/`playAudio` 사용을 권장합니다.)*

---

## 4. 외부 데이터 푸시 API (`/api/widgets/{key}`)

NAS, 그록봇, 크론잡 등 내부망 어디서든 원하는 `key`로 JSON을 밀어 넣으면 디스크(`widgets.json`)에 영구 저장되고 모든 카드의 `state.widgets.{key}`로 즉시 전달됩니다.

| 메서드 & 경로 | 설명 |
| --- | --- |
| `POST /api/widgets/{key}` (또는 `PUT`) | JSON 객체 저장 (키별 통째 교체, `receivedAt`·`receivedAtMs` 자동 추가, SSE 즉시 푸시) |
| `GET /api/widgets` | 저장된 전체 위젯 맵 조회 |
| `GET /api/widgets/{key}` | 단일 위젯 조회 |
| `DELETE /api/widgets/{key}` | 단일 위젯 삭제 |

```bash
curl -X POST http://<DEVICE_IP>:8080/api/widgets/my-widget \
  -H "Content-Type: application/json" \
  -d '{"title":"택배 도착","count":1}'
```

---

## 5. 테마 · 스타일 CSS 변수

스튜디오의 카드별 `스타일` 편집기에서 사용자가 바꾼 값이 자동으로 CSS 변수로 주입됩니다. 카드 CSS에서 아래 변수를 기본값과 함께 사용하면 전체 다크 테마와 자연스럽게 어울립니다.

```css
.card {
  border-radius: var(--card-radius, 18px);
  background: var(--card-bg, linear-gradient(145deg, rgba(255,255,255,0.045) 0%, rgba(15,23,42,0.28) 100%));
  color: var(--card-text, #F8FAFC);
  border: 1px solid rgba(255,255,255,0.075);
}
.accent {
  color: var(--card-accent, #38BDF8);
}
```

---

## 6. 업로드 · 라이브 편집 · 배포

- **웹 스튜디오 UI**: `http://<DEVICE_IP>:8080/studio` → **`카드팩 업로드 (.zip)`** 탭에서 드래그&드롭 업로드 및 내장 코드 편집기로 HTML/CSS/JS 즉시 수정 가능
- **CLI 업로드**:
  ```bash
  curl -X POST -F "file=@my-card.zip" http://<DEVICE_IP>:8080/api/cards/upload
  ```
- **샘플 템플릿 다운로드**: `GET http://<DEVICE_IP>:8080/api/cards/template.zip`
- **카드팩 목록 조회**: `GET http://<DEVICE_IP>:8080/api/cards`
- **카드팩 삭제**: `DELETE http://<DEVICE_IP>:8080/api/cards/{id}`

---

## 7. 최소 예제 (상태 표시 + 클릭 효과음 + HA 토글)

```html
<!doctype html>
<html lang="ko">
<head>
  <meta charset="utf-8" />
  <script src="/front-card-sdk.js"></script>
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html, body { width: 100%; height: 100%; background: transparent; color: var(--card-text, #F8FAFC); font-family: sans-serif; }
    .card {
      width: 100%; height: 100%; padding: 14px;
      border-radius: var(--card-radius, 18px);
      background: var(--card-bg, rgba(255,255,255,0.05));
      border: 1px solid rgba(255,255,255,0.08);
      display: flex; align-items: center; justify-content: space-between; cursor: pointer;
    }
    .val { font-size: 22px; font-weight: 800; color: var(--card-accent, #38BDF8); }
  </style>
</head>
<body>
  <div class="card" id="btn">
    <div>
      <div style="font-size:13px;color:#94A3B8">내 커스텀 위젯</div>
      <div class="val" id="val">대기 중</div>
    </div>
    <span style="font-size:20px">🔔</span>
  </div>
  <script>
    window.FrontCard.onState((state, props) => {
      const w = state?.widgets?.[props.widgetKey || "my-widget"];
      document.getElementById("val").textContent = w?.title || "데이터 대기 중";
    });
    document.getElementById("btn").addEventListener("click", () => {
      window.FrontCard.playSound("chime", { volume: 75 });
    });
  </script>
</body>
</html>
```
