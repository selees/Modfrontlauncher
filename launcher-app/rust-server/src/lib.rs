use axum::{
    body::Body,
    extract::{
        ws::{CloseFrame as AxumCloseFrame, Message as AxumWsMessage, WebSocket, WebSocketUpgrade},
        DefaultBodyLimit, Multipart, Path, Query, State,
    },
    handler::Handler,
    http::{header, HeaderMap, HeaderValue, StatusCode},
    response::{
        sse::{Event, KeepAlive, Sse},
        Html, IntoResponse, Response,
    },
    routing::{delete, get, post},
    Json, Router,
};
use futures_util::{stream::Stream, SinkExt};
use jni::{
    objects::{JClass, JString},
    sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE},
    JNIEnv,
};
use once_cell::sync::OnceCell;
use rustls::{pki_types::ServerName, ClientConfig as RustlsClientConfig, RootCertStore};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::{BTreeMap, VecDeque},
    convert::Infallible,
    fs,
    io::{Cursor, Read, Write},
    net::SocketAddr,
    path::{Component, PathBuf},
    sync::{Arc, Condvar, Mutex, RwLock},
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::{
    io::{AsyncRead, AsyncWrite},
    net::TcpStream,
    sync::broadcast,
};
use tokio_rustls::TlsConnector;
use tokio_stream::{wrappers::BroadcastStream, StreamExt};
use tokio_tungstenite::tungstenite::{
    client::IntoClientRequest,
    protocol::{frame::coding::CloseCode as TungCloseCode, CloseFrame as TungCloseFrame},
    Error as TungError, Message as TungMessage,
};
use tower_http::cors::{Any, CorsLayer};
use url::Url;
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

const BRIDGE_WS_USER_AGENT: &str = "Mozilla/5.0 (Linux; Android 11; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.6099.230 Mobile Safari/537.36";
static BRIDGE_TLS_CONNECTOR: OnceCell<TlsConnector> = OnceCell::new();

const DASHBOARD_HTML: &str = include_str!("web/dashboard.html");
const STUDIO_HTML: &str = include_str!("web/studio.html");
const CARD_SDK_JS: &str = include_str!("web/front-card-sdk.js");
const PC_MODE_CSS: &str = include_str!("web/pc-mode.css");
const PC_MODE_JS: &str = include_str!("web/pc-mode.js");
static PC_DASHBOARD_HTML: OnceCell<String> = OnceCell::new();
const EV6_PNG: &[u8] = include_bytes!("../../app/src/main/res/drawable-nodpi/ev6_yacht_blue.png");
const BAMBU_PNG: &[u8] = include_bytes!("../../app/src/main/res/drawable-nodpi/bambu_a1.png");

static SERVER_STATE: OnceCell<Arc<AppState>> = OnceCell::new();

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CardSlot {
    id: String,
    #[serde(rename = "type")]
    card_type: String, // "status_bar" | "header_clock_weather" | "room_climate" | "ev6" | "bambu_a1" | "spotify" | "dock" | "ha_entity" | "custom:<packId>"
    title: String,
    span: String,      // "full" | "half"
    enabled: bool,
    #[serde(default)]
    height_px: Option<u32>,
    #[serde(default)]
    props: Value,
    #[serde(default = "default_empty_obj")]
    style: Value,
}

fn default_empty_obj() -> Value {
    json!({})
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DashboardPage {
    id: String,
    name: String,
    #[serde(default)]
    cards: Vec<CardSlot>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LayoutConfig {
    #[serde(default = "default_layout_version")]
    version: u32,
    #[serde(default = "default_theme")]
    theme: String,
    #[serde(default = "default_empty_obj")]
    global_style: Value,
    #[serde(default = "default_true")]
    pin_status_bar: bool,
    #[serde(default = "default_true")]
    pin_dock: bool,
    #[serde(default)]
    pages: Vec<DashboardPage>,
    // Legacy v1 support: auto-migrated into pages[0]
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    cards: Vec<CardSlot>,
}

fn default_layout_version() -> u32 {
    3
}
fn default_theme() -> String {
    "seamless-dark".to_string()
}
fn default_true() -> bool {
    true
}

fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn iso8601_utc_from_ms(ms: u64) -> String {
    let total_secs = (ms / 1000) as i64;
    let days = total_secs.div_euclid(86400);
    let secs_of_day = total_secs.rem_euclid(86400);
    let hour = secs_of_day / 3600;
    let minute = (secs_of_day % 3600) / 60;
    let second = secs_of_day % 60;

    // Howard Hinnant civil_from_days algorithm (UTC)
    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = y + if m <= 2 { 1 } else { 0 };
    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{minute:02}:{second:02}Z")
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct GrokBotEntry {
    bot_id: String,
    name: String,
    character: String,
    state: String,
    #[serde(default)]
    message: String,
    #[serde(default = "default_bot_shape")]
    shape: String,
    #[serde(default)]
    color: String,
    #[serde(default)]
    avatar_url: String,
    #[serde(default)]
    updated_at_ms: u64,
    #[serde(default)]
    last_activity_ms: u64,
    #[serde(default)]
    read_at_ms: u64,
    #[serde(default)]
    last_done_sfx_activity_ms: u64,
}

fn default_bot_shape() -> String {
    "circle".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct GrokBotStore {
    #[serde(default)]
    last_active_bot_id: String,
    #[serde(default)]
    bots: BTreeMap<String, GrokBotEntry>,
    #[serde(default)]
    updated_at_ms: u64,
}

fn infer_character_defaults(raw_id: &str, raw_char: &str) -> (&'static str, &'static str, &'static str) {
    let key = if !raw_char.trim().is_empty() {
        raw_char.trim().to_lowercase()
    } else {
        raw_id.trim().to_lowercase()
    };
    if key.contains("rio") || key.contains("리오") {
        ("rio", "리오", "#F43F5E")
    } else if key.contains("himari") || key.contains("히마리") {
        ("himari", "히마리", "#C4B5FD")
    } else if key.contains("hibiki") || key.contains("히비키") {
        ("hibiki", "히비키", "#FACC15")
    } else if key.contains("yuzu") || key.contains("유즈") {
        ("yuzu", "유즈", "#FB923C")
    } else if key.contains("yuuka") || key.contains("유우카") {
        ("yuuka", "유우카", "#60A5FA")
    } else if key.contains("hare") || key.contains("하레") {
        ("hare", "하레", "#A3E635")
    } else if key.contains("momoi") || key.contains("모모이") {
        ("momoi", "모모이", "#F472B6")
    } else if key.contains("noa") || key.contains("노아") {
        ("noa", "노아", "#7DD3FC")
    } else if key.contains("ayane") || key.contains("아야네") {
        ("ayane", "아야네", "#F87171")
    } else if key.contains("mika") || key.contains("미카") {
        ("mika", "미카", "#F9A8D4")
    } else {
        ("default", "Grok Bot", "#94A3B8")
    }
}

fn normalize_bot_state(raw: &str) -> String {
    match raw.trim().to_lowercase().as_str() {
        "thinking" | "think" | "reasoning" | "planning" => "thinking".to_string(),
        "working" | "work" | "running" | "busy" | "coding" | "active" | "executing" => "working".to_string(),
        "needs_you" | "needs-you" | "attention" | "waiting" | "approval" | "alert" | "question" => "needs_you".to_string(),
        "sleeping" | "sleep" | "zzz" | "nap" => "sleeping".to_string(),
        "done" | "completed" | "success" | "happy" => "done".to_string(),
        "offline" | "disconnected" | "down" => "offline".to_string(),
        _ => "idle".to_string(),
    }
}

fn default_grokbot_store() -> GrokBotStore {
    let now = now_epoch_ms();
    let mut bots = BTreeMap::new();
    bots.insert(
        "rio".to_string(),
        GrokBotEntry {
            bot_id: "rio".to_string(),
            name: "리오".to_string(),
            character: "rio".to_string(),
            state: "idle".to_string(),
            message: "대기 중 · 서버 이벤트 수신 준비 완료".to_string(),
            shape: "circle".to_string(),
            color: "#F43F5E".to_string(),
            avatar_url: String::new(),
            updated_at_ms: now,
            last_activity_ms: 0,
            read_at_ms: 0,
            last_done_sfx_activity_ms: 0,
        },
    );
    GrokBotStore {
        last_active_bot_id: "rio".to_string(),
        bots,
        updated_at_ms: now,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CustomCardManifest {
    id: String,
    name: String,
    #[serde(default)]
    description: String,
    #[serde(default = "default_version")]
    version: String,
    #[serde(default)]
    author: String,
    #[serde(default = "default_span")]
    default_span: String,
    #[serde(default = "default_height")]
    default_height_px: u32,
    #[serde(default = "default_entry")]
    entry: String,
    #[serde(default)]
    default_props: Value,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    capabilities: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    allowed_ws_hosts: Vec<String>,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    settings_title: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    settings_hint: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    settings_schema: Vec<Value>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    settings_actions: Vec<Value>,
    #[serde(default)]
    system_builtin: bool,
    #[serde(default)]
    has_overrides: bool,
}

struct EmbeddedSystemPack {
    id: &'static str,
    files: &'static [(&'static str, &'static str)],
}

const SYSTEM_PACKS: &[EmbeddedSystemPack] = &[
    EmbeddedSystemPack {
        id: "clock-weather",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/clock-weather/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/clock-weather/index.html"),
            ),
        ],
    },
];

/// Default page card packs bundled inside the APK (seeded on fresh install / layout reset, freely editable or removable).
const BUNDLED_DEFAULT_PACKS: &[EmbeddedSystemPack] = &[
    EmbeddedSystemPack {
        id: "room-climate",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/room-climate/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/room-climate/index.html"),
            ),
        ],
    },
    EmbeddedSystemPack {
        id: "ev-vehicle",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/ev-vehicle/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/ev-vehicle/index.html"),
            ),
        ],
    },
    EmbeddedSystemPack {
        id: "spotify-player",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/spotify-player/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/spotify-player/index.html"),
            ),
        ],
    },
    EmbeddedSystemPack {
        id: "market-stocks",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/market-stocks/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/market-stocks/index.html"),
            ),
        ],
    },
    EmbeddedSystemPack {
        id: "exchange-rate",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/exchange-rate/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/exchange-rate/index.html"),
            ),
        ],
    },
    EmbeddedSystemPack {
        id: "crypto-ticker",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/crypto-ticker/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/crypto-ticker/index.html"),
            ),
        ],
    },
];

fn is_system_pack(id: &str) -> bool {
    SYSTEM_PACKS.iter().any(|p| p.id == id)
}

fn dir_has_any_file(dir: &std::path::Path) -> bool {
    let Ok(entries) = fs::read_dir(dir) else {
        return false;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_file() {
            return true;
        }
        if p.is_dir() && dir_has_any_file(&p) {
            return true;
        }
    }
    false
}

fn pack_override_dir(data_dir: &std::path::Path, id: &str) -> PathBuf {
    data_dir.join("card_overrides").join(sanitize_card_id(id))
}

fn pack_has_overrides(data_dir: &std::path::Path, id: &str) -> bool {
    dir_has_any_file(&pack_override_dir(data_dir, id))
}

fn prune_empty_dirs(dir: &std::path::Path, stop_at: &std::path::Path) {
    let mut cur = dir.to_path_buf();
    while cur != stop_at && cur.starts_with(stop_at) {
        if fs::read_dir(&cur)
            .ok()
            .map_or(false, |mut it| it.next().is_none())
        {
            let _ = fs::remove_dir(&cur);
            if let Some(parent) = cur.parent() {
                cur = parent.to_path_buf();
            } else {
                break;
            }
        } else {
            break;
        }
    }
}

fn default_version() -> String {
    "1.0.0".to_string()
}
fn default_span() -> String {
    "full".to_string()
}
fn default_height() -> u32 {
    220
}
fn default_entry() -> String {
    "index.html".to_string()
}

fn default_grokbot_finance_page() -> DashboardPage {
    DashboardPage {
        id: "page_markets".into(),
        name: "주요 시세".into(),
        cards: vec![
            CardSlot {
                id: "slot_market_stocks".into(),
                card_type: "custom:market-stocks".into(),
                title: "주요 주식 · 지수".into(),
                span: "full".into(),
                enabled: true,
                height_px: Some(200),
                props: json!({}),
                style: json!({}),
            },
            CardSlot {
                id: "slot_exchange_rate".into(),
                card_type: "custom:exchange-rate".into(),
                title: "주요 환율".into(),
                span: "full".into(),
                enabled: true,
                height_px: Some(100),
                props: json!({}),
                style: json!({}),
            },
            CardSlot {
                id: "slot_crypto_ticker".into(),
                card_type: "custom:crypto-ticker".into(),
                title: "주요 코인 시세 (BTC · ETH · SOL)".into(),
                span: "full".into(),
                enabled: true,
                height_px: Some(100),
                props: json!({ "markets": "KRW-BTC,KRW-ETH,KRW-SOL" }),
                style: json!({}),
            },
        ],
    }
}

fn default_layout() -> LayoutConfig {
    LayoutConfig {
        version: 3,
        theme: "seamless-dark".to_string(),
        global_style: json!({}),
        pin_status_bar: true,
        pin_dock: true,
        pages: vec![
            DashboardPage {
                id: "page_main".into(),
                name: "메인".into(),
                cards: vec![
                    CardSlot {
                        id: "slot_clock_weather".into(),
                        card_type: "custom:clock-weather".into(),
                        title: "시계 · 날씨 · 미세먼지".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(150),
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_room_climate".into(),
                        card_type: "custom:room-climate".into(),
                        title: "실내 온습도".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(50),
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_ev_vehicle".into(),
                        card_type: "custom:ev-vehicle".into(),
                        title: "전기차 배터리".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(150),
                        props: json!({ "imageUrl": "", "name": "" }),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_spotify_player".into(),
                        card_type: "custom:spotify-player".into(),
                        title: "Spotify 플레이어".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(150),
                        props: json!({}),
                        style: json!({}),
                    },
                ],
            },
            default_grokbot_finance_page(),
        ],
        cards: Vec::new(),
    }
}

fn string_has_mojibake(s: &str) -> bool {
    s.contains('ì') || s.contains('ë') || s.contains('ê') || s.contains('Ã')
}

fn has_mojibake(layout: &LayoutConfig) -> bool {
    layout.cards.iter().any(|c| string_has_mojibake(&c.title))
        || layout.pages.iter().any(|p| {
            string_has_mojibake(&p.name)
                || p.cards.iter().any(|c| string_has_mojibake(&c.title))
        })
}

