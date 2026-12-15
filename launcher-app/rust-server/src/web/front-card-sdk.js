// FrontLauncher Custom Card SDK v1.7 (adds Generic Card Modal openModal/closeModal + WS Bridge & WebAuth)
// Include <script src="/front-card-sdk.js"></script> in your custom card's index.html.
(function () {
  const listeners = new Set();
  const styleListeners = new Set();
  const themeListeners = new Set();
  let lastPayload = { state: null, props: {}, packConfig: {}, cardId: "", span: "full", style: {}, theme: null };
  let lastInfoPanelSig = "";

  function applyCardSpan(span) {
    const val = span === "half" ? "half" : "full";
    document.documentElement.setAttribute("data-card-span", val);
    return val;
  }
  try {
    const sp = new URLSearchParams(window.location.search || "").get("span");
    applyCardSpan(sp === "half" ? "half" : "full");
  } catch (_) {
    applyCardSpan("full");
  }

  function resolvePackId(explicitId) {
    if (explicitId && String(explicitId).trim()) return String(explicitId).trim();
    try {
      const m = String(window.location.pathname || "").match(/^\/cards\/([^\/]+)/);
      if (m && m[1]) return decodeURIComponent(m[1]);
    } catch (_) {}
    if (lastPayload.cardId && String(lastPayload.cardId).trim()) return String(lastPayload.cardId).trim();
    return "custom-card";
  }

  function applyIncomingTheme(theme, style) {
    const root = document.documentElement;
    const st = (style && typeof style === "object") ? style : {};
    const th = (theme && typeof theme === "object") ? theme : null;

    let themeTag = document.getElementById("front-card-theme-css");
    if (!th) {
      root.removeAttribute("data-theme-mode");
      root.removeAttribute("data-theme-surface");
      if (themeTag) themeTag.textContent = "";
      return;
    }

    const mode = th.mode === "light" ? "light" : "dark";
    const surface = String(th.surfacePreset || "seamless");
    root.setAttribute("data-theme-mode", mode);
    root.setAttribute("data-theme-surface", surface);

    const setVar = (k, v) => {
      if (v != null && v !== "") root.style.setProperty(k, String(v));
      else root.style.removeProperty(k);
    };

    setVar("--theme-mode", mode);
    setVar("--theme-text-1", th.text1);
    setVar("--theme-text-2", th.text2);
    setVar("--theme-text-3", th.text3);
    setVar("--theme-accent", th.accent);
    setVar("--theme-accent-2", th.accent2 || th.accent);
    setVar("--theme-surface", th.surfaceBg);
    setVar("--theme-surface-2", th.surfaceBg2);
    setVar("--theme-border", th.borderColor);
    setVar("--theme-shadow", th.cardShadow || "none");
    setVar("--theme-radius", th.radiusPx != null ? `${Number(th.radiusPx)}px` : "18px");
    setVar("--theme-blur", th.blurPx != null ? `${Number(th.blurPx)}px` : "0px");
    setVar("--theme-font", th.fontFamily || "");
    setVar("--theme-track", th.trackBg || (mode === "light" ? "rgba(15,23,42,0.10)" : "rgba(255,255,255,0.10)"));
    setVar("--theme-good", th.goodColor || (mode === "light" ? "#059669" : "#34D399"));
    setVar("--theme-warn", th.warnColor || (mode === "light" ? "#D97706" : "#FBBF24"));
    setVar("--theme-danger", th.dangerColor || (mode === "light" ? "#DC2626" : "#F87171"));

    // Mirror into standard card variables (slot style overrides will overwrite these right after)
    setVar("--text-1", th.text1);
    setVar("--text-2", st.subTextColor || th.text2);
    setVar("--text-3", st.subTextColor || th.text3);
    setVar("--sky", th.accent);
    setVar("--green", th.goodColor || (mode === "light" ? "#059669" : "#34D399"));
    if (!st.textColor) setVar("--card-text", th.text1);
    if (!st.accentColor) setVar("--card-accent", th.accent);
    if (st.radiusPx == null || st.radiusPx === "") {
      setVar("--card-radius", th.radiusPx != null ? `${Number(th.radiusPx)}px` : "18px");
    }

    if (!themeTag) {
      themeTag = document.createElement("style");
      themeTag.id = "front-card-theme-css";
      document.head.appendChild(themeTag);
    }

    const cssParts = [];
    if (th.fontFaceResolved && th.fontFaceResolved.family && th.fontFaceResolved.url) {
      const fam = String(th.fontFaceResolved.family).replace(/['"\\]/g, "");
      const url = String(th.fontFaceResolved.url).replace(/['"\\]/g, "");
      cssParts.push(`@font-face { font-family: "${fam}"; src: url("${url}"); font-display: swap; }`);
    }
    if (th.fontFamily) {
      cssParts.push(`html, body { font-family: ${th.fontFamily} !important; }`);
    }
    if (!st.hideInnerBorder && surface !== "seamless" && surface !== "borderless") {
      const blurRule = (th.blurPx && Number(th.blurPx) > 0)
        ? `backdrop-filter: blur(${Number(th.blurPx)}px); -webkit-backdrop-filter: blur(${Number(th.blurPx)}px);`
        : "";
      cssParts.push(
        `body > .fin-section, body > .gb-section, body > .card, body > .gb-card, body > .wrap, body > .panel, body > .header-row, body > .climate-strip, body > .ev-wrap, body > .bambu-card, body > .sp-card {` +
        ` background: var(--card-bg, var(--theme-surface)) !important;` +
        ` border-color: var(--theme-border) !important;` +
        ` box-shadow: var(--theme-shadow, none) !important;` +
        ` border-radius: var(--card-radius, var(--theme-radius, 18px)) !important;` +
        ` ${blurRule} }`
      );
    }
    if (mode === "light") {
      cssParts.push(
        `html[data-theme-mode="light"] .fx-cell, html[data-theme-mode="light"] .stock-cell, html[data-theme-mode="light"] .stat-box, html[data-theme-mode="light"] .chip, html[data-theme-mode="light"] .sub-card, html[data-theme-mode="light"] .cell, html[data-theme-mode="light"] .sys-box, html[data-theme-mode="light"] .disk-box, html[data-theme-mode="light"] .svc, html[data-theme-mode="light"] .dev-chip, html[data-theme-mode="light"] .order-row, html[data-theme-mode="light"] .orders-count, html[data-theme-mode="light"] .row.info {` +
        ` background: var(--theme-surface-2, rgba(15,23,42,0.045)) !important;` +
        ` border-color: var(--theme-border, rgba(15,23,42,0.10)) !important; }` +
        `html[data-theme-mode="light"] .stock-mkt, html[data-theme-mode="light"] .row-tag.info { background: rgba(15,23,42,0.08) !important; color: var(--theme-text-2) !important; }`
      );
    }
    if (th.cardCss && String(th.cardCss).trim()) {
      cssParts.push(String(th.cardCss).trim());
    }
    themeTag.textContent = cssParts.join("\n");
  }

  function applyIncomingStyle(style) {
    if (!style || typeof style !== "object") return;
    const root = document.documentElement;
    if (style.accentColor) {
      root.style.setProperty("--card-accent", style.accentColor);
      root.style.setProperty("--sky", style.accentColor);
    } else if (lastPayload.theme && lastPayload.theme.accent) {
      root.style.setProperty("--card-accent", lastPayload.theme.accent);
      root.style.setProperty("--sky", lastPayload.theme.accent);
    } else {
      root.style.removeProperty("--card-accent");
    }
    if (style.textColor) {
      root.style.setProperty("--card-text", style.textColor);
    } else if (lastPayload.theme && lastPayload.theme.text1) {
      root.style.setProperty("--card-text", lastPayload.theme.text1);
    } else {
      root.style.removeProperty("--card-text");
    }
    if (style.subTextColor) {
      root.style.setProperty("--card-sub-text", style.subTextColor);
      root.style.setProperty("--text-2", style.subTextColor);
      root.style.setProperty("--text-3", style.subTextColor);
      root.style.setProperty("--theme-text-2", style.subTextColor);
      root.style.setProperty("--theme-text-3", style.subTextColor);
    } else {
      root.style.removeProperty("--card-sub-text");
      if (lastPayload.theme && lastPayload.theme.text2) {
        root.style.setProperty("--text-2", lastPayload.theme.text2);
        root.style.setProperty("--theme-text-2", lastPayload.theme.text2);
      } else {
        root.style.removeProperty("--text-2");
        root.style.removeProperty("--theme-text-2");
      }
      if (lastPayload.theme && lastPayload.theme.text3) {
        root.style.setProperty("--text-3", lastPayload.theme.text3);
        root.style.setProperty("--theme-text-3", lastPayload.theme.text3);
      } else {
        root.style.removeProperty("--text-3");
        root.style.removeProperty("--theme-text-3");
      }
    }
    if (style.bgCss) root.style.setProperty("--card-bg", style.bgCss);
    else root.style.removeProperty("--card-bg");
    if (style.radiusPx != null && style.radiusPx !== "") {
      root.style.setProperty("--card-radius", style.radiusPx + "px");
    } else if (lastPayload.theme && lastPayload.theme.radiusPx != null) {
      root.style.setProperty("--card-radius", Number(lastPayload.theme.radiusPx) + "px");
    } else {
      root.style.removeProperty("--card-radius");
    }
    if (style.scalePct && Number(style.scalePct) !== 100) {
      root.style.zoom = String(Number(style.scalePct) / 100);
    } else {
      root.style.zoom = "";
    }

    let borderTag = document.getElementById("front-card-border-css");
    if (style.hideInnerBorder) {
      if (!borderTag) {
        borderTag = document.createElement("style");
        borderTag.id = "front-card-border-css";
        document.head.appendChild(borderTag);
      }
      borderTag.textContent = "body > :first-child { border: none !important; background: transparent !important; box-shadow: none !important; }";
    } else if (borderTag) {
      borderTag.textContent = "";
    }

    const themeImgShadow = !(lastPayload.theme && lastPayload.theme.imageShadow === false);
    const hideImgShadow = style.imageShadow === false || ((style.imageShadow == null || style.imageShadow === "") && !themeImgShadow);
    let imgShadowTag = document.getElementById("front-card-imgshadow-css");
    if (hideImgShadow) {
      if (!imgShadowTag) {
        imgShadowTag = document.createElement("style");
        imgShadowTag.id = "front-card-imgshadow-css";
        document.head.appendChild(imgShadowTag);
      }
      imgShadowTag.textContent =
        "img, svg.ev-img, svg.bambu-img, .ev-img, .bambu-img, .sp-art, .avatar, .chibi-img, .bot-avatar {" +
        " filter: none !important; box-shadow: none !important; }";
    } else if (imgShadowTag) {
      imgShadowTag.textContent = "";
    }

    let tag = document.getElementById("front-card-user-css");
    if (style.customCss && String(style.customCss).trim()) {
      if (!tag) {
        tag = document.createElement("style");
        tag.id = "front-card-user-css";
        document.head.appendChild(tag);
      }
      const raw = String(style.customCss).trim();
      tag.textContent = raw.includes("{") ? raw : `body { ${raw} }`;
    } else if (tag) {
      tag.textContent = "";
    }
  }

  let inactiveTag = null;
  function setCardPageActive(active) {
    if (!inactiveTag) {
      inactiveTag = document.createElement("style");
      inactiveTag.id = "front-card-inactive-css";
      inactiveTag.textContent = "html.fc-inactive *, html.fc-inactive *::before, html.fc-inactive *::after { animation-play-state: paused !important; }";
      document.head.appendChild(inactiveTag);
    }
    document.documentElement.classList.toggle("fc-inactive", active === false);
  }

  window.addEventListener("message", (event) => {
    const msg = event.data;
    if (!msg || typeof msg !== "object") return;
    if (msg.type === "FRONT_PAGE_ACTIVE") {
      setCardPageActive(msg.active !== false);
      return;
    }
    if (msg.type === "FRONT_STATE") {
      if (typeof msg.pageActive === "boolean") setCardPageActive(msg.pageActive);
      const nextSpan = msg.span ? applyCardSpan(msg.span) : (document.documentElement.getAttribute("data-card-span") || "full");
      lastPayload = {
        state: msg.state || null,
        props: msg.props || {},
        packConfig: (msg.packConfig && typeof msg.packConfig === "object") ? msg.packConfig : {},
        cardId: msg.cardId || "",
        span: nextSpan,
        style: msg.style || {},
        theme: msg.theme || null
      };
      applyIncomingTheme(lastPayload.theme, lastPayload.style);
      applyIncomingStyle(lastPayload.style);
      listeners.forEach((fn) => {
        try {
          fn(lastPayload.state, lastPayload.props, lastPayload.cardId, lastPayload.style, lastPayload.theme, lastPayload.packConfig);
        } catch (err) {
          console.error("[FrontCardSDK] listener error", err);
        }
      });
      styleListeners.forEach((fn) => {
        try {
          fn(lastPayload.style);
        } catch (_) {}
      });
      themeListeners.forEach((fn) => {
        try {
          fn(lastPayload.theme);
        } catch (_) {}
      });
    }
  });

  window.FrontCard = {
    onState(callback) {
      listeners.add(callback);
      if (lastPayload.state) {
        try {
          callback(lastPayload.state, lastPayload.props, lastPayload.cardId, lastPayload.style, lastPayload.theme, lastPayload.packConfig);
        } catch (_) {}
      }
      return () => listeners.delete(callback);
    },
    onStyle(callback) {
      styleListeners.add(callback);
      if (lastPayload.style) {
        try {
          callback(lastPayload.style);
        } catch (_) {}
      }
      return () => styleListeners.delete(callback);
    },
    onTheme(callback) {
      themeListeners.add(callback);
      if (lastPayload.theme) {
        try {
          callback(lastPayload.theme);
        } catch (_) {}
      }
      return () => themeListeners.delete(callback);
    },
    getState() {
      return lastPayload.state;
    },
    getProps() {
      return lastPayload.props;
    },
    getPackConfig() {
      return lastPayload.packConfig || {};
    },
    getStyle() {
      return lastPayload.style;
    },
    getTheme() {
      return lastPayload.theme;
    },
    getSpan() {
      return lastPayload.span || document.documentElement.getAttribute("data-card-span") || "full";
    },
    action(actionName, payload) {
      window.parent.postMessage(
        { type: "FRONT_ACTION", action: actionName, payload: payload ?? "" },
        "*"
      );
    },
    callHaService(domain, service, entityId) {
      window.parent.postMessage(
        {
          type: "FRONT_ACTION",
          action: "ha_call_service",
          payload: JSON.stringify({ domain, service, entityId })
        },
        "*"
      );
    },
    playSound(preset = "chime", options = {}) {
      const opts = typeof options === "number" ? { volume: options } : (options || {});
      window.parent.postMessage(
        {
          type: "FRONT_ACTION",
          action: "card_play_sound",
          payload: JSON.stringify({
            preset: String(preset || "chime"),
            volume: opts.volume != null ? Number(opts.volume) : undefined,
            respectSleep: opts.respectSleep !== false
          })
        },
        "*"
      );
    },
    playMelody(notes, options = {}) {
      if (!Array.isArray(notes) || !notes.length) return;
      const opts = typeof options === "number" ? { volume: options } : (options || {});
      window.parent.postMessage(
        {
          type: "FRONT_ACTION",
          action: "card_play_melody",
          payload: JSON.stringify({
            notes,
            volume: opts.volume != null ? Number(opts.volume) : undefined,
            respectSleep: opts.respectSleep !== false
          })
        },
        "*"
      );
    },
    playAudio(src, options = {}) {
      if (!src) return;
      const opts = typeof options === "number" ? { volume: options } : (options || {});
      let resolved = String(src).trim();
      try {
        const u = new URL(resolved, window.location.href);
        // When hosted by FrontLauncher's local Rust server, route device MediaPlayer via loopback
        if (u.pathname.startsWith("/cards/") || u.pathname.startsWith("/assets/")) {
          const port = u.port || "8080";
          resolved = `http://127.0.0.1:${port}${u.pathname}${u.search}`;
        } else {
          resolved = u.href;
        }
      } catch (_) {}
      window.parent.postMessage(
        {
          type: "FRONT_ACTION",
          action: "card_play_audio",
          payload: JSON.stringify({
            url: resolved,
            volume: opts.volume != null ? Number(opts.volume) : undefined,
            respectSleep: opts.respectSleep !== false
          })
        },
        "*"
      );
    },
    stopAudio() {
      window.parent.postMessage(
        { type: "FRONT_ACTION", action: "card_stop_audio", payload: "" },
        "*"
      );
    },
    setInfoPanel(items, cardIdOverride) {
      const packId = resolvePackId(cardIdOverride);
      const list = Array.isArray(items)
        ? items
        : (items && typeof items === "object" ? [items] : []);
      const normalized = list
        .filter((it) => it && typeof it === "object")
        .map((it, idx) => ({
          key: String(it.key || `item_${idx}`),
          label: String(it.label ?? ""),
          value: String(it.value ?? ""),
          tone: String(it.tone || "")
        }));
      const sig = packId + "::" + JSON.stringify(normalized);
      if (sig === lastInfoPanelSig) return Promise.resolve(true);
      lastInfoPanelSig = sig;
      return fetch(`/api/studio/info-panel/${encodeURIComponent(packId)}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ items: normalized })
      }).then((r) => r.ok).catch(() => {
        lastInfoPanelSig = "";
        return false;
      });
    },
    // Persistent per-card key/value storage kept on the device (survives reboots and pack re-installs).
    //   await FrontCard.storage.getAll()            -> { key: value, ... }
    //   await FrontCard.storage.get("k", fallback)  -> value | fallback
    //   await FrontCard.storage.set("k", value)     -> boolean  (value must be JSON-serializable)
    //   await FrontCard.storage.setMany({a:1,b:2})  -> boolean
    //   await FrontCard.storage.remove("k")         -> boolean
    //   await FrontCard.storage.clear()             -> boolean
    storage: (function () {
      function url() {
        return `/api/cards/${encodeURIComponent(resolvePackId())}/storage`;
      }
      function getAll() {
        return fetch(url(), { cache: "no-store" })
          .then((r) => (r.ok ? r.json() : { data: {} }))
          .then((j) => (j && j.data && typeof j.data === "object" ? j.data : {}))
          .catch(() => ({}));
      }
      function patch(obj) {
        return fetch(url(), {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(obj)
        }).then((r) => r.ok).catch(() => false);
      }
      return {
        getAll,
        get(key, fallback) {
          return getAll().then((d) => (Object.prototype.hasOwnProperty.call(d, key) ? d[key] : fallback));
        },
        set(key, value) {
          return patch({ [String(key)]: value === undefined ? null : value });
        },
        setMany(obj) {
          return patch(obj && typeof obj === "object" ? obj : {});
        },
        remove(key) {
          return patch({ [String(key)]: null });
        },
        clear() {
          return fetch(url(), { method: "DELETE" }).then((r) => r.ok).catch(() => false);
        }
      };
    })(),
    clearInfoPanel(cardIdOverride) {
      const packId = resolvePackId(cardIdOverride);
      lastInfoPanelSig = "";
      return fetch(`/api/studio/info-panel/${encodeURIComponent(packId)}`, {
        method: "DELETE"
      }).then((r) => r.ok).catch(() => false);
    },
    // Generic Bridge APIs (v1.6): Capabilities, WebView Auth Sessions, Bidirectional WS Proxy
    getBridgeCapabilities() {
      return fetch("/api/bridge/capabilities", { cache: "no-store" })
        .then((r) => (r.ok ? r.json() : { ok: false, wsBridge: false, webAuth: false }))
        .catch(() => ({ ok: false, wsBridge: false, webAuth: false }));
    },
    getAuthStatus(sessionKey) {
      const key = String(sessionKey || "").trim();
      if (!key) return Promise.resolve({ ok: false, sessionKey: "", authenticated: false, updatedAtMs: 0 });
      return fetch(`/api/bridge/auth/${encodeURIComponent(key)}`, { cache: "no-store" })
        .then((r) => (r.ok ? r.json() : { ok: false, sessionKey: key, authenticated: false, updatedAtMs: 0 }))
        .catch(() => ({ ok: false, sessionKey: key, authenticated: false, updatedAtMs: 0 }));
    },
    openAuthLogin(opts) {
      if (!opts || typeof opts !== "object") return;
      window.parent.postMessage(
        {
          type: "FRONT_ACTION",
          action: "bridge_auth_login",
          payload: JSON.stringify(opts)
        },
        "*"
      );
    },
    logoutAuth(sessionKey) {
      const key = String(sessionKey || "").trim();
      if (!key) return Promise.resolve(false);
      return fetch(`/api/bridge/auth/${encodeURIComponent(key)}`, { method: "DELETE" })
        .then((r) => r.ok)
        .catch(() => false);
    },
    connectBridgeWs(opts) {
      const cfg = (opts && typeof opts === "object") ? opts : {};
      const packId = resolvePackId(cfg.packId);
      const targetUrl = String(cfg.url || "").trim();
      if (!targetUrl) throw new Error("FrontCard.connectBridgeWs: url is required");
      const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
      const params = new URLSearchParams();
      params.set("packId", packId);
      params.set("url", targetUrl);
      if (cfg.origin) params.set("origin", String(cfg.origin).trim());
      if (cfg.session) params.set("session", String(cfg.session).trim());
      const wsUrl = `${proto}//${window.location.host}/api/bridge/ws?${params.toString()}`;
      return new WebSocket(wsUrl);
    },
    // Generic Card Detail Modal (v1.7): opens a pack-local HTML page inside a full-screen launcher overlay
    openModal(entryOrUrl, options = {}) {
      const packId = resolvePackId(options && options.packId);
      const raw = String(entryOrUrl || "detail.html").trim();
      let url = raw;
      if (!raw.startsWith("/")) {
        const clean = raw.replace(/^\.\//, "");
        url = `/cards/${encodeURIComponent(packId)}/${clean}`;
      }
      window.parent.postMessage(
        {
          type: "FRONT_OPEN_MODAL",
          packId,
          cardId: lastPayload.cardId || "",
          url,
          title: String((options && options.title) || ""),
          subtitle: String((options && options.subtitle) || "")
        },
        "*"
      );
    },
    closeModal() {
      window.parent.postMessage({ type: "FRONT_CLOSE_MODAL" }, "*");
    }
  };

  // Notify parent host that card iframe is ready for immediate state push
  try {
    window.parent.postMessage({ type: "FRONT_CARD_READY" }, "*");
  } catch (_) {}
})();
