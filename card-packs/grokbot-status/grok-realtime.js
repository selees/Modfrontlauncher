// GrokBot Realtime Client for ModFrontLauncher Card Pack (grokbot-status)
// Uses generic /api/bridge/ws + /api/bridge/auth/grok primitives provided by the launcher,
// keeping all Grok protocol, push handling, completion detection, and reconnection logic inside the card pack.
(function () {
  const PACK_ID = "grokbot-status";
  const SESSION_KEY = "grok";
  const UPSTREAM_WS_URL = "wss://grok.com/ws/bot/";
  const UPSTREAM_ORIGIN = "https://grok.com";
  const LOGIN_CONFIG = {
    sessionKey: SESSION_KEY,
    loginUrl: "https://accounts.x.ai/sign-in?redirect=grok-com",
    cookieDomain: UPSTREAM_ORIGIN,
    requiredCookies: ["sso", "sso-rw"],
    title: "Grok 로그인"
  };

  const LIVE_WORKING_STATES = new Set(["working", "thinking", "needs_you"]);
  const ACTIVE_STATES = new Set(["working", "thinking", "needs_you", "done"]);
  const IGNORED_FRAME_KINDS = new Set(["hello_ack", "ping", "pong", "heartbeat", "keepalive"]);

  const PUSH_DEBOUNCE_MS = 180;
  const RECONCILE_ACTIVE_MS = 5000;
  const RECONCILE_IDLE_MS = 20000;
  const KEEPALIVE_PUSH_MS = 30000;
  const DONE_HOLD_MS = 10000;
  const INITIAL_BACKOFF_MS = 2000;
  const MAX_BACKOFF_MS = 30000;
  const RPC_TIMEOUT_MS = 12000;
  const HELLO_TIMEOUT_MS = 10000;

  const CHARACTER_MAP = {
    "리오": "rio",
    "히마리": "himari",
    "히비키": "hibiki",
    "유즈": "yuzu",
    "유우카": "yuuka",
    "하레": "hare",
    "모모이": "momoi",
    "노아": "noa",
    "아야네": "ayane",
    "미카": "mika"
  };

  function asBool(v) {
    return v === true || v === 1 || String(v || "").toLowerCase() === "true" || String(v || "") === "1";
  }

  function asLong(v) {
    if (typeof v === "number" && Number.isFinite(v)) return Math.trunc(v);
    if (typeof v === "string" && v.trim()) {
      const n = Number(v.trim());
      return Number.isFinite(n) ? Math.trunc(n) : 0;
    }
    return 0;
  }

  function normalizeEpochMs(v) {
    if (!v || v <= 0) return 0;
    return v < 1e12 ? v * 1000 : v;
  }

  function sanitizeId(raw) {
    const cleaned = String(raw || "")
      .trim()
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, "-")
      .replace(/^-+|-+$/g, "")
      .slice(0, 48);
    return cleaned || "bot";
  }

  function extractPreview(raw) {
    if (raw == null) return "";
    if (typeof raw === "string") return raw.trim();
    if (typeof raw === "object") {
      const direct = raw.text || raw.preview || raw.message || "";
      if (typeof direct === "string" && direct.trim() && !direct.trim().startsWith("{")) {
        return direct.trim();
      }
      if (raw.text && typeof raw.text === "object" && typeof raw.text.text === "string" && raw.text.text.trim()) {
        return raw.text.text.trim();
      }
    }
    return "";
  }

  function unwrapAgentsArray(raw) {
    if (raw == null) return null;
    if (Array.isArray(raw)) return raw;
    if (typeof raw === "string") {
      const t = raw.trim();
      if (t.startsWith("[") || t.startsWith("{")) {
        try {
          return unwrapAgentsArray(JSON.parse(t));
        } catch (_) {
          return null;
        }
      }
      return null;
    }
    if (typeof raw === "object") {
      if (Array.isArray(raw.agents)) return raw.agents;
      if (Array.isArray(raw.result)) return raw.result;
      if (Array.isArray(raw.value)) return raw.value;
      if (raw.result && raw.result !== raw && typeof raw.result === "object") {
        return unwrapAgentsArray(raw.result);
      }
    }
    return null;
  }

  function normalizeBot(id, agent, rosterRow) {
    const rawName = String((agent && agent.name) || (rosterRow && rosterRow.name) || id || "").trim() || id;
    const knownChar = CHARACTER_MAP[rawName];
    const character = knownChar || "default";
    const botId = knownChar || sanitizeId(id || rawName);

    const rosterStatus = String((rosterRow && rosterRow.status) || "").toLowerCase();
    const isRunning =
      asBool(agent && agent.isRunning) ||
      asBool(agent && agent.isRunningTurn) ||
      asBool(agent && agent.isRetrying) ||
      asBool(agent && agent.hasRunningSubagents) ||
      rosterStatus === "running";
    const isComposing = asBool(agent && agent.isComposingMessage);
    const unreadCount = asLong(agent && agent.unreadCount);
    const unreadThreadCount = asLong(agent && agent.unreadThreadCount);
    const hasUnread = asBool(agent && agent.hasUnread) || unreadCount > 0 || unreadThreadCount > 0;
    const needsAttention = Boolean((agent && agent.awaitingUserResponse) || (agent && agent.boxHandoff));

    let state = "idle";
    if (needsAttention) state = "needs_you";
    else if (isComposing && !isRunning) state = "thinking";
    else if (isRunning || isComposing || rosterStatus === "running") state = "working";
    else if (hasUnread) state = "done";

    const act = agent && agent.currentActivity;
    const detail =
      act && typeof act === "object"
        ? String(act.detail || "").trim()
        : typeof act === "string"
        ? act.trim()
        : "";
    const preview = extractPreview(agent && agent.lastMessagePreview) || extractPreview(agent && agent.lastEntry);
    const message = (detail || preview).replace(/\s+/g, " ").trim().slice(0, 120);

    const updatedMs = normalizeEpochMs(
      asLong(agent && agent.updatedAt) || asLong(rosterRow && rosterRow.lastTurnAt)
    );

    return {
      botId,
      character,
      name: rawName,
      state,
      message,
      lastActivityMs: updatedMs
    };
  }

  function botSignature(b) {
    return `${b.botId}|${b.character}|${b.name}|${b.state}|${b.message}|${b.lastActivityMs}`;
  }

  function botPayload(b) {
    const o = {
      botId: b.botId,
      character: b.character,
      name: b.name,
      state: b.state,
      message: b.message
    };
    if (b.lastActivityMs > 0) o.lastActivityMs = b.lastActivityMs;
    return o;
  }

  function isStudioContext() {
    try {
      const qs = new URLSearchParams(window.location.search || "");
      if (qs.get("studio") === "1" || qs.get("preview") === "1") return true;
      if (document.referrer && /\/studio(\b|\/|\?|#)/i.test(document.referrer)) return true;
    } catch (_) {}
    return false;
  }

  class GrokRealtimeClient {
    constructor(options) {
      const opts = options || {};
      this.onStatusChange = typeof opts.onStatusChange === "function" ? opts.onStatusChange : () => {};
      this.onStoreSynced = typeof opts.onStoreSynced === "function" ? opts.onStoreSynced : () => {};
      this.bridgeMode = "auto";
      this.caps = { wsBridge: false, webAuth: false, checked: false };
      this.status = {
        mode: "passive", // "realtime" | "connecting" | "reconnecting" | "auth_required" | "auth_expired" | "passive"
        authenticated: false,
        connected: false,
        botCount: 0,
        activeCount: 0,
        text: ""
      };

      this.ws = null;
      this.stopped = false;
      this.nextRpcId = 0;
      this.pending = new Map();
      this.helloTimer = null;
      this.helloResolved = false;
      this.pushDebounceTimer = null;
      this.reconcileTimer = null;
      this.reconnectTimer = null;
      this.holdExpireTimer = null;
      this.backoffMs = INITIAL_BACKOFF_MS;
      this.syncInFlight = false;
      this.syncQueued = false;

      this.initialSynced = false;
      this.lastNewestBotId = "";
      this.lastSent = new Map();
      this.observedRaw = new Map();
      this.doneHold = new Map();
      this.lastRawBots = [];
    }

    setBridgeMode(mode) {
      const norm = String(mode || "auto").toLowerCase();
      if (norm === this.bridgeMode) return;
      this.bridgeMode = norm;
      this.evaluateLifecycle();
    }

    shouldRunClient() {
      if (!this.caps.wsBridge) return false;
      if (this.bridgeMode === "passive") return false;
      if (this.bridgeMode === "client") return true;
      return !isStudioContext();
    }

    emitStatus(patch) {
      this.status = Object.assign({}, this.status, patch);
      try {
        this.onStatusChange(this.status);
      } catch (_) {}
    }

    async detectCapabilities() {
      try {
        const r = await fetch("/api/bridge/capabilities", { cache: "no-store" });
        if (r.ok) {
          const j = await r.json();
          this.caps = {
            wsBridge: !!j.wsBridge,
            webAuth: !!j.webAuth,
            checked: true
          };
          return this.caps;
        }
      } catch (_) {}
      this.caps = { wsBridge: false, webAuth: false, checked: true };
      return this.caps;
    }

    async checkAuthSession() {
      if (!this.caps.webAuth) return null;
      try {
        const r = await fetch(`/api/bridge/auth/${encodeURIComponent(SESSION_KEY)}`, { cache: "no-store" });
        if (r.ok) {
          const j = await r.json();
          return !!j.authenticated;
        }
      } catch (_) {}
      return false;
    }

    openLogin() {
      if (window.FrontCard && typeof window.FrontCard.openAuthLogin === "function") {
        window.FrontCard.openAuthLogin(LOGIN_CONFIG);
        return;
      }
      if (this.caps.webAuth) {
        window.FrontCard.action("bridge_auth_login", JSON.stringify(LOGIN_CONFIG));
      } else {
        window.FrontCard.action("open_grok_login");
      }
    }

    async start() {
      this.stopped = false;
      await this.detectCapabilities();
      await this.evaluateLifecycle();
    }

    async onAuthHint(loggedInHint) {
      if (!this.caps.checked) return;
      if (!this.shouldRunClient()) {
        this.emitStatus({
          mode: "passive",
          authenticated: !!loggedInHint,
          connected: false
        });
        return;
      }
      const authed = this.caps.webAuth ? await this.checkAuthSession() : !!loggedInHint;
      if (authed) {
        if (!this.ws || this.ws.readyState === WebSocket.CLOSED || this.ws.readyState === WebSocket.CLOSING) {
          if (this.status.mode === "auth_required" || this.status.mode === "auth_expired") {
            this.resetSyncState();
            this.connectNow();
          }
        }
      } else if (authed === false) {
        this.disconnectSocket();
        this.resetSyncState();
        this.emitStatus({
          mode: "auth_required",
          authenticated: false,
          connected: false,
          botCount: 0,
          activeCount: 0,
          text: "로그인 필요"
        });
      }
    }

    async evaluateLifecycle() {
      if (this.stopped) return;
      if (!this.shouldRunClient()) {
        this.disconnectSocket();
        this.emitStatus({
          mode: "passive",
          connected: false,
          text: this.caps.wsBridge ? "스튜디오 미리보기 (SSE)" : "SSE 수신 모드"
        });
        return;
      }
      const authed = await this.checkAuthSession();
      if (authed === false) {
        this.disconnectSocket();
        this.emitStatus({
          mode: "auth_required",
          authenticated: false,
          connected: false,
          text: "로그인 필요"
        });
        return;
      }
      this.emitStatus({ authenticated: true });
      if (!this.ws || this.ws.readyState === WebSocket.CLOSED) {
        this.connectNow();
      }
    }

    resetSyncState() {
      this.initialSynced = false;
      this.lastNewestBotId = "";
      this.lastSent.clear();
      this.observedRaw.clear();
      this.doneHold.clear();
      this.lastRawBots = [];
      if (this.holdExpireTimer) {
        clearTimeout(this.holdExpireTimer);
        this.holdExpireTimer = null;
      }
    }

    buildBridgeWsUrl() {
      const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
      const params = new URLSearchParams({
        packId: PACK_ID,
        url: UPSTREAM_WS_URL,
        origin: UPSTREAM_ORIGIN,
        session: SESSION_KEY
      });
      return `${proto}//${window.location.host}/api/bridge/ws?${params.toString()}`;
    }

    clearTimers() {
      if (this.helloTimer) { clearTimeout(this.helloTimer); this.helloTimer = null; }
      if (this.pushDebounceTimer) { clearTimeout(this.pushDebounceTimer); this.pushDebounceTimer = null; }
      if (this.reconcileTimer) { clearTimeout(this.reconcileTimer); this.reconcileTimer = null; }
      if (this.reconnectTimer) { clearTimeout(this.reconnectTimer); this.reconnectTimer = null; }
    }

    rejectPending(err) {
      for (const [, waiter] of this.pending) {
        clearTimeout(waiter.timer);
        waiter.reject(err);
      }
      this.pending.clear();
    }

    disconnectSocket() {
      this.clearTimers();
      this.rejectPending(new Error("WebSocket closed"));
      this.syncInFlight = false;
      this.syncQueued = false;
      if (this.ws) {
        const old = this.ws;
        this.ws = null;
        try {
          old.onopen = old.onmessage = old.onerror = old.onclose = null;
          old.close(1000, "client_stop");
        } catch (_) {}
      }
    }

    stop() {
      this.stopped = true;
      this.disconnectSocket();
      if (this.holdExpireTimer) {
        clearTimeout(this.holdExpireTimer);
        this.holdExpireTimer = null;
      }
    }

    connectNow() {
      if (this.stopped || !this.shouldRunClient()) return;
      this.disconnectSocket();
      this.helloResolved = false;

      const wsUrl = this.buildBridgeWsUrl();
      this.emitStatus({
        mode: this.initialSynced ? "reconnecting" : "connecting",
        connected: false,
        text: this.initialSynced ? "실시간 재연결 중..." : "실시간 스트림 연결 중..."
      });

      let socket;
      try {
        socket = new WebSocket(wsUrl);
      } catch (err) {
        this.scheduleReconnect(`연결 생성 실패: ${err.message || err}`);
        return;
      }
      this.ws = socket;

      socket.onopen = () => {
        if (this.ws !== socket) return;
        try {
          socket.send(JSON.stringify({
            protocol_version: "1.0.0",
            kind: "bot_client",
            capabilities: []
          }));
        } catch (_) {}

        this.helloTimer = setTimeout(() => {
          if (this.ws === socket && !this.helloResolved) {
            try { socket.close(4000, "hello_timeout"); } catch (_) {}
          }
        }, HELLO_TIMEOUT_MS);
      };

      socket.onmessage = (ev) => {
        if (this.ws !== socket) return;
        if (typeof ev.data === "string") {
          this.handleFrame(ev.data);
        } else if (ev.data instanceof Blob) {
          ev.data.text().then((txt) => {
            if (this.ws === socket) this.handleFrame(txt);
          }).catch(() => {});
        }
      };

      socket.onerror = () => {
        // onclose will handle reconnect or auth error
      };

      socket.onclose = (ev) => {
        if (this.ws !== socket) return;
        this.ws = null;
        this.clearTimers();
        this.rejectPending(new Error(`WS closed (${ev.code})`));
        this.syncInFlight = false;
        this.syncQueued = false;

        if (this.stopped || !this.shouldRunClient()) return;

        if (ev.code === 4401 || ev.reason === "auth_expired") {
          this.emitStatus({
            mode: "auth_expired",
            authenticated: false,
            connected: false,
            text: "세션 만료 · 다시 로그인해 주세요"
          });
          return;
        }
        this.scheduleReconnect(`연결 종료 (${ev.code})`);
      };
    }

    scheduleReconnect(reason) {
      if (this.stopped || !this.shouldRunClient()) return;
      if (this.reconnectTimer) return;
      const wait = this.backoffMs;
      this.backoffMs = Math.min(this.backoffMs * 2, MAX_BACKOFF_MS);
      this.emitStatus({
        mode: "reconnecting",
        connected: false,
        text: `재연결 대기 (${Math.round(wait / 1000)}초 · ${reason})`
      });
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        this.connectNow();
      }, wait);
    }

    handleFrame(text) {
      let msg;
      try {
        msg = JSON.parse(text);
      } catch (_) {
        return;
      }
      if (!msg || typeof msg !== "object") return;

      const kind = String(msg.kind || "").toLowerCase();
      const type = String(msg.type || "").toLowerCase();
      const method = String(msg.method || "").toLowerCase();

      let isHello = false;
      if (
        kind === "hello_ack" ||
        type === "hello_ack" ||
        Object.prototype.hasOwnProperty.call(msg, "protocol_version") ||
        Object.prototype.hasOwnProperty.call(msg, "supported_protocol_versions") ||
        Object.prototype.hasOwnProperty.call(msg, "connection_id")
      ) {
        isHello = true;
        if (!this.helloResolved) {
          this.helloResolved = true;
          if (this.helloTimer) { clearTimeout(this.helloTimer); this.helloTimer = null; }
          this.triggerSync("hello_ack", true);
        }
      }

      if (msg.id != null && this.pending.has(msg.id)) {
        const waiter = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        clearTimeout(waiter.timer);
        if (msg.error) {
          waiter.reject(new Error((msg.error && msg.error.message) || "RPC 오류"));
        } else {
          waiter.resolve(msg.result);
        }
        return;
      }

      if (isHello) return;
      if (IGNORED_FRAME_KINDS.has(kind) || IGNORED_FRAME_KINDS.has(type) || IGNORED_FRAME_KINDS.has(method)) {
        return;
      }

      // Unsolicited real-time server push frame -> debounced in-band resync over open socket
      this.triggerSync("push", false);
    }

    rpc(method, params) {
      const socket = this.ws;
      if (!socket || socket.readyState !== WebSocket.OPEN) {
        return Promise.reject(new Error("WebSocket not open"));
      }
      const id = ++this.nextRpcId;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          this.pending.delete(id);
          reject(new Error(`RPC timeout: ${method}`));
        }, RPC_TIMEOUT_MS);
        this.pending.set(id, { resolve, reject, timer });
        try {
          socket.send(JSON.stringify({ jsonrpc: "2.0", id, method, params: params || {} }));
        } catch (err) {
          clearTimeout(timer);
          this.pending.delete(id);
          reject(err);
        }
      });
    }

    triggerSync(reason, immediate) {
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN || !this.helloResolved) return;
      if (immediate) {
        if (this.pushDebounceTimer) { clearTimeout(this.pushDebounceTimer); this.pushDebounceTimer = null; }
        this.runSync();
        return;
      }
      if (this.pushDebounceTimer) clearTimeout(this.pushDebounceTimer);
      this.pushDebounceTimer = setTimeout(() => {
        this.pushDebounceTimer = null;
        this.runSync();
      }, PUSH_DEBOUNCE_MS);
    }

    scheduleNextReconcile(anyLiveWorking) {
      if (this.reconcileTimer) clearTimeout(this.reconcileTimer);
      const waitMs = anyLiveWorking ? RECONCILE_ACTIVE_MS : RECONCILE_IDLE_MS;
      this.reconcileTimer = setTimeout(() => {
        this.reconcileTimer = null;
        this.triggerSync("reconcile", true);
      }, waitMs);
    }

    async runSync() {
      if (this.syncInFlight) {
        this.syncQueued = true;
        return;
      }
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN || !this.helloResolved) return;
      this.syncInFlight = true;
      try {
        const rosterRaw = (await this.rpc("bot.roster", {})) || {};
        const rosterList = Array.isArray(rosterRaw.agents) ? rosterRaw.agents : [];
        const firstAgentId = (rosterList[0] && rosterList[0].agentId) || "";

        let listedArr = null;
        try {
          const cmdRes = await this.rpc("bot.command", {
            agentId: firstAgentId,
            name: "listAgents",
            args: {}
          });
          listedArr = unwrapAgentsArray(cmdRes);
        } catch (_) {
          listedArr = null;
        }

        if (rosterList.length > 0 && (!listedArr || listedArr.length === 0)) {
          // Avoid state flap if listAgents temporarily returns empty
          this.scheduleNextReconcile(false);
          return;
        }

        const listedById = new Map();
        for (const item of listedArr || []) {
          if (!item || typeof item !== "object") continue;
          const id = item.id || item.agentId || "";
          if (id) listedById.set(id, item);
        }
        const rosterById = new Map();
        for (const row of rosterList) {
          if (!row || typeof row !== "object") continue;
          const id = row.agentId || "";
          if (id) rosterById.set(id, row);
        }

        const allIds = new Set([...listedById.keys(), ...rosterById.keys()]);
        const bots = [];
        for (const id of allIds) {
          bots.push(normalizeBot(id, listedById.get(id), rosterById.get(id)));
        }
        bots.sort((a, b) => (b.lastActivityMs || 0) - (a.lastActivityMs || 0));

        this.backoffMs = INITIAL_BACKOFF_MS;
        this.lastRawBots = bots;
        await this.syncToLocalServer(bots, false);

        const anyLiveWorking = bots.some((b) => LIVE_WORKING_STATES.has(b.state));
        this.scheduleNextReconcile(anyLiveWorking);
      } catch (err) {
        // If RPC failed on an apparently open socket, close to force clean reconnect
        if (this.ws && this.ws.readyState === WebSocket.OPEN) {
          try { this.ws.close(4001, "rpc_failed"); } catch (_) {}
        }
      } finally {
        this.syncInFlight = false;
        if (this.syncQueued && this.ws && this.ws.readyState === WebSocket.OPEN) {
          this.syncQueued = false;
          this.triggerSync("queued", false);
        }
      }
    }

    scheduleDoneHoldExpiry() {
      if (this.holdExpireTimer) {
        clearTimeout(this.holdExpireTimer);
        this.holdExpireTimer = null;
      }
      let earliest = Infinity;
      for (const [, hold] of this.doneHold) {
        if (hold.untilMs < earliest) earliest = hold.untilMs;
      }
      if (!Number.isFinite(earliest)) return;
      const waitMs = Math.max(200, earliest - Date.now() + 150);
      this.holdExpireTimer = setTimeout(() => {
        this.holdExpireTimer = null;
        if (this.lastRawBots.length > 0) {
          this.syncToLocalServer(this.lastRawBots, true).catch(() => {});
        }
      }, waitMs);
    }

    async postStatus(payload) {
      const r = await fetch("/api/grokbot/status", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      });
      if (!r.ok) return null;
      return r.json().catch(() => null);
    }

    async syncToLocalServer(rawBots, fromTimer) {
      if (!rawBots || rawBots.length === 0) {
        this.emitStatus({
          mode: "realtime",
          authenticated: true,
          connected: true,
          botCount: 0,
          activeCount: 0,
          text: "실시간 WS 연결됨 · 등록된 봇 없음"
        });
        return;
      }

      const now = Date.now();
      const effectiveBots = rawBots.map((b) => {
        const prev = this.observedRaw.get(b.botId);
        if (!fromTimer && this.initialSynced && prev) {
          const finishedFromWorking = LIVE_WORKING_STATES.has(prev.rawState) && b.state === "idle";
          const fastTurnFinished =
            prev.rawState === "idle" &&
            b.state === "idle" &&
            b.lastActivityMs > prev.lastActivityMs &&
            now - b.lastActivityMs >= 0 &&
            now - b.lastActivityMs <= 90000 &&
            b.message &&
            b.message !== prev.message;
          if (finishedFromWorking || fastTurnFinished) {
            this.doneHold.set(b.botId, {
              untilMs: now + DONE_HOLD_MS,
              syntheticActMs: Math.max(b.lastActivityMs, now)
            });
          } else if (ACTIVE_STATES.has(b.state)) {
            this.doneHold.delete(b.botId);
          }
        }
        if (!fromTimer) {
          this.observedRaw.set(b.botId, {
            rawState: b.state,
            lastActivityMs: b.lastActivityMs,
            message: b.message
          });
        }

        const hold = this.doneHold.get(b.botId);
        if (hold && now < hold.untilMs && b.state === "idle") {
          return Object.assign({}, b, { state: "done", lastActivityMs: hold.syntheticActMs });
        }
        if (hold && now >= hold.untilMs) {
          this.doneHold.delete(b.botId);
          return Object.assign({}, b, { lastActivityMs: Math.max(b.lastActivityMs, hold.syntheticActMs) });
        }
        return b;
      });

      effectiveBots.sort((a, b) => (b.lastActivityMs || 0) - (a.lastActivityMs || 0));
      if (this.doneHold.size > 0) this.scheduleDoneHoldExpiry();

      const newest = effectiveBots[0];
      const anyActive = effectiveBots.some((b) => ACTIVE_STATES.has(b.state));
      let pushedStore = null;
      let pushedOk = true;

      try {
        if (!this.initialSynced) {
          pushedStore = await this.postStatus({
            bots: effectiveBots.map(botPayload),
            replaceAll: true
          });
          pushedOk = !!pushedStore;
          if (pushedOk) {
            this.lastSent.clear();
            for (const b of effectiveBots) this.lastSent.set(b.botId, { sig: botSignature(b), ts: now });
            this.lastNewestBotId = newest.botId;
            this.initialSynced = true;
          }
        } else {
          const toPush = [];
          for (const b of effectiveBots) {
            const prev = this.lastSent.get(b.botId);
            const sig = botSignature(b);
            const changed = !prev || prev.sig !== sig;
            const needsKeepalive = LIVE_WORKING_STATES.has(b.state) && (!prev || now - prev.ts >= KEEPALIVE_PUSH_MS);
            if (changed || needsKeepalive) toPush.push(b);
          }
          if (toPush.length > 0) {
            if (toPush.length === 1 && !anyActive && toPush[0].botId === newest.botId) {
              pushedStore = await this.postStatus(botPayload(toPush[0]));
              pushedOk = !!pushedStore;
            } else {
              pushedStore = await this.postStatus({
                bots: toPush.map(botPayload),
                replaceAll: false
              });
              pushedOk = !!pushedStore;
              if (pushedOk && !anyActive && newest.botId !== this.lastNewestBotId) {
                const s2 = await this.postStatus(botPayload(newest));
                if (s2) pushedStore = s2;
              }
            }
            if (pushedOk) {
              for (const b of toPush) this.lastSent.set(b.botId, { sig: botSignature(b), ts: now });
              this.lastNewestBotId = newest.botId;
            }
          } else if (!anyActive && newest.botId !== this.lastNewestBotId) {
            pushedStore = await this.postStatus(botPayload(newest));
            pushedOk = !!pushedStore;
            if (pushedOk) {
              this.lastSent.set(newest.botId, { sig: botSignature(newest), ts: now });
              this.lastNewestBotId = newest.botId;
            }
          }
        }
      } catch (_) {
        pushedOk = false;
      }

      if (!pushedOk) this.initialSynced = false;
      if (pushedStore && pushedStore.bots) {
        try { this.onStoreSynced(pushedStore); } catch (_) {}
      }

      const activeCount = effectiveBots.filter((b) => ACTIVE_STATES.has(b.state)).length;
      this.emitStatus({
        mode: "realtime",
        authenticated: true,
        connected: true,
        botCount: effectiveBots.length,
        activeCount,
        text: activeCount > 0
          ? `실시간 WS · 봇 ${effectiveBots.length}대 (${activeCount}명 활동)`
          : `실시간 WS · 봇 ${effectiveBots.length}대`
      });
    }
  }

  window.GrokRealtimeClient = GrokRealtimeClient;
})();