fn normalize_layout(mut layout: LayoutConfig) -> LayoutConfig {
    if layout.pages.is_empty() && !layout.cards.is_empty() {
        let mut pin_status = false;
        let mut pin_dock = false;
        let mut body_cards = Vec::new();
        for c in layout.cards.drain(..) {
            match c.card_type.as_str() {
                "status_bar" => {
                    if c.enabled {
                        pin_status = true;
                    }
                }
                "dock" => {
                    if c.enabled {
                        pin_dock = true;
                    }
                }
                _ => body_cards.push(c),
            }
        }
        layout.pin_status_bar = pin_status;
        layout.pin_dock = pin_dock;
        let def = default_layout();
        layout.pages.push(DashboardPage {
            id: "page_main".into(),
            name: "메인".into(),
            cards: body_cards,
        });
        if let Some(second) = def.pages.into_iter().nth(1) {
            layout.pages.push(second);
        }
    }
    if layout.pages.is_empty() {
        return default_layout();
    }
    if layout.version < 3 {
        let has_v3_cards = layout.pages.iter().any(|p| {
            p.cards.iter().any(|c| {
                matches!(
                    c.card_type.as_str(),
                    "grokbot_status" | "exchange_rate" | "market_stocks"
                )
            })
        });
        if !has_v3_cards {
            let is_empty_smart_placeholder = layout.pages.get(1).map_or(false, |p| {
                !p.cards.is_empty()
                    && p.cards.iter().all(|c| {
                        c.card_type == "ha_entity"
                            && c.props
                                .get("entityId")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .trim()
                                .is_empty()
                    })
            });
            if is_empty_smart_placeholder {
                layout.pages[1] = default_grokbot_finance_page();
            } else {
                let insert_idx = if layout.pages.len() >= 1 { 1 } else { 0 };
                layout.pages.insert(insert_idx, default_grokbot_finance_page());
            }
        }
    }
    for (idx, page) in layout.pages.iter_mut().enumerate() {
        if page.id.trim().is_empty() {
            page.id = format!("page_{}", idx + 1);
        }
        if page.name.trim().is_empty() {
            page.name = format!("페이지 {}", idx + 1);
        }
    }
    layout.version = 3;
    layout.cards.clear();
    layout
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct InfoPanelItem {
    #[serde(default)]
    key: String,
    label: String,
    value: String,
    #[serde(default)]
    tone: String,
}

/// Card packs that were renamed when they were generalized (old id -> new id).
/// Layout slots that still reference an old id are migrated once the new pack is installed.
const LEGACY_PACK_IDS: &[(&str, &str)] = &[
    ("hare-booth", "shop-sales"),
    ("yuuka-budget", "monthly-budget"),
    ("bambu-printer", "printer-3d"),
    ("homeserver-monitor", "server-monitor"),
];

/// Minimum interval between snapshot cache writes (flash-friendly).
const SNAPSHOT_PERSIST_INTERVAL_MS: u64 = 30_000;
/// Per-card storage size limit.
const CARD_STORAGE_MAX_BYTES: usize = 256 * 1024;

/// Write a file atomically: write to a temp file, fsync, keep the previous version as `.bak`, then rename.
/// A power loss in the middle of a write can therefore never leave a half-written (corrupt) file behind.
fn write_atomic(path: &std::path::Path, data: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_extension("tmp");
    {
        let mut f = fs::File::create(&tmp)?;
        f.write_all(data)?;
        f.sync_all()?;
    }
    if path.exists() {
        let _ = fs::copy(path, path.with_extension("bak"));
    }
    fs::rename(&tmp, path)
}

/// Read and parse a JSON-ish file; if the main file is missing/corrupt, fall back to the `.bak` copy.
fn read_with_backup<T>(
    path: &std::path::Path,
    parse: impl Fn(&str) -> Option<T>,
) -> Option<T> {
    if let Some(v) = fs::read_to_string(path).ok().and_then(|raw| parse(&raw)) {
        return Some(v);
    }
    let bak = path.with_extension("bak");
    fs::read_to_string(&bak).ok().and_then(|raw| parse(&raw))
}

const MAX_SOUND_LOGS: usize = 200;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SoundLogEntry {
    #[serde(default)]
    ts_ms: u64,
    #[serde(default)]
    source: String,
    #[serde(default)]
    action: String,
    #[serde(default)]
    detail: String,
    #[serde(default)]
    volume_pct: Option<u32>,
    #[serde(default = "default_sound_outcome")]
    outcome: String,
}

fn default_sound_outcome() -> String {
    "played".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BridgeAuthSession {
    cookie: String,
    #[serde(default)]
    updated_at_ms: u64,
}

struct AppState {
    data_dir: PathBuf,
    snapshot_cache: Mutex<Value>,
    snapshot_last_persist_ms: Mutex<u64>,
    storage_lock: Mutex<()>,
    layout: RwLock<LayoutConfig>,
    pc_config: RwLock<Value>,
    custom_themes: RwLock<Vec<Value>>,
    grokbot: RwLock<GrokBotStore>,
    widgets: RwLock<BTreeMap<String, Value>>,
    pack_configs: RwLock<BTreeMap<String, Value>>,
    bridge_auth: RwLock<BTreeMap<String, BridgeAuthSession>>,
    ha_credentials: RwLock<(String, String)>, // (ha_url, ha_token) — strictly internal, never exposed
    info_panel: RwLock<BTreeMap<String, Vec<InfoPanelItem>>>,
    sound_logs: RwLock<VecDeque<SoundLogEntry>>,
    state_json: RwLock<String>,
    config_json: RwLock<String>,
    sse_tx: broadcast::Sender<(String, String)>, // (event_name, json_data)
    cmd_queue: Mutex<VecDeque<String>>,
    cmd_cvar: Condvar,
}

impl AppState {
    fn new(data_dir: PathBuf, initial_config_json: String) -> Self {
        let _ = fs::create_dir_all(&data_dir);
        let _ = fs::create_dir_all(data_dir.join("cards"));
        let _ = fs::create_dir_all(data_dir.join("card_overrides"));
        let _ = fs::create_dir_all(data_dir.join("card_data"));
        let _ = fs::create_dir_all(data_dir.join("themes"));
        let _ = fs::create_dir_all(data_dir.join("theme_overrides"));
        for sub in ["cards", "themes"] {
            if let Ok(entries) = fs::read_dir(data_dir.join(sub)) {
                for e in entries.flatten() {
                    let stale = e
                        .file_name()
                        .to_str()
                        .map_or(false, |n| n.starts_with(".staging-"));
                    if stale {
                        let _ = fs::remove_dir_all(e.path());
                    }
                }
            }
        }
        let layout_path = data_dir.join("layout.json");
        let loaded = read_with_backup(&layout_path, |raw| {
            serde_json::from_str::<LayoutConfig>(raw)
                .ok()
                .filter(|l| (!l.pages.is_empty() || !l.cards.is_empty()) && !has_mojibake(l))
        });

        let (layout, needs_save) = match loaded {
            Some(l) => {
                let needs_upgrade = l.version < 3 || l.pages.is_empty();
                (normalize_layout(l), needs_upgrade)
            }
            None => (default_layout(), true),
        };
        if needs_save {
            if let Ok(pretty) = serde_json::to_string_pretty(&layout) {
                let _ = write_atomic(&layout_path, pretty.as_bytes());
            }
        }

        let grokbot_path = data_dir.join("grokbot_status.json");
        let grokbot = read_with_backup(&grokbot_path, |raw| {
            serde_json::from_str::<GrokBotStore>(raw)
                .ok()
                .filter(|g| !g.bots.is_empty())
        })
        .unwrap_or_else(default_grokbot_store);

        let widgets_path = data_dir.join("widgets.json");
        let widgets = read_with_backup(&widgets_path, |raw| {
            serde_json::from_str::<BTreeMap<String, Value>>(raw).ok()
        })
        .unwrap_or_default();

        let pack_configs_path = data_dir.join("pack_configs.json");
        let pack_configs = read_with_backup(&pack_configs_path, |raw| {
            serde_json::from_str::<BTreeMap<String, Value>>(raw).ok()
        })
        .unwrap_or_default();

        let bridge_auth_path = data_dir.join("bridge_auth_sessions.json");
        let bridge_auth = read_with_backup(&bridge_auth_path, |raw| {
            serde_json::from_str::<BTreeMap<String, BridgeAuthSession>>(raw).ok()
        })
        .unwrap_or_default();

        // Last known finance/weather snapshot so cards are not empty right after a reboot.
        let snapshot_cache = read_with_backup(&data_dir.join("snapshot_cache.json"), |raw| {
            serde_json::from_str::<Value>(raw).ok().filter(|v| v.is_object())
        })
        .unwrap_or_else(|| json!({}));

        let sound_logs_path = data_dir.join("sound_logs.json");
        let sound_logs = read_with_backup(&sound_logs_path, |raw| {
            serde_json::from_str::<VecDeque<SoundLogEntry>>(raw).ok().map(|mut q| {
                q.truncate(MAX_SOUND_LOGS);
                q
            })
        })
        .unwrap_or_default();

        let custom_themes_path = data_dir.join("themes.json");
        let custom_themes = read_with_backup(&custom_themes_path, |raw| {
            serde_json::from_str::<Vec<Value>>(raw).ok()
        })
        .unwrap_or_default();

        let pc_config_path = data_dir.join("pc_config.json");
        let pc_config = read_with_backup(&pc_config_path, |raw| {
            serde_json::from_str::<Value>(raw).ok().filter(|v| v.is_object())
        })
        .unwrap_or_else(default_pc_config);

        let (sse_tx, _) = broadcast::channel(64);
        let app = Self {
            data_dir,
            snapshot_cache: Mutex::new(snapshot_cache),
            snapshot_last_persist_ms: Mutex::new(0),
            storage_lock: Mutex::new(()),
            layout: RwLock::new(layout),
            pc_config: RwLock::new(pc_config),
            custom_themes: RwLock::new(custom_themes),
            grokbot: RwLock::new(grokbot),
            widgets: RwLock::new(widgets),
            pack_configs: RwLock::new(pack_configs),
            bridge_auth: RwLock::new(bridge_auth),
            ha_credentials: RwLock::new((String::new(), String::new())),
            info_panel: RwLock::new(BTreeMap::new()),
            sound_logs: RwLock::new(sound_logs),
            state_json: RwLock::new("{}".to_string()),
            config_json: RwLock::new(if initial_config_json.trim().is_empty() {
                "{}".to_string()
            } else {
                initial_config_json
            }),
            sse_tx,
            cmd_queue: Mutex::new(VecDeque::new()),
            cmd_cvar: Condvar::new(),
        };
        app.sync_system_cards();
        app.migrate_legacy_packs();
        app
    }

    fn write_embedded_pack(cards_dir: &std::path::Path, pack: &EmbeddedSystemPack) {
        let dir = cards_dir.join(pack.id);
        let _ = fs::create_dir_all(&dir);
        for (rel, content) in pack.files {
            let target = dir.join(rel);
            if let Some(parent) = target.parent() {
                let _ = fs::create_dir_all(parent);
            }
            let unchanged = fs::read_to_string(&target)
                .ok()
                .map_or(false, |cur| cur == *content);
            if !unchanged {
                let _ = fs::write(&target, content.as_bytes());
            }
        }
    }

    fn embedded_manifest_version(pack: &EmbeddedSystemPack) -> Option<String> {
        let (_, mf) = pack.files.iter().find(|(rel, _)| *rel == "manifest.json")?;
        let v: Value = serde_json::from_str(mf).ok()?;
        v.get("version").and_then(|x| x.as_str()).map(|s| s.to_string())
    }

    fn seed_bundled_default_packs(&self, force: bool) {
        let cards_dir = self.data_dir.join("cards");
        let marker = self.data_dir.join(".bundled_packs_v103");
        let should_seed_all = force || !marker.is_file();
        for pack in BUNDLED_DEFAULT_PACKS {
            if should_seed_all {
                Self::write_embedded_pack(&cards_dir, pack);
            } else {
                let installed_mf = cards_dir.join(pack.id).join("manifest.json");
                if installed_mf.is_file() {
                    let cur_ver = fs::read_to_string(&installed_mf)
                        .ok()
                        .and_then(|s| serde_json::from_str::<Value>(&s).ok())
                        .and_then(|v| v.get("version").and_then(|x| x.as_str()).map(|s| s.to_string()));
                    let emb_ver = Self::embedded_manifest_version(pack);
                    if emb_ver.is_some() && cur_ver != emb_ver {
                        Self::write_embedded_pack(&cards_dir, pack);
                    }
                }
            }
        }
        if should_seed_all {
            let _ = fs::write(&marker, b"1");
        }
    }

    /// Seed or refresh built-in system card packs (base files only; user edits in card_overrides/ stay untouched).
    fn sync_system_cards(&self) {
        let cards_dir = self.data_dir.join("cards");
        for pack in SYSTEM_PACKS {
            Self::write_embedded_pack(&cards_dir, pack);
        }
        self.seed_bundled_default_packs(false);
        // Repair fragmented MediaRecorder MP4 duration/tfdt metadata once if needed
        let wp_mp4 = self.data_dir.join("wallpaper.mp4");
        if wp_mp4.is_file() {
            if let Ok(mut bytes) = fs::read(&wp_mp4) {
                if repair_fragmented_mp4_in_place(&mut bytes) {
                    let _ = write_atomic(&wp_mp4, &bytes);
                }
            }
        }
    }

    /// Rename layout slots of legacy (personalized) pack ids to their generalized replacements.
    /// Only runs for packs whose replacement is actually installed, so no slot ever points to a missing pack.
    fn migrate_legacy_packs(&self) {
        let cards_dir = self.data_dir.join("cards");
        let renames: Vec<(&str, &str)> = LEGACY_PACK_IDS
            .iter()
            .copied()
            .filter(|(_, new)| cards_dir.join(new).join("manifest.json").exists())
            .collect();
        if renames.is_empty() {
            return;
        }
        let Ok(mut layout) = self.layout.read().map(|g| g.clone()) else {
            return;
        };
        let mut changed = false;
        for page in &mut layout.pages {
            for slot in &mut page.cards {
                for (old, new) in &renames {
                    if slot.card_type == format!("custom:{old}") {
                        slot.card_type = format!("custom:{new}");
                        changed = true;
                    }
                }
            }
        }
        if changed {
            let _ = self.save_layout(layout);
        }
        for (old, _) in &renames {
            let dir = cards_dir.join(old);
            if dir.exists() {
                let _ = fs::remove_dir_all(dir);
            }
        }
    }

    /// Merge cached finance/weather into an incoming state when the incoming data is still empty
    /// (e.g. right after boot before the first network fetch), and persist fresh data (throttled).
    fn apply_snapshot_cache(&self, raw_state: &str) -> String {
        let Ok(mut incoming) = serde_json::from_str::<Value>(raw_state) else {
            return raw_state.to_string();
        };
        let Some(obj) = incoming.as_object_mut() else {
            return raw_state.to_string();
        };
        let Ok(mut cache) = self.snapshot_cache.lock() else {
            return raw_state.to_string();
        };

        let mut cache_dirty = false;

        // finance: exchangeRates / stocks (use the cached lists while the incoming ones are still empty)
        if let Some(fin) = obj.get_mut("finance").and_then(|v| v.as_object_mut()) {
            let cache_obj = cache.as_object_mut().unwrap();
            let cached_fin = cache_obj
                .entry("finance".to_string())
                .or_insert_with(|| json!({}));
            if !cached_fin.is_object() {
                *cached_fin = json!({});
            }
            let cf = cached_fin.as_object_mut().unwrap();
            let mut fresh = false;
            for key in ["exchangeRates", "stocks"] {
                let incoming_nonempty = fin
                    .get(key)
                    .and_then(|a| a.as_array())
                    .map_or(false, |a| !a.is_empty());
                if incoming_nonempty {
                    let v = fin.get(key).unwrap().clone();
                    if cf.get(key) != Some(&v) {
                        cf.insert(key.to_string(), v);
                        cache_dirty = true;
                    }
                    fresh = true;
                } else if let Some(cached) = cf
                    .get(key)
                    .filter(|a| a.as_array().map_or(false, |a| !a.is_empty()))
                {
                    fin.insert(key.to_string(), cached.clone());
                }
            }
            if fresh {
                if let Some(u) = fin.get("updatedAt").cloned() {
                    if cf.get("updatedAt") != Some(&u) {
                        cf.insert("updatedAt".to_string(), u);
                        cache_dirty = true;
                    }
                }
            } else if let Some(u) = cf.get("updatedAt") {
                let missing = fin
                    .get("updatedAt")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .is_empty();
                if missing {
                    fin.insert("updatedAt".to_string(), u.clone());
                }
            }
        }
        // weather: use the cached snapshot until a real temperature arrives
        if let Some(w) = obj.get("weather").cloned() {
            let has_temp = w.get("tempC").map_or(false, |t| !t.is_null());
            if has_temp {
                if cache.get("weather") != Some(&w) {
                    cache.as_object_mut().unwrap().insert("weather".to_string(), w);
                    cache_dirty = true;
                }
            } else if let Some(cached) = cache.get("weather").cloned() {
                obj.insert("weather".to_string(), cached);
            }
        }

        if cache_dirty {
            let now = now_epoch_ms();
            if let Ok(mut last) = self.snapshot_last_persist_ms.lock() {
                if now.saturating_sub(*last) >= SNAPSHOT_PERSIST_INTERVAL_MS {
                    *last = now;
                    if let Ok(pretty) = serde_json::to_string(&*cache) {
                        let _ = write_atomic(&self.data_dir.join("snapshot_cache.json"), pretty.as_bytes());
                    }
                }
            }
        }

        serde_json::to_string(&incoming).unwrap_or_else(|_| raw_state.to_string())
    }

    fn enriched_state_json(&self) -> String {
        let base_raw = self
            .state_json
            .read()
            .map(|g| g.clone())
            .unwrap_or_else(|_| "{}".to_string());
        let widgets_val = self
            .widgets
            .read()
            .ok()
            .and_then(|g| serde_json::to_value(&*g).ok())
            .unwrap_or_else(|| json!({}));
        let pack_configs_val = self
            .pack_configs
            .read()
            .ok()
            .and_then(|g| serde_json::to_value(&*g).ok())
            .unwrap_or_else(|| json!({}));
        let (bridge_auth_val, grok_session_auth) = self
            .bridge_auth
            .read()
            .ok()
            .map(|g| {
                let mut summary = serde_json::Map::new();
                let mut grok_ok = false;
                for (k, v) in g.iter() {
                    let ok = !v.cookie.trim().is_empty();
                    if k == "grok" && ok {
                        grok_ok = true;
                    }
                    summary.insert(
                        k.clone(),
                        json!({
                            "authenticated": ok,
                            "updatedAtMs": v.updated_at_ms
                        }),
                    );
                }
                (Value::Object(summary), grok_ok)
            })
            .unwrap_or_else(|| (json!({}), false));
        let mut obj = serde_json::from_str::<Value>(&base_raw).unwrap_or_else(|_| json!({}));
        if let Some(map) = obj.as_object_mut() {
            map.insert("widgets".to_string(), widgets_val);
            map.insert("packConfigs".to_string(), pack_configs_val);
            map.insert("bridgeAuth".to_string(), bridge_auth_val);
            if grok_session_auth {
                map.insert("grokLoggedIn".to_string(), Value::Bool(true));
            }
            serde_json::to_string(&obj).unwrap_or(base_raw)
        } else {
            base_raw
        }
    }

    fn set_bridge_auth_session(&self, raw_key: &str, raw_cookie: &str) -> (String, bool, u64) {
        let key = sanitize_session_key(raw_key);
        if key.is_empty() {
            return (String::new(), false, 0);
        }
        let trimmed = raw_cookie.trim().to_string();
        let (authenticated, updated_at_ms, snapshot) = {
            let mut guard = match self.bridge_auth.write() {
                Ok(g) => g,
                Err(_) => return (key, false, 0),
            };
            if trimmed.is_empty() {
                guard.remove(&key);
                (false, 0u64, guard.clone())
            } else {
                let now = now_epoch_ms();
                guard.insert(
                    key.clone(),
                    BridgeAuthSession {
                        cookie: trimmed,
                        updated_at_ms: now,
                    },
                );
                (true, now, guard.clone())
            }
        };
        if let Ok(pretty) = serde_json::to_string_pretty(&snapshot) {
            let _ = write_atomic(
                &self.data_dir.join("bridge_auth_sessions.json"),
                pretty.as_bytes(),
            );
        }
        let evt = json!({
            "ok": true,
            "sessionKey": key,
            "authenticated": authenticated,
            "updatedAtMs": updated_at_ms
        })
        .to_string();
        let _ = self.sse_tx.send(("bridge_auth".to_string(), evt));
        let enriched = self.enriched_state_json();
        let _ = self.sse_tx.send(("state".to_string(), enriched));
        (key, authenticated, updated_at_ms)
    }

    fn get_bridge_auth_status(&self, raw_key: &str) -> (String, bool, u64) {
        let key = sanitize_session_key(raw_key);
        if key.is_empty() {
            return (String::new(), false, 0);
        }
        self.bridge_auth
            .read()
            .ok()
            .and_then(|g| {
                g.get(&key)
                    .filter(|s| !s.cookie.trim().is_empty())
                    .map(|s| (key.clone(), true, s.updated_at_ms))
            })
            .unwrap_or((key, false, 0))
    }

    fn get_bridge_auth_cookie(&self, raw_key: &str) -> Option<String> {
        let key = sanitize_session_key(raw_key);
        if key.is_empty() {
            return None;
        }
        self.bridge_auth
            .read()
            .ok()
            .and_then(|g| g.get(&key).map(|s| s.cookie.trim().to_string()))
            .filter(|c| !c.is_empty())
    }

    fn is_ws_host_allowed(&self, pack_id: &str, target_host: &str) -> bool {
        let safe_id = sanitize_card_id(pack_id);
        let host = target_host.trim().trim_end_matches('.').to_ascii_lowercase();
        if safe_id.is_empty() || host.is_empty() {
            return false;
        }
        let override_manifest = pack_override_dir(&self.data_dir, &safe_id).join("manifest.json");
        let base_manifest = self.data_dir.join("cards").join(&safe_id).join("manifest.json");
        let chosen = if override_manifest.is_file() {
            override_manifest
        } else if base_manifest.is_file() {
            base_manifest
        } else {
            return false;
        };
        let Ok(raw) = fs::read_to_string(chosen) else {
            return false;
        };
        let Ok(manifest) = serde_json::from_str::<CustomCardManifest>(&raw) else {
            return false;
        };
        manifest.allowed_ws_hosts.iter().any(|allowed| {
            let pat = allowed.trim().trim_end_matches('.').to_ascii_lowercase();
            if pat.is_empty() {
                return false;
            }
            if let Some(base) = pat.strip_prefix("*.") {
                !base.is_empty() && (host == base || host.ends_with(&format!(".{base}")))
            } else {
                host == pat
            }
        })
    }

    fn save_pack_configs(&self, next: BTreeMap<String, Value>) -> Result<String, String> {
        let serialized = serde_json::to_string(&next).map_err(|e| e.to_string())?;
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        let _ = write_atomic(&self.data_dir.join("pack_configs.json"), pretty.as_bytes());
        if let Ok(mut guard) = self.pack_configs.write() {
            *guard = next;
        }
        let _ = self.sse_tx.send(("pack_configs".to_string(), serialized.clone()));
        let enriched = self.enriched_state_json();
        let _ = self.sse_tx.send(("state".to_string(), enriched));
        Ok(serialized)
    }

    fn save_widgets(&self, next: BTreeMap<String, Value>) -> Result<String, String> {
        let serialized = serde_json::to_string(&next).map_err(|e| e.to_string())?;
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        let _ = write_atomic(&self.data_dir.join("widgets.json"), pretty.as_bytes());
        if let Ok(mut guard) = self.widgets.write() {
            *guard = next;
        }
        let _ = self.sse_tx.send(("widgets".to_string(), serialized.clone()));
        let enriched = self.enriched_state_json();
        let _ = self.sse_tx.send(("state".to_string(), enriched));
        Ok(serialized)
    }

    fn save_grokbot(&self, next: GrokBotStore) -> Result<String, String> {
        let serialized = serde_json::to_string(&next).map_err(|e| e.to_string())?;
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        let _ = write_atomic(&self.data_dir.join("grokbot_status.json"), pretty.as_bytes());
        if let Ok(mut guard) = self.grokbot.write() {
            *guard = next;
        }
        let _ = self.sse_tx.send(("grokbot".to_string(), serialized.clone()));
        Ok(serialized)
    }

    fn save_layout(&self, next: LayoutConfig) -> Result<(), String> {
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        write_atomic(&self.data_dir.join("layout.json"), pretty.as_bytes()).map_err(|e| e.to_string())?;
        if let Ok(mut guard) = self.layout.write() {
            *guard = next;
        }
        let _ = self.sse_tx.send(("layout".to_string(), pretty));
        Ok(())
    }

    fn save_custom_themes(&self, next: Vec<Value>) -> Result<(), String> {
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        write_atomic(&self.data_dir.join("themes.json"), pretty.as_bytes()).map_err(|e| e.to_string())?;
        if let Ok(mut guard) = self.custom_themes.write() {
            *guard = next;
        }
        let payload = self.themes_payload_json();
        let _ = self.sse_tx.send(("themes".to_string(), payload));
        Ok(())
    }

    fn find_wallpaper_path(&self) -> Option<PathBuf> {
        for ext in ["webp", "png", "jpg", "jpeg", "gif", "mp4", "webm"] {
            let p = self.data_dir.join(format!("wallpaper.{ext}"));
            if p.is_file() {
                return Some(p);
            }
        }
        None
    }

    fn find_pc_wallpaper_path(&self) -> Option<PathBuf> {
        for ext in ["webp", "png", "jpg", "jpeg", "gif", "mp4", "webm"] {
            let p = self.data_dir.join(format!("pc_wallpaper.{ext}"));
            if p.is_file() {
                return Some(p);
            }
        }
        None
    }

    fn clear_pc_wallpapers(&self) {
        for old_ext in ["webp", "png", "jpg", "jpeg", "gif", "mp4", "webm"] {
            let p = self.data_dir.join(format!("pc_wallpaper.{old_ext}"));
            if p.exists() {
                let _ = fs::remove_file(&p);
            }
        }
        let web_dir = self.data_dir.join("pc_wallpaper_web");
        if web_dir.exists() {
            let _ = fs::remove_dir_all(&web_dir);
        }
    }

    fn pc_wallpaper_meta(&self) -> (String, String, String, Value) {
        if let Some(p) = self.find_pc_wallpaper_path() {
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("jpg")
                .to_ascii_lowercase();
            let kind = if ext == "mp4" || ext == "webm" {
                "video".to_string()
            } else {
                "image".to_string()
            };
            let mtime = fs::metadata(&p)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or_else(now_epoch_ms);
            let url = format!("/api/pc/wallpaper?t={mtime}");
            return (url.clone(), kind, url, json!({ "ext": ext }));
        }
        if let Some((url, preview_url, meta)) = self.inspect_pc_web_wallpaper() {
            return (url, "web".to_string(), preview_url, meta);
        }
        (String::new(), String::new(), String::new(), Value::Null)
    }

    fn pc_config_payload_value(&self) -> Value {
        let mut cfg = self
            .pc_config
            .read()
            .map(|g| g.clone())
            .unwrap_or_else(|_| default_pc_config());
        let (wp_url, wp_kind, wp_preview, wp_meta) = self.pc_wallpaper_meta();
        if let Some(obj) = cfg.as_object_mut() {
            obj.insert("pcWallpaperUrl".to_string(), json!(wp_url));
            obj.insert("pcWallpaperKind".to_string(), json!(wp_kind));
            obj.insert("pcWallpaperPreviewUrl".to_string(), json!(wp_preview));
            obj.insert("pcWallpaperMeta".to_string(), wp_meta);
        }
        cfg
    }

    fn save_pc_config(&self, mut next: Value) -> Result<Value, String> {
        if !next.is_object() {
            return Err("JSON 객체가 필요합니다.".to_string());
        }
        let mut merged = default_pc_config();
        if let (Some(dst), Some(src)) = (merged.as_object_mut(), next.as_object_mut()) {
            for (k, v) in src.iter() {
                if matches!(
                    k.as_str(),
                    "pcWallpaperUrl"
                        | "pcWallpaperKind"
                        | "pcWallpaperPreviewUrl"
                        | "pcWallpaperMeta"
                ) {
                    continue;
                }
                dst.insert(k.clone(), v.clone());
            }
        }
        let pretty = serde_json::to_string_pretty(&merged).map_err(|e| e.to_string())?;
        write_atomic(&self.data_dir.join("pc_config.json"), pretty.as_bytes())
            .map_err(|e| e.to_string())?;
        if let Ok(mut guard) = self.pc_config.write() {
            *guard = merged;
        }
        let payload = self.pc_config_payload_value();
        if let Ok(s) = serde_json::to_string(&payload) {
            let _ = self.sse_tx.send(("pc_config".to_string(), s));
        }
        Ok(payload)
    }

    fn inspect_web_wallpaper_in_dir(&self, dir_name: &str, url_prefix: &str) -> Option<(String, String, Value)> {
        let dir = self.data_dir.join(dir_name);
        if !dir.is_dir() {
            return None;
        }
        let mtime = fs::metadata(&dir)
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as u64)
            .unwrap_or_else(now_epoch_ms);
        let pj = fs::read_to_string(dir.join("project.json"))
            .ok()
            .and_then(|s| serde_json::from_str::<Value>(&s).ok());
        let entry = pj
            .as_ref()
            .and_then(|v| v.get("file").and_then(|x| x.as_str()))
            .map(|s| s.trim().replace('\\', "/"))
            .filter(|s| !s.is_empty() && is_safe_rel_path(std::path::Path::new(s)) && dir.join(s).is_file())
            .or_else(|| {
                if dir.join("index.html").is_file() {
                    Some("index.html".to_string())
                } else {
                    None
                }
            })?;
        let preview_rel = pj
            .as_ref()
            .and_then(|v| v.get("preview").and_then(|x| x.as_str()))
            .map(|s| s.trim().replace('\\', "/"))
            .filter(|s| !s.is_empty() && is_safe_rel_path(std::path::Path::new(s)) && dir.join(s).is_file())
            .or_else(|| {
                ["preview.gif", "preview.jpg", "preview.png", "preview.webp"]
                    .iter()
                    .find(|f| dir.join(f).is_file())
                    .map(|s| s.to_string())
            });
        let title = pj
            .as_ref()
            .and_then(|v| v.get("title").and_then(|x| x.as_str()))
            .unwrap_or("라이브 웹 배경화면")
            .trim()
            .to_string();
        let props = pj
            .as_ref()
            .and_then(|v| v.get("general"))
            .and_then(|g| g.get("properties"))
            .cloned()
            .unwrap_or_else(|| json!({}));
        let url = format!("{url_prefix}/{entry}?t={mtime}");
        let preview_url = preview_rel
            .map(|r| format!("{url_prefix}/{r}?t={mtime}"))
            .unwrap_or_default();
        let meta = json!({
            "title": title,
            "entry": entry,
            "properties": props
        });
        Some((url, preview_url, meta))
    }

    fn inspect_web_wallpaper(&self) -> Option<(String, String, Value)> {
        self.inspect_web_wallpaper_in_dir("wallpaper_web", "/wallpaper-web")
    }

    fn inspect_pc_web_wallpaper(&self) -> Option<(String, String, Value)> {
        self.inspect_web_wallpaper_in_dir("pc_wallpaper_web", "/pc-wallpaper-web")
    }

    fn read_theme_pack_file(&self, safe_id: &str, rel: &str) -> Option<String> {
        let rel_path = std::path::Path::new(rel);
        if !is_safe_rel_path(rel_path) {
            return None;
        }
        let ov = self.data_dir.join("theme_overrides").join(safe_id).join(rel_path);
        if ov.is_file() {
            return fs::read_to_string(&ov).ok();
        }
        let base = self.data_dir.join("themes").join(safe_id).join(rel_path);
        fs::read_to_string(&base).ok()
    }

    fn list_theme_packs(&self) -> Vec<Value> {
        let themes_dir = self.data_dir.join("themes");
        let Ok(entries) = fs::read_dir(&themes_dir) else {
            return Vec::new();
        };
        let mut out = Vec::new();
        for entry in entries.flatten() {
            let path = entry.path();
            if !path.is_dir() {
                continue;
            }
            let Some(dir_name) = path.file_name().and_then(|n| n.to_str()) else {
                continue;
            };
            if dir_name.starts_with('.') {
                continue;
            }
            let safe_id = sanitize_card_id(dir_name);
            let Some(raw_json) = self.read_theme_pack_file(&safe_id, "theme.json") else {
                continue;
            };
            let Ok(mut meta) = serde_json::from_str::<Value>(&raw_json) else {
                continue;
            };
            let Some(obj) = meta.as_object_mut() else {
                continue;
            };
            let pack_id = format!("pack-{safe_id}");
            let mtime = fs::metadata(&path)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or_else(now_epoch_ms);
            obj.insert("id".to_string(), json!(pack_id));
            obj.insert("packId".to_string(), json!(safe_id));
            obj.insert("isPack".to_string(), json!(true));
            obj.insert(
                "hasOverrides".to_string(),
                json!(dir_has_any_file(&self.data_dir.join("theme_overrides").join(&safe_id))),
            );

            // Optional bundled theme.css / card.css
            if let Some(tcss) = self.read_theme_pack_file(&safe_id, "theme.css") {
                if !tcss.trim().is_empty() {
                    obj.insert("themeCss".to_string(), json!(tcss));
                }
            }
            if let Some(ccss) = self.read_theme_pack_file(&safe_id, "card.css") {
                if !ccss.trim().is_empty() {
                    obj.insert("cardCss".to_string(), json!(ccss));
                }
            }

            // Optional bundled wallpaper (image or video)
            let explicit_wp = obj
                .get("wallpaper")
                .and_then(|v| v.as_str())
                .map(|s| s.trim().replace('\\', "/"))
                .unwrap_or_default();
            let wp_rel = if !explicit_wp.is_empty()
                && is_safe_rel_path(std::path::Path::new(&explicit_wp))
                && (self.data_dir.join("theme_overrides").join(&safe_id).join(&explicit_wp).is_file()
                    || path.join(&explicit_wp).is_file())
            {
                Some(explicit_wp)
            } else {
                [
                    "wallpaper.mp4",
                    "wallpaper.webm",
                    "wallpaper.webp",
                    "wallpaper.png",
                    "wallpaper.jpg",
                    "wallpaper.jpeg",
                    "wallpaper.gif",
                ]
                .iter()
                .find(|f| {
                    self.data_dir.join("theme_overrides").join(&safe_id).join(f).is_file()
                        || path.join(f).is_file()
                })
                .map(|s| s.to_string())
            };
            if let Some(rel) = wp_rel {
                let lower_rel = rel.to_ascii_lowercase();
                let wp_kind = if lower_rel.ends_with(".mp4") || lower_rel.ends_with(".webm") {
                    "video"
                } else {
                    "image"
                };
                obj.insert(
                    "wallpaperUrl".to_string(),
                    json!(format!("/themes/{safe_id}/{rel}?v={mtime}")),
                );
                obj.insert("wallpaperKind".to_string(), json!(wp_kind));
            }

            // Optional bundled custom fontFace: { family, file }
            if let Some(ff) = obj.get("fontFace").and_then(|v| v.as_object()).cloned() {
                let family = ff.get("family").and_then(|v| v.as_str()).unwrap_or("").trim();
                let file = ff
                    .get("file")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .trim()
                    .replace('\\', "/");
                if !family.is_empty()
                    && !file.is_empty()
                    && is_safe_rel_path(std::path::Path::new(&file))
                    && (self.data_dir.join("theme_overrides").join(&safe_id).join(&file).is_file()
                        || path.join(&file).is_file())
                {
                    obj.insert(
                        "fontFaceResolved".to_string(),
                        json!({
                            "family": family,
                            "url": format!("/themes/{safe_id}/{file}?v={mtime}")
                        }),
                    );
                }
            }

            out.push(meta);
        }
        out.sort_by(|a, b| {
            let na = a.get("name").and_then(|v| v.as_str()).unwrap_or("");
            let nb = b.get("name").and_then(|v| v.as_str()).unwrap_or("");
            na.cmp(nb)
        });
        out
    }

    fn wallpaper_library_dir(&self) -> PathBuf {
        self.data_dir.join("wallpaper_library")
    }

    fn load_wallpaper_library(&self) -> Vec<WallpaperLibEntry> {
        let dir = self.wallpaper_library_dir();
        let idx_path = dir.join("index.json");
        let mut items: Vec<WallpaperLibEntry> = fs::read_to_string(&idx_path)
            .ok()
            .and_then(|raw| serde_json::from_str::<Vec<WallpaperLibEntry>>(&raw).ok())
            .unwrap_or_default();
        items.retain(|it| {
            let safe = sanitize_card_id(&it.id);
            !safe.is_empty() && dir.join(format!("{safe}.{}", it.ext)).is_file()
        });
        items.sort_by(|a, b| b.created_at_ms.cmp(&a.created_at_ms));
        items
    }

    fn save_wallpaper_library(&self, items: &[WallpaperLibEntry]) -> Result<(), String> {
        let dir = self.wallpaper_library_dir();
        fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        let pretty = serde_json::to_string_pretty(items).map_err(|e| e.to_string())?;
        write_atomic(&dir.join("index.json"), pretty.as_bytes()).map_err(|e| e.to_string())
    }

    fn wallpaper_library_payload(&self) -> Vec<Value> {
        self.load_wallpaper_library()
            .into_iter()
            .map(|it| {
                let url = format!("/api/themes/wallpapers/{}/media?t={}", it.id, it.created_at_ms);
                json!({
                    "id": it.id,
                    "name": it.name,
                    "kind": it.kind,
                    "ext": it.ext,
                    "sizeBytes": it.size_bytes,
                    "createdAtMs": it.created_at_ms,
                    "url": url
                })
            })
            .collect()
    }

    fn themes_payload_value(&self) -> Value {
        let custom = self
            .custom_themes
            .read()
            .map(|g| g.clone())
            .unwrap_or_default();
        let packs = self.list_theme_packs();
        let wp_lib = self.wallpaper_library_payload();
        let web_info = self.inspect_web_wallpaper();
        let (has_web_src, web_src_url, web_src_preview, web_src_meta) = match &web_info {
            Some((u, p, m)) => (true, u.clone(), p.clone(), m.clone()),
            None => (false, String::new(), String::new(), Value::Null),
        };
        if let Some(p) = self.find_wallpaper_path() {
            let mtime = fs::metadata(&p)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or_else(now_epoch_ms);
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let kind = if ext == "mp4" || ext == "webm" {
                "video"
            } else {
                "image"
            };
            let url = format!("/api/themes/wallpaper?t={mtime}");
            return json!({
                "custom": custom,
                "packs": packs,
                "wallpaperLibrary": wp_lib,
                "hasWallpaper": true,
                "wallpaperKind": kind,
                "wallpaperUrl": url,
                "wallpaperPreviewUrl": url,
                "wallpaperMeta": json!({ "ext": ext }),
                "hasWebSource": has_web_src,
                "webSourceUrl": web_src_url,
                "webSourcePreviewUrl": web_src_preview,
                "webSourceMeta": web_src_meta
            });
        }
        if let Some((url, preview_url, meta)) = web_info {
            return json!({
                "custom": custom,
                "packs": packs,
                "wallpaperLibrary": wp_lib,
                "hasWallpaper": true,
                "wallpaperKind": "web",
                "wallpaperUrl": url,
                "wallpaperPreviewUrl": preview_url,
                "wallpaperMeta": meta,
                "hasWebSource": true,
                "webSourceUrl": url,
                "webSourcePreviewUrl": preview_url,
                "webSourceMeta": meta
            });
        }
        json!({
            "custom": custom,
            "packs": packs,
            "wallpaperLibrary": wp_lib,
            "hasWallpaper": false,
            "wallpaperKind": "",
            "wallpaperUrl": "",
            "wallpaperPreviewUrl": "",
            "wallpaperMeta": null,
            "hasWebSource": false,
            "webSourceUrl": "",
            "webSourcePreviewUrl": "",
            "webSourceMeta": null
        })
    }

    fn themes_payload_json(&self) -> String {
        serde_json::to_string(&self.themes_payload_value()).unwrap_or_else(|_| "{}".to_string())
    }

    fn push_command(&self, cmd_json: String) {
        if let Ok(mut q) = self.cmd_queue.lock() {
            q.push_back(cmd_json);
            self.cmd_cvar.notify_one();
        }
    }

    fn wait_next_command(&self) -> String {
        let mut guard = match self.cmd_queue.lock() {
            Ok(g) => g,
            Err(p) => p.into_inner(),
        };
        loop {
            if let Some(cmd) = guard.pop_front() {
                return cmd;
            }
            guard = match self.cmd_cvar.wait(guard) {
                Ok(g) => g,
                Err(p) => p.into_inner(),
            };
        }
    }

    fn list_custom_cards(&self) -> Vec<CustomCardManifest> {
        let mut out = Vec::new();
        let cards_dir = self.data_dir.join("cards");
        let Ok(entries) = fs::read_dir(cards_dir) else {
            return out;
        };
        for entry in entries.flatten() {
            let p = entry.path();
            let hidden = p
                .file_name()
                .and_then(|n| n.to_str())
                .map_or(false, |n| n.starts_with('.'));
            if p.is_dir() && !hidden {
                let folder_id = p
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("")
                    .to_string();
                let override_manifest = pack_override_dir(&self.data_dir, &folder_id).join("manifest.json");
                let base_manifest = p.join("manifest.json");
                let chosen = if override_manifest.is_file() {
                    override_manifest
                } else {
                    base_manifest
                };
                if let Ok(raw) = fs::read_to_string(chosen) {
                    if let Ok(mut m) = serde_json::from_str::<CustomCardManifest>(&raw) {
                        let safe_id = sanitize_card_id(&m.id);
                        m.system_builtin = is_system_pack(&safe_id);
                        m.has_overrides = pack_has_overrides(&self.data_dir, &safe_id);
                        out.push(m);
                    }
                }
            }
        }
        out.sort_by(|a, b| {
            b.system_builtin
                .cmp(&a.system_builtin)
                .then_with(|| a.name.cmp(&b.name))
        });
        out
    }
}

fn sanitize_session_key(raw: &str) -> String {
    let cleaned: String = raw
        .trim()
        .to_ascii_lowercase()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(48)
        .collect();
    cleaned.trim_matches(|c| c == '-' || c == '_').to_string()
}

fn sanitize_card_id(raw: &str) -> String {
    let cleaned: String = raw
        .trim()
        .to_lowercase()
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else {
                '-'
            }
        })
        .collect();
    let trimmed = cleaned.trim_matches('-').to_string();
    if trimmed.is_empty() {
        format!(
            "card-{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(1)
        )
    } else {
        trimmed.chars().take(48).collect()
    }
}

