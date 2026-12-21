(function () {
  if (!window.__FRONT_PC_MODE__) return;

  const DEFAULT_PC_CONFIG = {
    resolution: "16:9",       // "16:9" | "16:10" | "auto"
    fitMode: "contain",       // "contain" | "cover"
    maxPages: 4,              // 1..4
    pageIds: [],              // [] => auto first N pages
    theme: "inherit",         // "inherit" | preset id | custom-* | pack-*
    wallpaperSource: "theme", // "theme" | "none" | "device" | "pc" | "library:<id>"
    wallpaperDimPct: 45,
    wallpaperBlurPx: 0,
    wallpaperFit: "cover",
    wallpaperPosX: 50,
    wallpaperPosY: 50,
    wallpaperZoom: 100,
    wallpaperWebQuality: "1080p",
    wallpaperWebFps: 60,
    wallpaperProps: {},
    showTopBar: true,
    showPageHeaders: true,
    columnStyle: "glass",     // "glass" | "seamless" | "solid"
    columnGapPx: 18,
    columnRadiusPx: 22,
    pcWallpaperUrl: "",
    pcWallpaperKind: "",
    pcWallpaperPreviewUrl: "",
    pcWallpaperMeta: null
  };

  let pcConfig = Object.assign({}, DEFAULT_PC_CONFIG);
  let wallpaperLibrary = [];
  let activePcPageIndexes = new Set();
  let saveTimer = null;
  let drawerOpen = false;
  let pcShellMounted = false;
  let lastLocalSaveMs = 0;
  let quickDimActive = false;

  function normalizePcConfig(raw) {
    const src = (raw && typeof raw === "object") ? raw : {};
    const merged = Object.assign({}, DEFAULT_PC_CONFIG, src);
    if (!["16:9", "16:10", "auto"].includes(merged.resolution)) merged.resolution = "16:9";
    if (!["contain", "cover"].includes(merged.fitMode)) merged.fitMode = "contain";
    merged.maxPages = Math.max(1, Math.min(4, Math.round(Number(merged.maxPages) || 4)));
    merged.pageIds = Array.isArray(merged.pageIds)
      ? merged.pageIds.map(String).filter(Boolean).slice(0, 4)
      : [];
    merged.theme = String(merged.theme || "inherit");
    merged.wallpaperSource = String(merged.wallpaperSource || "theme");
    merged.wallpaperDimPct = Math.max(0, Math.min(90, Number.isFinite(Number(merged.wallpaperDimPct)) ? Number(merged.wallpaperDimPct) : 45));
    merged.wallpaperBlurPx = Math.max(0, Math.min(30, Number.isFinite(Number(merged.wallpaperBlurPx)) ? Number(merged.wallpaperBlurPx) : 0));
    merged.wallpaperFit = merged.wallpaperFit === "screen" ? "screen" : "cover";
    merged.wallpaperPosX = Math.max(0, Math.min(100, Number.isFinite(Number(merged.wallpaperPosX)) ? Number(merged.wallpaperPosX) : 50));
    merged.wallpaperPosY = Math.max(0, Math.min(100, Number.isFinite(Number(merged.wallpaperPosY)) ? Number(merged.wallpaperPosY) : 50));
    merged.wallpaperZoom = Math.max(80, Math.min(250, Number.isFinite(Number(merged.wallpaperZoom)) ? Number(merged.wallpaperZoom) : 100));
    if (!["720p", "900p", "1080p", "native"].includes(merged.wallpaperWebQuality)) merged.wallpaperWebQuality = "1080p";
    merged.wallpaperWebFps = Math.max(15, Math.min(60, Math.round(Number(merged.wallpaperWebFps) || 60)));
    merged.wallpaperProps = (merged.wallpaperProps && typeof merged.wallpaperProps === "object" && !Array.isArray(merged.wallpaperProps))
      ? Object.assign({}, merged.wallpaperProps)
      : {};
    merged.showTopBar = merged.showTopBar !== false;
    merged.showPageHeaders = merged.showPageHeaders !== false;
    if (!["glass", "seamless", "solid"].includes(merged.columnStyle)) merged.columnStyle = "glass";
    merged.columnGapPx = Math.max(6, Math.min(36, Number.isFinite(Number(merged.columnGapPx)) ? Number(merged.columnGapPx) : 18));
    merged.columnRadiusPx = Math.max(0, Math.min(32, Number.isFinite(Number(merged.columnRadiusPx)) ? Number(merged.columnRadiusPx) : 22));
    merged.pcWallpaperUrl = String(merged.pcWallpaperUrl || "");
    merged.pcWallpaperKind = String(merged.pcWallpaperKind || "");
    merged.pcWallpaperPreviewUrl = String(merged.pcWallpaperPreviewUrl || "");
    merged.pcWallpaperMeta = (merged.pcWallpaperMeta && typeof merged.pcWallpaperMeta === "object") ? merged.pcWallpaperMeta : null;
    return merged;
  }

  function getStageDimensions() {
    if (pcConfig.resolution === "16:9") return { fixed: true, w: 1920, h: 1080, label: "16:9 · 1920×1080" };
    if (pcConfig.resolution === "16:10") return { fixed: true, w: 1920, h: 1200, label: "16:10 · 1920×1200" };
    return {
      fixed: false,
      w: Math.max(640, window.innerWidth || 1920),
      h: Math.max(480, window.innerHeight || 1080),
      label: `자동 · ${window.innerWidth}×${window.innerHeight}`
    };
  }

  window.__PC_GET_VIEWPORT_SIZE__ = function () {
    const dim = getStageDimensions();
    return { width: dim.w, height: dim.h };
  };

  function ensurePcDom() {
    if (pcShellMounted) return;
    pcShellMounted = true;
    document.documentElement.classList.add("pc-mode");

    const viewport = document.createElement("div");
    viewport.id = "pcViewport";
    viewport.className = "pc-viewport";

    const stage = document.createElement("div");
    stage.id = "pcStage";
    stage.className = "pc-stage";

    // Move background layers into pcStage so 16:9 / 16:10 clipping is exact
    ["wallpaperBg", "wallpaperVideo", "wallpaperWeb", "wallpaperDim", "ambientBg"].forEach((id) => {
      const el = document.getElementById(id);
      if (el) stage.appendChild(el);
    });

    const shell = document.createElement("div");
    shell.id = "pcShell";
    shell.className = "pc-shell";
    shell.innerHTML = `
      <header id="pcTopBar" class="pc-topbar">
        <div class="pc-topbar-left">
          <div class="pc-top-actions">
            <button type="button" id="pcSettingsBtn" class="pc-circle-btn is-settings" title="PC 모드 설정" aria-label="PC 모드 설정">
              <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.09a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.09a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>
            </button>
            <button type="button" id="pcReconnectBtn" class="pc-circle-btn" title="대시보드 재연결 (새로고침 없이 SSE·카드 재접속)" aria-label="대시보드 재연결">
              <svg viewBox="0 0 24 24"><path d="M21 12a9 9 0 1 1-2.64-6.36"/><polyline points="21 3 21 9 15 9"/></svg>
              <span id="pcConnDot" class="pc-conn-dot" title="연결됨"></span>
            </button>
          </div>
        </div>
        <div class="pc-topbar-right">
          <div id="pcTopNet" class="pc-top-net tnum"></div>
          <span id="pcTopAlarm" class="sys-chip alarm tnum hidden"></span>
          <span id="pcTopDate" class="pc-top-date"></span>
          <span id="pcTopClock" class="pc-top-clock tnum">--:--</span>
        </div>
      </header>
      <main class="pc-pages-wrap">
        <div id="pcPagesGrid" class="pc-pages-grid"></div>
      </main>
    `;
    stage.appendChild(shell);
    viewport.appendChild(stage);
    document.body.insertBefore(viewport, document.body.firstChild);

    const settingsBtn = document.getElementById("pcSettingsBtn");
    if (settingsBtn) settingsBtn.addEventListener("click", () => togglePcDrawer(true));

    // Wallpaper Engine CEF reliably forwards left mousedown/click but often drops native dblclick.
    // Track manual 2-tap timing on capture-phase mousedown/click with a generous invisible hit area.
    (function setupClockDoubleTap() {
      let lastTapMs = 0;
      let lastToggleMs = 0;
      let lastDownMs = 0;

      function isInClockHitArea(e) {
        if (drawerOpen) return false;
        const modal = document.getElementById("cardModalBackdrop");
        if (modal && !modal.classList.contains("hidden")) return false;
        const clockEl = document.getElementById("pcTopClock");
        if (!clockEl) return false;
        const rect = clockEl.getBoundingClientRect();
        if (!rect || rect.width <= 0 || rect.height <= 0) return false;
        const pad = 14;
        return (
          e.clientX >= rect.left - pad &&
          e.clientX <= rect.right + pad &&
          e.clientY >= rect.top - pad &&
          e.clientY <= rect.bottom + pad
        );
      }

      function registerClockTap(now) {
        if (now - lastToggleMs < 350) return;
        if (lastTapMs > 0 && (now - lastTapMs) <= 650) {
          lastTapMs = 0;
          lastToggleMs = now;
          quickDimActive = !quickDimActive;
          refreshPcThemeOnly();
        } else {
          lastTapMs = now;
        }
      }

      window.addEventListener("mousedown", (e) => {
        if (e.button !== 0) return;
        if (!isInClockHitArea(e)) {
          lastTapMs = 0;
          return;
        }
        const now = Date.now();
        lastDownMs = now;
        registerClockTap(now);
      }, true);

      // Fallback if an environment dispatches click without mousedown
      window.addEventListener("click", (e) => {
        if (e.button !== 0) return;
        const now = Date.now();
        if (now - lastDownMs < 120) return;
        if (!isInClockHitArea(e)) return;
        registerClockTap(now);
      }, true);
    })();

    const reconnectBtn = document.getElementById("pcReconnectBtn");
    if (reconnectBtn) {
      let reconnecting = false;
      reconnectBtn.addEventListener("click", async () => {
        if (reconnecting) return;
        reconnecting = true;
        reconnectBtn.classList.remove("state-ok", "state-err");
        reconnectBtn.classList.add("is-reconnecting");
        reconnectBtn.title = "대시보드 재연결 중...";
        try {
          const res = (typeof window.reconnectDashboard === "function")
            ? await window.reconnectDashboard()
            : { ok: false };
          reconnectBtn.classList.remove("is-reconnecting");
          if (res && res.ok) {
            reconnectBtn.classList.add("state-ok");
            reconnectBtn.title = "대시보드 재연결 완료";
            setTimeout(() => {
              reconnectBtn.classList.remove("state-ok");
              reconnectBtn.title = "대시보드 재연결 (새로고침 없이 SSE·카드 재접속)";
            }, 1600);
          } else {
            reconnectBtn.classList.add("state-err");
            reconnectBtn.title = "재연결 실패 · 다시 시도하려면 클릭";
          }
        } finally {
          reconnecting = false;
        }
      });
    }

    // Settings Drawer Backdrop & Panel
    const backdrop = document.createElement("div");
    backdrop.id = "pcDrawerBackdrop";
    backdrop.className = "pc-drawer-backdrop hidden";
    backdrop.innerHTML = `
      <aside class="pc-drawer" role="dialog" aria-label="PC 모드 설정">
        <div class="pc-drawer-head">
          <div>
            <div class="pc-drawer-title">PC 대시보드 설정</div>
            <div class="pc-drawer-sub">기기 화면과 독립적으로 저장됩니다</div>
          </div>
          <button type="button" id="pcDrawerClose" class="pc-drawer-close" aria-label="닫기">✕</button>
        </div>
        <div id="pcDrawerBody" class="pc-drawer-body"></div>
      </aside>
    `;
    backdrop.addEventListener("click", (e) => {
      if (e.target === backdrop) togglePcDrawer(false);
    });
    document.body.appendChild(backdrop);
    document.getElementById("pcDrawerClose").addEventListener("click", () => togglePcDrawer(false));

    // Action delegation inside PC shell (Spotify, HA toggle, weather/finance refresh, etc.)
    shell.addEventListener("click", (e) => {
      const spBtn = e.target.closest("[data-sp]");
      if (spBtn) {
        e.stopPropagation();
        sendAction("spotify_control", spBtn.dataset.sp);
        return;
      }
      const haToggle = e.target.closest("[data-ha-toggle]");
      if (haToggle) {
        e.stopPropagation();
        const eid = haToggle.dataset.haToggle;
        const domain = eid.split(".")[0] || "homeassistant";
        sendAction("ha_call_service", JSON.stringify({ domain, service: "toggle", entityId: eid }));
        return;
      }
      const actEl = e.target.closest("[data-act]");
      if (actEl) {
        e.stopPropagation();
        const act = actEl.dataset.act;
        if (act === "open_settings") {
          togglePcDrawer(true);
        } else {
          sendAction(act);
        }
      }
    });

    window.addEventListener("resize", () => {
      applyPcStageGeometry();
      if (resolvedTheme && resolvedTheme.wallpaperUrl) applyWallpaperTransform(resolvedTheme);
    });

    window.addEventListener("keydown", (e) => {
      if (e.key === "Escape" && drawerOpen) {
        togglePcDrawer(false);
      }
    });
  }

  function applyPcStageGeometry() {
    const stage = document.getElementById("pcStage");
    if (!stage) return;
    const dim = getStageDimensions();
    const vw = Math.max(1, window.innerWidth || dim.w);
    const vh = Math.max(1, window.innerHeight || dim.h);

    if (dim.fixed) {
      stage.classList.add("is-fixed");
      stage.style.width = `${dim.w}px`;
      stage.style.height = `${dim.h}px`;
      const scaleX = vw / dim.w;
      const scaleY = vh / dim.h;
      const scale = pcConfig.fitMode === "cover"
        ? Math.max(scaleX, scaleY)
        : Math.min(scaleX, scaleY);
      stage.style.transform = `translate(-50%, -50%) scale(${scale.toFixed(4)})`;
    } else {
      stage.classList.remove("is-fixed");
      stage.style.width = "100%";
      stage.style.height = "100%";
      stage.style.transform = "none";
    }

    const resBadge = document.getElementById("pcResBadge");
    if (resBadge) resBadge.textContent = dim.label;
  }

  function resolvePcSelectedPages() {
    const allPages = getPages();
    const indexed = allPages.map((page, index) => ({ page, index }));
    const maxN = Math.max(1, Math.min(4, pcConfig.maxPages || 4));

    if (Array.isArray(pcConfig.pageIds) && pcConfig.pageIds.length > 0) {
      const picked = [];
      pcConfig.pageIds.forEach((pid) => {
        const found = indexed.find((it) => it.page && String(it.page.id) === String(pid));
        if (found && !picked.some((p) => p.index === found.index)) {
          picked.push(found);
        }
      });
      if (picked.length > 0) return picked.slice(0, maxN);
    }
    return indexed.slice(0, maxN);
  }

  // Transform resolved theme for PC-specific theme & wallpaper selection
  window.__PC_TRANSFORM_THEME__ = function (deviceTheme) {
    let th = Object.assign({}, deviceTheme);
    const chosenKey = pcConfig.theme || "inherit";

    if (chosenKey !== "inherit") {
      const savedPack = (themePacksList || []).find((t) => t && t.id === chosenKey);
      const savedCustom = !savedPack ? (customThemesList || []).find((t) => t && t.id === chosenKey) : null;
      const sourceObj = savedPack || savedCustom;
      const basePreset = THEME_PRESETS[chosenKey]
        || (sourceObj && THEME_PRESETS[sourceObj.basePreset])
        || (sourceObj && sourceObj.mode === "light" ? THEME_PRESETS["clean-light"] : THEME_PRESETS["seamless-dark"]);
      const customTokens = (sourceObj && sourceObj.tokens && typeof sourceObj.tokens === "object") ? sourceObj.tokens : {};
      th = Object.assign({}, basePreset, customTokens);
      if (sourceObj && sourceObj.mode) th.mode = sourceObj.mode;
      if (savedPack) {
        th.id = savedPack.id;
        th.name = savedPack.name || savedPack.id;
        th.themeCss = savedPack.themeCss || "";
        th.cardCss = savedPack.cardCss || "";
        th.fontFaceResolved = savedPack.fontFaceResolved || null;
      } else {
        th.themeCss = "";
        th.cardCss = th.cardCss || "";
        th.fontFaceResolved = null;
      }
      const sp = th.surfacePreset || "seamless";
      if (customTokens.cardBgHex || customTokens.cardOpacity != null) {
        const defaultHex = th.mode === "light" ? "#FFFFFF" : "#111827";
        const hex = customTokens.cardBgHex || defaultHex;
        const op = customTokens.cardOpacity != null && customTokens.cardOpacity !== ""
          ? Number(customTokens.cardOpacity) / 100
          : (th.mode === "light" ? 0.88 : (sp === "glass" ? 0.14 : 0.72));
        th.surfaceBg = hexToRgba(hex, op);
      }
      if (sp === "glass" && (!th.blurPx || Number(th.blurPx) === 0)) th.blurPx = 12;
      if (sp === "neon" && !customTokens.borderColor) {
        th.borderColor = hexToRgba(th.accent || "#22D3EE", 0.42);
        th.cardShadow = `0 0 18px ${hexToRgba(th.accent || "#22D3EE", 0.16)}`;
      }
      if (th.fontFaceResolved && th.fontFaceResolved.family) {
        th.fontFamily = `"${th.fontFaceResolved.family}", ${FONT_PRESETS[th.fontPreset] || FONT_PRESETS.system}`;
      } else {
        th.fontFamily = FONT_PRESETS[th.fontPreset] || FONT_PRESETS.system;
      }
      if (savedPack && savedPack.wallpaperUrl) {
        th.wallpaperUrl = savedPack.wallpaperUrl;
        th.wallpaperKind = savedPack.wallpaperKind || "image";
      } else {
        th.wallpaperUrl = "";
        th.wallpaperKind = "";
      }
      th.effectiveKey = chosenKey;
    }

    // Apply PC-specific wallpaper source override
    const wpSrc = pcConfig.wallpaperSource || "theme";
    if (wpSrc === "none") {
      th.wallpaperUrl = "";
      th.wallpaperKind = "";
    } else if (wpSrc === "device") {
      th.wallpaperUrl = serverWallpaperUrl || "";
      th.wallpaperKind = serverWallpaperKind || (serverWallpaperUrl ? "image" : "");
    } else if (wpSrc === "device-web") {
      th.wallpaperUrl = serverWebSourceUrl || "";
      th.wallpaperKind = serverWebSourceUrl ? "web" : "";
    } else if (wpSrc === "pc") {
      th.wallpaperUrl = pcConfig.pcWallpaperUrl || "";
      th.wallpaperKind = pcConfig.pcWallpaperKind || (pcConfig.pcWallpaperUrl ? "image" : "");
    } else if (wpSrc.startsWith("library:")) {
      const id = wpSrc.slice("library:".length);
      const found = (wallpaperLibrary || []).find((it) => it && it.id === id);
      if (found && found.url) {
        th.wallpaperUrl = found.url;
        th.wallpaperKind = found.kind || "image";
      } else {
        th.wallpaperUrl = "";
        th.wallpaperKind = "";
      }
    }

    if (th.wallpaperUrl) {
      th.wallpaperDimPct = quickDimActive ? 90 : pcConfig.wallpaperDimPct;
      th.wallpaperBlurPx = quickDimActive ? 24 : pcConfig.wallpaperBlurPx;
      th.wallpaperFit = pcConfig.wallpaperFit;
      th.wallpaperPosX = pcConfig.wallpaperPosX;
      th.wallpaperPosY = pcConfig.wallpaperPosY;
      th.wallpaperZoom = pcConfig.wallpaperZoom;
      th.wallpaperWebQuality = pcConfig.wallpaperWebQuality || "1080p";
      th.wallpaperWebFps = pcConfig.wallpaperWebFps || 60;
      th.wallpaperProps = pcConfig.wallpaperProps || {};
      th.wallpaperBlurMode = "css";
    }
    return th;
  };

  window.__PC_IS_PAGE_ACTIVE__ = function (pageIdx) {
    if (pageIdx == null) return true;
    return activePcPageIndexes.has(pageIdx);
  };

  function updatePcTopBar() {
    const topBar = document.getElementById("pcTopBar");
    if (!topBar) return;
    topBar.classList.toggle("bar-minimal", !pcConfig.showTopBar);

    const st = latestState || {};
    const clockEl = document.getElementById("pcTopClock");
    const dateEl = document.getElementById("pcTopDate");
    const netEl = document.getElementById("pcTopNet");
    const alarmEl = document.getElementById("pcTopAlarm");

    if (clockEl) {
      if (st.timeText) {
        clockEl.textContent = st.timeText;
      } else {
        const now = new Date();
        clockEl.textContent = `${String(now.getHours()).padStart(2, "0")}:${String(now.getMinutes()).padStart(2, "0")}`;
      }
    }
    if (dateEl) dateEl.textContent = st.dateText || "";
    if (netEl) {
      const parts = [];
      if (st.wifiName) parts.push(`<span>${esc(st.wifiName)}</span>`);
      if (st.downloadSpeedText) parts.push(`<span class="spd-dl">↓ ${esc(st.downloadSpeedText)}</span>`);
      if (st.uploadSpeedText) parts.push(`<span class="spd-ul">↑ ${esc(st.uploadSpeedText)}</span>`);
      netEl.innerHTML = parts.join("");
    }
    if (alarmEl) {
      const hasAlarm = !!(st.nextAlarmText && String(st.nextAlarmText).trim());
      alarmEl.classList.toggle("hidden", !hasAlarm);
      if (hasAlarm) alarmEl.textContent = `⏰ ${st.nextAlarmText}`;
    }
  }

  function applyPcColumnAppearance() {
    const gridEl = document.getElementById("pcPagesGrid");
    if (!gridEl) return;
    gridEl.style.setProperty("--pc-col-gap", `${pcConfig.columnGapPx}px`);
    gridEl.style.setProperty("--pc-col-radius", `${pcConfig.columnRadiusPx}px`);
    gridEl.querySelectorAll(".pc-page-col").forEach((col) => {
      col.classList.remove("style-glass", "style-seamless", "style-solid");
      col.classList.add(`style-${pcConfig.columnStyle || "glass"}`);
    });
    gridEl.querySelectorAll(".pc-col-head").forEach((hdr) => {
      hdr.classList.toggle("hidden", !pcConfig.showPageHeaders);
    });
    updatePcTopBar();
  }

  function refreshPcThemeOnly() {
    applyGlobalStyle();
    applyPcStageGeometry();
    applyPcColumnAppearance();
    customIframes.forEach(({ iframe, card, pageIdx }) => {
      pushStateToIframe(iframe, card, pageIdx);
    });
    pushStateToCardModal();
  }

  window.__PC_BUILD_LAYOUT__ = function () {
    ensurePcDom();
    applyGlobalStyle();
    applyPcStageGeometry();

    const gridEl = document.getElementById("pcPagesGrid");
    if (!gridEl) return;

    const selected = resolvePcSelectedPages();
    const colCount = Math.max(1, Math.min(4, selected.length));
    activePcPageIndexes = new Set(selected.map((it) => it.index));

    gridEl.dataset.cols = String(colCount);
    gridEl.style.setProperty("--pc-cols", String(colCount));
    gridEl.style.setProperty("--pc-col-gap", `${pcConfig.columnGapPx}px`);
    gridEl.style.setProperty("--pc-col-radius", `${pcConfig.columnRadiusPx}px`);

    const badge = document.getElementById("pcPagesBadge");
    if (badge) badge.textContent = `페이지 ${selected.length} / ${getPages().length}`;

    gridEl.innerHTML = "";
    customIframes.clear();
    const slotCssChunks = [];

    selected.forEach(({ page, index: pIdx }, colPos) => {
      const col = document.createElement("section");
      col.className = `pc-page-col style-${pcConfig.columnStyle || "glass"}`;
      col.dataset.pageIndex = String(pIdx);

      const visibleCards = (page.cards || []).filter((c) => c.enabled !== false && c.type !== "dock");

      const hdr = document.createElement("div");
      hdr.className = "pc-col-head" + (pcConfig.showPageHeaders ? "" : " hidden");
      hdr.innerHTML = `
        <span class="pc-col-title">
          <span class="pc-col-idx tnum">${colPos + 1}</span>
          <span>${esc(page.name || ("페이지 " + (pIdx + 1)))}</span>
        </span>
        <span class="pc-col-sub tnum">${visibleCards.length}개 카드</span>
      `;
      col.appendChild(hdr);

      const body = document.createElement("div");
      body.className = "pc-col-body";

      if (visibleCards.length === 0) {
        body.innerHTML = `<div class="pc-empty-col">표시할 카드가 없습니다.<br/>웹 스튜디오에서 카드를 배치해 보세요.</div>`;
      } else {
        const grid = document.createElement("div");
        grid.className = "grid";

        visibleCards.forEach((card) => {
          const slot = document.createElement("div");
          slot.className = `slot ${card.span === "half" ? "half" : "full"}`;
          slot.dataset.slotId = card.id;
          slot.dataset.cardType = card.type;
          applySlotStyle(slot, card, slotCssChunks);

          if (card.type.startsWith("custom:")) {
            const packId = card.type.slice("custom:".length);
            const manifest = customCardsMap[packId];
            const entry = (manifest && manifest.entry) || "index.html";
            const h = card.heightPx || (manifest && manifest.defaultHeightPx) || 190;
            const r = (card.style && card.style.radiusPx != null && card.style.radiusPx !== "") ? Number(card.style.radiusPx) : 16;
            const spanKey = card.span === "half" ? "half" : "full";
            slot.style.height = `${h}px`;
            slot.style.minHeight = `${h}px`;
            slot.style.maxHeight = `${h}px`;
            slot.innerHTML = `<div class="custom-frame-wrap" style="border-radius:${r}px"><iframe class="custom-frame" sandbox="allow-scripts allow-same-origin" src="/cards/${encodeURIComponent(packId)}/${entry}?v=${cardsReloadSeq}&span=${spanKey}"></iframe></div>`;
            const iframe = slot.querySelector("iframe");
            customIframes.set(card.id, { iframe, card, pageIdx: pIdx });
            iframe.addEventListener("load", () => pushStateToIframe(iframe, card, pIdx));
          }

          grid.appendChild(slot);
        });
        body.appendChild(grid);
      }

      col.appendChild(body);
      gridEl.appendChild(col);
    });

    const slotCssEl = document.getElementById("slotUserCss");
    if (slotCssEl) slotCssEl.textContent = slotCssChunks.join("\n");

    window.__PC_RENDER_STATE__();
    if (drawerOpen) renderPcDrawerBody();
  };

  window.__PC_RENDER_STATE__ = function () {
    const st = latestState || {};
    const amb = document.getElementById("ambientBg");
    if (amb) amb.classList.toggle("ev6-charging", !!st.ev6IsCharging);
    updatePcTopBar();

    const selected = resolvePcSelectedPages();
    selected.forEach(({ page }) => {
      (page.cards || []).filter((c) => c.enabled !== false && c.type !== "dock").forEach((card) => {
        const slot = document.querySelector(`#pcPagesGrid .slot[data-slot-id="${CSS.escape(card.id)}"]`);
        if (slot) renderCardIntoSlot(slot, card, st);
      });
    });
    pushStateToCardModal();
  };

  async function loadPcConfig() {
    try {
      const cached = localStorage.getItem("front_pc_config_v1");
      if (cached) pcConfig = normalizePcConfig(JSON.parse(cached));
    } catch (_) {}
    try {
      const res = await fetch("/api/pc/config");
      if (res.ok) {
        const data = await res.json();
        pcConfig = normalizePcConfig(data);
        try { localStorage.setItem("front_pc_config_v1", JSON.stringify(pcConfig)); } catch (_) {}
      }
    } catch (_) {}
  }

  async function loadWallpaperLibrary() {
    try {
      const res = await fetch("/api/themes/wallpapers");
      if (res.ok) {
        const data = await res.json();
        wallpaperLibrary = Array.isArray(data.items) ? data.items : [];
      }
    } catch (_) {}
  }

  window.__PC_BEFORE_BOOTSTRAP__ = async function () {
    ensurePcDom();
    await Promise.all([loadPcConfig(), loadWallpaperLibrary()]);
  };

  window.__PC_RELOAD_CONFIG__ = async function () {
    await Promise.all([loadPcConfig(), loadWallpaperLibrary()]);
  };

  window.__PC_ON_SSE_STATE__ = function (state) {
    const dot = document.getElementById("pcConnDot");
    const btn = document.getElementById("pcReconnectBtn");
    if (dot) {
      dot.classList.remove("connecting", "error");
      if (state === "connecting") {
        dot.classList.add("connecting");
        dot.title = "재연결 중";
      } else if (state === "error") {
        dot.classList.add("error");
        dot.title = "연결 끊김";
      } else {
        dot.title = "연결됨";
      }
    }
    if (btn && state === "error") {
      btn.classList.add("state-err");
    } else if (btn && state === "open") {
      btn.classList.remove("state-err");
    }
  };

  window.__PC_ON_CONFIG_SSE__ = function (rawJson) {
    if (Date.now() - lastLocalSaveMs < 600) return;
    try {
      const next = normalizePcConfig(JSON.parse(rawJson));
      const layoutChanged =
        next.maxPages !== pcConfig.maxPages ||
        JSON.stringify(next.pageIds) !== JSON.stringify(pcConfig.pageIds);
      pcConfig = next;
      try { localStorage.setItem("front_pc_config_v1", JSON.stringify(pcConfig)); } catch (_) {}
      if (layoutChanged) window.__PC_BUILD_LAYOUT__();
      else refreshPcThemeOnly();
      if (drawerOpen) renderPcDrawerBody();
    } catch (_) {}
  };

  function setToast(text, isErr) {
    const el = document.getElementById("pcStatusToast");
    if (!el) return;
    el.style.color = isErr ? "#F87171" : "#34D399";
    el.textContent = text || "";
  }

  function scheduleSavePcConfig(immediate) {
    try { localStorage.setItem("front_pc_config_v1", JSON.stringify(pcConfig)); } catch (_) {}
    clearTimeout(saveTimer);
    const run = async () => {
      lastLocalSaveMs = Date.now();
      try {
        const res = await fetch("/api/pc/config", {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(pcConfig)
        });
        if (res.ok) {
          const saved = await res.json();
          if (saved && saved.config) {
            pcConfig.pcWallpaperUrl = saved.config.pcWallpaperUrl || pcConfig.pcWallpaperUrl;
            pcConfig.pcWallpaperKind = saved.config.pcWallpaperKind || pcConfig.pcWallpaperKind;
            pcConfig.pcWallpaperPreviewUrl = saved.config.pcWallpaperPreviewUrl || pcConfig.pcWallpaperPreviewUrl;
            pcConfig.pcWallpaperMeta = saved.config.pcWallpaperMeta || pcConfig.pcWallpaperMeta;
          }
          setToast("설정이 서버에 저장되었습니다.", false);
        }
      } catch (_) {
        setToast("저장 실패 (로컬에만 반영됨)", true);
      }
    };
    if (immediate) run();
    else saveTimer = setTimeout(run, 220);
  }

  function updatePcConfig(patch, opts) {
    const mode = (opts && opts.mode) || "theme"; // "geometry" | "theme" | "layout"
    pcConfig = normalizePcConfig(Object.assign({}, pcConfig, patch));
    if (mode === "geometry") {
      applyPcStageGeometry();
      if (resolvedTheme && resolvedTheme.wallpaperUrl) applyWallpaperTransform(resolvedTheme);
    } else if (mode === "layout") {
      window.__PC_BUILD_LAYOUT__();
    } else {
      refreshPcThemeOnly();
    }
    scheduleSavePcConfig(!!(opts && opts.immediate));
    if (drawerOpen && !(opts && opts.keepDrawer)) renderPcDrawerBody();
  }

  async function togglePcDrawer(open) {
    drawerOpen = !!open;
    const bd = document.getElementById("pcDrawerBackdrop");
    if (!bd) return;
    bd.classList.toggle("hidden", !drawerOpen);
    if (drawerOpen) {
      await loadWallpaperLibrary();
      renderPcDrawerBody();
    }
  }

  function toggleFullscreen() {
    if (!document.fullscreenElement) {
      document.documentElement.requestFullscreen?.().catch(() => {});
    } else {
      document.exitFullscreen?.().catch(() => {});
    }
  }

  function getAllThemeChoices() {
    const list = [{
      id: "inherit",
      name: "기기 테마 따르기",
      tag: "자동 연동",
      bg: "#0F172A",
      accent: "#38BDF8"
    }];
    const presetOrder = [
      "seamless-dark", "oled-black", "frosted-glass", "clean-light",
      "warm-paper", "cyber-neon", "nord-slate", "sunset-warm"
    ];
    presetOrder.forEach((id) => {
      const p = THEME_PRESETS[id];
      if (!p) return;
      list.push({
        id,
        name: p.name,
        tag: p.mode === "light" ? "라이트 프리셋" : "다크 프리셋",
        bg: p.bgTop || "#0B1019",
        accent: p.accent || "#38BDF8"
      });
    });
    (customThemesList || []).forEach((t) => {
      if (!t || !t.id) return;
      const tk = t.tokens || {};
      list.push({
        id: t.id,
        name: t.name || t.id,
        tag: "커스텀 테마",
        bg: tk.bgTop || "#1E293B",
        accent: tk.accent || "#38BDF8"
      });
    });
    (themePacksList || []).forEach((t) => {
      if (!t || !t.id) return;
      const tk = t.tokens || {};
      list.push({
        id: t.id,
        name: t.name || t.id,
        tag: t.wallpaperUrl ? "테마 팩 · 배경포함" : "테마 팩",
        bg: tk.bgTop || "#1E293B",
        accent: tk.accent || "#38BDF8"
      });
    });
    return list;
  }

  function getActiveWebWallpaperMeta() {
    if (pcConfig.wallpaperSource === "pc" && pcConfig.pcWallpaperKind === "web") {
      return pcConfig.pcWallpaperMeta || { title: "PC 웹 월페이퍼", properties: {} };
    }
    if (pcConfig.wallpaperSource === "device-web" && serverWebSourceUrl) {
      return serverWebSourceMeta || { title: "기기 원본 웹 월페이퍼", properties: {} };
    }
    if (pcConfig.wallpaperSource === "device" && serverWallpaperKind === "web") {
      return serverWallpaperMeta || serverWebSourceMeta || { title: "기기 웹 월페이퍼", properties: {} };
    }
    if (resolvedTheme && resolvedTheme.wallpaperKind === "web") {
      return pcConfig.pcWallpaperMeta || serverWebSourceMeta || serverWallpaperMeta || { title: "웹 월페이퍼", properties: {} };
    }
    return null;
  }

  function weColorToHex(raw) {
    const s = String(raw || "").trim();
    if (/^#[0-9a-f]{6}$/i.test(s)) return s;
    const parts = s.split(/\s+/).map(Number);
    if (parts.length >= 3 && parts.every((n) => Number.isFinite(n))) {
      const toByte = (v) => Math.max(0, Math.min(255, Math.round(v <= 1 ? v * 255 : v)));
      return "#" + [toByte(parts[0]), toByte(parts[1]), toByte(parts[2])]
        .map((b) => b.toString(16).padStart(2, "0")).join("");
    }
    return "#38bdf8";
  }

  function hexToWeColor(hex) {
    const clean = String(hex || "").replace("#", "").trim();
    if (clean.length !== 6) return "0.22 0.74 0.97";
    const r = parseInt(clean.slice(0, 2), 16) / 255;
    const g = parseInt(clean.slice(2, 4), 16) / 255;
    const b = parseInt(clean.slice(4, 6), 16) / 255;
    return `${r.toFixed(3)} ${g.toFixed(3)} ${b.toFixed(3)}`;
  }

  function renderWebWallpaperControlsHtml(meta) {
    if (!meta) return "";
    const propsObj = (meta.properties && typeof meta.properties === "object") ? meta.properties : {};
    const propEntries = Object.entries(propsObj)
      .filter(([, def]) => def && typeof def === "object" && def.type && def.type !== "text")
      .sort((a, b) => (Number(a[1].order) || 999) - (Number(b[1].order) || 999));

    const propsHtml = propEntries.map(([key, def]) => {
      const label = String(def.text || key).replace(/<[^>]+>/g, "").trim() || key;
      const curVal = (pcConfig.wallpaperProps && pcConfig.wallpaperProps[key] !== undefined)
        ? pcConfig.wallpaperProps[key]
        : def.value;
      const t = String(def.type || "").toLowerCase();
      if (t === "bool") {
        const on = !!curVal && curVal !== "false" && curVal !== "0";
        return `
          <div class="pc-toggle-row">
            <span>${esc(label)}</span>
            <button type="button" class="pc-switch ${on ? "on" : ""}" data-pc-weprop-bool="${esc(key)}"></button>
          </div>`;
      }
      if (t === "slider") {
        const min = Number.isFinite(Number(def.min)) ? Number(def.min) : 0;
        const max = Number.isFinite(Number(def.max)) ? Number(def.max) : 100;
        const step = Number.isFinite(Number(def.step)) ? Number(def.step) : ((max - min) <= 2 ? 0.05 : 1);
        const val = Number.isFinite(Number(curVal)) ? Number(curVal) : min;
        return `
          <div class="pc-field">
            <div class="pc-label-row"><span>${esc(label)}</span><span class="pc-label-val" data-pc-weprop-val="${esc(key)}">${esc(val)}</span></div>
            <input type="range" class="pc-range" data-pc-weprop-slider="${esc(key)}" min="${min}" max="${max}" step="${step}" value="${val}" />
          </div>`;
      }
      if (t === "combo" && Array.isArray(def.options)) {
        return `
          <div class="pc-field">
            <div class="pc-label-row"><span>${esc(label)}</span></div>
            <select class="pc-select" data-pc-weprop-combo="${esc(key)}">
              ${def.options.map((o) => {
                const ov = o && o.value !== undefined ? String(o.value) : "";
                const ol = (o && o.label) ? String(o.label) : ov;
                return `<option value="${esc(ov)}" ${String(curVal) === ov ? "selected" : ""}>${esc(ol)}</option>`;
              }).join("")}
            </select>
          </div>`;
      }
      if (t === "color") {
        const hex = weColorToHex(curVal);
        return `
          <div class="pc-field">
            <div class="pc-label-row"><span>${esc(label)}</span><span class="pc-label-val">${esc(hex)}</span></div>
            <div class="pc-color-row">
              <input type="color" class="pc-color-input" data-pc-weprop-color="${esc(key)}" value="${esc(hex)}" />
              <span style="font-size:11px;color:#94A3B8">실시간 반영</span>
            </div>
          </div>`;
      }
      if (t === "textinput") {
        return `
          <div class="pc-field">
            <div class="pc-label-row"><span>${esc(label)}</span></div>
            <input type="text" class="pc-input" data-pc-weprop-text="${esc(key)}" value="${esc(curVal || "")}" />
          </div>`;
      }
      return "";
    }).join("");

    return `
      <div class="pc-we-box">
        <div class="pc-we-head">
          <span class="pc-we-title">${esc(meta.title || "웹 월페이퍼")}</span>
          <span class="pc-we-badge">WALLPAPER ENGINE</span>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>웹 월페이퍼 렌더링 화질</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperWebQuality === "720p" ? "active" : ""}" data-pc-weq="720p">720p</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperWebQuality === "1080p" ? "active" : ""}" data-pc-weq="1080p">1080p</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperWebQuality === "native" ? "active" : ""}" data-pc-weq="native">원본</button>
          </div>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>목표 프레임 (FPS)</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperWebFps <= 30 ? "active" : ""}" data-pc-wefps="30">30 FPS</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperWebFps > 30 ? "active" : ""}" data-pc-wefps="60">60 FPS</button>
          </div>
        </div>
        ${propsHtml ? `<div style="border-top:1px solid rgba(255,255,255,0.08);padding-top:8px;display:flex;flex-direction:column;gap:8px">${propsHtml}</div>` : ""}
      </div>`;
  }

  function renderPcDrawerBody() {
    const body = document.getElementById("pcDrawerBody");
    if (!body) return;

    const allPages = getPages();
    const selectedIds = pcConfig.pageIds.length > 0
      ? pcConfig.pageIds.filter((id) => allPages.some((p) => String(p.id) === String(id)))
      : allPages.slice(0, pcConfig.maxPages).map((p) => String(p.id));

    const orderedPages = [];
    selectedIds.forEach((id) => {
      const p = allPages.find((x) => String(x.id) === String(id));
      if (p) orderedPages.push({ page: p, selected: true });
    });
    allPages.forEach((p) => {
      if (!selectedIds.includes(String(p.id))) orderedPages.push({ page: p, selected: false });
    });

    const themeChoices = getAllThemeChoices();
    const isFs = !!document.fullscreenElement;

    body.innerHTML = `
      <section class="pc-sec">
        <div class="pc-sec-title">
          <span>화면 비율 · 해상도</span>
          <span style="font-size:11px;color:#94A3B8">${esc(getStageDimensions().label)}</span>
        </div>
        <div class="pc-field">
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.resolution === "16:9" ? "active" : ""}" data-pc-res="16:9">16:9<br/><span style="font-size:10px;opacity:.75">1920×1080</span></button>
            <button type="button" class="pc-seg-btn ${pcConfig.resolution === "16:10" ? "active" : ""}" data-pc-res="16:10">16:10<br/><span style="font-size:10px;opacity:.75">1920×1200</span></button>
            <button type="button" class="pc-seg-btn ${pcConfig.resolution === "auto" ? "active" : ""}" data-pc-res="auto">자동<br/><span style="font-size:10px;opacity:.75">창 맞춤</span></button>
          </div>
        </div>
        ${pcConfig.resolution !== "auto" ? `
        <div class="pc-field">
          <div class="pc-label-row"><span>화면 맞춤 방식</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.fitMode === "contain" ? "active" : ""}" data-pc-fit="contain">비율 유지 (잘림 없음)</button>
            <button type="button" class="pc-seg-btn ${pcConfig.fitMode === "cover" ? "active" : ""}" data-pc-fit="cover">화면 꽉 채우기</button>
          </div>
        </div>` : ""}
        <div class="pc-btn-row">
          <button type="button" id="pcFullscreenBtn" class="pc-btn primary">${isFs ? "전체화면 종료" : "전체화면 전환"}</button>
        </div>
      </section>

      <section class="pc-sec">
        <div class="pc-sec-title">
          <span>대시보드 페이지 배치 (최대 4개)</span>
          <span style="font-size:11px;color:#94A3B8">선택 ${selectedIds.length}개</span>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>한 번에 표시할 최대 페이지 수</span><span class="pc-label-val">${pcConfig.maxPages}개</span></div>
          <div class="pc-seg">
            ${[1, 2, 3, 4].map((n) => `<button type="button" class="pc-seg-btn ${pcConfig.maxPages === n ? "active" : ""}" data-pc-maxpages="${n}">${n}개</button>`).join("")}
          </div>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>표시할 페이지 · 순서</span><button type="button" id="pcAutoPagesBtn" class="pc-mini-btn">자동(앞 4개)</button></div>
          <div class="pc-page-list">
            ${orderedPages.map(({ page, selected }) => {
              const selIdx = selectedIds.indexOf(String(page.id));
              const cardCnt = (page.cards || []).filter((c) => c.enabled !== false && c.type !== "dock").length;
              return `
                <div class="pc-page-item ${selected ? "selected" : ""}">
                  <label class="pc-page-check">
                    <input type="checkbox" data-pc-page-toggle="${esc(page.id)}" ${selected ? "checked" : ""} />
                    <span>${esc(page.name || page.id)}</span>
                    <span class="pc-page-meta">(${cardCnt}장)</span>
                  </label>
                  ${selected ? `
                  <div class="pc-order-btns">
                    <button type="button" class="pc-mini-btn" data-pc-page-move="${esc(page.id)}" data-dir="-1" ${selIdx <= 0 ? "disabled" : ""}>↑</button>
                    <button type="button" class="pc-mini-btn" data-pc-page-move="${esc(page.id)}" data-dir="1" ${selIdx >= selectedIds.length - 1 ? "disabled" : ""}>↓</button>
                  </div>` : ""}
                </div>`;
            }).join("")}
          </div>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>페이지 패널 스타일</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.columnStyle === "glass" ? "active" : ""}" data-pc-colstyle="glass">글래스</button>
            <button type="button" class="pc-seg-btn ${pcConfig.columnStyle === "seamless" ? "active" : ""}" data-pc-colstyle="seamless">심리스</button>
            <button type="button" class="pc-seg-btn ${pcConfig.columnStyle === "solid" ? "active" : ""}" data-pc-colstyle="solid">솔리드</button>
          </div>
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>페이지 간격</span><span id="pcGapVal" class="pc-label-val">${pcConfig.columnGapPx}px</span></div>
          <input type="range" id="pcGapRange" class="pc-range" min="6" max="36" step="2" value="${pcConfig.columnGapPx}" />
        </div>
        <div class="pc-toggle-row">
          <span>상단 통합 상태바 표시</span>
          <button type="button" class="pc-switch ${pcConfig.showTopBar ? "on" : ""}" data-pc-toggle="showTopBar"></button>
        </div>
        <div class="pc-toggle-row">
          <span>페이지별 상단 제목 표시</span>
          <button type="button" class="pc-switch ${pcConfig.showPageHeaders ? "on" : ""}" data-pc-toggle="showPageHeaders"></button>
        </div>
      </section>

      <section class="pc-sec">
        <div class="pc-sec-title"><span>PC 전용 배경테마</span></div>
        <div class="pc-theme-grid">
          ${themeChoices.map((t) => `
            <button type="button" class="pc-theme-card ${pcConfig.theme === t.id ? "active" : ""}" data-pc-theme="${esc(t.id)}">
              <span class="pc-theme-swatch" style="background:${esc(t.bg)};--sw-accent:${esc(t.accent)}"></span>
              <span class="pc-theme-info">
                <span class="pc-theme-name">${esc(t.name)}</span>
                <span class="pc-theme-tag">${esc(t.tag)}</span>
              </span>
            </button>
          `).join("")}
        </div>

        <div class="pc-field" style="margin-top:4px">
          <div class="pc-label-row"><span>PC 배경화면 소스</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperSource === "theme" ? "active" : ""}" data-pc-wpsrc="theme">테마 기본</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperSource === "none" ? "active" : ""}" data-pc-wpsrc="none">배경 없음</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperSource === "device" ? "active" : ""}" data-pc-wpsrc="device">기기 배경</button>
            ${serverWebSourceUrl ? `<button type="button" class="pc-seg-btn ${pcConfig.wallpaperSource === "device-web" ? "active" : ""}" data-pc-wpsrc="device-web">기기 월페이퍼</button>` : ""}
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperSource === "pc" ? "active" : ""}" data-pc-wpsrc="pc" ${pcConfig.pcWallpaperUrl ? "" : "style='opacity:.7'"}>PC 업로드</button>
          </div>
        </div>

        <div class="pc-btn-row">
          <label class="pc-btn primary" style="cursor:pointer">
            <span>PC 배경 · 월페이퍼(.zip) 업로드</span>
            <input type="file" id="pcWpUploadInput" accept="image/*,video/mp4,video/webm,.zip,application/zip" style="display:none" />
          </label>
          ${pcConfig.pcWallpaperUrl ? `<button type="button" id="pcWpDeleteBtn" class="pc-btn danger" style="flex:0 0 auto;min-width:74px">삭제</button>` : ""}
        </div>

        ${renderWebWallpaperControlsHtml(getActiveWebWallpaperMeta())}

        ${wallpaperLibrary.length > 0 ? `
        <div class="pc-field">
          <div class="pc-label-row"><span>서버 배경 보관함 (${wallpaperLibrary.length})</span></div>
          <div class="pc-wp-grid">
            ${wallpaperLibrary.map((it) => {
              const key = "library:" + it.id;
              const isAct = pcConfig.wallpaperSource === key;
              return `
                <button type="button" class="pc-wp-item ${isAct ? "active" : ""}" data-pc-wpsrc="${esc(key)}" title="${esc(it.name || it.id)}">
                  ${it.kind === "video"
                    ? `<video src="${esc(it.url)}" muted playsinline preload="metadata"></video>`
                    : `<img src="${esc(it.url)}" alt="" loading="lazy" />`}
                  <span class="pc-wp-label">${esc(it.name || it.id)}</span>
                </button>`;
            }).join("")}
          </div>
        </div>` : ""}

        <div class="pc-field">
          <div class="pc-label-row"><span>배경 어둡게 (딤)</span><span id="pcDimVal" class="pc-label-val">${pcConfig.wallpaperDimPct}%</span></div>
          <input type="range" id="pcDimRange" class="pc-range" min="0" max="90" step="1" value="${pcConfig.wallpaperDimPct}" />
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>배경 블러</span><span id="pcBlurVal" class="pc-label-val">${pcConfig.wallpaperBlurPx}px</span></div>
          <input type="range" id="pcBlurRange" class="pc-range" min="0" max="24" step="1" value="${pcConfig.wallpaperBlurPx}" />
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>배경 확대</span><span id="pcZoomVal" class="pc-label-val">${pcConfig.wallpaperZoom}%</span></div>
          <input type="range" id="pcZoomRange" class="pc-range" min="100" max="200" step="2" value="${pcConfig.wallpaperZoom}" />
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>가로 위치</span><span id="pcPosXVal" class="pc-label-val">${pcConfig.wallpaperPosX}%</span></div>
          <input type="range" id="pcPosXRange" class="pc-range" min="0" max="100" step="1" value="${pcConfig.wallpaperPosX}" />
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>세로 위치</span><span id="pcPosYVal" class="pc-label-val">${pcConfig.wallpaperPosY}%</span></div>
          <input type="range" id="pcPosYRange" class="pc-range" min="0" max="100" step="1" value="${pcConfig.wallpaperPosY}" />
        </div>
        <div class="pc-field">
          <div class="pc-label-row"><span>배경 채우기</span></div>
          <div class="pc-seg">
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperFit === "cover" ? "active" : ""}" data-pc-wpfit="cover">꽉 채우기 (Cover)</button>
            <button type="button" class="pc-seg-btn ${pcConfig.wallpaperFit === "screen" ? "active" : ""}" data-pc-wpfit="screen">비율 맞추기 (Contain)</button>
          </div>
        </div>
      </section>

      <section class="pc-sec">
        <div class="pc-sec-title"><span>빠른 이동 · 관리</span></div>
        <div class="pc-btn-row">
          <a href="/studio" target="_blank" class="pc-btn">웹 스튜디오 열기</a>
          <a href="/" target="_blank" class="pc-btn">기기 화면 보기</a>
        </div>
        <div class="pc-btn-row">
          <button type="button" id="pcResetBtn" class="pc-btn danger">PC 설정 초기화</button>
        </div>
        <div id="pcStatusToast" class="pc-status-toast"></div>
      </section>
    `;

    bindPcDrawerEvents(body, selectedIds);
  }

  function bindPcDrawerEvents(body, selectedIds) {
    body.querySelectorAll("[data-pc-res]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ resolution: btn.dataset.pcRes }, { mode: "geometry", immediate: true }));
    });
    body.querySelectorAll("[data-pc-fit]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ fitMode: btn.dataset.pcFit }, { mode: "geometry", immediate: true }));
    });
    const fsBtn = body.querySelector("#pcFullscreenBtn");
    if (fsBtn) fsBtn.addEventListener("click", toggleFullscreen);

    body.querySelectorAll("[data-pc-maxpages]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextMax = Number(btn.dataset.pcMaxpages) || 4;
        const nextIds = pcConfig.pageIds.length > nextMax ? pcConfig.pageIds.slice(0, nextMax) : pcConfig.pageIds;
        updatePcConfig({ maxPages: nextMax, pageIds: nextIds }, { mode: "layout", immediate: true });
      });
    });

    const autoPagesBtn = body.querySelector("#pcAutoPagesBtn");
    if (autoPagesBtn) {
      autoPagesBtn.addEventListener("click", () => {
        updatePcConfig({ pageIds: [], maxPages: 4 }, { mode: "layout", immediate: true });
      });
    }

    body.querySelectorAll("[data-pc-page-toggle]").forEach((cb) => {
      cb.addEventListener("change", () => {
        const pid = cb.dataset.pcPageToggle;
        let next = selectedIds.slice();
        if (cb.checked) {
          if (!next.includes(pid)) {
            if (next.length >= 4) {
              cb.checked = false;
              setToast("최대 4개 페이지까지 동시에 표시할 수 있습니다.", true);
              return;
            }
            next.push(pid);
          }
        } else {
          if (next.length <= 1) {
            cb.checked = true;
            setToast("최소 1개 페이지는 표시해야 합니다.", true);
            return;
          }
          next = next.filter((x) => x !== pid);
        }
        const nextMax = Math.max(pcConfig.maxPages, next.length);
        updatePcConfig({ pageIds: next, maxPages: Math.min(4, nextMax) }, { mode: "layout", immediate: true });
      });
    });

    body.querySelectorAll("[data-pc-page-move]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const pid = btn.dataset.pcPageMove;
        const dir = Number(btn.dataset.dir) || 0;
        const next = selectedIds.slice();
        const idx = next.indexOf(pid);
        const target = idx + dir;
        if (idx < 0 || target < 0 || target >= next.length) return;
        const tmp = next[idx];
        next[idx] = next[target];
        next[target] = tmp;
        updatePcConfig({ pageIds: next }, { mode: "layout", immediate: true });
      });
    });

    body.querySelectorAll("[data-pc-colstyle]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ columnStyle: btn.dataset.pcColstyle }, { mode: "theme", immediate: true }));
    });

    body.querySelectorAll("[data-pc-toggle]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const k = btn.dataset.pcToggle;
        updatePcConfig({ [k]: !pcConfig[k] }, { mode: "theme", immediate: true });
      });
    });

    body.querySelectorAll("[data-pc-theme]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ theme: btn.dataset.pcTheme }, { mode: "theme", immediate: true }));
    });

    body.querySelectorAll("[data-pc-wpsrc]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const src = btn.dataset.pcWpsrc;
        if (src === "pc" && !pcConfig.pcWallpaperUrl) {
          setToast("먼저 PC 배경 파일을 업로드해 주세요.", true);
          return;
        }
        updatePcConfig({ wallpaperSource: src }, { mode: "theme", immediate: true });
      });
    });

    body.querySelectorAll("[data-pc-wpfit]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ wallpaperFit: btn.dataset.pcWpfit }, { mode: "theme", immediate: true }));
    });

    body.querySelectorAll("[data-pc-weq]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ wallpaperWebQuality: btn.dataset.pcWeq }, { mode: "theme", immediate: true }));
    });

    body.querySelectorAll("[data-pc-wefps]").forEach((btn) => {
      btn.addEventListener("click", () => updatePcConfig({ wallpaperWebFps: Number(btn.dataset.pcWefps) || 60 }, { mode: "theme", immediate: true }));
    });

    const patchWeProp = (key, val, keepDrawer) => {
      const nextProps = Object.assign({}, pcConfig.wallpaperProps || {}, { [key]: val });
      updatePcConfig({ wallpaperProps: nextProps }, { mode: "theme", keepDrawer: !!keepDrawer });
    };
    body.querySelectorAll("[data-pc-weprop-bool]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const k = btn.dataset.pcWepropBool;
        const on = !btn.classList.contains("on");
        patchWeProp(k, on, false);
      });
    });
    body.querySelectorAll("[data-pc-weprop-slider]").forEach((inp) => {
      inp.addEventListener("input", () => {
        const k = inp.dataset.pcWepropSlider;
        const v = Number(inp.value);
        const valEl = body.querySelector(`[data-pc-weprop-val="${CSS.escape(k)}"]`);
        if (valEl) valEl.textContent = String(v);
        patchWeProp(k, v, true);
      });
    });
    body.querySelectorAll("[data-pc-weprop-combo]").forEach((sel) => {
      sel.addEventListener("change", () => patchWeProp(sel.dataset.pcWepropCombo, sel.value, true));
    });
    body.querySelectorAll("[data-pc-weprop-color]").forEach((inp) => {
      inp.addEventListener("input", () => patchWeProp(inp.dataset.pcWepropColor, hexToWeColor(inp.value), true));
    });
    body.querySelectorAll("[data-pc-weprop-text]").forEach((inp) => {
      inp.addEventListener("change", () => patchWeProp(inp.dataset.pcWepropText, inp.value, true));
    });

    const bindSlider = (inputId, valId, key, unit) => {
      const inp = body.querySelector("#" + inputId);
      const valEl = body.querySelector("#" + valId);
      if (!inp) return;
      inp.addEventListener("input", () => {
        const v = Number(inp.value);
        if (valEl) valEl.textContent = `${v}${unit}`;
        if ((key === "wallpaperDimPct" || key === "wallpaperBlurPx") && quickDimActive) {
          quickDimActive = false;
        }
        updatePcConfig({ [key]: v }, { mode: "theme", keepDrawer: true });
      });
    };
    bindSlider("pcGapRange", "pcGapVal", "columnGapPx", "px");
    bindSlider("pcDimRange", "pcDimVal", "wallpaperDimPct", "%");
    bindSlider("pcBlurRange", "pcBlurVal", "wallpaperBlurPx", "px");
    bindSlider("pcZoomRange", "pcZoomVal", "wallpaperZoom", "%");
    bindSlider("pcPosXRange", "pcPosXVal", "wallpaperPosX", "%");
    bindSlider("pcPosYRange", "pcPosYVal", "wallpaperPosY", "%");

    const uploadInp = body.querySelector("#pcWpUploadInput");
    if (uploadInp) {
      uploadInp.addEventListener("change", async () => {
        const file = uploadInp.files && uploadInp.files[0];
        if (!file) return;
        const maxBytes = 1024 * 1024 * 1024;
        if (file.size > maxBytes) {
          setToast("파일이 1GB를 초과합니다. 1GB 이하 파일을 선택해 주세요.", true);
          uploadInp.value = "";
          return;
        }
        const totalMb = (file.size / (1024 * 1024)).toFixed(1);
        setToast(`PC 배경 업로드 시작... (0 / ${totalMb} MB)`, false);
        try {
          const data = await new Promise((resolve, reject) => {
            const fd = new FormData();
            fd.append("file", file);
            const xhr = new XMLHttpRequest();
            xhr.open("POST", "/api/pc/wallpaper", true);
            xhr.upload.onprogress = (ev) => {
              if (ev.lengthComputable && ev.total > 0) {
                const pct = Math.min(100, Math.round((ev.loaded / ev.total) * 100));
                const loadedMb = (ev.loaded / (1024 * 1024)).toFixed(1);
                setToast(
                  pct >= 100
                    ? `서버에 저장·압축 해제 중... (${totalMb} MB)`
                    : `PC 배경 업로드 중... ${pct}% (${loadedMb} / ${totalMb} MB)`,
                  false
                );
              }
            };
            xhr.onload = () => {
              let parsed = null;
              try { parsed = JSON.parse(xhr.responseText || "{}"); } catch (_) {}
              if (xhr.status >= 200 && xhr.status < 300 && parsed && parsed.ok) {
                resolve(parsed);
              } else {
                reject(new Error((parsed && parsed.error) || `업로드 실패 (HTTP ${xhr.status})`));
              }
            };
            xhr.onerror = () => reject(new Error("네트워크 연결이 끊어졌습니다. 기기 연결·저장공간을 확인해 주세요."));
            xhr.ontimeout = () => reject(new Error("업로드 시간이 초과되었습니다."));
            xhr.send(fd);
          });
          pcConfig = normalizePcConfig(Object.assign({}, pcConfig, {
            pcWallpaperUrl: data.url || "",
            pcWallpaperKind: data.kind || "image",
            pcWallpaperPreviewUrl: data.previewUrl || "",
            pcWallpaperMeta: data.meta || null,
            wallpaperSource: "pc",
            wallpaperProps: {}
          }));
          refreshPcThemeOnly();
          scheduleSavePcConfig(true);
          renderPcDrawerBody();
          setToast(data.kind === "web" ? "PC 웹 월페이퍼가 적용되었습니다." : "PC 전용 배경이 적용되었습니다.", false);
        } catch (err) {
          setToast(err.message || "업로드 실패", true);
        } finally {
          uploadInp.value = "";
        }
      });
    }

    const delBtn = body.querySelector("#pcWpDeleteBtn");
    if (delBtn) {
      delBtn.addEventListener("click", async () => {
        try {
          await fetch("/api/pc/wallpaper", { method: "DELETE" });
          pcConfig = normalizePcConfig(Object.assign({}, pcConfig, {
            pcWallpaperUrl: "",
            pcWallpaperKind: "",
            pcWallpaperPreviewUrl: "",
            pcWallpaperMeta: null,
            wallpaperProps: {},
            wallpaperSource: pcConfig.wallpaperSource === "pc" ? "theme" : pcConfig.wallpaperSource
          }));
          refreshPcThemeOnly();
          scheduleSavePcConfig(true);
          renderPcDrawerBody();
          setToast("PC 업로드 배경을 삭제했습니다.", false);
        } catch (_) {
          setToast("삭제 실패", true);
        }
      });
    }

    const resetBtn = body.querySelector("#pcResetBtn");
    if (resetBtn) {
      resetBtn.addEventListener("click", () => {
        const keepUrl = pcConfig.pcWallpaperUrl;
        const keepKind = pcConfig.pcWallpaperKind;
        const keepPreview = pcConfig.pcWallpaperPreviewUrl;
        const keepMeta = pcConfig.pcWallpaperMeta;
        pcConfig = normalizePcConfig(Object.assign({}, DEFAULT_PC_CONFIG, {
          pcWallpaperUrl: keepUrl,
          pcWallpaperKind: keepKind,
          pcWallpaperPreviewUrl: keepPreview,
          pcWallpaperMeta: keepMeta
        }));
        window.__PC_BUILD_LAYOUT__();
        scheduleSavePcConfig(true);
        renderPcDrawerBody();
        setToast("PC 설정을 기본값으로 되돌렸습니다.", false);
      });
    }
  }

  document.addEventListener("fullscreenchange", () => {
    applyPcStageGeometry();
    if (drawerOpen) renderPcDrawerBody();
  });

  // Start deferred dashboard bootstrap now that all PC hooks are installed
  if (typeof bootstrap === "function") {
    bootstrap();
  }
})();
