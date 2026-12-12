use axum::{
    body::Body,
    extract::{DefaultBodyLimit, Multipart, Path, State},
    http::{header, HeaderMap, StatusCode},
    response::{
        sse::{Event, KeepAlive, Sse},
        Html, IntoResponse, Response,
    },
    routing::{delete, get, post},
    Json, Router,
};
use futures_util::stream::Stream;
use jni::{
    objects::{JClass, JString},
    sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE},
    JNIEnv,
};
use once_cell::sync::OnceCell;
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
use tokio::sync::broadcast;
use tokio_stream::{wrappers::BroadcastStream, StreamExt};
use tower_http::cors::{Any, CorsLayer};
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

const DASHBOARD_HTML: &str = include_str!("web/dashboard.html");
const STUDIO_HTML: &str = include_str!("web/studio.html");
const CARD_SDK_JS: &str = include_str!("web/front-card-sdk.js");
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
    EmbeddedSystemPack {
        id: "network-bar",
        files: &[
            (
                "manifest.json",
                include_str!("../../../card-packs/network-bar/manifest.json"),
            ),
            (
                "index.html",
                include_str!("../../../card-packs/network-bar/index.html"),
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
        id: "page_grokbot_finance".into(),
        name: "금융 · 위젯".into(),
        cards: vec![
            CardSlot {
                id: "slot_fx".into(),
                card_type: "exchange_rate".into(),
                title: "주요 환율".into(),
                span: "full".into(),
                enabled: true,
                height_px: None,
                props: json!({}),
                style: json!({}),
            },
            CardSlot {
                id: "slot_stocks".into(),
                card_type: "market_stocks".into(),
                title: "주요 주식 · 지수".into(),
                span: "full".into(),
                enabled: true,
                height_px: None,
                props: json!({}),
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
        pin_status_bar: false,
        pin_dock: true,
        pages: vec![
            DashboardPage {
                id: "page_main".into(),
                name: "메인".into(),
                cards: vec![
                    CardSlot {
                        id: "slot_network_bar".into(),
                        card_type: "custom:network-bar".into(),
                        title: "상단 네트워크바".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(32),
                        props: json!({ "routerLabel": "", "showWifi": true, "showSpeed": true }),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_header".into(),
                        card_type: "custom:clock-weather".into(),
                        title: "시계 · 날씨 · 미세먼지".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: Some(146),
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_climate".into(),
                        card_type: "room_climate".into(),
                        title: "실내 온습도".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: None,
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_ev6".into(),
                        card_type: "ev6".into(),
                        title: "전기차 배터리".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: None,
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_bambu".into(),
                        card_type: "bambu_a1".into(),
                        title: "3D 프린터".into(),
                        span: "half".into(),
                        enabled: true,
                        height_px: None,
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_spotify".into(),
                        card_type: "spotify".into(),
                        title: "Spotify 플레이어".into(),
                        span: "half".into(),
                        enabled: true,
                        height_px: None,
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

struct AppState {
    data_dir: PathBuf,
    snapshot_cache: Mutex<Value>,
    snapshot_last_persist_ms: Mutex<u64>,
    storage_lock: Mutex<()>,
    layout: RwLock<LayoutConfig>,
    grokbot: RwLock<GrokBotStore>,
    widgets: RwLock<BTreeMap<String, Value>>,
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
        if let Ok(entries) = fs::read_dir(data_dir.join("cards")) {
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

        let (sse_tx, _) = broadcast::channel(64);
        let app = Self {
            data_dir,
            snapshot_cache: Mutex::new(snapshot_cache),
            snapshot_last_persist_ms: Mutex::new(0),
            storage_lock: Mutex::new(()),
            layout: RwLock::new(layout),
            grokbot: RwLock::new(grokbot),
            widgets: RwLock::new(widgets),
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

    /// Seed or refresh built-in system card packs (base files only; user edits in card_overrides/ stay untouched).
    fn sync_system_cards(&self) {
        let cards_dir = self.data_dir.join("cards");
        for pack in SYSTEM_PACKS {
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
        let mut obj = serde_json::from_str::<Value>(&base_raw).unwrap_or_else(|_| json!({}));
        if let Some(map) = obj.as_object_mut() {
            map.insert("widgets".to_string(), widgets_val);
            serde_json::to_string(&obj).unwrap_or(base_raw)
        } else {
            base_raw
        }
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
        Some("mp3") => "audio/mpeg",
        Some("wav") => "audio/wav",
        Some("ogg") | Some("oga") => "audio/ogg",
        Some("m4a") => "audio/mp4",
        Some("aac") => "audio/aac",
        Some("flac") => "audio/flac",
        Some("webm") => "audio/webm",
        _ => "application/octet-stream",
    }
}

// ---------------- HTTP Handlers ----------------

async fn serve_dashboard() -> Html<&'static str> {
    Html(DASHBOARD_HTML)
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
                    .route("/studio", get(serve_studio))
                    .route("/front-card-sdk.js", get(serve_card_sdk))
                    .route("/assets/ev6_yacht_blue.png", get(serve_ev6_png))
                    .route("/assets/bambu_a1.png", get(serve_bambu_png))
                    .route("/api/health", get(api_health))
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
                    .route("/cards/:id/*rel", get(serve_custom_card_asset))
                    .layer(DefaultBodyLimit::max(16 * 1024 * 1024))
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
}