fn is_safe_rel_path(path: &std::path::Path) -> bool {
    if path.is_absolute() {
        return false;
    }
    for comp in path.components() {
        match comp {
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => return false,
            _ => {}
        }
    }
    true
}

fn mime_for_path(path: &std::path::Path) -> &'static str {
    match path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .as_deref()
    {
        Some("html") | Some("htm") => "text/html; charset=utf-8",
        Some("css") => "text/css; charset=utf-8",
        Some("js") | Some("mjs") => "application/javascript; charset=utf-8",
        Some("json") => "application/json; charset=utf-8",
        Some("svg") => "image/svg+xml",
        Some("png") => "image/png",
        Some("jpg") | Some("jpeg") => "image/jpeg",
        Some("webp") => "image/webp",
        Some("gif") => "image/gif",
        Some("woff2") => "font/woff2",
        Some("woff") => "font/woff",
        Some("ttf") => "font/ttf",
        Some("otf") => "font/otf",
        Some("mp3") => "audio/mpeg",
        Some("wav") => "audio/wav",
        Some("ogg") | Some("oga") => "audio/ogg",
        Some("m4a") => "audio/mp4",
        Some("aac") => "audio/aac",
        Some("flac") => "audio/flac",
        Some("webm") => "video/webm",
        Some("mp4") | Some("m4v") => "video/mp4",
        Some("ogv") => "video/ogg",
        Some("wasm") => "application/wasm",
        Some("atlas") | Some("txt") => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    }
}

fn default_pc_config() -> Value {
    json!({
        "resolution": "16:9",
        "fitMode": "contain",
        "maxPages": 4,
        "pageIds": [],
        "theme": "inherit",
        "wallpaperSource": "theme",
        "wallpaperDimPct": 45,
        "wallpaperBlurPx": 0,
        "wallpaperFit": "cover",
        "wallpaperPosX": 50,
        "wallpaperPosY": 50,
        "wallpaperZoom": 100,
        "wallpaperWebQuality": "1080p",
        "wallpaperWebFps": 60,
        "wallpaperProps": {},
        "showTopBar": true,
        "showPageHeaders": true,
        "columnStyle": "glass",
        "columnGapPx": 18,
        "columnRadiusPx": 22
    })
}

// ---------------- HTTP Handlers ----------------

async fn serve_dashboard() -> Html<&'static str> {
    Html(DASHBOARD_HTML)
}

async fn serve_pc_dashboard() -> impl IntoResponse {
    let html = PC_DASHBOARD_HTML.get_or_init(|| {
        let head_inject = format!(
            "<script>window.__FRONT_PC_MODE__=true;window.__PC_BOOT_DEFER__=true;</script>\n  <style id=\"pcModeCss\">\n{PC_MODE_CSS}\n  </style>\n</head>"
        );
        let body_inject = format!(
            "\n  <script id=\"pcModeJs\">\n{PC_MODE_JS}\n  </script>\n</body>"
        );
        DASHBOARD_HTML
            .replacen(
                "<title>FrontLauncher Dashboard</title>",
                "<title>FrontLauncher PC Dashboard</title>",
                1,
            )
            .replacen("</head>", &head_inject, 1)
            .replacen("</body>", &body_inject, 1)
    });
    (
        [
            (header::CONTENT_TYPE, "text/html; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store"),
        ],
        html.as_str(),
    )
}

async fn api_get_pc_config(State(app): State<Arc<AppState>>) -> Json<Value> {
    Json(app.pc_config_payload_value())
}

async fn api_put_pc_config(
    State(app): State<Arc<AppState>>,
    Json(body): Json<Value>,
) -> impl IntoResponse {
    match app.save_pc_config(body) {
        Ok(cfg) => (StatusCode::OK, Json(json!({ "ok": true, "config": cfg }))),
        Err(e) => (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": e })),
        ),
    }
}

async fn api_get_pc_wallpaper(
    State(app): State<Arc<AppState>>,
    req_headers: HeaderMap,
) -> Response {
    let Some(path) = app.find_pc_wallpaper_path() else {
        return (StatusCode::NOT_FOUND, "No PC wallpaper").into_response();
    };
    serve_file_with_range(&path, &req_headers)
}

async fn api_upload_pc_wallpaper(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    const MAX_PC_UPLOAD_BYTES: u64 = 1024 * 1024 * 1024; // 1 GB streaming limit
    const MAX_PC_ZIP_UNPACK_BYTES: u64 = 1536 * 1024 * 1024; // 1.5 GB unpacked limit

    let tmp_path = app
        .data_dir
        .join(format!(".staging-pc-wp-upload-{}.tmp", now_epoch_ms()));
    let mut file_name = String::new();
    let mut header_buf: Vec<u8> = Vec::with_capacity(64);
    let mut total_written: u64 = 0;
    let mut got_file = false;

    while let Ok(Some(mut field)) = multipart.next_field().await {
        let field_name = field.name().unwrap_or("").to_lowercase();
        let fname = field.file_name().unwrap_or("").to_string();
        if (field_name == "file" || field_name == "wallpaper" || !fname.is_empty()) && !got_file {
            got_file = true;
            file_name = fname;
            let mut out_file = match fs::File::create(&tmp_path) {
                Ok(f) => std::io::BufWriter::with_capacity(256 * 1024, f),
                Err(e) => {
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(json!({ "ok": false, "error": format!("임시 파일 생성 실패: {e}") })),
                    );
                }
            };
            loop {
                match field.chunk().await {
                    Ok(Some(chunk)) => {
                        if header_buf.len() < 64 {
                            let need = 64 - header_buf.len();
                            header_buf.extend_from_slice(&chunk[..chunk.len().min(need)]);
                        }
                        total_written += chunk.len() as u64;
                        if total_written > MAX_PC_UPLOAD_BYTES {
                            drop(out_file);
                            let _ = fs::remove_file(&tmp_path);
                            return (
                                StatusCode::PAYLOAD_TOO_LARGE,
                                Json(json!({ "ok": false, "error": "PC 배경 파일은 최대 1GB 이하만 업로드할 수 있습니다." })),
                            );
                        }
                        if let Err(e) = out_file.write_all(&chunk) {
                            drop(out_file);
                            let _ = fs::remove_file(&tmp_path);
                            return (
                                StatusCode::INTERNAL_SERVER_ERROR,
                                Json(json!({ "ok": false, "error": format!("디스크 쓰기 실패(저장공간 부족 확인): {e}") })),
                            );
                        }
                    }
                    Ok(None) => break,
                    Err(e) => {
                        drop(out_file);
                        let _ = fs::remove_file(&tmp_path);
                        return (
                            StatusCode::BAD_REQUEST,
                            Json(json!({ "ok": false, "error": format!("파일 스트리밍 수신 실패: {e}") })),
                        );
                    }
                }
            }
            if let Err(e) = out_file.flush() {
                drop(out_file);
                let _ = fs::remove_file(&tmp_path);
                return (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    Json(json!({ "ok": false, "error": format!("디스크 플러시 실패: {e}") })),
                );
            }
        }
    }

    if !got_file || total_written == 0 {
        let _ = fs::remove_file(&tmp_path);
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "업로드할 이미지, MP4/WEBM, 또는 Wallpaper Engine 웹 배경(.zip)이 필요합니다." })),
        );
    }

    let Some(ext) = detect_wallpaper_media_ext(&header_buf, &file_name) else {
        let _ = fs::remove_file(&tmp_path);
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "PNG/JPG/WEBP/GIF 이미지, MP4/WEBM 영상, 또는 Wallpaper Engine 웹 배경(.zip)만 지원합니다." })),
        );
    };

    if ext == "zip" {
        let zip_file = match fs::File::open(&tmp_path) {
            Ok(f) => f,
            Err(e) => {
                let _ = fs::remove_file(&tmp_path);
                return (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    Json(json!({ "ok": false, "error": format!("ZIP 열기 실패: {e}") })),
                );
            }
        };
        let mut archive = match zip::ZipArchive::new(zip_file) {
            Ok(a) => a,
            Err(e) => {
                let _ = fs::remove_file(&tmp_path);
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "ok": false, "error": format!("유효한 ZIP 파일이 아닙니다: {e}") })),
                );
            }
        };

        // Pass 1: inspect entry names without loading file contents into RAM
        let mut entry_indices: Vec<(usize, String)> = Vec::new();
        for i in 0..archive.len() {
            let Ok(f) = archive.by_index(i) else { continue };
            if f.is_dir() {
                continue;
            }
            let raw_name = f.name().replace('\\', "/");
            if raw_name.starts_with("__MACOSX/")
                || raw_name.ends_with("/.DS_Store")
                || raw_name == ".DS_Store"
            {
                continue;
            }
            entry_indices.push((i, raw_name));
        }
        if entry_indices.is_empty() {
            let _ = fs::remove_file(&tmp_path);
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "ZIP 파일이 비어 있습니다." })),
            );
        }
        let strip_prefix: Option<String> = {
            let first_segs: Vec<&str> = entry_indices
                .iter()
                .filter_map(|(_, n)| n.split('/').next())
                .collect();
            let all_nested = entry_indices.iter().all(|(_, n)| n.contains('/'));
            if all_nested
                && !first_segs.is_empty()
                && first_segs.iter().all(|s| *s == first_segs[0])
            {
                Some(format!("{}/", first_segs[0]))
            } else {
                None
            }
        };
        let mut normalized: Vec<(usize, String)> = Vec::new();
        for (idx, name) in entry_indices {
            let rel = match &strip_prefix {
                Some(pref) => name.strip_prefix(pref).unwrap_or(&name).to_string(),
                None => name,
            };
            if rel.is_empty() || !is_safe_rel_path(std::path::Path::new(&rel)) {
                continue;
            }
            normalized.push((idx, rel));
        }

        // Read small project.json if present
        let pj_val: Option<Value> = normalized
            .iter()
            .find(|(_, rel)| rel == "project.json")
            .and_then(|(idx, _)| {
                let mut f = archive.by_index(*idx).ok()?;
                let mut buf = Vec::new();
                f.read_to_end(&mut buf).ok()?;
                serde_json::from_slice::<Value>(&buf).ok()
            });

        if let Some(ref pj) = pj_val {
            let we_type = pj
                .get("type")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            if we_type == "scene" {
                let _ = fs::remove_file(&tmp_path);
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({
                        "ok": false,
                        "error": "Wallpaper Engine 'Scene(.pkg)' 포맷은 브라우저에서 직접 실행할 수 없습니다. 웹 월페이퍼(.zip) 또는 MP4/WEBM 영상으로 올려주세요."
                    })),
                );
            }
            if we_type == "video" {
                if let Some(vfile) = pj.get("file").and_then(|v| v.as_str()) {
                    let vnorm = vfile.trim().replace('\\', "/");
                    if let Some((vidx, _)) = normalized.iter().find(|(_, n)| n.eq_ignore_ascii_case(&vnorm)) {
                        let vext = if vnorm.to_ascii_lowercase().ends_with(".webm") {
                            "webm"
                        } else {
                            "mp4"
                        };
                        let stage_vid = app.data_dir.join(format!(".staging-pc-vid-{}.{vext}", now_epoch_ms()));
                        let extract_ok = (|| -> Result<(), String> {
                            let mut f = archive.by_index(*vidx).map_err(|e| e.to_string())?;
                            let out = fs::File::create(&stage_vid).map_err(|e| e.to_string())?;
                            let mut w = std::io::BufWriter::with_capacity(256 * 1024, out);
                            std::io::copy(&mut f, &mut w).map_err(|e| e.to_string())?;
                            w.flush().map_err(|e| e.to_string())?;
                            Ok(())
                        })();
                        let _ = fs::remove_file(&tmp_path);
                        if let Err(e) = extract_ok {
                            let _ = fs::remove_file(&stage_vid);
                            return (
                                StatusCode::INTERNAL_SERVER_ERROR,
                                Json(json!({ "ok": false, "error": format!("비디오 추출 실패: {e}") })),
                            );
                        }
                        app.clear_pc_wallpapers();
                        let dst = app.data_dir.join(format!("pc_wallpaper.{vext}"));
                        if let Err(e) = fs::rename(&stage_vid, &dst) {
                            let _ = fs::remove_file(&stage_vid);
                            return (
                                StatusCode::INTERNAL_SERVER_ERROR,
                                Json(json!({ "ok": false, "error": format!("저장 실패: {e}") })),
                            );
                        }
                        let (url, kind, preview, meta) = app.pc_wallpaper_meta();
                        let payload = app.pc_config_payload_value();
                        if let Ok(s) = serde_json::to_string(&payload) {
                            let _ = app.sse_tx.send(("pc_config".to_string(), s));
                        }
                        return (
                            StatusCode::OK,
                            Json(json!({ "ok": true, "url": url, "kind": kind, "previewUrl": preview, "meta": meta })),
                        );
                    }
                }
            }
        }

        let entry_name = pj_val
            .as_ref()
            .and_then(|v| v.get("file").and_then(|x| x.as_str()))
            .map(|s| s.trim().replace('\\', "/"))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "index.html".to_string());
        if !normalized.iter().any(|(_, n)| n == &entry_name) {
            let _ = fs::remove_file(&tmp_path);
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("웹 월페이퍼 진입 파일({entry_name})이 ZIP 안에 없습니다.") })),
            );
        }

        let staging = app
            .data_dir
            .join(format!(".staging-pc-wpweb-{}", now_epoch_ms()));
        let _ = fs::create_dir_all(&staging);
        let mut unpacked_total: u64 = 0;
        for (idx, rel) in normalized {
            let out = staging.join(&rel);
            if let Some(parent) = out.parent() {
                let _ = fs::create_dir_all(parent);
            }
            let copy_res = (|| -> Result<u64, String> {
                let mut f = archive.by_index(idx).map_err(|e| e.to_string())?;
                let file = fs::File::create(&out).map_err(|e| e.to_string())?;
                let mut w = std::io::BufWriter::with_capacity(128 * 1024, file);
                let n = std::io::copy(&mut f, &mut w).map_err(|e| e.to_string())?;
                w.flush().map_err(|e| e.to_string())?;
                Ok(n)
            })();
            match copy_res {
                Ok(n) => {
                    unpacked_total += n;
                    if unpacked_total > MAX_PC_ZIP_UNPACK_BYTES {
                        let _ = fs::remove_dir_all(&staging);
                        let _ = fs::remove_file(&tmp_path);
                        return (
                            StatusCode::PAYLOAD_TOO_LARGE,
                            Json(json!({ "ok": false, "error": "압축 해제 크기가 1.5GB를 초과합니다." })),
                        );
                    }
                }
                Err(e) => {
                    let _ = fs::remove_dir_all(&staging);
                    let _ = fs::remove_file(&tmp_path);
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(json!({ "ok": false, "error": format!("압축 해제 실패: {e}") })),
                    );
                }
            }
        }
        drop(archive);
        let _ = fs::remove_file(&tmp_path);

        app.clear_pc_wallpapers();
        let dst = app.data_dir.join("pc_wallpaper_web");
        if let Err(e) = fs::rename(&staging, &dst) {
            let _ = fs::remove_dir_all(&staging);
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "ok": false, "error": format!("PC 웹 월페이퍼 배치 실패: {e}") })),
            );
        }
        let (url, kind, preview, meta) = app.pc_wallpaper_meta();
        let payload = app.pc_config_payload_value();
        if let Ok(s) = serde_json::to_string(&payload) {
            let _ = app.sse_tx.send(("pc_config".to_string(), s));
        }
        return (
            StatusCode::OK,
            Json(json!({ "ok": true, "url": url, "kind": kind, "previewUrl": preview, "meta": meta })),
        );
    }

    // For smaller MP4s (<= 64MB), repair MediaRecorder fragmented moov duration if needed;
    // large PC MP4s (> 64MB) skip RAM copy and move directly on disk.
    if ext == "mp4" && total_written <= 64 * 1024 * 1024 {
        if let Ok(mut bytes) = fs::read(&tmp_path) {
            if repair_fragmented_mp4_in_place(&mut bytes) {
                let _ = write_atomic(&tmp_path, &bytes);
            }
        }
    }
    app.clear_pc_wallpapers();
    let dst = app.data_dir.join(format!("pc_wallpaper.{ext}"));
    if let Err(e) = fs::rename(&tmp_path, &dst) {
        let _ = fs::remove_file(&tmp_path);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("저장 실패: {e}") })),
        );
    }
    let (url, kind, preview, meta) = app.pc_wallpaper_meta();
    let payload = app.pc_config_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("pc_config".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({ "ok": true, "url": url, "kind": kind, "previewUrl": preview, "meta": meta })),
    )
}

async fn api_delete_pc_wallpaper(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    app.clear_pc_wallpapers();
    let payload = app.pc_config_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("pc_config".to_string(), s));
    }
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn serve_studio() -> Html<&'static str> {
    Html(STUDIO_HTML)
}

async fn serve_card_sdk() -> impl IntoResponse {
    (
        [(header::CONTENT_TYPE, "application/javascript; charset=utf-8")],
        CARD_SDK_JS,
    )
}

async fn serve_ev6_png() -> impl IntoResponse {
    ([(header::CONTENT_TYPE, "image/png")], EV6_PNG)
}

async fn serve_bambu_png() -> impl IntoResponse {
    ([(header::CONTENT_TYPE, "image/png")], BAMBU_PNG)
}

async fn api_health(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let version = app
        .state_json
        .read()
        .ok()
        .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
        .and_then(|v| {
            v.get("appVersion")
                .and_then(|s| s.as_str())
                .map(|s| s.trim().to_string())
        })
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| env!("LAUNCHER_VERSION_BASE").to_string());
    Json(json!({
        "ok": true,
        "engine": "rust-axum",
        "version": version
    }))
}

// ---------------- Generic Bridge (Capabilities, WebView Auth Sessions, Bidirectional WS Proxy) ----------------

async fn api_bridge_capabilities() -> impl IntoResponse {
    Json(json!({
        "ok": true,
        "wsBridge": true,
        "webAuth": true
    }))
}

async fn api_get_bridge_auth(
    State(app): State<Arc<AppState>>,
    Path(session_key): Path<String>,
) -> impl IntoResponse {
    let (key, authenticated, updated_at_ms) = app.get_bridge_auth_status(&session_key);
    if key.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "Invalid sessionKey" })),
        );
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "sessionKey": key,
            "authenticated": authenticated,
            "updatedAtMs": updated_at_ms
        })),
    )
}

async fn api_delete_bridge_auth(
    State(app): State<Arc<AppState>>,
    Path(session_key): Path<String>,
) -> impl IntoResponse {
    let (key, authenticated, updated_at_ms) = app.set_bridge_auth_session(&session_key, "");
    if key.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "Invalid sessionKey" })),
        );
    }
    app.push_command(
        json!({
            "type": "action",
            "action": "bridge_auth_cleared",
            "payload": key
        })
        .to_string(),
    );
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "sessionKey": key,
            "authenticated": authenticated,
            "updatedAtMs": updated_at_ms
        })),
    )
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BridgeWsQuery {
    #[serde(default)]
    pack_id: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    origin: Option<String>,
    #[serde(default)]
    session: Option<String>,
}

fn bridge_tls_connector() -> TlsConnector {
    BRIDGE_TLS_CONNECTOR
        .get_or_init(|| {
            let mut root_store = RootCertStore::empty();
            root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
            let config = RustlsClientConfig::builder_with_provider(Arc::new(
                rustls::crypto::ring::default_provider(),
            ))
            .with_safe_default_protocol_versions()
            .expect("valid TLS protocol versions")
            .with_root_certificates(root_store)
            .with_no_client_auth();
            TlsConnector::from(Arc::new(config))
        })
        .clone()
}

async fn close_client_ws(socket: &mut WebSocket, code: u16, reason: &'static str) {
    let _ = socket
        .send(AxumWsMessage::Close(Some(AxumCloseFrame {
            code,
            reason: reason.into(),
        })))
        .await;
}

fn sanitize_close_code(code: u16) -> u16 {
    if (1000..=4999).contains(&code) && !matches!(code, 1005 | 1006 | 1015) {
        code
    } else {
        1000
    }
}

async fn run_bridge_ws_relay<S>(
    client_ws: WebSocket,
    upstream_ws: tokio_tungstenite::WebSocketStream<S>,
) where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let (mut client_tx, mut client_rx) = futures_util::StreamExt::split(client_ws);
    let (mut up_tx, mut up_rx) = futures_util::StreamExt::split(upstream_ws);
    let mut ping_interval = tokio::time::interval(Duration::from_secs(20));
    ping_interval.tick().await; // skip immediate first tick

    loop {
        tokio::select! {
            _ = ping_interval.tick() => {
                if up_tx.send(TungMessage::Ping(Vec::new())).await.is_err() {
                    break;
                }
                if client_tx.send(AxumWsMessage::Ping(Vec::new())).await.is_err() {
                    break;
                }
            }
            c_msg = futures_util::StreamExt::next(&mut client_rx) => {
                match c_msg {
                    Some(Ok(AxumWsMessage::Text(txt))) => {
                        if up_tx.send(TungMessage::Text(txt)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(AxumWsMessage::Binary(bin))) => {
                        if up_tx.send(TungMessage::Binary(bin)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(AxumWsMessage::Ping(p))) => {
                        if up_tx.send(TungMessage::Ping(p)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(AxumWsMessage::Pong(p))) => {
                        if up_tx.send(TungMessage::Pong(p)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(AxumWsMessage::Close(cf))) => {
                        let tcf = cf.map(|f| TungCloseFrame {
                            code: TungCloseCode::from(sanitize_close_code(f.code)),
                            reason: f.reason.to_string().into(),
                        });
                        let _ = up_tx.send(TungMessage::Close(tcf)).await;
                        break;
                    }
                    Some(Err(_)) | None => {
                        let _ = up_tx.send(TungMessage::Close(None)).await;
                        break;
                    }
                }
            }
            u_msg = futures_util::StreamExt::next(&mut up_rx) => {
                match u_msg {
                    Some(Ok(TungMessage::Text(txt))) => {
                        if client_tx.send(AxumWsMessage::Text(txt)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(TungMessage::Binary(bin))) => {
                        if client_tx.send(AxumWsMessage::Binary(bin)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(TungMessage::Ping(p))) => {
                        if up_tx.send(TungMessage::Pong(p.clone())).await.is_err() {
                            break;
                        }
                        let _ = client_tx.send(AxumWsMessage::Ping(p)).await;
                    }
                    Some(Ok(TungMessage::Pong(_))) => {}
                    Some(Ok(TungMessage::Close(cf))) => {
                        let acf = cf.map(|f| AxumCloseFrame {
                            code: sanitize_close_code(u16::from(f.code)),
                            reason: f.reason.to_string().into(),
                        });
                        let _ = client_tx.send(AxumWsMessage::Close(acf)).await;
                        break;
                    }
                    Some(Ok(TungMessage::Frame(_))) => {}
                    Some(Err(err)) => {
                        log::warn!("Bridge WS upstream error: {err}");
                        let _ = client_tx
                            .send(AxumWsMessage::Close(Some(AxumCloseFrame {
                                code: 1011,
                                reason: "upstream_error".into(),
                            })))
                            .await;
                        break;
                    }
                    None => {
                        let _ = client_tx
                            .send(AxumWsMessage::Close(Some(AxumCloseFrame {
                                code: 1000,
                                reason: "upstream_closed".into(),
                            })))
                            .await;
                        break;
                    }
                }
            }
        }
    }
}

async fn handle_bridge_ws_session(
    mut client_ws: WebSocket,
    app: Arc<AppState>,
    parsed_url: Url,
    origin: Option<String>,
    session_key: Option<String>,
) {
    let cookie = if let Some(ref sk) = session_key {
        if !sk.is_empty() {
            match app.get_bridge_auth_cookie(sk) {
                Some(c) => Some(c),
                None => {
                    close_client_ws(&mut client_ws, 4401, "auth_expired").await;
                    return;
                }
            }
        } else {
            None
        }
    } else {
        None
    };

    let mut req = match parsed_url.as_str().into_client_request() {
        Ok(r) => r,
        Err(err) => {
            log::warn!("Bridge WS request build failed: {err}");
            close_client_ws(&mut client_ws, 1008, "invalid_upstream_url").await;
            return;
        }
    };
    {
        let headers = req.headers_mut();
        if let Ok(ua) = HeaderValue::from_str(BRIDGE_WS_USER_AGENT) {
            headers.insert(header::USER_AGENT, ua);
        }
        if let Some(ref orig) = origin {
            let trimmed = orig.trim();
            if !trimmed.is_empty() {
                if let Ok(v) = HeaderValue::from_str(trimmed) {
                    headers.insert(header::ORIGIN, v);
                }
            }
        }
        if let Some(ref c) = cookie {
            if let Ok(v) = HeaderValue::from_str(c) {
                headers.insert(header::COOKIE, v);
            }
        }
    }

    let Some(host) = parsed_url.host_str().map(|s| s.to_string()) else {
        close_client_ws(&mut client_ws, 1008, "missing_host").await;
        return;
    };
    let is_tls = parsed_url.scheme() == "wss";
    let port = parsed_url.port_or_known_default().unwrap_or(if is_tls { 443 } else { 80 });

    let tcp = match tokio::time::timeout(Duration::from_secs(12), TcpStream::connect((host.as_str(), port))).await {
        Ok(Ok(stream)) => {
            let _ = stream.set_nodelay(true);
            stream
        }
        Ok(Err(err)) => {
            log::warn!("Bridge WS TCP connect failed for {host}:{port}: {err}");
            close_client_ws(&mut client_ws, 1011, "upstream_connect_failed").await;
            return;
        }
        Err(_) => {
            log::warn!("Bridge WS TCP connect timed out for {host}:{port}");
            close_client_ws(&mut client_ws, 1011, "upstream_connect_timeout").await;
            return;
        }
    };

    if is_tls {
        let server_name = match ServerName::try_from(host.clone()) {
            Ok(sn) => sn,
            Err(_) => {
                close_client_ws(&mut client_ws, 1008, "invalid_tls_host").await;
                return;
            }
        };
        let tls_stream = match tokio::time::timeout(
            Duration::from_secs(12),
            bridge_tls_connector().connect(server_name, tcp),
        )
        .await
        {
            Ok(Ok(s)) => s,
            Ok(Err(err)) => {
                log::warn!("Bridge WS TLS handshake failed for {host}: {err}");
                close_client_ws(&mut client_ws, 1011, "upstream_tls_failed").await;
                return;
            }
            Err(_) => {
                log::warn!("Bridge WS TLS handshake timed out for {host}");
                close_client_ws(&mut client_ws, 1011, "upstream_tls_timeout").await;
                return;
            }
        };
        match tokio::time::timeout(
            Duration::from_secs(12),
            tokio_tungstenite::client_async(req, tls_stream),
        )
        .await
        {
            Ok(Ok((upstream_ws, _resp))) => {
                log::info!("Bridge WS connected (wss) host={host}");
                run_bridge_ws_relay(client_ws, upstream_ws).await;
            }
            Ok(Err(TungError::Http(resp)))
                if matches!(resp.status().as_u16(), 401 | 403) =>
            {
                log::warn!(
                    "Bridge WS upstream auth rejected host={host} status={}",
                    resp.status().as_u16()
                );
                close_client_ws(&mut client_ws, 4401, "auth_expired").await;
            }
            Ok(Err(err)) => {
                log::warn!("Bridge WS upstream handshake failed host={host}: {err}");
                close_client_ws(&mut client_ws, 1011, "upstream_handshake_failed").await;
            }
            Err(_) => {
                log::warn!("Bridge WS upstream handshake timed out host={host}");
                close_client_ws(&mut client_ws, 1011, "upstream_handshake_timeout").await;
            }
        }
    } else {
        match tokio::time::timeout(
            Duration::from_secs(12),
            tokio_tungstenite::client_async(req, tcp),
        )
        .await
        {
            Ok(Ok((upstream_ws, _resp))) => {
                log::info!("Bridge WS connected (ws) host={host}");
                run_bridge_ws_relay(client_ws, upstream_ws).await;
            }
            Ok(Err(TungError::Http(resp)))
                if matches!(resp.status().as_u16(), 401 | 403) =>
            {
                log::warn!(
                    "Bridge WS upstream auth rejected host={host} status={}",
                    resp.status().as_u16()
                );
                close_client_ws(&mut client_ws, 4401, "auth_expired").await;
            }
            Ok(Err(err)) => {
                log::warn!("Bridge WS upstream handshake failed host={host}: {err}");
                close_client_ws(&mut client_ws, 1011, "upstream_handshake_failed").await;
            }
            Err(_) => {
                log::warn!("Bridge WS upstream handshake timed out host={host}");
                close_client_ws(&mut client_ws, 1011, "upstream_handshake_timeout").await;
            }
        }
    }
}

async fn api_bridge_ws(
    State(app): State<Arc<AppState>>,
    Query(q): Query<BridgeWsQuery>,
    ws: Option<WebSocketUpgrade>,
) -> Response {
    let pack_id = q.pack_id.trim().to_string();
    if pack_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "packId query parameter is required" })),
        )
            .into_response();
    }
    let parsed_url = match Url::parse(q.url.trim()) {
        Ok(u) if matches!(u.scheme(), "ws" | "wss") && u.host_str().is_some() => u,
        _ => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "Valid ws:// or wss:// url parameter is required" })),
            )
                .into_response();
        }
    };
    let target_host = parsed_url.host_str().unwrap_or("");
    if !app.is_ws_host_allowed(&pack_id, target_host) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({
                "ok": false,
                "error": format!("Host '{}' is not permitted in allowedWsHosts for card pack '{}'", target_host, pack_id)
            })),
        )
            .into_response();
    }
    let Some(ws) = ws else {
        return (
            StatusCode::UPGRADE_REQUIRED,
            Json(json!({ "ok": false, "error": "WebSocket upgrade required" })),
        )
            .into_response();
    };
    let origin = q.origin.map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let session = q
        .session
        .map(|s| sanitize_session_key(&s))
        .filter(|s| !s.is_empty());

    ws.on_upgrade(move |socket| handle_bridge_ws_session(socket, app, parsed_url, origin, session))
}

