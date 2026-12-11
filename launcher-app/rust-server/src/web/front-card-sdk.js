// FrontLauncher Custom Card SDK v1.2
// Include <script src="/front-card-sdk.js"></script> in your custom card's index.html.
(function () {
  const listeners = new Set();
  const styleListeners = new Set();
  let lastPayload = { state: null, props: {}, cardId: "", style: {} };

  function applyIncomingStyle(style) {
    if (!style || typeof style !== "object") return;
    const root = document.documentElement;
    if (style.accentColor) root.style.setProperty("--card-accent", style.accentColor);
    else root.style.removeProperty("--card-accent");
    if (style.textColor) root.style.setProperty("--card-text", style.textColor);
    else root.style.removeProperty("--card-text");
    if (style.bgCss) root.style.setProperty("--card-bg", style.bgCss);
    else root.style.removeProperty("--card-bg");
    if (style.radiusPx != null && style.radiusPx !== "") {
      root.style.setProperty("--card-radius", style.radiusPx + "px");
    } else {
      root.style.removeProperty("--card-radius");
    }
    if (style.scalePct && Number(style.scalePct) !== 100) {
      root.style.zoom = String(Number(style.scalePct) / 100);
    } else {
      root.style.zoom = "";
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

  window.addEventListener("message", (event) => {
    const msg = event.data;
    if (!msg || typeof msg !== "object") return;
    if (msg.type === "FRONT_STATE") {
      lastPayload = {
        state: msg.state || null,
        props: msg.props || {},
        cardId: msg.cardId || "",
        style: msg.style || {}
      };
      applyIncomingStyle(lastPayload.style);
      listeners.forEach((fn) => {
        try {
          fn(lastPayload.state, lastPayload.props, lastPayload.cardId, lastPayload.style);
        } catch (err) {
          console.error("[FrontCardSDK] listener error", err);
        }
      });
      styleListeners.forEach((fn) => {
        try {
          fn(lastPayload.style);
        } catch (_) {}
      });
    }
  });

  window.FrontCard = {
    onState(callback) {
      listeners.add(callback);
      if (lastPayload.state) {
        try {
          callback(lastPayload.state, lastPayload.props, lastPayload.cardId, lastPayload.style);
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
    getState() {
      return lastPayload.state;
    },
    getProps() {
      return lastPayload.props;
    },
    getStyle() {
      return lastPayload.style;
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
    }
  };

  // Notify parent host that card iframe is ready for immediate state push
  try {
    window.parent.postMessage({ type: "FRONT_CARD_READY" }, "*");
  } catch (_) {}
})();
