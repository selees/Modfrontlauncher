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
        name: "그록봇 · 금융".into(),
        cards: vec![
            CardSlot {
                id: "slot_grokbot".into(),
                card_type: "grokbot_status".into(),
                title: "그록봇 상태".into(),
                span: "full".into(),
                enabled: true,
                height_px: None,
                props: json!({}),
                style: json!({}),
            },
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
        pin_status_bar: true,
        pin_dock: true,
        pages: vec![
            DashboardPage {
                id: "page_main".into(),
                name: "메인".into(),
                cards: vec![
                    CardSlot {
                        id: "slot_header".into(),
                        card_type: "header_clock_weather".into(),
                        title: "시계 · 날씨 · 미세먼지".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: None,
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
                        title: "현대기아 전기차".into(),
                        span: "full".into(),
                        enabled: true,
                        height_px: None,
                        props: json!({}),
                        style: json!({}),
                    },
                    CardSlot {
                        id: "slot_bambu".into(),
                        card_type: "bambu_a1".into(),
                        title: "Bambu Lab A1 3D 프린터".into(),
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

struct AppState {
    data_dir: PathBuf,
    layout: RwLock<LayoutConfig>,
    grokbot: RwLock<GrokBotStore>,
    widgets: RwLock<BTreeMap<String, Value>>,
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
        let layout_path = data_dir.join("layout.json");
        let loaded = fs::read_to_string(&layout_path)
            .ok()
            .and_then(|raw| serde_json::from_str::<LayoutConfig>(&raw).ok())
            .filter(|l| (!l.pages.is_empty() || !l.cards.is_empty()) && !has_mojibake(l));

        let (layout, needs_save) = match loaded {
            Some(l) => {
                let needs_upgrade = l.version < 3 || l.pages.is_empty();
                (normalize_layout(l), needs_upgrade)
            }
            None => (default_layout(), true),
        };
        if needs_save {
            if let Ok(pretty) = serde_json::to_string_pretty(&layout) {
                let _ = fs::write(&layout_path, pretty);
            }
        }

        let grokbot_path = data_dir.join("grokbot_status.json");
        let grokbot = fs::read_to_string(&grokbot_path)
            .ok()
            .and_then(|raw| serde_json::from_str::<GrokBotStore>(&raw).ok())
            .filter(|g| !g.bots.is_empty())
            .unwrap_or_else(default_grokbot_store);

        let widgets_path = data_dir.join("widgets.json");
        let widgets = fs::read_to_string(&widgets_path)
            .ok()
            .and_then(|raw| serde_json::from_str::<BTreeMap<String, Value>>(&raw).ok())
            .unwrap_or_default();

        let (sse_tx, _) = broadcast::channel(64);
        Self {
            data_dir,
            layout: RwLock::new(layout),
            grokbot: RwLock::new(grokbot),
            widgets: RwLock::new(widgets),
            state_json: RwLock::new("{}".to_string()),
            config_json: RwLock::new(if initial_config_json.trim().is_empty() {
                "{}".to_string()
            } else {
                initial_config_json
            }),
            sse_tx,
            cmd_queue: Mutex::new(VecDeque::new()),
            cmd_cvar: Condvar::new(),
        }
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
        let _ = fs::write(self.data_dir.join("widgets.json"), &pretty);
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
        let _ = fs::write(self.data_dir.join("grokbot_status.json"), &pretty);
        if let Ok(mut guard) = self.grokbot.write() {
            *guard = next;
        }
        let _ = self.sse_tx.send(("grokbot".to_string(), serialized.clone()));
        Ok(serialized)
    }

    fn save_layout(&self, next: LayoutConfig) -> Result<(), String> {
        let pretty = serde_json::to_string_pretty(&next).map_err(|e| e.to_string())?;
        fs::write(self.data_dir.join("layout.json"), &pretty).map_err(|e| e.to_string())?;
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
            if p.is_dir() {
                let manifest_path = p.join("manifest.json");
                if let Ok(raw) = fs::read_to_string(manifest_path) {
                    if let Ok(m) = serde_json::from_str::<CustomCardManifest>(&raw) {
                        out.push(m);
                    }
                }
            }
        }
        out.sort_by(|a, b| a.name.cmp(&b.name));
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
        .and_then(|s| serde_json::from_str::<Value>(&s).ok())
        .and_then(|v| v.get("appVersion").and_then(|x| x.as_str()).map(|x| x.to_string()))
        .unwrap_or_else(|| "1.0.0".to_string());
    Json(json!({
        "ok": true,
        "engine": "rust-axum",
        "version": version
    }))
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
        // Preserve existing read_at_ms timestamps across replaceAll syncs so dismissed bots stay dismissed
        let prev_reads: BTreeMap<String, u64> = app
            .grokbot
            .read()
            .map(|g| {
                g.bots
                    .iter()
                    .filter(|(_, b)| b.read_at_ms > 0)
                    .map(|(k, b)| (k.clone(), b.read_at_ms))
                    .collect()
            })
            .unwrap_or_default();
        let mut fresh = GrokBotStore {
            last_active_bot_id: String::new(),
            bots: BTreeMap::new(),
            updated_at_ms: now,
        };
        for (k, r) in prev_reads {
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
        for (id, entry) in &store.bots {
            let changed = prev_states.get(id).map(|s| s.as_str()) != Some(entry.state.as_str());
            if changed || force_sfx {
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
            entry.read_at_ms = now.max(floor.saturating_add(1000));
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
            entry.read_at_ms = now.max(floor.saturating_add(1000));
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

    let initial = tokio_stream::iter(vec![
        Ok::<Event, Infallible>(Event::default().event("state").data(initial_state)),
        Ok::<Event, Infallible>(Event::default().event("layout").data(initial_layout)),
        Ok::<Event, Infallible>(Event::default().event("grokbot").data(initial_grokbot)),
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
        { "type": "header_clock_weather", "name": "시계 · 날씨 · 미세먼지", "description": "큰 시계, 날짜, 다음 알람, 국내 날씨 및 미세먼지", "defaultSpan": "full" },
        { "type": "room_climate", "name": "실내 온습도", "description": "Home Assistant 실내 온도·습도 및 쾌적도", "defaultSpan": "full" },
        { "type": "ev6", "name": "현대기아 전기차", "description": "배터리 잔량 · 주행가능거리 · 충전상태 · 목표충전량", "defaultSpan": "full" },
        { "type": "bambu_a1", "name": "Bambu Lab A1 3D 프린터", "description": "진행률 · 소비전력(W) · 노즐/베드 온도 · 탭 시 카메라", "defaultSpan": "half" },
        { "type": "spotify", "name": "Spotify 플레이어", "description": "앨범 아트 · 재생/일시정지/이전/다음 컨트롤", "defaultSpan": "half" },
        { "type": "grokbot_status", "name": "그록봇 상태 (치비 모션)", "description": "치비 헤어·헤일로 아바타 모션 · 다중 봇 동시 작업 자동 스케일링", "defaultSpan": "full" },
        { "type": "exchange_rate", "name": "주요 환율", "description": "실시간 하나은행 고시 환율 (USD · JPY · EUR · CNY)", "defaultSpan": "full" },
        { "type": "market_stocks", "name": "주요 주식 · 지수", "description": "코스피 · 나스닥 · 삼성전자 · SK하이닉스 실시간 시세", "defaultSpan": "full" },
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
    manifest.default_height_px = manifest.default_height_px.clamp(80, 720);

    let dest_dir = app.data_dir.join("cards").join(&manifest.id);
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

    Ok(manifest)
}

async fn api_delete_card_pack(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let dir = app.data_dir.join("cards").join(&safe_id);
    if dir.exists() {
        let _ = fs::remove_dir_all(&dir);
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
    Json(json!({ "ok": true }))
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

fn collect_editable_files(base: &std::path::Path, cur: &std::path::Path, out: &mut Vec<Value>) {
    let Ok(entries) = fs::read_dir(cur) else {
        return;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            collect_editable_files(base, &p, out);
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
                out.push(json!({
                    "path": rel_str,
                    "content": content
                }));
            }
        }
    }
}

async fn api_get_card_pack_files(
    State(app): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    let safe_id = sanitize_card_id(&id);
    let dir = app.data_dir.join("cards").join(&safe_id);
    if !dir.is_dir() {
        return (
            StatusCode::NOT_FOUND,
            [(header::CONTENT_TYPE, "application/json; charset=utf-8")],
            json!({ "ok": false, "error": "카드팩을 찾을 수 없습니다." }).to_string(),
        );
    }
    let mut files = Vec::new();
    collect_editable_files(&dir, &dir, &mut files);
    files.sort_by(|a, b| {
        let pa = a["path"].as_str().unwrap_or("");
        let pb = b["path"].as_str().unwrap_or("");
        pa.cmp(pb)
    });
    let body = serde_json::to_string(&json!({
        "ok": true,
        "id": safe_id,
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
    let dir = app.data_dir.join("cards").join(&safe_id);
    if !dir.is_dir() {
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
    let target = dir.join(rel_path);
    if let Some(parent) = target.parent() {
        let _ = fs::create_dir_all(parent);
    }
    match fs::write(&target, req.content.as_bytes()) {
        Ok(()) => {
            let custom = app.list_custom_cards();
            if let Ok(s) = serde_json::to_string(&custom) {
                let _ = app.sse_tx.send(("cards".to_string(), s));
            }
            (StatusCode::OK, Json(json!({ "ok": true })))
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": e.to_string() })),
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
    let full_path = app.data_dir.join("cards").join(&safe_id).join(rel_path);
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