async fn relay_ha_authenticated_ws<S>(
    mut client_ws: WebSocket,
    mut upstream_ws: tokio_tungstenite::WebSocketStream<S>,
    ha_token: String,
) where
    S: AsyncRead + AsyncWrite + Unpin,
{
    // Perform HA WebSocket auth handshake internally so raw haToken never leaves the server
    let authed = tokio::time::timeout(Duration::from_secs(10), async {
        while let Some(msg) = futures_util::StreamExt::next(&mut upstream_ws).await {
            match msg {
                Ok(TungMessage::Text(txt)) => {
                    if let Ok(v) = serde_json::from_str::<Value>(&txt) {
                        match v.get("type").and_then(|t| t.as_str()).unwrap_or("") {
                            "auth_required" => {
                                let auth_payload = json!({
                                    "type": "auth",
                                    "access_token": ha_token
                                })
                                .to_string();
                                if upstream_ws.send(TungMessage::Text(auth_payload)).await.is_err() {
                                    return Err("ha_auth_send_failed");
                                }
                            }
                            "auth_ok" => {
                                let _ = client_ws.send(AxumWsMessage::Text(txt)).await;
                                return Ok(());
                            }
                            "auth_invalid" => {
                                return Err("ha_auth_invalid");
                            }
                            _ => {}
                        }
                    }
                }
                Ok(TungMessage::Ping(p)) => {
                    let _ = upstream_ws.send(TungMessage::Pong(p)).await;
                }
                Ok(TungMessage::Close(_)) | Err(_) => return Err("ha_auth_closed"),
                _ => {}
            }
        }
        Err("ha_auth_eof")
    })
    .await;

    match authed {
        Ok(Ok(())) => {
            run_bridge_ws_relay(client_ws, upstream_ws).await;
        }
        Ok(Err("ha_auth_invalid")) => {
            close_client_ws(&mut client_ws, 4401, "ha_auth_invalid").await;
        }
        Ok(Err(reason)) => {
            close_client_ws(&mut client_ws, 1011, reason).await;
        }
        Err(_) => {
            close_client_ws(&mut client_ws, 1011, "ha_auth_timeout").await;
        }
    }
}

async fn handle_ha_ws_session(mut client_ws: WebSocket, app: Arc<AppState>) {
    let (ha_url, ha_token) = app
        .ha_credentials
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    let clean_url = ha_url.trim().trim_end_matches('/').to_string();
    let clean_token = ha_token.trim().to_string();
    if clean_url.is_empty() || clean_token.is_empty() {
        close_client_ws(&mut client_ws, 4401, "ha_not_configured").await;
        return;
    }
    let ws_url_str = if let Some(rest) = clean_url.strip_prefix("https://") {
        format!("wss://{rest}/api/websocket")
    } else if let Some(rest) = clean_url.strip_prefix("http://") {
        format!("ws://{rest}/api/websocket")
    } else {
        close_client_ws(&mut client_ws, 1008, "invalid_ha_url").await;
        return;
    };
    let parsed_url = match Url::parse(&ws_url_str) {
        Ok(u) if u.host_str().is_some() => u,
        _ => {
            close_client_ws(&mut client_ws, 1008, "invalid_ha_url").await;
            return;
        }
    };
    let req = match parsed_url.as_str().into_client_request() {
        Ok(r) => r,
        Err(_) => {
            close_client_ws(&mut client_ws, 1008, "invalid_ha_request").await;
            return;
        }
    };
    let host = parsed_url.host_str().unwrap_or("").to_string();
    let is_tls = parsed_url.scheme() == "wss";
    let port = parsed_url
        .port_or_known_default()
        .unwrap_or(if is_tls { 443 } else { 80 });

    let tcp = match tokio::time::timeout(
        Duration::from_secs(10),
        TcpStream::connect((host.as_str(), port)),
    )
    .await
    {
        Ok(Ok(s)) => {
            let _ = s.set_nodelay(true);
            s
        }
        _ => {
            close_client_ws(&mut client_ws, 1011, "ha_connect_failed").await;
            return;
        }
    };

    if is_tls {
        let Ok(sn) = ServerName::try_from(host.clone()) else {
            close_client_ws(&mut client_ws, 1008, "invalid_tls_host").await;
            return;
        };
        let Ok(Ok(tls_stream)) = tokio::time::timeout(
            Duration::from_secs(10),
            bridge_tls_connector().connect(sn, tcp),
        )
        .await
        else {
            close_client_ws(&mut client_ws, 1011, "ha_tls_failed").await;
            return;
        };
        match tokio::time::timeout(
            Duration::from_secs(10),
            tokio_tungstenite::client_async(req, tls_stream),
        )
        .await
        {
            Ok(Ok((up_ws, _))) => relay_ha_authenticated_ws(client_ws, up_ws, clean_token).await,
            _ => close_client_ws(&mut client_ws, 1011, "ha_ws_handshake_failed").await,
        }
    } else {
        match tokio::time::timeout(
            Duration::from_secs(10),
            tokio_tungstenite::client_async(req, tcp),
        )
        .await
        {
            Ok(Ok((up_ws, _))) => relay_ha_authenticated_ws(client_ws, up_ws, clean_token).await,
            _ => close_client_ws(&mut client_ws, 1011, "ha_ws_handshake_failed").await,
        }
    }
}

async fn api_ha_ws(
    State(app): State<Arc<AppState>>,
    ws: Option<WebSocketUpgrade>,
) -> Response {
    let Some(ws) = ws else {
        return (
            StatusCode::UPGRADE_REQUIRED,
            Json(json!({ "ok": false, "error": "WebSocket upgrade required" })),
        )
            .into_response();
    };
    ws.on_upgrade(move |socket| handle_ha_ws_session(socket, app))
}

fn info_panel_snapshot_json(app: &AppState) -> String {
    app.info_panel
        .read()
        .ok()
        .and_then(|g| serde_json::to_string(&json!({ "cards": &*g })).ok())
        .unwrap_or_else(|| "{\"cards\":{}}".to_string())
}

async fn api_get_info_panel(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let body = info_panel_snapshot_json(&app);
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], body)
}

async fn api_post_info_panel(
    State(app): State<Arc<AppState>>,
    Path(card_id): Path<String>,
    Json(payload): Json<Value>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&card_id);
    if safe_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": "유효하지 않은 카드 ID입니다." }).to_string(),
        );
    }

    let raw_items = if let Some(arr) = payload.as_array() {
        arr.clone()
    } else if let Some(arr) = payload.get("items").and_then(|v| v.as_array()) {
        arr.clone()
    } else if payload.is_object() && payload.get("label").is_some() {
        vec![payload]
    } else {
        Vec::new()
    };

    let mut clean: Vec<InfoPanelItem> = Vec::new();
    for (idx, item) in raw_items.into_iter().take(8).enumerate() {
        let label = item
            .get("label")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .chars()
            .take(32)
            .collect::<String>();
        let value = item
            .get("value")
            .map(|v| match v {
                Value::String(s) => s.trim().to_string(),
                other => other.to_string(),
            })
            .unwrap_or_default()
            .chars()
            .take(64)
            .collect::<String>();
        if label.is_empty() && value.is_empty() {
            continue;
        }
        let key = item
            .get("key")
            .and_then(|v| v.as_str())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| format!("item_{idx}"));
        let tone = item
            .get("tone")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_ascii_lowercase();
        let safe_tone = match tone.as_str() {
            "ok" | "warn" | "err" | "off" | "info" => tone,
            _ => String::new(),
        };
        clean.push(InfoPanelItem {
            key,
            label,
            value,
            tone: safe_tone,
        });
    }

    let mut changed = false;
    if let Ok(mut guard) = app.info_panel.write() {
        if clean.is_empty() {
            changed = guard.remove(&safe_id).is_some();
        } else if guard.get(&safe_id) != Some(&clean) {
            guard.insert(safe_id.clone(), clean);
            changed = true;
        }
    }

    let snapshot = info_panel_snapshot_json(&app);
    if changed {
        let _ = app.sse_tx.send(("info_panel".to_string(), snapshot.clone()));
    }
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
        snapshot,
    )
}

async fn api_delete_info_panel(
    State(app): State<Arc<AppState>>,
    Path(card_id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&card_id);
    let mut changed = false;
    if let Ok(mut guard) = app.info_panel.write() {
        changed = guard.remove(&safe_id).is_some();
    }
    let snapshot = info_panel_snapshot_json(&app);
    if changed {
        let _ = app.sse_tx.send(("info_panel".to_string(), snapshot.clone()));
    }
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
        snapshot,
    )
}

fn save_sound_logs(data_dir: &std::path::Path, logs: &VecDeque<SoundLogEntry>) {
    let path = data_dir.join("sound_logs.json");
    if let Ok(pretty) = serde_json::to_string_pretty(logs) {
        let _ = write_atomic(&path, pretty.as_bytes());
    }
}

async fn api_get_sound_logs(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let logs: Vec<SoundLogEntry> = app
        .sound_logs
        .read()
        .map(|q| q.iter().cloned().collect())
        .unwrap_or_default();
    Json(json!({
        "ok": true,
        "count": logs.len(),
        "logs": logs
    }))
}

async fn api_post_sound_log(
    State(app): State<Arc<AppState>>,
    Json(mut entry): Json<SoundLogEntry>,
) -> impl IntoResponse {
    if entry.ts_ms == 0 {
        entry.ts_ms = now_epoch_ms();
    }
    if entry.source.trim().is_empty() {
        entry.source = "app".to_string();
    }
    if entry.outcome.trim().is_empty() {
        entry.outcome = "played".to_string();
    }
    entry.detail = entry.detail.chars().take(160).collect();

    if let Ok(mut logs) = app.sound_logs.write() {
        logs.push_front(entry.clone());
        if logs.len() > MAX_SOUND_LOGS {
            logs.truncate(MAX_SOUND_LOGS);
        }
        save_sound_logs(&app.data_dir, &logs);
    }

    if let Ok(payload) = serde_json::to_string(&entry) {
        let _ = app.sse_tx.send(("sound_log".to_string(), payload));
    }

    Json(json!({
        "ok": true,
        "entry": entry
    }))
}

async fn api_delete_sound_logs(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    if let Ok(mut logs) = app.sound_logs.write() {
        logs.clear();
        save_sound_logs(&app.data_dir, &logs);
    }
    let _ = app
        .sse_tx
        .send(("sound_log".to_string(), json!({ "cleared": true }).to_string()));
    Json(json!({ "ok": true }))
}

async fn api_get_widgets(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let body = app
        .widgets
        .read()
        .ok()
        .and_then(|g| serde_json::to_string(&*g).ok())
        .unwrap_or_else(|| "{}".to_string());
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], body)
}

async fn api_get_widget_by_key(
    State(app): State<Arc<AppState>>,
    Path(key): Path<String>,
) -> impl IntoResponse {
    let safe_key = sanitize_card_id(&key);
    let found = app
        .widgets
        .read()
        .ok()
        .and_then(|g| g.get(&safe_key).cloned());
    match found {
        Some(val) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            serde_json::to_string(&val).unwrap_or_else(|_| "{}".to_string()),
        ),
        None => (
            StatusCode::NOT_FOUND,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": "widget key not found" }).to_string(),
        ),
    }
}

async fn api_post_widget(
    State(app): State<Arc<AppState>>,
    Path(key): Path<String>,
    Json(mut payload): Json<Value>,
) -> impl IntoResponse {
    let safe_key = sanitize_card_id(&key);
    let now_ms = now_epoch_ms();
    let received_at = iso8601_utc_from_ms(now_ms);
    if !payload.is_object() {
        payload = json!({ "value": payload });
    }
    if let Some(obj) = payload.as_object_mut() {
        obj.insert("receivedAt".to_string(), json!(received_at));
        obj.insert("receivedAtMs".to_string(), json!(now_ms));
    }
    let mut map = app
        .widgets
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    map.insert(safe_key.clone(), payload.clone());
    match app.save_widgets(map) {
        Ok(_) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            serde_json::to_string(&json!({
                "ok": true,
                "key": safe_key,
                "data": payload
            }))
            .unwrap_or_else(|_| "{\"ok\":true}".to_string()),
        ),
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": e }).to_string(),
        ),
    }
}

async fn api_delete_widget(
    State(app): State<Arc<AppState>>,
    Path(key): Path<String>,
) -> impl IntoResponse {
    let safe_key = sanitize_card_id(&key);
    let mut map = app
        .widgets
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    let existed = map.remove(&safe_key).is_some();
    match app.save_widgets(map) {
        Ok(_) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": true, "key": safe_key, "deleted": existed }).to_string(),
        ),
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": e }).to_string(),
        ),
    }
}

async fn api_get_grokbot_status(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let store = app
        .grokbot
        .read()
        .map(|g| g.clone())
        .unwrap_or_else(|_| default_grokbot_store());
    let body = serde_json::to_string(&store).unwrap_or_else(|_| "{}".to_string());
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], body)
}

fn apply_single_bot_json(store: &mut GrokBotStore, item: &Value, now: u64) -> Option<String> {
    let raw_id = item
        .get("botId")
        .or_else(|| item.get("bot_id"))
        .or_else(|| item.get("id"))
        .or_else(|| item.get("character"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if raw_id.is_empty() {
        return None;
    }
    let bot_id = sanitize_card_id(raw_id);
    let raw_char = item
        .get("character")
        .or_else(|| item.get("avatar"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let existing = store.bots.get(&bot_id).cloned();
    let (inferred_char, inferred_name, inferred_color) = infer_character_defaults(
        &bot_id,
        if !raw_char.is_empty() {
            raw_char
        } else {
            existing.as_ref().map(|e| e.character.as_str()).unwrap_or("")
        },
    );
    let character = if !raw_char.trim().is_empty() {
        inferred_char.to_string()
    } else if let Some(ref ex) = existing {
        ex.character.clone()
    } else {
        inferred_char.to_string()
    };
    let name = item
        .get("name")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| existing.as_ref().map(|e| e.name.clone()))
        .unwrap_or_else(|| {
            if inferred_char == "default" {
                raw_id.to_string()
            } else {
                inferred_name.to_string()
            }
        });
    let state = item
        .get("state")
        .or_else(|| item.get("status"))
        .and_then(|v| v.as_str())
        .map(normalize_bot_state)
        .or_else(|| existing.as_ref().map(|e| e.state.clone()))
        .unwrap_or_else(|| "idle".to_string());
    let message = item
        .get("message")
        .or_else(|| item.get("text"))
        .or_else(|| item.get("task"))
        .and_then(|v| v.as_str())
        .map(|s| s.trim().chars().take(120).collect::<String>())
        .unwrap_or_else(|| existing.as_ref().map(|e| e.message.clone()).unwrap_or_default());
    let shape = item
        .get("shape")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .or_else(|| existing.as_ref().map(|e| e.shape.clone()))
        .unwrap_or_else(|| "circle".to_string());
    let color = item
        .get("color")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| existing.as_ref().map(|e| e.color.clone()).filter(|s| !s.is_empty()))
        .unwrap_or_else(|| inferred_color.to_string());
    let avatar_url = item
        .get("avatarUrl")
        .or_else(|| item.get("avatar_url"))
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|| existing.as_ref().map(|e| e.avatar_url.clone()).unwrap_or_default());

    let is_active = matches!(state.as_str(), "thinking" | "working" | "needs_you" | "done");
    let incoming_activity_ms = item
        .get("lastActivityMs")
        .or_else(|| item.get("last_activity_ms"))
        .and_then(|v| v.as_u64())
        .unwrap_or(0);
    let prev_activity_ms = existing.as_ref().map(|e| e.last_activity_ms).unwrap_or(0);
    let prev_state = existing.as_ref().map(|e| e.state.as_str()).unwrap_or("");
    let state_changed = !prev_state.is_empty() && prev_state != state;
    let last_activity_ms = if incoming_activity_ms > 0 {
        incoming_activity_ms
    } else if is_active || state_changed {
        now
    } else {
        prev_activity_ms
    };
    let read_at_ms = existing.as_ref().map(|e| e.read_at_ms).unwrap_or(0);
    let last_done_sfx_activity_ms = existing
        .as_ref()
        .map(|e| e.last_done_sfx_activity_ms)
        .unwrap_or(0);
    // Do not resurrect a dismissed "done" state for an activity that was already marked read
    let state = if state == "done" && read_at_ms > 0 && last_activity_ms > 0 && last_activity_ms <= read_at_ms {
        "idle".to_string()
    } else {
        state
    };
    let is_active = matches!(state.as_str(), "thinking" | "working" | "needs_you" | "done");

    let entry = GrokBotEntry {
        bot_id: bot_id.clone(),
        name,
        character,
        state,
        message,
        shape,
        color,
        avatar_url,
        updated_at_ms: now,
        last_activity_ms,
        read_at_ms,
        last_done_sfx_activity_ms,
    };
    store.bots.insert(bot_id.clone(), entry);
    if is_active || store.last_active_bot_id.is_empty() || store.bots.len() == 1 {
        store.last_active_bot_id = bot_id.clone();
    } else if store.last_active_bot_id == bot_id {
        store.last_active_bot_id = bot_id.clone();
    }
    Some(bot_id)
}

fn sfx_priority(state: &str) -> u8 {
    match state {
        "needs_you" => 5,
        "done" => 4,
        "working" => 3,
        "thinking" => 2,
        "sleeping" => 1,
        _ => 0,
    }
}

async fn api_post_grokbot_status(
    State(app): State<Arc<AppState>>,
    Json(payload): Json<Value>,
) -> impl IntoResponse {
    let now = now_epoch_ms();
    let prev_states: BTreeMap<String, String> = app
        .grokbot
        .read()
        .map(|g| {
            g.bots
                .iter()
                .map(|(k, b)| (k.clone(), b.state.clone()))
                .collect()
        })
        .unwrap_or_default();
    if payload.get("clearAll").and_then(|v| v.as_bool()).unwrap_or(false) {
        let reset = default_grokbot_store();
        match app.save_grokbot(reset) {
            Ok(serialized) => {
                return (
                    StatusCode::OK,
                    [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
                    serialized,
                );
            }
            Err(e) => {
                return (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
                    json!({ "ok": false, "error": e }).to_string(),
                );
            }
        }
    }

    let mut store = if payload.get("replaceAll").and_then(|v| v.as_bool()).unwrap_or(false) {
        // Preserve existing read_at_ms & last_done_sfx_activity_ms across replaceAll syncs so dismissed/notified bots stay quiet
        let prev_meta: BTreeMap<String, (u64, u64)> = app
            .grokbot
            .read()
            .map(|g| {
                g.bots
                    .iter()
                    .filter(|(_, b)| b.read_at_ms > 0 || b.last_done_sfx_activity_ms > 0)
                    .map(|(k, b)| (k.clone(), (b.read_at_ms, b.last_done_sfx_activity_ms)))
                    .collect()
            })
            .unwrap_or_default();
        let mut fresh = GrokBotStore {
            last_active_bot_id: String::new(),
            bots: BTreeMap::new(),
            updated_at_ms: now,
        };
        for (k, (r, d)) in prev_meta {
            fresh.bots.insert(
                k.clone(),
                GrokBotEntry {
                    bot_id: k,
                    name: String::new(),
                    character: String::new(),
                    state: "idle".to_string(),
                    message: String::new(),
                    shape: "circle".to_string(),
                    color: String::new(),
                    avatar_url: String::new(),
                    updated_at_ms: 0,
                    last_activity_ms: 0,
                    read_at_ms: r,
                    last_done_sfx_activity_ms: d,
                },
            );
        }
        fresh
    } else {
        app.grokbot
            .read()
            .map(|g| g.clone())
            .unwrap_or_else(|_| default_grokbot_store())
    };
    let is_replace_all = payload.get("replaceAll").and_then(|v| v.as_bool()).unwrap_or(false);

    if let Some(remove_id) = payload
        .get("removeBotId")
        .or_else(|| payload.get("remove_bot_id"))
        .and_then(|v| v.as_str())
    {
        let key = sanitize_card_id(remove_id);
        store.bots.remove(&key);
        if store.last_active_bot_id == key {
            store.last_active_bot_id = store
                .bots
                .values()
                .max_by_key(|b| b.updated_at_ms)
                .map(|b| b.bot_id.clone())
                .unwrap_or_default();
        }
    } else if let Some(arr) = payload.get("bots").and_then(|v| v.as_array()) {
        let mut seen = std::collections::HashSet::new();
        for item in arr {
            if let Some(id) = apply_single_bot_json(&mut store, item, now) {
                seen.insert(id);
            }
        }
        if is_replace_all {
            store.bots.retain(|k, _| seen.contains(k));
        }
    } else {
        if let Some(id) = apply_single_bot_json(&mut store, &payload, now) {
            // Even when transitioning to idle/sleeping, remember this bot as the most recently touched if no other bot is currently active
            let any_other_active = store.bots.values().any(|b| {
                b.bot_id != id
                    && matches!(b.state.as_str(), "thinking" | "working" | "needs_you" | "done")
            });
            if !any_other_active {
                store.last_active_bot_id = id;
            }
        } else {
            return (
                StatusCode::BAD_REQUEST,
                [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
                json!({ "ok": false, "error": "botId 또는 bots 배열이 필요합니다." }).to_string(),
            );
        }
    }

    if store.bots.is_empty() {
        store = default_grokbot_store();
    } else {
        store.updated_at_ms = now;
    }

    let silent = payload.get("silent").and_then(|v| v.as_bool()).unwrap_or(false);
    let force_sfx = payload.get("playSfx").and_then(|v| v.as_bool()).unwrap_or(false);
    let mut best_sfx: Option<String> = None;
    let mut best_prio: u8 = 0;
    if !silent && (!is_replace_all || force_sfx) {
        for (id, entry) in store.bots.iter_mut() {
            let changed = prev_states.get(id).map(|s| s.as_str()) != Some(entry.state.as_str());
            if changed || force_sfx {
                if !force_sfx && entry.state == "done" {
                    let act = entry.last_activity_ms;
                    if (entry.read_at_ms > 0 && act > 0 && act <= entry.read_at_ms)
                        || (act > 0 && act <= entry.last_done_sfx_activity_ms)
                    {
                        continue;
                    }
                    entry.last_done_sfx_activity_ms = act.max(now);
                }
                let p = sfx_priority(&entry.state);
                if p > best_prio {
                    best_prio = p;
                    best_sfx = Some(entry.state.clone());
                }
            }
        }
    }

    match app.save_grokbot(store) {
        Ok(serialized) => {
            if let Some(sfx_state) = best_sfx {
                app.push_command(
                    json!({
                        "type": "action",
                        "action": "grokbot_sfx",
                        "payload": sfx_state
                    })
                    .to_string(),
                );
            }
            (
                StatusCode::OK,
                [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
                serialized,
            )
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": e }).to_string(),
        ),
    }
}

async fn api_delete_grokbot_status(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let reset = default_grokbot_store();
    match app.save_grokbot(reset) {
        Ok(serialized) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            serialized,
        ),
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": e }).to_string(),
        ),
    }
}

async fn api_mark_grokbot_read(
    State(app): State<Arc<AppState>>,
    Json(payload): Json<Value>,
) -> impl IntoResponse {
    let now = now_epoch_ms();
    let mut store = app
        .grokbot
        .read()
        .map(|g| g.clone())
        .unwrap_or_else(|_| default_grokbot_store());

    let mark_all = payload.get("all").and_then(|v| v.as_bool()).unwrap_or(false);
    if mark_all {
        for entry in store.bots.values_mut() {
            let floor = entry.last_activity_ms.max(entry.updated_at_ms);
            let mark_ts = now.max(floor.saturating_add(1000));
            entry.read_at_ms = mark_ts;
            entry.last_done_sfx_activity_ms = entry.last_done_sfx_activity_ms.max(mark_ts);
            if entry.state == "done" {
                entry.state = "idle".to_string();
            }
        }
    } else if let Some(raw_id) = payload
        .get("botId")
        .or_else(|| payload.get("bot_id"))
        .and_then(|v| v.as_str())
    {
        let key = sanitize_card_id(raw_id);
        if let Some(entry) = store.bots.get_mut(&key) {
            let floor = entry.last_activity_ms.max(entry.updated_at_ms);
            let mark_ts = now.max(floor.saturating_add(1000));
            entry.read_at_ms = mark_ts;
            entry.last_done_sfx_activity_ms = entry.last_done_sfx_activity_ms.max(mark_ts);
            if entry.state == "done" {
                entry.state = "idle".to_string();
            }
        }
    } else {
        return (
            StatusCode::BAD_REQUEST,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": "botId 또는 all:true가 필요합니다." }).to_string(),
        );
    }

    store.updated_at_ms = now;
    match app.save_grokbot(store) {
        Ok(serialized) => {
            app.push_command(
                json!({
                    "type": "action",
                    "action": "grokbot_sfx",
                    "payload": "read"
                })
                .to_string(),
            );
            (
                StatusCode::OK,
                [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
                serialized,
            )
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": e }).to_string(),
        ),
    }
}

async fn api_get_state(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let raw = app.enriched_state_json();
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], raw)
}

async fn api_get_config(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let raw = app
        .config_json
        .read()
        .map(|g| g.clone())
        .unwrap_or_else(|_| "{}".to_string());
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], raw)
}

async fn api_put_config(
    State(app): State<Arc<AppState>>,
    Json(payload): Json<Value>,
) -> impl IntoResponse {
    let merged_serialized = if let Ok(mut g) = app.config_json.write() {
        let mut base = serde_json::from_str::<Value>(&g).unwrap_or_else(|_| json!({}));
        if let (Some(base_obj), Some(patch_obj)) = (base.as_object_mut(), payload.as_object()) {
            for (k, v) in patch_obj {
                if k != "haToken" {
                    base_obj.insert(k.clone(), v.clone());
                }
            }
        }
        let s = serde_json::to_string(&base).unwrap_or_else(|_| "{}".to_string());
        *g = s.clone();
        s
    } else {
        serde_json::to_string(&payload).unwrap_or_else(|_| "{}".to_string())
    };
    app.push_command(
        json!({
            "type": "update_config",
            "config": payload
        })
        .to_string(),
    );
    let _ = app.sse_tx.send(("config".to_string(), merged_serialized));
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn api_get_layout(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let layout = app
        .layout
        .read()
        .map(|g| g.clone())
        .unwrap_or_else(|_| default_layout());
    let body = serde_json::to_string(&layout).unwrap_or_else(|_| "{}".to_string());
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], body)
}

async fn api_put_layout(
    State(app): State<Arc<AppState>>,
    Json(layout): Json<LayoutConfig>,
) -> impl IntoResponse {
    let normalized = normalize_layout(layout);
    match app.save_layout(normalized.clone()) {
        Ok(()) => (StatusCode::OK, Json(json!({ "ok": true, "layout": normalized }))),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

async fn api_reset_layout(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    app.seed_bundled_default_packs(true);
    let def = default_layout();
    match app.save_layout(def.clone()) {
        Ok(()) => (StatusCode::OK, Json(json!({ "ok": true, "layout": def }))),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

#[derive(Deserialize)]
struct ActionRequest {
    action: String,
    #[serde(default)]
    payload: Value,
}

async fn api_post_action(
    State(app): State<Arc<AppState>>,
    Json(req): Json<ActionRequest>,
) -> impl IntoResponse {
    app.push_command(
        json!({
            "type": "action",
            "action": req.action,
            "payload": req.payload
        })
        .to_string(),
    );
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn api_events(
    State(app): State<Arc<AppState>>,
) -> Sse<impl Stream<Item = Result<Event, Infallible>>> {
    let rx = app.sse_tx.subscribe();
    let initial_state = app.enriched_state_json();
    let initial_layout = app
        .layout
        .read()
        .ok()
        .and_then(|g| serde_json::to_string(&*g).ok())
        .unwrap_or_else(|| "{}".to_string());
    let initial_grokbot = app
        .grokbot
        .read()
        .ok()
        .and_then(|g| serde_json::to_string(&*g).ok())
        .unwrap_or_else(|| "{}".to_string());
    let initial_info_panel = info_panel_snapshot_json(&app);

    let initial = tokio_stream::iter(vec![
        Ok::<Event, Infallible>(Event::default().event("state").data(initial_state)),
        Ok::<Event, Infallible>(Event::default().event("layout").data(initial_layout)),
        Ok::<Event, Infallible>(Event::default().event("grokbot").data(initial_grokbot)),
        Ok::<Event, Infallible>(Event::default().event("info_panel").data(initial_info_panel)),
    ]);

    let updates = BroadcastStream::new(rx).filter_map(|res| match res {
        Ok((name, data)) => Some(Ok::<Event, Infallible>(Event::default().event(name).data(data))),
        Err(_) => None,
    });

    Sse::new(initial.chain(updates)).keep_alive(
        KeepAlive::new()
            .interval(Duration::from_secs(15))
            .text("ping"),
    )
}

async fn api_list_cards(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let builtins = json!([
        { "type": "status_bar", "name": "상단 네트워크 상태바", "description": "Wi-Fi SSID · 공유기 이름 · 다운로드/업로드 속도", "defaultSpan": "full" },
        { "type": "ha_entity", "name": "HA 범용 엔티티 카드", "description": "원하는 Home Assistant 엔티티 상태 표시 및 스위치/조명 토글", "defaultSpan": "half", "defaultProps": { "entityId": "", "label": "HA 센서", "unit": "", "toggleable": false } },
        { "type": "dock", "name": "하단 3아이콘 도크", "description": "HA · 앱 목록 · 런처 설정 바로가기", "defaultSpan": "full" }
    ]);
    let custom = app.list_custom_cards();
    let body = serde_json::to_string(&json!({
        "builtins": builtins,
        "custom": custom
    }))
    .unwrap_or_else(|_| "{}".to_string());
    ([(header::CONTENT_TYPE, "application/json; charset=utf-8")], body)
}

async fn api_upload_card_pack(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    let mut zip_bytes: Option<Vec<u8>> = None;
    while let Ok(Some(field)) = multipart.next_field().await {
        let fname = field.file_name().unwrap_or("").to_lowercase();
        let name = field.name().unwrap_or("").to_lowercase();
        if name == "file" || name == "pack" || fname.ends_with(".zip") {
            match field.bytes().await {
                Ok(b) => {
                    zip_bytes = Some(b.to_vec());
                    break;
                }
                Err(e) => {
                    return (
                        StatusCode::BAD_REQUEST,
                        Json(json!({ "ok": false, "error": format!("업로드 읽기 실패: {e}") })),
                    );
                }
            }
        }
    }

    let Some(bytes) = zip_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": ".zip 카드팩 파일이 필요합니다." })),
        );
    };

    match install_card_zip(&app, &bytes) {
        Ok(manifest) => {
            let custom = app.list_custom_cards();
            if let Ok(s) = serde_json::to_string(&custom) {
                let _ = app.sse_tx.send(("cards".to_string(), s));
            }
            (
                StatusCode::OK,
                Json(json!({ "ok": true, "manifest": manifest })),
            )
        }
        Err(err) => (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

fn install_card_zip(app: &AppState, bytes: &[u8]) -> Result<CustomCardManifest, String> {
    let cursor = Cursor::new(bytes);
    let mut archive = ZipArchive::new(cursor).map_err(|e| format!("ZIP 열기 실패: {e}"))?;

    // Find manifest.json (root or single top-level folder)
    let mut manifest_raw: Option<String> = None;
    let mut strip_prefix: Option<String> = None;

    for i in 0..archive.len() {
        let mut f = archive.by_index(i).map_err(|e| e.to_string())?;
        let name = f.name().replace('\\', "/");
        if name == "manifest.json" {
            let mut s = String::new();
            f.read_to_string(&mut s).map_err(|e| e.to_string())?;
            manifest_raw = Some(s);
            strip_prefix = None;
            break;
        }
        let parts: Vec<&str> = name.split('/').filter(|p| !p.is_empty()).collect();
        if parts.len() == 2 && parts[1] == "manifest.json" {
            let mut s = String::new();
            f.read_to_string(&mut s).map_err(|e| e.to_string())?;
            manifest_raw = Some(s);
            strip_prefix = Some(format!("{}/", parts[0]));
            break;
        }
    }

    let manifest_str =
        manifest_raw.ok_or_else(|| "ZIP 안에 manifest.json 파일이 없습니다.".to_string())?;
    let mut manifest: CustomCardManifest = serde_json::from_str(&manifest_str)
        .map_err(|e| format!("manifest.json 형식 오류: {e}"))?;

    manifest.id = sanitize_card_id(&manifest.id);
    if manifest.name.trim().is_empty() {
        manifest.name = manifest.id.clone();
    }
    if manifest.default_span != "half" && manifest.default_span != "full" {
        manifest.default_span = "full".to_string();
    }
    manifest.default_height_px = manifest.default_height_px.clamp(28, 720);
    manifest.system_builtin = is_system_pack(&manifest.id);
    manifest.has_overrides = false;

    // Extract into a staging folder first and swap it in at the end, so an interrupted install
    // (power loss, crash, bad ZIP) never destroys an already installed pack.
    let final_dir = app.data_dir.join("cards").join(&manifest.id);
    let dest_dir = app
        .data_dir
        .join("cards")
        .join(format!(".staging-{}", manifest.id));
    if dest_dir.exists() {
        let _ = fs::remove_dir_all(&dest_dir);
    }
    fs::create_dir_all(&dest_dir).map_err(|e| format!("폴더 생성 실패: {e}"))?;

    let mut total_extracted: u64 = 0;
    const MAX_TOTAL_BYTES: u64 = 25 * 1024 * 1024;

    for i in 0..archive.len() {
        let mut f = archive.by_index(i).map_err(|e| e.to_string())?;
        let raw_name = f.name().replace('\\', "/");
        let rel_str = if let Some(ref pref) = strip_prefix {
            match raw_name.strip_prefix(pref) {
                Some(rest) => rest,
                None => continue,
            }
        } else {
            raw_name.as_str()
        };
        if rel_str.is_empty() || rel_str.ends_with('/') {
            continue;
        }
        let rel_path = std::path::Path::new(rel_str);
        if !is_safe_rel_path(rel_path) {
            return Err(format!("허용되지 않는 경로가 포함되어 있습니다: {rel_str}"));
        }
        let out_path = dest_dir.join(rel_path);
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut buf = Vec::new();
        f.read_to_end(&mut buf).map_err(|e| e.to_string())?;
        total_extracted += buf.len() as u64;
        if total_extracted > MAX_TOTAL_BYTES {
            let _ = fs::remove_dir_all(&dest_dir);
            return Err("카드팩 압축 해제 용량이 25MB를 초과합니다.".to_string());
        }
        fs::write(&out_path, buf).map_err(|e| e.to_string())?;
    }

    // Write normalized manifest back
    if let Ok(pretty) = serde_json::to_string_pretty(&manifest) {
        let _ = fs::write(dest_dir.join("manifest.json"), pretty);
    }

    let entry_path = dest_dir.join(&manifest.entry);
    if !entry_path.exists() {
        let _ = fs::remove_dir_all(&dest_dir);
        return Err(format!("진입 HTML 파일({})이 ZIP 안에 없습니다.", manifest.entry));
    }

    if final_dir.exists() {
        fs::remove_dir_all(&final_dir).map_err(|e| format!("기존 카드팩 교체 실패: {e}"))?;
    }
    if let Err(e) = fs::rename(&dest_dir, &final_dir) {
        let _ = fs::remove_dir_all(&dest_dir);
        return Err(format!("카드팩 설치 실패: {e}"));
    }

    // Clear previous code overrides when installing a fresh package archive so new base files take effect
    let ov_dir = pack_override_dir(&app.data_dir, &manifest.id);
    if ov_dir.exists() {
        let _ = fs::remove_dir_all(&ov_dir);
    }

    // A generalized pack replaces its legacy (personalized) predecessor in existing layouts.
    app.migrate_legacy_packs();

    Ok(manifest)
}

async fn api_delete_card_pack(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    if is_system_pack(&safe_id) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({
                "ok": false,
                "error": "시스템 내장 카드팩은 삭제할 수 없습니다."
            })),
        );
    }
    let dir = app.data_dir.join("cards").join(&safe_id);
    if dir.exists() {
        let _ = fs::remove_dir_all(&dir);
    }
    let ov_dir = pack_override_dir(&app.data_dir, &safe_id);
    if ov_dir.exists() {
        let _ = fs::remove_dir_all(&ov_dir);
    }
    // Remove matching slots from all pages
    if let Ok(current) = app.layout.read().map(|g| g.clone()) {
        let custom_type = format!("custom:{safe_id}");
        let mut updated = current.clone();
        let mut changed = false;
        for page in &mut updated.pages {
            let before = page.cards.len();
            page.cards.retain(|c| c.card_type != custom_type);
            if page.cards.len() != before {
                changed = true;
            }
        }
        if changed {
            let _ = app.save_layout(updated);
        }
    }
    let custom = app.list_custom_cards();
    if let Ok(s) = serde_json::to_string(&custom) {
        let _ = app.sse_tx.send(("cards".to_string(), s));
    }
    (StatusCode::OK, Json(json!({ "ok": true })))
}

async fn api_download_template_zip() -> impl IntoResponse {
    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let opts = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

        let manifest = r#"{
  "id": "hello-custom-card",
  "name": "샘플 커스텀 카드",
  "description": "FrontCard SDK로 실시간 상태·HA 연동을 표시하는 예제 카드팩",
  "version": "1.0.0",
  "author": "FrontLauncher",
  "defaultSpan": "half",
  "defaultHeightPx": 180,
  "entry": "index.html",
  "defaultProps": {
    "subtitle": "내가 만든 커스텀 카드!"
  }
}
"#;
        let index_html = r#"<!doctype html>
<html lang="ko">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <script src="/front-card-sdk.js"></script>
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html, body {
      width: 100%; height: 100%; overflow: hidden;
      background: transparent; color: #f8fafc;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
    }
    .card {
      width: 100%; height: 100%; padding: 14px 16px;
      border-radius: var(--card-radius, 18px);
      background: var(--card-bg, linear-gradient(135deg, rgba(56,189,248,0.14), rgba(165,180,252,0.08)));
      border: 1px solid rgba(255,255,255,0.08);
      color: var(--card-text, #f8fafc);
      display: flex; flex-direction: column; justify-content: space-between;
    }
    .tag { font-size: 11px; color: var(--card-accent, #38bdf8); font-weight: 700; letter-spacing: 0.5px; }
    .val { font-size: 28px; font-weight: 700; font-variant-numeric: tabular-nums; margin-top: 4px; }
    .sub { font-size: 12px; color: #94a3b8; }
  </style>
</head>
<body>
  <div class="card">
    <div>
      <div class="tag">CUSTOM CARD PACK</div>
      <div class="val" id="clock">--:--</div>
    </div>
    <div class="sub" id="sub">실시간 데이터 대기 중...</div>
  </div>
  <script>
    window.FrontCard.onState((state, props) => {
      if (!state) return;
      document.getElementById("clock").textContent = state.timeText || "--:--";
      const temp = state.roomTempText && state.roomTempText !== "--" ? `${state.roomTempText}°C` : "";
      document.getElementById("sub").textContent = (props && props.subtitle ? props.subtitle : "커스텀 카드") + (temp ? ` · 실내 ${temp}` : "");
    });
  </script>
</body>
</html>
"#;
        let _ = zip.start_file("manifest.json", opts);
        let _ = zip.write_all(manifest.as_bytes());
        let _ = zip.start_file("index.html", opts);
        let _ = zip.write_all(index_html.as_bytes());
        let _ = zip.finish();
    }

    let mut headers = HeaderMap::new();
    headers.insert(header::CONTENT_TYPE, "application/zip".parse().unwrap());
    headers.insert(
        header::CONTENT_DISPOSITION,
        "attachment; filename=\"sample-custom-card.zip\""
            .parse()
            .unwrap(),
    );
    (headers, buf.into_inner())
}

fn collect_editable_file_map(
    base: &std::path::Path,
    cur: &std::path::Path,
    out: &mut BTreeMap<String, String>,
) {
    let Ok(entries) = fs::read_dir(cur) else {
        return;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            collect_editable_file_map(base, &p, out);
        } else if p.is_file() {
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let editable = matches!(ext.as_str(), "html" | "htm" | "css" | "js" | "json" | "svg" | "txt");
            if !editable {
                continue;
            }
            if let Ok(meta) = p.metadata() {
                if meta.len() > 256 * 1024 {
                    continue;
                }
            }
            if let (Ok(rel), Ok(content)) = (p.strip_prefix(base), fs::read_to_string(&p)) {
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                out.insert(rel_str, content);
            }
        }
    }
}

async fn api_get_card_pack_files(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let base_dir = app.data_dir.join("cards").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": "카드팩을 찾을 수 없습니다." }).to_string(),
        );
    }
    let ov_dir = pack_override_dir(&app.data_dir, &safe_id);
    let mut base_map = BTreeMap::new();
    collect_editable_file_map(&base_dir, &base_dir, &mut base_map);
    let mut ov_map = BTreeMap::new();
    if ov_dir.is_dir() {
        collect_editable_file_map(&ov_dir, &ov_dir, &mut ov_map);
    }

    let mut all_paths: std::collections::BTreeSet<String> = base_map.keys().cloned().collect();
    for k in ov_map.keys() {
        all_paths.insert(k.clone());
    }
    let files: Vec<Value> = all_paths
        .into_iter()
        .map(|path| {
            let base_content = base_map.get(&path);
            let ov_content = ov_map.get(&path);
            let modified = ov_content.is_some();
            let content = ov_content
                .or(base_content)
                .cloned()
                .unwrap_or_default();
            json!({
                "path": path,
                "content": content,
                "modified": modified,
                "hasBase": base_content.is_some()
            })
        })
        .collect();

    let body = serde_json::to_string(&json!({
        "ok": true,
        "id": safe_id,
        "systemBuiltin": is_system_pack(&safe_id),
        "hasOverrides": !ov_map.is_empty(),
        "files": files
    }))
    .unwrap_or_else(|_| "{}".to_string());
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
        body,
    )
}

#[derive(Deserialize)]
struct UpdateCardFileRequest {
    path: String,
    content: String,
}

async fn api_put_card_pack_file(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(req): Json<UpdateCardFileRequest>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let base_dir = app.data_dir.join("cards").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "카드팩을 찾을 수 없습니다." })),
        );
    }
    let rel_clean = req.path.trim().replace('\\', "/");
    let rel_path = std::path::Path::new(&rel_clean);
    if rel_clean.is_empty() || !is_safe_rel_path(rel_path) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "허용되지 않는 파일 경로입니다." })),
        );
    }
    if req.content.len() > 512 * 1024 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "파일 크기가 512KB를 초과합니다." })),
        );
    }
    if rel_clean == "manifest.json" {
        if let Err(e) = serde_json::from_str::<CustomCardManifest>(&req.content) {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("manifest.json 문법 오류: {e}") })),
            );
        }
    }

    // Write user edits to card_overrides/<id>/ so base files in cards/<id>/ stay pristine for reset
    let ov_root = pack_override_dir(&app.data_dir, &safe_id);
    let ov_target = ov_root.join(rel_path);
    let base_target = base_dir.join(rel_path);
    let matches_base = fs::read(&base_target)
        .ok()
        .map_or(false, |b| b == req.content.as_bytes());

    let write_res = if matches_base {
        if ov_target.exists() {
            let _ = fs::remove_file(&ov_target);
            if let Some(parent) = ov_target.parent() {
                prune_empty_dirs(parent, &app.data_dir.join("card_overrides"));
            }
        }
        Ok(())
    } else {
        if let Some(parent) = ov_target.parent() {
            let _ = fs::create_dir_all(parent);
        }
        write_atomic(&ov_target, req.content.as_bytes())
    };

    match write_res {
        Ok(()) => {
            let custom = app.list_custom_cards();
            if let Ok(s) = serde_json::to_string(&custom) {
                let _ = app.sse_tx.send(("cards".to_string(), s));
            }
            (
                StatusCode::OK,
                Json(json!({
                    "ok": true,
                    "modified": !matches_base,
                    "hasOverrides": pack_has_overrides(&app.data_dir, &safe_id)
                })),
            )
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": e.to_string() })),
        ),
    }
}

#[derive(Deserialize, Default)]
struct ResetCardPackRequest {
    #[serde(default)]
    path: String,
}

async fn api_reset_card_pack(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    body: Option<Json<ResetCardPackRequest>>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let base_dir = app.data_dir.join("cards").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "카드팩을 찾을 수 없습니다." })),
        );
    }
    let ov_root = pack_override_dir(&app.data_dir, &safe_id);
    let rel_clean = body
        .map(|Json(r)| r.path.trim().replace('\\', "/"))
        .unwrap_or_default();

    if rel_clean.is_empty() {
        if ov_root.exists() {
            let _ = fs::remove_dir_all(&ov_root);
        }
    } else {
        let rel_path = std::path::Path::new(&rel_clean);
        if !is_safe_rel_path(rel_path) {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "허용되지 않는 파일 경로입니다." })),
            );
        }
        let target = ov_root.join(rel_path);
        if target.is_file() {
            let _ = fs::remove_file(&target);
            if let Some(parent) = target.parent() {
                prune_empty_dirs(parent, &app.data_dir.join("card_overrides"));
            }
        }
    }

    let custom = app.list_custom_cards();
    if let Ok(s) = serde_json::to_string(&custom) {
        let _ = app.sse_tx.send(("cards".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "hasOverrides": pack_has_overrides(&app.data_dir, &safe_id)
        })),
    )
}

// ---- Per-card persistent storage (survives reboots and pack re-installs) ----

fn card_storage_path(app: &AppState, id: &str) -> PathBuf {
    app.data_dir
        .join("card_data")
        .join(format!("{}.json", sanitize_card_id(id)))
}

fn read_card_storage(path: &std::path::Path) -> serde_json::Map<String, Value> {
    read_with_backup(path, |raw| {
        serde_json::from_str::<Value>(raw)
            .ok()
            .and_then(|v| v.as_object().cloned())
    })
    .unwrap_or_default()
}

fn card_storage_update(
    app: &AppState,
    id: &str,
    patch: Option<&serde_json::Map<String, Value>>,
) -> Result<serde_json::Map<String, Value>, String> {
    let _guard = app.storage_lock.lock().map_err(|_| "storage lock poisoned".to_string())?;
    let path = card_storage_path(app, id);
    let mut data = read_card_storage(&path);
    match patch {
        // None => clear everything
        None => data.clear(),
        Some(p) => {
            for (k, v) in p {
                if v.is_null() {
                    data.remove(k);
                } else {
                    data.insert(k.clone(), v.clone());
                }
            }
        }
    }
    let serialized = serde_json::to_string(&data).map_err(|e| e.to_string())?;
    if serialized.len() > CARD_STORAGE_MAX_BYTES {
        return Err(format!(
            "카드 저장소 용량({}KB)을 초과했습니다.",
            CARD_STORAGE_MAX_BYTES / 1024
        ));
    }
    write_atomic(&path, serialized.as_bytes()).map_err(|e| e.to_string())?;
    Ok(data)
}

async fn api_get_card_storage(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let data = {
        let _guard = app.storage_lock.lock();
        read_card_storage(&card_storage_path(&app, &id))
    };
    Json(json!({ "ok": true, "data": data }))
}

async fn api_put_card_storage(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(patch): Json<Value>,
) -> impl IntoResponse {
    let Some(patch_obj) = patch.as_object() else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "JSON 객체가 필요합니다." })),
        );
    };
    match card_storage_update(&app, &id, Some(patch_obj)) {
        Ok(data) => (StatusCode::OK, Json(json!({ "ok": true, "data": data }))),
        Err(err) => (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

async fn api_delete_card_storage(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    match card_storage_update(&app, &id, None) {
        Ok(_) => (StatusCode::OK, Json(json!({ "ok": true }))),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

// ---- Generic per-pack settings (schema-driven, no APK rebuild needed for new card pack settings) ----

async fn api_get_all_pack_configs(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    let all = app
        .pack_configs
        .read()
        .ok()
        .and_then(|g| serde_json::to_value(&*g).ok())
        .unwrap_or_else(|| json!({}));
    Json(json!({ "ok": true, "packConfigs": all }))
}

async fn api_get_pack_config(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let cfg = app
        .pack_configs
        .read()
        .ok()
        .and_then(|g| g.get(&safe_id).cloned())
        .unwrap_or_else(|| json!({}));
    Json(json!({ "ok": true, "config": cfg }))
}

async fn api_put_pack_config(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(patch): Json<Value>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let Some(patch_obj) = patch.as_object() else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "JSON 객체가 필요합니다." })),
        );
    };
    let mut next = app
        .pack_configs
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    let mut entry = next
        .get(&safe_id)
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();
    for (k, v) in patch_obj {
        if v.is_null() {
            entry.remove(k);
        } else {
            entry.insert(k.clone(), v.clone());
        }
    }
    let updated_cfg = Value::Object(entry);
    next.insert(safe_id, updated_cfg.clone());
    match app.save_pack_configs(next) {
        Ok(_) => (StatusCode::OK, Json(json!({ "ok": true, "config": updated_cfg }))),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

async fn api_delete_pack_config(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let mut next = app
        .pack_configs
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    next.remove(&safe_id);
    match app.save_pack_configs(next) {
        Ok(_) => (StatusCode::OK, Json(json!({ "ok": true }))),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": err })),
        ),
    }
}

async fn serve_custom_card_asset(
    State(app): State<Arc<AppState>>,
    Path((id, rel)): Path<(String, String)>,
) -> Response {
    let safe_id = sanitize_card_id(&id);
    let rel_path = std::path::Path::new(&rel);
    if !is_safe_rel_path(rel_path) {
        return (StatusCode::FORBIDDEN, "Invalid path").into_response();
    }
    let ov_path = pack_override_dir(&app.data_dir, &safe_id).join(rel_path);
    let full_path = if ov_path.is_file() {
        ov_path
    } else {
        app.data_dir.join("cards").join(&safe_id).join(rel_path)
    };
    match fs::read(&full_path) {
        Ok(bytes) => {
            let mime = mime_for_path(&full_path);
            Response::builder()
                .status(StatusCode::OK)
                .header(header::CONTENT_TYPE, mime)
                .header(header::CACHE_CONTROL, "no-cache")
                .body(Body::from(bytes))
                .unwrap()
        }
        Err(_) => (StatusCode::NOT_FOUND, "Asset not found").into_response(),
    }
}

fn detect_image_ext(bytes: &[u8], filename: &str) -> Option<&'static str> {
    if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        return Some("png");
    }
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        return Some("jpg");
    }
    if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some("webp");
    }
    if bytes.len() >= 6 && (&bytes[0..6] == b"GIF87a" || &bytes[0..6] == b"GIF89a") {
        return Some("gif");
    }
    let lower = filename.to_lowercase();
    if lower.ends_with(".png") {
        Some("png")
    } else if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
        Some("jpg")
    } else if lower.ends_with(".webp") {
        Some("webp")
    } else if lower.ends_with(".gif") {
        Some("gif")
    } else {
        None
    }
}

async fn api_get_themes(State(app): State<Arc<AppState>>) -> Json<Value> {
    Json(app.themes_payload_value())
}

async fn api_save_custom_theme(
    State(app): State<Arc<AppState>>,
    Json(mut body): Json<Value>,
) -> impl IntoResponse {
    let Some(obj) = body.as_object_mut() else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "JSON 객체가 필요합니다." })),
        );
    };
    let name = obj
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if name.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "테마 이름이 필요합니다." })),
        );
    }
    let raw_id = obj
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let safe_id = if !raw_id.is_empty() {
        let s = sanitize_card_id(&raw_id);
        if s.starts_with("custom-") {
            s
        } else {
            format!("custom-{s}")
        }
    } else {
        format!("custom-{}", now_epoch_ms())
    };
    obj.insert("id".to_string(), json!(safe_id));
    obj.insert("name".to_string(), json!(name));
    obj.insert("updatedAtMs".to_string(), json!(now_epoch_ms()));

    let mut list = app
        .custom_themes
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    if let Some(pos) = list
        .iter()
        .position(|it| it.get("id").and_then(|v| v.as_str()) == Some(safe_id.as_str()))
    {
        list[pos] = body.clone();
    } else {
        if list.len() >= 32 {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "저장 가능한 커스텀 테마는 최대 32개입니다." })),
            );
        }
        list.push(body.clone());
    }
    match app.save_custom_themes(list) {
        Ok(_) => (
            StatusCode::OK,
            Json(json!({ "ok": true, "theme": body, "themes": app.themes_payload_value() })),
        ),
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": e })),
        ),
    }
}

async fn api_delete_custom_theme(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let mut list = app
        .custom_themes
        .read()
        .map(|g| g.clone())
        .unwrap_or_default();
    let before = list.len();
    list.retain(|it| it.get("id").and_then(|v| v.as_str()) != Some(safe_id.as_str()));
    if list.len() == before {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "해당 커스텀 테마를 찾을 수 없습니다." })),
        );
    }
    match app.save_custom_themes(list) {
        Ok(_) => (
            StatusCode::OK,
            Json(json!({ "ok": true, "themes": app.themes_payload_value() })),
        ),
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": e })),
        ),
    }
}

fn detect_wallpaper_media_ext(bytes: &[u8], filename: &str) -> Option<&'static str> {
    if bytes.len() >= 4 && &bytes[0..4] == b"PK\x03\x04" {
        return Some("zip");
    }
    if let Some(img) = detect_image_ext(bytes, filename) {
        return Some(img);
    }
    if bytes.len() >= 12 && &bytes[4..8] == b"ftyp" {
        return Some("mp4");
    }
    if bytes.len() >= 4 && &bytes[0..4] == b"\x1A\x45\xDF\xA3" {
        return Some("webm");
    }
    let lower = filename.to_lowercase();
    if lower.ends_with(".zip") {
        Some("zip")
    } else if lower.ends_with(".mp4") || lower.ends_with(".m4v") {
        Some("mp4")
    } else if lower.ends_with(".webm") {
        Some("webm")
    } else {
        None
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WallpaperLibEntry {
    id: String,
    name: String,
    kind: String, // "image" | "video"
    ext: String,
    size_bytes: u64,
    created_at_ms: u64,
}

fn serve_file_with_range(path: &std::path::Path, req_headers: &HeaderMap) -> Response {
    match fs::read(path) {
        Ok(bytes) => {
            let mime = mime_for_path(path);
            let total = bytes.len();
            if let Some(range_hdr) = req_headers
                .get(header::RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(|s| s.strip_prefix("bytes="))
            {
                let mut parts = range_hdr.split('-');
                let start = parts
                    .next()
                    .and_then(|s| s.trim().parse::<usize>().ok())
                    .unwrap_or(0);
                let end = parts
                    .next()
                    .and_then(|s| s.trim().parse::<usize>().ok())
                    .unwrap_or_else(|| total.saturating_sub(1))
                    .min(total.saturating_sub(1));
                if start < total && start <= end {
                    let slice = bytes[start..=end].to_vec();
                    let cr = format!("bytes {start}-{end}/{total}");
                    return Response::builder()
                        .status(StatusCode::PARTIAL_CONTENT)
                        .header(header::CONTENT_TYPE, mime)
                        .header(header::ACCEPT_RANGES, "bytes")
                        .header(header::CONTENT_RANGE, cr)
                        .header(header::CONTENT_LENGTH, slice.len())
                        .header(header::CACHE_CONTROL, "no-cache")
                        .body(Body::from(slice))
                        .unwrap();
                }
            }
            Response::builder()
                .status(StatusCode::OK)
                .header(header::CONTENT_TYPE, mime)
                .header(header::ACCEPT_RANGES, "bytes")
                .header(header::CONTENT_LENGTH, total)
                .header(header::CACHE_CONTROL, "no-cache")
                .body(Body::from(bytes))
                .unwrap()
        }
        Err(_) => (StatusCode::NOT_FOUND, "Asset not found").into_response(),
    }
}

async fn api_get_wallpaper(
    State(app): State<Arc<AppState>>,
    req_headers: HeaderMap,
) -> Response {
    let Some(path) = app.find_wallpaper_path() else {
        return (StatusCode::NOT_FOUND, "No wallpaper").into_response();
    };
    serve_file_with_range(&path, &req_headers)
}

fn read_be_u32(b: &[u8], off: usize) -> Option<u32> {
    let s = b.get(off..off + 4)?;
    Some(u32::from_be_bytes([s[0], s[1], s[2], s[3]]))
}

fn read_be_u64(b: &[u8], off: usize) -> Option<u64> {
    let s = b.get(off..off + 8)?;
    Some(u64::from_be_bytes([s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7]]))
}

fn mp4_next_box(b: &[u8], start: usize, end: usize) -> Option<(usize, usize, usize, [u8; 4])> {
    if start + 8 > end {
        return None;
    }
    let sz32 = read_be_u32(b, start)? as usize;
    let typ = [b[start + 4], b[start + 5], b[start + 6], b[start + 7]];
    let (hdr, total) = if sz32 == 1 {
        let sz64 = read_be_u64(b, start + 8)? as usize;
        (16usize, sz64)
    } else if sz32 == 0 {
        (8usize, end - start)
    } else {
        (8usize, sz32)
    };
    if total < hdr || start + total > end {
        return None;
    }
    Some((start, start + hdr, start + total, typ))
}

fn find_child_box(b: &[u8], start: usize, end: usize, target: &[u8; 4]) -> Option<(usize, usize, usize)> {
    let mut pos = start;
    while let Some((bs, payload, be, typ)) = mp4_next_box(b, pos, end) {
        if &typ == target {
            return Some((bs, payload, be));
        }
        pos = be;
    }
    None
}

/// Repairs Chrome/Edge MediaRecorder fragmented MP4s whose `moov` (`mvhd`/`tkhd`/`mdhd`)
/// only records the first fragment's duration (e.g. 1.72s) or has slightly overlapping `tfdt`s,
/// causing Media3/ExoPlayer to loop prematurely after the first `moof`.
fn repair_fragmented_mp4_in_place(bytes: &mut [u8]) -> bool {
    let len = bytes.len();
    let mut moov_range: Option<(usize, usize)> = None;
    let mut moof_ranges: Vec<(usize, usize)> = Vec::new();
    let mut pos = 0usize;
    while let Some((_, payload, be, typ)) = mp4_next_box(bytes, pos, len) {
        if &typ == b"moov" {
            moov_range = Some((payload, be));
        } else if &typ == b"moof" {
            moof_ranges.push((payload, be));
        }
        pos = be;
    }
    let Some((moov_s, moov_e)) = moov_range else {
        return false;
    };
    if moof_ranges.is_empty() {
        return false;
    }

    // Locate mvhd, tkhd, mdhd, trex inside moov
    let mvhd = find_child_box(bytes, moov_s, moov_e, b"mvhd");
    let trak = find_child_box(bytes, moov_s, moov_e, b"trak");
    let tkhd = trak.and_then(|(_, s, e)| find_child_box(bytes, s, e, b"tkhd"));
    let mdia = trak.and_then(|(_, s, e)| find_child_box(bytes, s, e, b"mdia"));
    let mdhd = mdia.and_then(|(_, s, e)| find_child_box(bytes, s, e, b"mdhd"));
    let mvex = find_child_box(bytes, moov_s, moov_e, b"mvex");
    let trex = mvex.and_then(|(_, s, e)| find_child_box(bytes, s, e, b"trex"));
    let mehd = mvex.and_then(|(_, s, e)| find_child_box(bytes, s, e, b"mehd"));

    let mvhd_ts: u64 = mvhd
        .and_then(|(bs, _, be)| {
            let ver = *bytes.get(bs + 8)?;
            let off = if ver == 1 { bs + 28 } else { bs + 20 };
            if off + 4 <= be { read_be_u32(bytes, off).map(|v| v as u64) } else { None }
        })
        .unwrap_or(1000);
    let mdhd_ts: u64 = mdhd
        .and_then(|(bs, _, be)| {
            let ver = *bytes.get(bs + 8)?;
            let off = if ver == 1 { bs + 28 } else { bs + 20 };
            if off + 4 <= be { read_be_u32(bytes, off).map(|v| v as u64) } else { None }
        })
        .unwrap_or(0);
    if mvhd_ts == 0 || mdhd_ts == 0 {
        return false;
    }
    let trex_def_dur: u64 = trex
        .and_then(|(bs, _, be)| if bs + 24 <= be { read_be_u32(bytes, bs + 20).map(|v| v as u64) } else { None })
        .unwrap_or(0);

    // Pass 1: sum true fragment durations and collect tfdt patch sites
    let mut cum_ticks: u64 = 0;
    let mut tfdt_patches: Vec<(usize, u8, u64)> = Vec::new();
    for (ms, me) in &moof_ranges {
        let Some((_, traf_s, traf_e)) = find_child_box(bytes, *ms, *me, b"traf") else {
            continue;
        };
        let mut def_dur = trex_def_dur;
        if let Some((bs, _, be)) = find_child_box(bytes, traf_s, traf_e, b"tfhd") {
            if bs + 16 <= be {
                let flags = ((bytes[bs + 9] as u32) << 16) | ((bytes[bs + 10] as u32) << 8) | (bytes[bs + 11] as u32);
                let mut off = bs + 16;
                if (flags & 0x01) != 0 { off += 8; }
                if (flags & 0x02) != 0 { off += 4; }
                if (flags & 0x08) != 0 && off + 4 <= be {
                    if let Some(d) = read_be_u32(bytes, off) {
                        def_dur = d as u64;
                    }
                }
            }
        }
        if let Some((bs, _, be)) = find_child_box(bytes, traf_s, traf_e, b"tfdt") {
            if bs + 16 <= be {
                let ver = bytes[bs + 8];
                if (ver == 1 && bs + 20 <= be) || (ver == 0 && bs + 16 <= be) {
                    tfdt_patches.push((bs, ver, cum_ticks));
                }
            }
        }
        let mut moof_ticks: u64 = 0;
        let mut tpos = traf_s;
        while let Some((bs, _, be, typ)) = mp4_next_box(bytes, tpos, traf_e) {
            if &typ == b"trun" && bs + 16 <= be {
                let flags = ((bytes[bs + 9] as u32) << 16) | ((bytes[bs + 10] as u32) << 8) | (bytes[bs + 11] as u32);
                let count = read_be_u32(bytes, bs + 12).unwrap_or(0) as usize;
                let mut off = bs + 16;
                if (flags & 0x01) != 0 { off += 4; }
                if (flags & 0x04) != 0 { off += 4; }
                let has_dur = (flags & 0x100) != 0;
                let has_sz = (flags & 0x200) != 0;
                let has_fl = (flags & 0x400) != 0;
                let has_ct = (flags & 0x800) != 0;
                for _ in 0..count {
                    if has_dur {
                        if off + 4 > be { break; }
                        moof_ticks += read_be_u32(bytes, off).unwrap_or(0) as u64;
                        off += 4;
                    } else {
                        moof_ticks += def_dur;
                    }
                    if has_sz { off += 4; }
                    if has_fl { off += 4; }
                    if has_ct { off += 4; }
                }
            }
            tpos = be;
        }
        cum_ticks += moof_ticks;
    }
    if cum_ticks == 0 {
        return false;
    }

    let total_mvhd_dur = ((cum_ticks as u128 * mvhd_ts as u128) / mdhd_ts as u128) as u64;
    let mut changed = false;

    fn patch_u32(bytes: &mut [u8], off: usize, val: u32, changed: &mut bool) {
        if off + 4 <= bytes.len() {
            let nb = val.to_be_bytes();
            if bytes[off..off + 4] != nb {
                bytes[off..off + 4].copy_from_slice(&nb);
                *changed = true;
            }
        }
    }
    fn patch_u64(bytes: &mut [u8], off: usize, val: u64, changed: &mut bool) {
        if off + 8 <= bytes.len() {
            let nb = val.to_be_bytes();
            if bytes[off..off + 8] != nb {
                bytes[off..off + 8].copy_from_slice(&nb);
                *changed = true;
            }
        }
    }

    // Patch mvhd duration
    if let Some((bs, _, be)) = mvhd {
        let ver = bytes[bs + 8];
        if ver == 1 && bs + 40 <= be {
            patch_u64(bytes, bs + 32, total_mvhd_dur, &mut changed);
        } else if ver == 0 && bs + 28 <= be {
            patch_u32(bytes, bs + 24, total_mvhd_dur.min(u32::MAX as u64) as u32, &mut changed);
        }
    }
    // Patch tkhd duration
    if let Some((bs, _, be)) = tkhd {
        let ver = bytes[bs + 8];
        if ver == 1 && bs + 44 <= be {
            patch_u64(bytes, bs + 36, total_mvhd_dur, &mut changed);
        } else if ver == 0 && bs + 32 <= be {
            patch_u32(bytes, bs + 28, total_mvhd_dur.min(u32::MAX as u64) as u32, &mut changed);
        }
    }
    // Patch mdhd duration
    if let Some((bs, _, be)) = mdhd {
        let ver = bytes[bs + 8];
        if ver == 1 && bs + 40 <= be {
            patch_u64(bytes, bs + 32, cum_ticks, &mut changed);
        } else if ver == 0 && bs + 28 <= be {
            patch_u32(bytes, bs + 24, cum_ticks.min(u32::MAX as u64) as u32, &mut changed);
        }
    }
    // Patch mehd if present
    if let Some((bs, _, be)) = mehd {
        let ver = bytes[bs + 8];
        if ver == 1 && bs + 20 <= be {
            patch_u64(bytes, bs + 12, total_mvhd_dur, &mut changed);
        } else if ver == 0 && bs + 16 <= be {
            patch_u32(bytes, bs + 12, total_mvhd_dur.min(u32::MAX as u64) as u32, &mut changed);
        }
    }
    // Patch monotonic tfdt in each moof
    for (bs, ver, ticks) in tfdt_patches {
        if ver == 1 {
            patch_u64(bytes, bs + 12, ticks, &mut changed);
        } else {
            patch_u32(bytes, bs + 12, ticks.min(u32::MAX as u64) as u32, &mut changed);
        }
    }

    changed
}

fn clear_media_wallpapers(data_dir: &std::path::Path) {
    for old_ext in ["webp", "png", "jpg", "jpeg", "gif", "mp4", "webm"] {
        let p = data_dir.join(format!("wallpaper.{old_ext}"));
        if p.exists() {
            let _ = fs::remove_file(&p);
        }
    }
}

fn clear_all_wallpapers(data_dir: &std::path::Path) {
    clear_media_wallpapers(data_dir);
    let web_dir = data_dir.join("wallpaper_web");
    if web_dir.exists() {
        let _ = fs::remove_dir_all(&web_dir);
    }
}

async fn api_upload_wallpaper(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    let mut img_bytes: Option<Vec<u8>> = None;
    let mut img_name = String::new();
    let mut keep_web_source = false;
    while let Ok(Some(field)) = multipart.next_field().await {
        let name = field.name().unwrap_or("").to_lowercase();
        let fname = field.file_name().unwrap_or("").to_string();
        if name == "keepwebsource" || name == "keep_web_source" {
            if let Ok(txt) = field.text().await {
                let t = txt.trim().to_ascii_lowercase();
                keep_web_source = t == "1" || t == "true" || t == "yes";
            }
            continue;
        }
        if (name == "file" || name == "wallpaper" || name == "image" || !fname.is_empty()) && img_bytes.is_none() {
            match field.bytes().await {
                Ok(b) => {
                    img_name = fname;
                    img_bytes = Some(b.to_vec());
                }
                Err(e) => {
                    return (
                        StatusCode::BAD_REQUEST,
                        Json(json!({ "ok": false, "error": format!("파일 읽기 실패: {e}") })),
                    );
                }
            }
        }
    }
    let Some(bytes) = img_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "배경 파일(이미지, MP4/WEBM, 또는 웹 배경 .zip)이 필요합니다." })),
        );
    };
    if bytes.is_empty() || bytes.len() > 64 * 1024 * 1024 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "배경 파일은 64MB 이하만 업로드할 수 있습니다." })),
        );
    }
    let Some(ext) = detect_wallpaper_media_ext(&bytes, &img_name) else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "PNG/JPG/WEBP/GIF 이미지, MP4/WEBM 영상, 또는 Wallpaper Engine 웹 배경(.zip)만 지원합니다." })),
        );
    };

    if ext == "zip" {
        let reader = Cursor::new(bytes);
        let mut archive = match zip::ZipArchive::new(reader) {
            Ok(a) => a,
            Err(e) => {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "ok": false, "error": format!("유효한 ZIP 파일이 아닙니다: {e}") })),
                );
            }
        };
        let mut entries_raw: Vec<(String, Vec<u8>)> = Vec::new();
        let mut total_bytes: usize = 0;
        for i in 0..archive.len() {
            let Ok(mut f) = archive.by_index(i) else { continue };
            if f.is_dir() {
                continue;
            }
            let raw_name = f.name().replace('\\', "/");
            if raw_name.starts_with("__MACOSX/") || raw_name.ends_with("/.DS_Store") || raw_name == ".DS_Store" {
                continue;
            }
            let mut buf = Vec::new();
            if f.read_to_end(&mut buf).is_err() {
                continue;
            }
            total_bytes += buf.len();
            if total_bytes > 128 * 1024 * 1024 {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "ok": false, "error": "압축 해제 크기가 128MB를 초과합니다." })),
                );
            }
            entries_raw.push((raw_name, buf));
        }
        if entries_raw.is_empty() {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "ZIP 파일이 비어 있습니다." })),
            );
        }
        let strip_prefix: Option<String> = {
            let first_segs: Vec<&str> = entries_raw
                .iter()
                .filter_map(|(n, _)| n.split('/').next())
                .collect();
            let all_nested = entries_raw.iter().all(|(n, _)| n.contains('/'));
            if all_nested && !first_segs.is_empty() && first_segs.iter().all(|s| *s == first_segs[0]) {
                Some(format!("{}/", first_segs[0]))
            } else {
                None
            }
        };
        let mut normalized: Vec<(String, Vec<u8>)> = Vec::new();
        for (name, buf) in entries_raw {
            let rel = match &strip_prefix {
                Some(pref) => name.strip_prefix(pref).unwrap_or(&name).to_string(),
                None => name,
            };
            if rel.is_empty() || !is_safe_rel_path(std::path::Path::new(&rel)) {
                continue;
            }
            normalized.push((rel, buf));
        }
        // Check Wallpaper Engine project.json type if present
        let pj_val = normalized
            .iter()
            .find(|(n, _)| n == "project.json")
            .and_then(|(_, b)| serde_json::from_slice::<Value>(b).ok());
        if let Some(ref pj) = pj_val {
            let we_type = pj
                .get("type")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            if we_type == "scene" {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({
                        "ok": false,
                        "error": "Wallpaper Engine 'Scene(.pkg)' 포맷은 웹뷰에서 직접 실행할 수 없습니다. MP4/WEBM 영상으로 변환해 업로드해 주세요."
                    })),
                );
            }
            if we_type == "video" {
                if let Some(vfile) = pj.get("file").and_then(|v| v.as_str()) {
                    let vnorm = vfile.trim().replace('\\', "/");
                    if let Some((_, vbytes)) = normalized.iter().find(|(n, _)| n.eq_ignore_ascii_case(&vnorm)) {
                        if let Some(vext) = detect_wallpaper_media_ext(vbytes, &vnorm) {
                            if vext == "mp4" || vext == "webm" {
                                clear_all_wallpapers(&app.data_dir);
                                let dst = app.data_dir.join(format!("wallpaper.{vext}"));
                                if let Err(e) = write_atomic(&dst, vbytes) {
                                    return (
                                        StatusCode::INTERNAL_SERVER_ERROR,
                                        Json(json!({ "ok": false, "error": format!("저장 실패: {e}") })),
                                    );
                                }
                                let payload = app.themes_payload_value();
                                if let Ok(s) = serde_json::to_string(&payload) {
                                    let _ = app.sse_tx.send(("themes".to_string(), s));
                                }
                                return (
                                    StatusCode::OK,
                                    Json(json!({
                                        "ok": true,
                                        "kind": "video",
                                        "url": payload.get("wallpaperUrl").cloned().unwrap_or(json!("")),
                                        "themes": payload
                                    })),
                                );
                            }
                        }
                    }
                }
            }
        }
        let entry_name = pj_val
            .as_ref()
            .and_then(|v| v.get("file").and_then(|x| x.as_str()))
            .map(|s| s.trim().replace('\\', "/"))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "index.html".to_string());
        if !normalized.iter().any(|(n, _)| n == &entry_name) {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("웹 배경 진입 파일({entry_name})이 ZIP 안에 없습니다.") })),
            );
        }

        let staging = app.data_dir.join(format!(".staging-wpweb-{}", now_epoch_ms()));
        let _ = fs::create_dir_all(&staging);
        for (rel, buf) in normalized {
            let out = staging.join(&rel);
            if let Some(parent) = out.parent() {
                let _ = fs::create_dir_all(parent);
            }
            if let Err(e) = fs::write(&out, &buf) {
                let _ = fs::remove_dir_all(&staging);
                return (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    Json(json!({ "ok": false, "error": format!("파일 저장 실패: {e}") })),
                );
            }
        }
        clear_all_wallpapers(&app.data_dir);
        let dst = app.data_dir.join("wallpaper_web");
        if let Err(e) = fs::rename(&staging, &dst) {
            let _ = fs::remove_dir_all(&staging);
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "ok": false, "error": format!("웹 배경 배치 실패: {e}") })),
            );
        }
        let payload = app.themes_payload_value();
        if let Ok(s) = serde_json::to_string(&payload) {
            let _ = app.sse_tx.send(("themes".to_string(), s));
        }
        return (
            StatusCode::OK,
            Json(json!({
                "ok": true,
                "kind": "web",
                "url": payload.get("wallpaperUrl").cloned().unwrap_or(json!("")),
                "themes": payload
            })),
        );
    }

    let mut bytes = bytes;
    if ext == "mp4" {
        repair_fragmented_mp4_in_place(&mut bytes);
    }
    if keep_web_source && (ext == "mp4" || ext == "webm") {
        clear_media_wallpapers(&app.data_dir);
    } else {
        clear_all_wallpapers(&app.data_dir);
    }
    let dst = app.data_dir.join(format!("wallpaper.{ext}"));
    if let Err(e) = write_atomic(&dst, &bytes) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("저장 실패: {e}") })),
        );
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "kind": payload.get("wallpaperKind").cloned().unwrap_or(json!("image")),
            "url": payload.get("wallpaperUrl").cloned().unwrap_or(json!("")),
            "size": bytes.len(),
            "themes": payload
        })),
    )
}

async fn api_delete_wallpaper(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    clear_all_wallpapers(&app.data_dir);
    let _ = app.sse_tx.send(("themes".to_string(), app.themes_payload_json()));
    (StatusCode::OK, Json(json!({ "ok": true, "themes": app.themes_payload_value() })))
}

async fn api_restore_web_wallpaper(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    if app.inspect_web_wallpaper().is_none() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "보관된 원본 웹 배경이 없습니다." })),
        );
    }
    clear_media_wallpapers(&app.data_dir);
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (StatusCode::OK, Json(json!({ "ok": true, "themes": payload })))
}

const WALLPAPER_WEB_RUNTIME_INJECT: &str = r#"<style id="fl-we-compat">#bg-layer{top:0!important;right:0!important;bottom:0!important;left:0!important;width:100%!important;height:100%!important;}</style><script id="fl-we-runtime">(function(){if(window.__flWeRuntime)return;window.__flWeRuntime=true;var isBake=/(?:^|[?&])bake=1(?:&|$)/.test(location.search);window.__flTargetFps=isBake?60:30;var oRAF=window.requestAnimationFrame.bind(window),oCAF=window.cancelAnimationFrame.bind(window),lastTs=0,handles={},seq=1000000;window.requestAnimationFrame=function(cb){var fps=Number(window.__flTargetFps);if(!fps||fps>=58)return oRAF(cb);var minGap=(1000/Math.max(5,fps))-2.5,id=seq++;function tick(ts){if(!handles[id])return;if(document.hidden||(lastTs&&(ts-lastTs)<minGap)){handles[id]=oRAF(tick);return;}delete handles[id];lastTs=ts;cb(ts);}handles[id]=oRAF(tick);return id;};window.cancelAnimationFrame=function(id){if(handles[id]){oCAF(handles[id]);delete handles[id];}else{oCAF(id);}};function isPot(n){return n>0&&(n&(n-1))===0;}var oGetCtx=HTMLCanvasElement.prototype.getContext;HTMLCanvasElement.prototype.getContext=function(type,attrs){if(isBake&&(type==="webgl"||type==="experimental-webgl"||type==="webgl2")){attrs=Object.assign({},attrs||{},{preserveDrawingBuffer:true,antialias:true});}var ctx=oGetCtx.call(this,type,attrs);if(!ctx||ctx.__flMipHooked)return ctx;if(type==="webgl"||type==="experimental-webgl"||type==="webgl2"){ctx.__flMipHooked=true;var isGl2=(type==="webgl2"),aniso=ctx.getExtension("EXT_texture_filter_anisotropic")||ctx.getExtension("WEBKIT_EXT_texture_filter_anisotropic")||ctx.getExtension("MOZ_EXT_texture_filter_anisotropic"),maxAniso=aniso?Math.min(4,ctx.getParameter(aniso.MAX_TEXTURE_MAX_ANISOTROPY_EXT)||4):0,bound2d=null,oBind=ctx.bindTexture.bind(ctx),oTexImg=ctx.texImage2D.bind(ctx),oTexParam=ctx.texParameteri.bind(ctx);ctx.bindTexture=function(t,tex){if(t===ctx.TEXTURE_2D)bound2d=tex;return oBind(t,tex);};ctx.texImage2D=function(){var r=oTexImg.apply(ctx,arguments);try{if(arguments[0]===ctx.TEXTURE_2D&&arguments[1]===0&&bound2d){var w=0,h=0;if(arguments.length===6){var s=arguments[5];if(s){w=s.naturalWidth||s.videoWidth||s.width||0;h=s.naturalHeight||s.videoHeight||s.height||0;}}else if(arguments.length>=9){w=Number(arguments[3])||0;h=Number(arguments[4])||0;}if(w>0&&h>0&&(isGl2||(isPot(w)&&isPot(h)))){ctx.generateMipmap(ctx.TEXTURE_2D);bound2d.__flMipReady=true;oTexParam(ctx.TEXTURE_2D,ctx.TEXTURE_MIN_FILTER,ctx.LINEAR_MIPMAP_LINEAR);if(aniso&&maxAniso>1){try{ctx.texParameterf(ctx.TEXTURE_2D,aniso.TEXTURE_MAX_ANISOTROPY_EXT,maxAniso);}catch(_){}}}}}catch(_){}return r;};ctx.texParameteri=function(t,p,v){if(t===ctx.TEXTURE_2D&&p===ctx.TEXTURE_MIN_FILTER&&bound2d&&bound2d.__flMipReady&&(v===ctx.LINEAR||v===ctx.NEAREST)){v=ctx.LINEAR_MIPMAP_LINEAR;}return oTexParam(t,p,v);};}return ctx;};})();</script>"#;

fn serve_web_wallpaper_from_dir(dir: &std::path::Path, rel: &str) -> Response {
    let rel_path = std::path::Path::new(rel);
    if !is_safe_rel_path(rel_path) {
        return (StatusCode::FORBIDDEN, "Invalid path").into_response();
    }
    let full_path = dir.join(rel_path);
    match fs::read(&full_path) {
        Ok(bytes) => {
            let mime = mime_for_path(&full_path);
            let out_bytes = if mime.starts_with("text/html") {
                if let Ok(html) = String::from_utf8(bytes.clone()) {
                    let lower = html.to_ascii_lowercase();
                    if let Some(pos) = lower.find("<head>") {
                        let insert_at = pos + 6;
                        let mut injected = String::with_capacity(html.len() + WALLPAPER_WEB_RUNTIME_INJECT.len());
                        injected.push_str(&html[..insert_at]);
                        injected.push_str(WALLPAPER_WEB_RUNTIME_INJECT);
                        injected.push_str(&html[insert_at..]);
                        injected.into_bytes()
                    } else {
                        let mut injected = String::with_capacity(html.len() + WALLPAPER_WEB_RUNTIME_INJECT.len());
                        injected.push_str(WALLPAPER_WEB_RUNTIME_INJECT);
                        injected.push_str(&html);
                        injected.into_bytes()
                    }
                } else {
                    bytes
                }
            } else {
                bytes
            };
            Response::builder()
                .status(StatusCode::OK)
                .header(header::CONTENT_TYPE, mime)
                .header(header::CACHE_CONTROL, "no-cache")
                .body(Body::from(out_bytes))
                .unwrap()
        }
        Err(_) => (StatusCode::NOT_FOUND, "Wallpaper asset not found").into_response(),
    }
}

async fn serve_wallpaper_web_asset(
    State(app): State<Arc<AppState>>,
    Path(rel): Path<String>,
) -> Response {
    serve_web_wallpaper_from_dir(&app.data_dir.join("wallpaper_web"), &rel)
}

async fn serve_pc_wallpaper_web_asset(
    State(app): State<Arc<AppState>>,
    Path(rel): Path<String>,
) -> Response {
    serve_web_wallpaper_from_dir(&app.data_dir.join("pc_wallpaper_web"), &rel)
}

async fn api_upload_theme_pack(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    let mut zip_bytes: Option<Vec<u8>> = None;
    while let Ok(Some(field)) = multipart.next_field().await {
        let fname = field.file_name().unwrap_or("").to_lowercase();
        let name = field.name().unwrap_or("").to_lowercase();
        if name == "file" || name == "theme" || name == "pack" || fname.ends_with(".zip") {
            match field.bytes().await {
                Ok(b) => {
                    zip_bytes = Some(b.to_vec());
                    break;
                }
                Err(e) => {
                    return (
                        StatusCode::BAD_REQUEST,
                        Json(json!({ "ok": false, "error": format!("업로드 읽기 실패: {e}") })),
                    );
                }
            }
        }
    }
    let Some(bytes) = zip_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": ".zip 테마팩 파일이 필요합니다." })),
        );
    };

    let reader = Cursor::new(bytes);
    let mut archive = match zip::ZipArchive::new(reader) {
        Ok(a) => a,
        Err(e) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("유효한 ZIP 파일이 아닙니다: {e}") })),
            );
        }
    };

    let mut entries_raw: Vec<(String, Vec<u8>)> = Vec::new();
    let mut total_bytes: usize = 0;
    for i in 0..archive.len() {
        let Ok(mut f) = archive.by_index(i) else { continue };
        if f.is_dir() {
            continue;
        }
        let raw_name = f.name().replace('\\', "/");
        if raw_name.starts_with("__MACOSX/") || raw_name.ends_with("/.DS_Store") || raw_name == ".DS_Store" {
            continue;
        }
        let mut buf = Vec::new();
        if f.read_to_end(&mut buf).is_err() {
            continue;
        }
        total_bytes += buf.len();
        if total_bytes > 80 * 1024 * 1024 {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "테마팩 용량이 80MB를 초과합니다." })),
            );
        }
        entries_raw.push((raw_name, buf));
    }

    if entries_raw.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "ZIP 파일이 비어 있습니다." })),
        );
    }

    // Strip optional single top-level wrapper folder
    let strip_prefix: Option<String> = {
        let first_segs: Vec<&str> = entries_raw
            .iter()
            .filter_map(|(n, _)| n.split('/').next())
            .collect();
        let all_nested = entries_raw.iter().all(|(n, _)| n.contains('/'));
        if all_nested && !first_segs.is_empty() && first_segs.iter().all(|s| *s == first_segs[0]) {
            Some(format!("{}/", first_segs[0]))
        } else {
            None
        }
    };

    let mut normalized: Vec<(String, Vec<u8>)> = Vec::new();
    for (name, buf) in entries_raw {
        let rel = match &strip_prefix {
            Some(pref) => name.strip_prefix(pref).unwrap_or(&name).to_string(),
            None => name,
        };
        if rel.is_empty() || !is_safe_rel_path(std::path::Path::new(&rel)) {
            continue;
        }
        normalized.push((rel, buf));
    }

    let Some((_, theme_json_bytes)) = normalized.iter().find(|(n, _)| n == "theme.json") else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "테마팩에 theme.json 파일이 없습니다." })),
        );
    };

    let mut parsed: Value = match serde_json::from_slice::<Value>(theme_json_bytes) {
        Ok(v) if v.is_object() => v,
        Ok(_) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "theme.json은 JSON 객체여야 합니다." })),
            );
        }
        Err(e) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("theme.json 파싱 실패: {e}") })),
            );
        }
    };

    let raw_id = parsed
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .strip_prefix("pack-")
        .unwrap_or_else(|| parsed.get("id").and_then(|v| v.as_str()).unwrap_or("").trim())
        .to_string();
    let theme_name = parsed
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if theme_name.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "theme.json에 name 필드가 필요합니다." })),
        );
    }
    let safe_id = sanitize_card_id(if raw_id.is_empty() { &theme_name } else { &raw_id });
    if let Some(obj) = parsed.as_object_mut() {
        obj.insert("id".to_string(), json!(safe_id));
        obj.insert("name".to_string(), json!(theme_name));
    }

    let themes_dir = app.data_dir.join("themes");
    let staging = themes_dir.join(format!(".staging-{safe_id}-{}", now_epoch_ms()));
    let target = themes_dir.join(&safe_id);
    let _ = fs::create_dir_all(&staging);

    for (rel, buf) in normalized {
        let out_path = staging.join(&rel);
        if let Some(parent) = out_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let mut data_to_write = if rel == "theme.json" {
            serde_json::to_vec_pretty(&parsed).unwrap_or(buf)
        } else {
            buf
        };
        if rel.to_ascii_lowercase().ends_with(".mp4") {
            repair_fragmented_mp4_in_place(&mut data_to_write);
        }
        if let Err(e) = fs::write(&out_path, data_to_write) {
            let _ = fs::remove_dir_all(&staging);
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "ok": false, "error": format!("파일 저장 실패: {e}") })),
            );
        }
    }

    if target.exists() {
        let _ = fs::remove_dir_all(&target);
    }
    if let Err(e) = fs::rename(&staging, &target) {
        let _ = fs::remove_dir_all(&staging);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("테마팩 배치 실패: {e}") })),
        );
    }

    // Clear stale overrides when installing/updating a pack
    let ov_dir = app.data_dir.join("theme_overrides").join(&safe_id);
    if ov_dir.exists() {
        let _ = fs::remove_dir_all(&ov_dir);
    }

    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "packId": safe_id,
            "themeId": format!("pack-{safe_id}"),
            "themes": payload
        })),
    )
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ExportThemeRequest {
    #[serde(default)]
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    author: String,
    #[serde(default)]
    base_preset: String,
    #[serde(default)]
    mode: String,
    #[serde(default = "default_empty_obj")]
    tokens: Value,
    #[serde(default)]
    theme_css: String,
    #[serde(default)]
    card_css: String,
    #[serde(default)]
    include_wallpaper: bool,
}

async fn api_export_theme_pack(
    State(app): State<Arc<AppState>>,
    Json(req): Json<ExportThemeRequest>,
) -> Response {
    let name = if req.name.trim().is_empty() {
        "My ModFront Theme".to_string()
    } else {
        req.name.trim().to_string()
    };
    let raw_id = if req.id.trim().is_empty() { &name } else { req.id.trim() };
    let safe_id = sanitize_card_id(raw_id.strip_prefix("pack-").unwrap_or(raw_id));

    let mut wallpaper_entry: Option<(String, Vec<u8>)> = None;
    if req.include_wallpaper {
        if let Some(wp_path) = app.find_wallpaper_path() {
            if let Ok(bytes) = fs::read(&wp_path) {
                let ext = wp_path
                    .extension()
                    .and_then(|e| e.to_str())
                    .unwrap_or("jpg")
                    .to_lowercase();
                wallpaper_entry = Some((format!("wallpaper.{ext}"), bytes));
            }
        }
    }

    let mut theme_json = json!({
        "id": safe_id,
        "name": name,
        "description": if req.description.trim().is_empty() { "ModFrontLauncher exported theme pack" } else { req.description.trim() },
        "version": "1.0.0",
        "author": if req.author.trim().is_empty() { "User" } else { req.author.trim() },
        "mode": if req.mode == "light" { "light" } else { "dark" },
        "basePreset": if req.base_preset.trim().is_empty() { "seamless-dark" } else { req.base_preset.trim() },
        "tokens": req.tokens
    });
    if let Some((ref wp_name, _)) = wallpaper_entry {
        if let Some(obj) = theme_json.as_object_mut() {
            obj.insert("wallpaper".to_string(), json!(wp_name));
        }
    }

    let mut cursor = Cursor::new(Vec::<u8>::new());
    {
        let mut zw = zip::ZipWriter::new(&mut cursor);
        let opts = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        let _ = zw.start_file("theme.json", opts);
        let _ = zw.write_all(
            serde_json::to_string_pretty(&theme_json)
                .unwrap_or_else(|_| "{}".to_string())
                .as_bytes(),
        );
        if !req.theme_css.trim().is_empty() {
            let _ = zw.start_file("theme.css", opts);
            let _ = zw.write_all(req.theme_css.as_bytes());
        }
        if !req.card_css.trim().is_empty() {
            let _ = zw.start_file("card.css", opts);
            let _ = zw.write_all(req.card_css.as_bytes());
        }
        if let Some((wp_name, wp_bytes)) = wallpaper_entry {
            let wp_opts = SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored);
            let _ = zw.start_file(&wp_name, wp_opts);
            let _ = zw.write_all(&wp_bytes);
        }
        let readme = format!(
            "# {name} (`{safe_id}`)\n\nModFrontLauncher 테마팩(`.zip`)입니다.\n웹 스튜디오 → **테마** 탭의 **테마팩 (.zip) 업로드**에 드래그&드롭해 설치할 수 있습니다.\n"
        );
        let _ = zw.start_file("README.md", opts);
        let _ = zw.write_all(readme.as_bytes());
        let _ = zw.finish();
    }

    let bytes = cursor.into_inner();
    let cd = format!("attachment; filename=\"{safe_id}.zip\"");
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "application/zip")
        .header(header::CONTENT_DISPOSITION, cd)
        .body(Body::from(bytes))
        .unwrap()
}

async fn api_download_theme_template_zip() -> Response {
    let theme_json = r##"{
  "id": "aurora-glass",
  "name": "Aurora Glass (샘플)",
  "description": "테마팩 .zip 샘플 템플릿 (theme.json + theme.css + card.css)",
  "version": "1.0.0",
  "author": "FrontLauncher",
  "mode": "dark",
  "basePreset": "frosted-glass",
  "tokens": {
    "surfacePreset": "glass",
    "bgTop": "#0B162C",
    "bgMid": "#0E1D38",
    "bgBot": "#070E1F",
    "ambient1": "rgba(45,212,191,0.22)",
    "ambient2": "rgba(129,140,248,0.20)",
    "ambient3": "rgba(56,189,248,0.14)",
    "ambientIntensity": 100,
    "text1": "#F8FAFC",
    "text2": "#CBD5E1",
    "text3": "#94A3B8",
    "accent": "#2DD4BF",
    "accent2": "#A78BFA",
    "surfaceBg": "rgba(255,255,255,0.085)",
    "borderColor": "rgba(45,212,191,0.24)",
    "cardShadow": "0 8px 28px rgba(0,0,0,0.28)",
    "radiusPx": 20,
    "blurPx": 14,
    "fontPreset": "system"
  }
}
"##;
    let theme_css = "/* 대시보드 캔버스에 추가 적용되는 CSS */\n.page-dot.active { box-shadow: 0 0 10px var(--sky); }\n";
    let card_css = "/* 모든 카드팩 iframe 내부에 공통 주입되는 CSS */\n";
    let readme = "# Aurora Glass 샘플 테마팩\n\n- `theme.json`: 색상·표면·폰트 토큰 정의\n- `theme.css`: 대시보드 추가 CSS\n- `card.css`: 카드팩 iframe 공통 추가 CSS\n- 선택적으로 `wallpaper.webp`(또는 `.jpg`/`.png`)와 `fonts/myfont.woff2` (`fontFace: { family, file }`)를 함께 넣을 수 있습니다.\n";

    let mut cursor = Cursor::new(Vec::<u8>::new());
    {
        let mut zw = zip::ZipWriter::new(&mut cursor);
        let opts = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        let _ = zw.start_file("theme.json", opts);
        let _ = zw.write_all(theme_json.as_bytes());
        let _ = zw.start_file("theme.css", opts);
        let _ = zw.write_all(theme_css.as_bytes());
        let _ = zw.start_file("card.css", opts);
        let _ = zw.write_all(card_css.as_bytes());
        let _ = zw.start_file("README.md", opts);
        let _ = zw.write_all(readme.as_bytes());
        let _ = zw.finish();
    }
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "application/zip")
        .header(header::CONTENT_DISPOSITION, "attachment; filename=\"aurora-glass-theme-template.zip\"")
        .body(Body::from(cursor.into_inner()))
        .unwrap()
}

async fn api_delete_theme_pack(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let raw = id.strip_prefix("pack-").unwrap_or(&id);
    let safe_id = sanitize_card_id(raw);
    let target = app.data_dir.join("themes").join(&safe_id);
    let ov = app.data_dir.join("theme_overrides").join(&safe_id);
    if !target.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "해당 테마팩을 찾을 수 없습니다." })),
        );
    }
    let _ = fs::remove_dir_all(&target);
    if ov.exists() {
        let _ = fs::remove_dir_all(&ov);
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (StatusCode::OK, Json(json!({ "ok": true, "themes": payload })))
}

async fn api_get_theme_pack_files(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(id.strip_prefix("pack-").unwrap_or(&id));
    let base_dir = app.data_dir.join("themes").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            r#"{"ok":false,"error":"테마팩을 찾을 수 없습니다."}"#.to_string(),
        );
    }
    let ov_dir = app.data_dir.join("theme_overrides").join(&safe_id);
    let mut base_map: BTreeMap<String, String> = BTreeMap::new();
    let mut ov_map: BTreeMap<String, String> = BTreeMap::new();
    collect_editable_file_map(&base_dir, &base_dir, &mut base_map);
    if ov_dir.is_dir() {
        collect_editable_file_map(&ov_dir, &ov_dir, &mut ov_map);
    }
    // Ensure theme.css and card.css are always offerable for quick editing
    base_map.entry("theme.css".to_string()).or_default();
    base_map.entry("card.css".to_string()).or_default();
    let mut all_paths: Vec<String> = base_map.keys().cloned().collect();
    for k in ov_map.keys() {
        if !base_map.contains_key(k) {
            all_paths.push(k.clone());
        }
    }
    all_paths.sort();
    let files: Vec<Value> = all_paths
        .into_iter()
        .map(|p| {
            let modified = ov_map.contains_key(&p);
            let content = ov_map
                .get(&p)
                .or_else(|| base_map.get(&p))
                .cloned()
                .unwrap_or_default();
            json!({ "path": p, "content": content, "modified": modified })
        })
        .collect();
    let body = serde_json::to_string(&json!({
        "ok": true,
        "id": safe_id,
        "hasOverrides": dir_has_any_file(&ov_dir),
        "files": files
    }))
    .unwrap_or_else(|_| "{}".to_string());
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
        body,
    )
}

async fn api_put_theme_pack_file(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(req): Json<UpdateCardFileRequest>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(id.strip_prefix("pack-").unwrap_or(&id));
    let base_dir = app.data_dir.join("themes").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "테마팩을 찾을 수 없습니다." })),
        );
    }
    let rel_clean = req.path.trim().replace('\\', "/");
    let rel_path = std::path::Path::new(&rel_clean);
    if rel_clean.is_empty() || !is_safe_rel_path(rel_path) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "허용되지 않는 파일 경로입니다." })),
        );
    }
    if req.content.len() > 512 * 1024 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "파일 크기가 512KB를 초과합니다." })),
        );
    }
    if rel_clean == "theme.json" {
        match serde_json::from_str::<Value>(&req.content) {
            Ok(v) if v.is_object() => {}
            _ => {
                return (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "ok": false, "error": "theme.json은 올바른 JSON 객체여야 합니다." })),
                );
            }
        }
    }
    let ov_root = app.data_dir.join("theme_overrides").join(&safe_id);
    let ov_target = ov_root.join(rel_path);
    let base_target = base_dir.join(rel_path);
    let base_bytes = fs::read(&base_target).unwrap_or_default();
    let matches_base = base_bytes == req.content.as_bytes();
    let write_res = if matches_base {
        if ov_target.exists() {
            let _ = fs::remove_file(&ov_target);
            if let Some(parent) = ov_target.parent() {
                prune_empty_dirs(parent, &app.data_dir.join("theme_overrides"));
            }
        }
        Ok(())
    } else {
        if let Some(parent) = ov_target.parent() {
            let _ = fs::create_dir_all(parent);
        }
        write_atomic(&ov_target, req.content.as_bytes())
    };
    match write_res {
        Ok(()) => {
            let payload = app.themes_payload_value();
            if let Ok(s) = serde_json::to_string(&payload) {
                let _ = app.sse_tx.send(("themes".to_string(), s));
            }
            (
                StatusCode::OK,
                Json(json!({
                    "ok": true,
                    "modified": !matches_base,
                    "hasOverrides": dir_has_any_file(&ov_root),
                    "themes": payload
                })),
            )
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": e.to_string() })),
        ),
    }
}

async fn api_reset_theme_pack(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    body: Option<Json<ResetCardPackRequest>>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(id.strip_prefix("pack-").unwrap_or(&id));
    let base_dir = app.data_dir.join("themes").join(&safe_id);
    if !base_dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "테마팩을 찾을 수 없습니다." })),
        );
    }
    let ov_root = app.data_dir.join("theme_overrides").join(&safe_id);
    let rel_req = body
        .map(|Json(r)| r.path.trim().replace('\\', "/"))
        .unwrap_or_default();
    if rel_req.is_empty() {
        if ov_root.exists() {
            let _ = fs::remove_dir_all(&ov_root);
        }
    } else {
        let rel_path = std::path::Path::new(&rel_req);
        if !is_safe_rel_path(rel_path) {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "허용되지 않는 파일 경로입니다." })),
            );
        }
        let target = ov_root.join(rel_path);
        if target.exists() {
            let _ = fs::remove_file(&target);
            if let Some(parent) = target.parent() {
                prune_empty_dirs(parent, &app.data_dir.join("theme_overrides"));
            }
        }
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "hasOverrides": dir_has_any_file(&ov_root),
            "themes": payload
        })),
    )
}

async fn serve_theme_pack_asset(
    State(app): State<Arc<AppState>>,
    Path((id, rel)): Path<(String, String)>,
    req_headers: HeaderMap,
) -> Response {
    let safe_id = sanitize_card_id(id.strip_prefix("pack-").unwrap_or(&id));
    let rel_path = std::path::Path::new(&rel);
    if !is_safe_rel_path(rel_path) {
        return (StatusCode::FORBIDDEN, "Invalid path").into_response();
    }
    let ov_path = app.data_dir.join("theme_overrides").join(&safe_id).join(rel_path);
    let full_path = if ov_path.is_file() {
        ov_path
    } else {
        app.data_dir.join("themes").join(&safe_id).join(rel_path)
    };
    serve_file_with_range(&full_path, &req_headers)
}

// ---------------- Wallpaper Library ----------------

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SaveCurrentWallpaperReq {
    #[serde(default)]
    name: String,
}

async fn api_list_wallpaper_library(State(app): State<Arc<AppState>>) -> impl IntoResponse {
    (
        StatusCode::OK,
        Json(json!({ "ok": true, "items": app.wallpaper_library_payload() })),
    )
}

async fn api_save_current_wallpaper_to_library(
    State(app): State<Arc<AppState>>,
    body: Option<Json<SaveCurrentWallpaperReq>>,
) -> impl IntoResponse {
    let Some(wp_path) = app.find_wallpaper_path() else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "현재 적용된 이미지 또는 영상 배경이 없습니다." })),
        );
    };
    let Ok(bytes) = fs::read(&wp_path) else {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": "현재 배경 파일을 읽을 수 없습니다." })),
        );
    };
    let ext = wp_path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("jpg")
        .to_ascii_lowercase();
    let kind = if ext == "mp4" || ext == "webm" {
        "video".to_string()
    } else {
        "image".to_string()
    };
    let now = now_epoch_ms();
    let raw_name = body.map(|Json(r)| r.name.trim().to_string()).unwrap_or_default();
    let name = if raw_name.is_empty() {
        if kind == "video" {
            format!("영상 배경 {}", now % 10000)
        } else {
            format!("이미지 배경 {}", now % 10000)
        }
    } else {
        raw_name.chars().take(48).collect()
    };
    let id = format!("wp-{now}");
    let dir = app.wallpaper_library_dir();
    if let Err(e) = fs::create_dir_all(&dir) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("보관함 생성 실패: {e}") })),
        );
    }
    let dst = dir.join(format!("{id}.{ext}"));
    if let Err(e) = write_atomic(&dst, &bytes) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("배경 보관 실패: {e}") })),
        );
    }
    let mut items = app.load_wallpaper_library();
    let entry = WallpaperLibEntry {
        id: id.clone(),
        name,
        kind,
        ext,
        size_bytes: bytes.len() as u64,
        created_at_ms: now,
    };
    items.insert(0, entry.clone());
    if let Err(e) = app.save_wallpaper_library(&items) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("인덱스 저장 실패: {e}") })),
        );
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "item": entry,
            "items": app.wallpaper_library_payload(),
            "themes": payload
        })),
    )
}

async fn api_upload_wallpaper_to_library(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    let mut file_bytes: Option<Vec<u8>> = None;
    let mut file_name = String::new();
    let mut custom_name = String::new();
    while let Ok(Some(field)) = multipart.next_field().await {
        let field_name = field.name().unwrap_or("").to_lowercase();
        let fname = field.file_name().unwrap_or("").to_string();
        if field_name == "name" {
            if let Ok(txt) = field.text().await {
                custom_name = txt.trim().to_string();
            }
            continue;
        }
        if (field_name == "file" || field_name == "wallpaper" || !fname.is_empty()) && file_bytes.is_none() {
            match field.bytes().await {
                Ok(b) => {
                    file_name = fname;
                    file_bytes = Some(b.to_vec());
                }
                Err(e) => {
                    return (
                        StatusCode::BAD_REQUEST,
                        Json(json!({ "ok": false, "error": format!("파일 읽기 실패: {e}") })),
                    );
                }
            }
        }
    }
    let Some(mut bytes) = file_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "업로드할 이미지 또는 MP4/WEBM 파일이 필요합니다." })),
        );
    };
    if bytes.is_empty() || bytes.len() > 64 * 1024 * 1024 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "배경 파일은 64MB 이하만 보관할 수 있습니다." })),
        );
    }
    let Some(ext) = detect_wallpaper_media_ext(&bytes, &file_name) else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "PNG/JPG/WEBP/GIF 이미지 또는 MP4/WEBM 영상만 보관할 수 있습니다." })),
        );
    };
    if ext == "zip" {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "보관함에는 이미지 또는 MP4/WEBM 영상 파일을 올려주세요." })),
        );
    }
    if ext == "mp4" {
        repair_fragmented_mp4_in_place(&mut bytes);
    }
    let kind = if ext == "mp4" || ext == "webm" {
        "video".to_string()
    } else {
        "image".to_string()
    };
    let now = now_epoch_ms();
    let stem = std::path::Path::new(&file_name)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let name: String = if !custom_name.is_empty() {
        custom_name
    } else if !stem.is_empty() {
        stem
    } else {
        format!("배경 {}", now % 10000)
    }
    .chars()
    .take(48)
    .collect();
    let id = format!("wp-{now}");
    let dir = app.wallpaper_library_dir();
    let _ = fs::create_dir_all(&dir);
    let dst = dir.join(format!("{id}.{ext}"));
    if let Err(e) = write_atomic(&dst, &bytes) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("파일 저장 실패: {e}") })),
        );
    }
    let mut items = app.load_wallpaper_library();
    let entry = WallpaperLibEntry {
        id: id.clone(),
        name,
        kind,
        ext: ext.to_string(),
        size_bytes: bytes.len() as u64,
        created_at_ms: now,
    };
    items.insert(0, entry.clone());
    if let Err(e) = app.save_wallpaper_library(&items) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("인덱스 저장 실패: {e}") })),
        );
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "item": entry,
            "items": app.wallpaper_library_payload(),
            "themes": payload
        })),
    )
}

async fn api_apply_library_wallpaper(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let items = app.load_wallpaper_library();
    let Some(entry) = items.into_iter().find(|it| it.id == safe_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "보관함에서 해당 배경을 찾을 수 없습니다." })),
        );
    };
    let src = app.wallpaper_library_dir().join(format!("{}.{}", entry.id, entry.ext));
    let Ok(bytes) = fs::read(&src) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "보관된 배경 파일을 읽을 수 없습니다." })),
        );
    };
    clear_media_wallpapers(&app.data_dir);
    let dst = app.data_dir.join(format!("wallpaper.{}", entry.ext));
    if let Err(e) = write_atomic(&dst, &bytes) {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("배경 적용 실패: {e}") })),
        );
    }
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (StatusCode::OK, Json(json!({ "ok": true, "themes": payload })))
}

async fn api_delete_library_wallpaper(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let mut items = app.load_wallpaper_library();
    let Some(pos) = items.iter().position(|it| it.id == safe_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": "보관함에서 해당 배경을 찾을 수 없습니다." })),
        );
    };
    let removed = items.remove(pos);
    let target = app.wallpaper_library_dir().join(format!("{}.{}", removed.id, removed.ext));
    if target.exists() {
        let _ = fs::remove_file(&target);
    }
    let _ = app.save_wallpaper_library(&items);
    let payload = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&payload) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "items": app.wallpaper_library_payload(),
            "themes": payload
        })),
    )
}

async fn api_get_library_wallpaper_media(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
    req_headers: HeaderMap,
) -> Response {
    let safe_id = sanitize_card_id(&id);
    let items = app.load_wallpaper_library();
    let Some(entry) = items.into_iter().find(|it| it.id == safe_id) else {
        return (StatusCode::NOT_FOUND, "Library wallpaper not found").into_response();
    };
    let path = app.wallpaper_library_dir().join(format!("{}.{}", entry.id, entry.ext));
    serve_file_with_range(&path, &req_headers)
}

// ---------------- Full Backup & Restore (.zip) ----------------

#[derive(Deserialize)]
struct BackupExportQuery {
    #[serde(default, alias = "includeMedia")]
    include_media: Option<String>,
}

fn is_stored_media_ext(path_str: &str) -> bool {
    let lower = path_str.to_ascii_lowercase();
    [".mp4", ".webm", ".webp", ".png", ".jpg", ".jpeg", ".gif", ".woff2", ".zip"]
        .iter()
        .any(|ext| lower.ends_with(ext))
}

fn zip_add_dir_recursive<W: Write + std::io::Seek>(
    zw: &mut ZipWriter<W>,
    base_dir: &std::path::Path,
    prefix: &str,
) {
    let Ok(entries) = fs::read_dir(base_dir) else {
        return;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        let Some(name) = p.file_name().and_then(|n| n.to_str()) else {
            continue;
        };
        if name.starts_with('.') {
            continue;
        }
        let rel = if prefix.is_empty() {
            name.to_string()
        } else {
            format!("{prefix}/{name}")
        };
        if p.is_dir() {
            zip_add_dir_recursive(zw, &p, &rel);
        } else if p.is_file() {
            if let Ok(bytes) = fs::read(&p) {
                let method = if is_stored_media_ext(&rel) {
                    zip::CompressionMethod::Stored
                } else {
                    zip::CompressionMethod::Deflated
                };
                let opts = SimpleFileOptions::default().compression_method(method);
                if zw.start_file(&rel, opts).is_ok() {
                    let _ = zw.write_all(&bytes);
                }
            }
        }
    }
}

async fn api_backup_export(
    State(app): State<Arc<AppState>>,
    Query(q): Query<BackupExportQuery>,
) -> Response {
    let include_media = q
        .include_media
        .as_deref()
        .map(|s| {
            let t = s.trim().to_ascii_lowercase();
            t == "1" || t == "true" || t == "yes"
        })
        .unwrap_or(false);

    let now = now_epoch_ms();
    let meta = json!({
        "app": "ModFrontLauncher",
        "formatVersion": 1,
        "exportedAtMs": now,
        "exportedAtIso": iso8601_utc_from_ms(now),
        "includeMedia": include_media
    });

    let mut cursor = Cursor::new(Vec::<u8>::new());
    {
        let mut zw = ZipWriter::new(&mut cursor);
        let text_opts = SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        let _ = zw.start_file("backup_meta.json", text_opts);
        let _ = zw.write_all(
            serde_json::to_string_pretty(&meta)
                .unwrap_or_else(|_| "{}".to_string())
                .as_bytes(),
        );

        for fname in [
            "layout.json",
            "themes.json",
            "widgets.json",
            "pack_configs.json",
            "grokbot_status.json",
            "led_prefs.json",
        ] {
            let p = app.data_dir.join(fname);
            if p.is_file() {
                if let Ok(bytes) = fs::read(&p) {
                    if zw.start_file(fname, text_opts).is_ok() {
                        let _ = zw.write_all(&bytes);
                    }
                }
            }
        }

        for dir_name in [
            "cards",
            "card_overrides",
            "themes",
            "theme_overrides",
            "card_storage",
        ] {
            let d = app.data_dir.join(dir_name);
            if d.is_dir() {
                zip_add_dir_recursive(&mut zw, &d, dir_name);
            }
        }

        if include_media {
            for ext in ["webp", "png", "jpg", "jpeg", "gif", "mp4", "webm"] {
                let fname = format!("wallpaper.{ext}");
                let p = app.data_dir.join(&fname);
                if p.is_file() {
                    if let Ok(bytes) = fs::read(&p) {
                        let m_opts = SimpleFileOptions::default()
                            .compression_method(zip::CompressionMethod::Stored);
                        if zw.start_file(&fname, m_opts).is_ok() {
                            let _ = zw.write_all(&bytes);
                        }
                    }
                }
            }
            for dir_name in ["wallpaper_web", "wallpaper_library"] {
                let d = app.data_dir.join(dir_name);
                if d.is_dir() {
                    zip_add_dir_recursive(&mut zw, &d, dir_name);
                }
            }
        }
        let _ = zw.finish();
    }

    let bytes = cursor.into_inner();
    let tag = if include_media { "full" } else { "config" };
    let fname = format!("modfront-backup-{tag}-{}.zip", now / 1000);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "application/zip")
        .header(
            header::CONTENT_DISPOSITION,
            format!("attachment; filename=\"{fname}\""),
        )
        .header(header::CONTENT_LENGTH, bytes.len())
        .body(Body::from(bytes))
        .unwrap()
}

fn is_allowed_backup_path(rel: &str) -> bool {
    if matches!(
        rel,
        "layout.json"
            | "themes.json"
            | "widgets.json"
            | "pack_configs.json"
            | "grokbot_status.json"
            | "led_prefs.json"
            | "wallpaper.webp"
            | "wallpaper.png"
            | "wallpaper.jpg"
            | "wallpaper.jpeg"
            | "wallpaper.gif"
            | "wallpaper.mp4"
            | "wallpaper.webm"
    ) {
        return true;
    }
    [
        "cards/",
        "card_overrides/",
        "themes/",
        "theme_overrides/",
        "card_storage/",
        "wallpaper_web/",
        "wallpaper_library/",
    ]
    .iter()
    .any(|pref| rel.starts_with(pref))
}

async fn api_backup_import(
    State(app): State<Arc<AppState>>,
    mut multipart: Multipart,
) -> impl IntoResponse {
    let mut zip_bytes: Option<Vec<u8>> = None;
    while let Ok(Some(field)) = multipart.next_field().await {
        let name = field.name().unwrap_or("").to_lowercase();
        let fname = field.file_name().unwrap_or("").to_lowercase();
        if name == "file" || name == "backup" || fname.ends_with(".zip") {
            match field.bytes().await {
                Ok(b) => {
                    zip_bytes = Some(b.to_vec());
                    break;
                }
                Err(e) => {
                    return (
                        StatusCode::BAD_REQUEST,
                        Json(json!({ "ok": false, "error": format!("백업 파일 읽기 실패: {e}") })),
                    );
                }
            }
        }
    }
    let Some(bytes) = zip_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "복원할 .zip 백업 파일이 필요합니다." })),
        );
    };

    let reader = Cursor::new(bytes);
    let mut archive = match ZipArchive::new(reader) {
        Ok(a) => a,
        Err(e) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": format!("유효한 ZIP 파일이 아닙니다: {e}") })),
            );
        }
    };

    let mut entries: Vec<(String, Vec<u8>)> = Vec::new();
    let mut total_bytes: usize = 0;
    for i in 0..archive.len() {
        let Ok(mut f) = archive.by_index(i) else { continue };
        if f.is_dir() {
            continue;
        }
        let rel = f.name().replace('\\', "/");
        if rel == "backup_meta.json"
            || rel.starts_with("__MACOSX/")
            || rel.ends_with("/.DS_Store")
            || rel == ".DS_Store"
        {
            continue;
        }
        if !is_safe_rel_path(std::path::Path::new(&rel)) || !is_allowed_backup_path(&rel) {
            continue;
        }
        let mut buf = Vec::new();
        if f.read_to_end(&mut buf).is_err() {
            continue;
        }
        total_bytes += buf.len();
        if total_bytes > 160 * 1024 * 1024 {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "ok": false, "error": "백업 압축 해제 용량이 160MB를 초과합니다." })),
            );
        }
        entries.push((rel, buf));
    }

    if entries.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "ok": false, "error": "ModFrontLauncher 백업 데이터가 포함되지 않은 ZIP 파일입니다." })),
        );
    }

    let has_media_wp = entries.iter().any(|(r, _)| r.starts_with("wallpaper."));
    let has_wp_web = entries.iter().any(|(r, _)| r.starts_with("wallpaper_web/"));
    let has_wp_lib = entries.iter().any(|(r, _)| r.starts_with("wallpaper_library/"));

    if has_media_wp {
        clear_media_wallpapers(&app.data_dir);
    }
    if has_wp_web {
        let d = app.data_dir.join("wallpaper_web");
        if d.exists() {
            let _ = fs::remove_dir_all(&d);
        }
    }
    if has_wp_lib {
        let d = app.wallpaper_library_dir();
        if d.exists() {
            let _ = fs::remove_dir_all(&d);
        }
    }
    for clean_dir in ["card_overrides", "theme_overrides", "card_storage"] {
        let pref = format!("{clean_dir}/");
        if entries.iter().any(|(r, _)| r.starts_with(&pref)) {
            let d = app.data_dir.join(clean_dir);
            if d.exists() {
                let _ = fs::remove_dir_all(&d);
            }
        }
    }

    let mut restored_files: usize = 0;
    for (rel, mut buf) in entries {
        if rel.to_ascii_lowercase().ends_with(".mp4") {
            repair_fragmented_mp4_in_place(&mut buf);
        }
        let dst = app.data_dir.join(&rel);
        if let Some(parent) = dst.parent() {
            let _ = fs::create_dir_all(parent);
        }
        if write_atomic(&dst, &buf).is_ok() {
            restored_files += 1;
        }
    }

    // Reload persisted in-memory states from restored files
    if let Ok(raw) = fs::read_to_string(app.data_dir.join("layout.json")) {
        if let Ok(parsed) = serde_json::from_str::<LayoutConfig>(&raw) {
            let normalized = normalize_layout(parsed);
            if let Ok(mut g) = app.layout.write() {
                *g = normalized;
            }
        }
    }
    if let Ok(raw) = fs::read_to_string(app.data_dir.join("themes.json")) {
        if let Ok(parsed) = serde_json::from_str::<Vec<Value>>(&raw) {
            if let Ok(mut g) = app.custom_themes.write() {
                *g = parsed;
            }
        }
    }
    if let Ok(raw) = fs::read_to_string(app.data_dir.join("widgets.json")) {
        if let Ok(parsed) = serde_json::from_str::<BTreeMap<String, Value>>(&raw) {
            if let Ok(mut g) = app.widgets.write() {
                *g = parsed;
            }
        }
    }
    if let Ok(raw) = fs::read_to_string(app.data_dir.join("pack_configs.json")) {
        if let Ok(parsed) = serde_json::from_str::<BTreeMap<String, Value>>(&raw) {
            if let Ok(mut g) = app.pack_configs.write() {
                *g = parsed;
            }
        }
    }
    if let Ok(raw) = fs::read_to_string(app.data_dir.join("grokbot_status.json")) {
        if let Ok(parsed) = serde_json::from_str::<GrokBotStore>(&raw) {
            if let Ok(mut g) = app.grokbot.write() {
                *g = parsed;
            }
        }
    }
    app.sync_system_cards();

    // Broadcast updates to dashboard & studio
    let layout_val = app
        .layout
        .read()
        .ok()
        .and_then(|g| serde_json::to_value(&*g).ok())
        .unwrap_or_else(|| json!({}));
    if let Ok(s) = serde_json::to_string(&layout_val) {
        let _ = app.sse_tx.send(("layout".to_string(), s));
    }
    let themes_val = app.themes_payload_value();
    if let Ok(s) = serde_json::to_string(&themes_val) {
        let _ = app.sse_tx.send(("themes".to_string(), s));
    }
    let _ = app.sse_tx.send(("cards".to_string(), "{}".to_string()));
    let _ = app.sse_tx.send(("state".to_string(), app.enriched_state_json()));

    (
        StatusCode::OK,
        Json(json!({
            "ok": true,
            "restoredFiles": restored_files,
            "includeMedia": has_media_wp || has_wp_web || has_wp_lib,
            "layout": layout_val,
            "themes": themes_val
        })),
    )
}

fn spawn_axum_server(port: u16, app: Arc<AppState>) {
    std::thread::Builder::new()
        .name("rust-front-server".into())
        .spawn(move || {
            let rt = tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
                .expect("tokio runtime");

            rt.block_on(async move {
                let cors = CorsLayer::new()
                    .allow_origin(Any)
                    .allow_methods(Any)
                    .allow_headers(Any);

                let router = Router::new()
                    .route("/", get(serve_dashboard))
                    .route("/pc", get(serve_pc_dashboard))
                    .route("/pc/", get(serve_pc_dashboard))
                    .route("/studio", get(serve_studio))
                    .route("/api/pc/config", get(api_get_pc_config).put(api_put_pc_config))
                    .route(
                        "/api/pc/wallpaper",
                        get(api_get_pc_wallpaper)
                            .post(api_upload_pc_wallpaper.layer(DefaultBodyLimit::disable()))
                            .delete(api_delete_pc_wallpaper),
                    )
                    .route("/front-card-sdk.js", get(serve_card_sdk))
                    .route("/assets/ev6_yacht_blue.png", get(serve_ev6_png))
                    .route("/assets/bambu_a1.png", get(serve_bambu_png))
                    .route("/api/health", get(api_health))
                    .route("/api/bridge/capabilities", get(api_bridge_capabilities))
                    .route(
                        "/api/bridge/auth/:session_key",
                        get(api_get_bridge_auth).delete(api_delete_bridge_auth),
                    )
                    .route("/api/bridge/ws", get(api_bridge_ws))
                    .route("/api/ha/ws", get(api_ha_ws))
                    .route(
                        "/api/sound/logs",
                        get(api_get_sound_logs)
                            .post(api_post_sound_log)
                            .delete(api_delete_sound_logs),
                    )
                    .route("/api/studio/info-panel", get(api_get_info_panel))
                    .route(
                        "/api/studio/info-panel/:card_id",
                        post(api_post_info_panel)
                            .put(api_post_info_panel)
                            .delete(api_delete_info_panel),
                    )
                    .route("/api/state", get(api_get_state))
                    .route(
                        "/api/grokbot/status",
                        get(api_get_grokbot_status)
                            .post(api_post_grokbot_status)
                            .delete(api_delete_grokbot_status),
                    )
                    .route("/api/grokbot/read", post(api_mark_grokbot_read))
                    .route("/api/widgets", get(api_get_widgets))
                    .route(
                        "/api/widgets/:key",
                        get(api_get_widget_by_key)
                            .post(api_post_widget)
                            .put(api_post_widget)
                            .delete(api_delete_widget),
                    )
                    .route("/api/events", get(api_events))
                    .route("/api/config", get(api_get_config).put(api_put_config))
                    .route("/api/layout", get(api_get_layout).put(api_put_layout))
                    .route("/api/layout/reset", post(api_reset_layout))
                    .route("/api/themes", get(api_get_themes))
                    .route("/api/themes/custom", post(api_save_custom_theme))
                    .route("/api/themes/custom/:id", delete(api_delete_custom_theme))
                    .route("/api/themes/upload", post(api_upload_theme_pack))
                    .route("/api/themes/export", post(api_export_theme_pack))
                    .route("/api/themes/template.zip", get(api_download_theme_template_zip))
                    .route("/api/themes/packs/:id", delete(api_delete_theme_pack))
                    .route(
                        "/api/themes/packs/:id/files",
                        get(api_get_theme_pack_files).put(api_put_theme_pack_file),
                    )
                    .route("/api/themes/packs/:id/reset", post(api_reset_theme_pack))
                    .route(
                        "/api/themes/wallpaper",
                        get(api_get_wallpaper)
                            .post(api_upload_wallpaper)
                            .delete(api_delete_wallpaper),
                    )
                    .route("/api/themes/wallpaper/restore-web", post(api_restore_web_wallpaper))
                    .route("/api/themes/wallpapers", get(api_list_wallpaper_library))
                    .route(
                        "/api/themes/wallpapers/save-current",
                        post(api_save_current_wallpaper_to_library),
                    )
                    .route(
                        "/api/themes/wallpapers/upload",
                        post(api_upload_wallpaper_to_library),
                    )
                    .route(
                        "/api/themes/wallpapers/:id/apply",
                        post(api_apply_library_wallpaper),
                    )
                    .route(
                        "/api/themes/wallpapers/:id/media",
                        get(api_get_library_wallpaper_media),
                    )
                    .route("/api/themes/wallpapers/:id", delete(api_delete_library_wallpaper))
                    .route("/api/backup/export", get(api_backup_export))
                    .route("/api/backup/import", post(api_backup_import))
                    .route("/themes/:id/*rel", get(serve_theme_pack_asset))
                    .route("/wallpaper-web/*rel", get(serve_wallpaper_web_asset))
                    .route("/pc-wallpaper-web/*rel", get(serve_pc_wallpaper_web_asset))
                    .route("/api/action", post(api_post_action))
                    .route("/api/cards", get(api_list_cards))
                    .route("/api/cards/upload", post(api_upload_card_pack))
                    .route("/api/cards/template.zip", get(api_download_template_zip))
                    .route("/api/cards/:id", delete(api_delete_card_pack))
                    .route(
                        "/api/cards/:id/files",
                        get(api_get_card_pack_files).put(api_put_card_pack_file),
                    )
                    .route("/api/cards/:id/reset", post(api_reset_card_pack))
                    .route(
                        "/api/cards/:id/storage",
                        get(api_get_card_storage)
                            .put(api_put_card_storage)
                            .delete(api_delete_card_storage),
                    )
                    .route("/api/pack-configs", get(api_get_all_pack_configs))
                    .route(
                        "/api/cards/:id/config",
                        get(api_get_pack_config)
                            .put(api_put_pack_config)
                            .delete(api_delete_pack_config),
                    )
                    .route("/cards/:id/*rel", get(serve_custom_card_asset))
                    .layer(DefaultBodyLimit::max(160 * 1024 * 1024))
                    .layer(cors)
                    .with_state(app);

                let addr = SocketAddr::from(([0, 0, 0, 0], port));
                log::info!("FrontServer (Rust/axum) starting on http://{addr}");
                match tokio::net::TcpListener::bind(addr).await {
                    Ok(listener) => {
                        if let Err(err) = axum::serve(listener, router).await {
                            log::error!("FrontServer serve error: {err}");
                        }
                    }
                    Err(err) => {
                        log::error!("FrontServer bind error on {addr}: {err}");
                    }
                }
            });
        })
        .expect("spawn rust server thread");
}

// ---------------- JNI Entrypoints ----------------

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativeStartServer(
    mut env: JNIEnv,
    _class: JClass,
    port: jint,
    data_dir: JString,
    initial_config_json: JString,
) -> jboolean {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("FrontRustServer"),
    );

    if SERVER_STATE.get().is_some() {
        return JNI_TRUE;
    }

    let dir_str: String = match env.get_string(&data_dir) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    let cfg_str: String = env
        .get_string(&initial_config_json)
        .map(|s| s.into())
        .unwrap_or_else(|_| "{}".to_string());

    let app = Arc::new(AppState::new(PathBuf::from(dir_str), cfg_str));
    if SERVER_STATE.set(app.clone()).is_ok() {
        spawn_axum_server(port.clamp(1024, 65535) as u16, app);
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativePushState(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) {
    let Some(app) = SERVER_STATE.get() else {
        return;
    };
    if let Ok(raw) = env.get_string(&state_json) {
        let s: String = raw.into();
        let s = app.apply_snapshot_cache(&s);
        if let Ok(mut g) = app.state_json.write() {
            *g = s;
        }
        let enriched = app.enriched_state_json();
        let _ = app.sse_tx.send(("state".to_string(), enriched));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativeSyncConfig(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
) {
    let Some(app) = SERVER_STATE.get() else {
        return;
    };
    if let Ok(raw) = env.get_string(&config_json) {
        let s: String = raw.into();
        if let Ok(mut g) = app.config_json.write() {
            *g = s.clone();
        }
        let _ = app.sse_tx.send(("config".to_string(), s));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativeSetBridgeAuthSession(
    mut env: JNIEnv,
    _class: JClass,
    session_key: JString,
    cookie: JString,
) {
    let Some(app) = SERVER_STATE.get() else {
        return;
    };
    let key: String = match env.get_string(&session_key) {
        Ok(s) => s.into(),
        Err(_) => return,
    };
    let val: String = env
        .get_string(&cookie)
        .map(|s| s.into())
        .unwrap_or_default();
    app.set_bridge_auth_session(&key, &val);
}

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativeSetHaCredentials(
    mut env: JNIEnv,
    _class: JClass,
    ha_url: JString,
    ha_token: JString,
) {
    let Some(app) = SERVER_STATE.get() else {
        return;
    };
    let url: String = env.get_string(&ha_url).map(|s| s.into()).unwrap_or_default();
    let tok: String = env.get_string(&ha_token).map(|s| s.into()).unwrap_or_default();
    if let Ok(mut g) = app.ha_credentials.write() {
        *g = (url.trim().to_string(), tok.trim().to_string());
    }
}

#[no_mangle]
pub extern "system" fn Java_com_tossfront_launcher_data_RustServerBridge_nativeWaitNextCommand(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let Some(app) = SERVER_STATE.get() else {
        std::thread::sleep(Duration::from_millis(500));
        return env
            .new_string("")
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut());
    };
    let cmd = app.wait_next_command();
    env.new_string(cmd)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod persistence_tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!(
            "frontserver-test-{name}-{}-{}",
            std::process::id(),
            now_epoch_ms()
        ));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn atomic_write_keeps_backup_and_recovers_from_corruption() {
        let d = temp_dir("atomic");
        let p = d.join("data.json");
        write_atomic(&p, b"{\"v\":1}").unwrap();
        write_atomic(&p, b"{\"v\":2}").unwrap();
        // simulate a corrupted main file (e.g. power loss on a non-atomic write)
        fs::write(&p, b"{\"v\":").unwrap();
        let v = read_with_backup(&p, |raw| serde_json::from_str::<Value>(raw).ok()).unwrap();
        assert_eq!(v["v"], 1);
        assert!(!d.join("data.tmp").exists());
    }

    #[test]
    fn widgets_and_layout_survive_restart() {
        let d = temp_dir("restart");
        {
            let app = AppState::new(d.clone(), "{}".into());
            let mut w = BTreeMap::new();
            w.insert("sales".to_string(), json!({ "orderCount": 3 }));
            app.save_widgets(w).unwrap();
        }
        let app2 = AppState::new(d.clone(), "{}".into());
        let w = app2.widgets.read().unwrap();
        assert_eq!(w["sales"]["orderCount"], 3);
    }

    #[test]
    fn snapshot_cache_fills_empty_finance_and_weather_after_reboot() {
        let d = temp_dir("snapshot");
        let fresh = json!({
            "finance": { "updatedAt": "10:00", "exchangeRates": [{ "code": "USD", "priceText": "1,400" }], "stocks": [] },
            "weather": { "tempC": 21, "kind": "CLEAR" }
        })
        .to_string();
        {
            let app = AppState::new(d.clone(), "{}".into());
            app.apply_snapshot_cache(&fresh);
            // force persistence regardless of throttle
            let cache = app.snapshot_cache.lock().unwrap().clone();
            write_atomic(&d.join("snapshot_cache.json"), cache.to_string().as_bytes()).unwrap();
        }
        let app2 = AppState::new(d.clone(), "{}".into());
        let empty = json!({
            "finance": { "updatedAt": "", "colorStyle": "KOREA", "exchangeRates": [], "stocks": [] },
            "weather": { "tempC": null, "kind": "UNKNOWN" }
        })
        .to_string();
        let out: Value = serde_json::from_str(&app2.apply_snapshot_cache(&empty)).unwrap();
        assert_eq!(out["finance"]["exchangeRates"][0]["code"], "USD");
        assert_eq!(out["finance"]["colorStyle"], "KOREA");
        assert_eq!(out["finance"]["updatedAt"], "10:00");
        assert_eq!(out["weather"]["tempC"], 21);
    }

    #[test]
    fn legacy_pack_slots_migrate_when_new_pack_installed() {
        let d = temp_dir("migrate");
        let app = AppState::new(d.clone(), "{}".into());
        let mut layout = app.layout.read().unwrap().clone();
        layout.pages[0].cards.push(CardSlot {
            id: "slot_x".into(),
            card_type: "custom:hare-booth".into(),
            title: "t".into(),
            span: "full".into(),
            enabled: true,
            height_px: None,
            props: json!({ "widgetKey": "booth" }),
            style: json!({}),
        });
        app.save_layout(layout).unwrap();
        fs::create_dir_all(d.join("cards").join("hare-booth")).unwrap();
        // new pack not installed yet -> untouched
        app.migrate_legacy_packs();
        assert!(app.layout.read().unwrap().pages[0]
            .cards
            .iter()
            .any(|c| c.card_type == "custom:hare-booth"));
        fs::create_dir_all(d.join("cards").join("shop-sales")).unwrap();
        fs::write(d.join("cards").join("shop-sales").join("manifest.json"), "{}").unwrap();
        app.migrate_legacy_packs();
        let l = app.layout.read().unwrap();
        assert!(l.pages[0].cards.iter().any(|c| c.card_type == "custom:shop-sales"));
        assert!(!d.join("cards").join("hare-booth").exists());
    }

    #[test]
    fn card_storage_roundtrip_merge_and_clear() {
        let d = temp_dir("storage");
        let app = AppState::new(d.clone(), "{}".into());
        let p1 = json!({ "a": 1, "b": "x" });
        card_storage_update(&app, "my-pack", p1.as_object()).unwrap();
        let p2 = json!({ "a": null, "c": [1, 2] });
        let data = card_storage_update(&app, "my-pack", p2.as_object()).unwrap();
        assert!(data.get("a").is_none());
        assert_eq!(data["b"], "x");
        let app2 = AppState::new(d.clone(), "{}".into());
        let again = read_card_storage(&card_storage_path(&app2, "my-pack"));
        assert_eq!(again["c"][1], 2);
        card_storage_update(&app2, "my-pack", None).unwrap();
        assert!(read_card_storage(&card_storage_path(&app2, "my-pack")).is_empty());
    }

    #[test]
    fn grokbot_dismissed_done_does_not_resurrect() {
        let mut store = default_grokbot_store();
        let act_ts: u64 = 1_700_000_000_000;
        let now: u64 = act_ts + 5_000;
        apply_single_bot_json(
            &mut store,
            &json!({ "botId": "hare", "state": "done", "lastActivityMs": act_ts }),
            now,
        );
        assert_eq!(store.bots["hare"].state, "done");

        // Simulate user marking read
        {
            let e = store.bots.get_mut("hare").unwrap();
            e.read_at_ms = now + 1_000;
            e.state = "idle".to_string();
        }
        // Polling again with the SAME lastActivityMs must keep it idle
        apply_single_bot_json(
            &mut store,
            &json!({ "botId": "hare", "state": "done", "lastActivityMs": act_ts }),
            now + 30_000,
        );
        assert_eq!(store.bots["hare"].state, "idle");

        // A genuinely newer activity MUST transition back to done
        apply_single_bot_json(
            &mut store,
            &json!({ "botId": "hare", "state": "done", "lastActivityMs": now + 60_000 }),
            now + 61_000,
        );
        assert_eq!(store.bots["hare"].state, "done");
    }

    #[test]
    fn bridge_auth_never_leaks_cookie_and_validates_allowed_ws_hosts() {
        let d = temp_test_dir("bridge-ws");
        let pack_dir = d.join("cards").join("grokbot-status");
        fs::create_dir_all(&pack_dir).unwrap();
        fs::write(
            pack_dir.join("manifest.json"),
            r#"{"id":"grokbot-status","name":"GrokBot","capabilities":["ws_bridge","web_auth"],"allowedWsHosts":["grok.com","*.example.com"]}"#,
        )
        .unwrap();

        let app = AppState::new(d.clone(), "{}".into());
        assert!(app.is_ws_host_allowed("grokbot-status", "grok.com"));
        assert!(app.is_ws_host_allowed("grokbot-status", "GROK.COM."));
        assert!(app.is_ws_host_allowed("grokbot-status", "ws.example.com"));
        assert!(!app.is_ws_host_allowed("grokbot-status", "evil.com"));
        assert!(!app.is_ws_host_allowed("unknown-pack", "grok.com"));

        let secret = "sso=super-secret-cookie-value-123";
        let (k, auth, ts) = app.set_bridge_auth_session("Grok", secret);
        assert_eq!(k, "grok");
        assert!(auth);
        assert!(ts > 0);
        assert_eq!(app.get_bridge_auth_cookie("grok").as_deref(), Some(secret));
        let enriched = app.enriched_state_json();
        assert!(!enriched.contains("super-secret-cookie-value-123"));
        assert!(enriched.contains("\"bridgeAuth\""));

        let (_, auth_after, _) = app.set_bridge_auth_session("grok", "");
        assert!(!auth_after);
        assert!(app.get_bridge_auth_cookie("grok").is_none());
    }
}