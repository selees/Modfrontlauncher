package com.tossfront.launcher.data

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class GrokBotStatusEntry(
    val botId: String,
    val character: String,
    val name: String,
    val state: String,       // working | thinking | needs_you | done | idle
    val message: String,
    val lastActivityMs: Long
) {
    fun signature(): String = "$botId|$character|$name|$state|$message|$lastActivityMs"

    fun toJson(): JSONObject = JSONObject().apply {
        put("botId", botId)
        put("character", character)
        put("name", name)
        put("state", state)
        put("message", message)
        if (lastActivityMs > 0L) put("lastActivityMs", lastActivityMs)
    }
}

data class GrokBotPollResult(
    val bots: List<GrokBotStatusEntry>,
    val authError: Boolean = false,
    val errorMessage: String = ""
)

class GrokBotClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "GrokBotClient"
        private const val WS_URL = "wss://grok.com/ws/bot/"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.6099.230 Mobile Safari/537.36"

        val ACTIVE_STATES = setOf("working", "thinking", "needs_you", "done")

        private val CHARACTER_MAP = mapOf(
            "리오" to "rio",
            "히마리" to "himari",
            "히비키" to "hibiki",
            "유즈" to "yuzu",
            "유우카" to "yuuka",
            "하레" to "hare",
            "모모이" to "momoi",
            "노아" to "noa",
            "아야네" to "ayane",
            "미카" to "mika"
        )

        fun hasSessionCookies(cookieHeader: String?): Boolean {
            if (cookieHeader.isNullOrBlank()) return false
            val pairs = cookieHeader.split(";").map { it.trim() }
            return pairs.any {
                it.startsWith("sso=") && it.substringAfter("sso=").isNotBlank()
            } || pairs.any {
                it.startsWith("sso-rw=") && it.substringAfter("sso-rw=").isNotBlank()
            }
        }
    }

    suspend fun fetchLiveStatuses(cookieHeader: String): GrokBotPollResult = withContext(Dispatchers.IO) {
        if (cookieHeader.isBlank()) {
            return@withContext GrokBotPollResult(emptyList(), authError = true, errorMessage = "로그인 필요")
        }

        val req = Request.Builder()
            .url(WS_URL)
            .header("Cookie", cookieHeader)
            .header("Origin", "https://grok.com")
            .header("User-Agent", USER_AGENT)
            .build()

        val opened = CompletableDeferred<WebSocket>()
        val helloAck = CompletableDeferred<Unit>()
        val pending = ConcurrentHashMap<Int, CompletableDeferred<Any?>>()
        val nextId = AtomicInteger(0)
        var httpFailureCode = 0
        var stage = "ws_open"

        fun handleFrame(frameKind: String, text: String) {
            val msg = runCatching { JSONObject(text) }.getOrNull()
            if (msg == null) {
                Log.i(TAG, "recv $frameKind non-json len=${text.length}")
                return
            }
            val keys = msg.keys().asSequence().toList().joinToString(",")
            val kind = msg.optString("kind", "")
            val type = msg.optString("type", "")
            Log.i(TAG, "recv $frameKind keys=[$keys] kind=$kind type=$type hasId=${msg.has("id")}")
            if (kind == "hello_ack" ||
                type == "hello_ack" ||
                msg.has("protocol_version") ||
                msg.has("supported_protocol_versions") ||
                msg.has("connection_id")
            ) {
                if (!helloAck.isCompleted) helloAck.complete(Unit)
            }
            if (msg.has("id") && !msg.isNull("id")) {
                val id = msg.optInt("id", -1)
                val waiter = pending.remove(id)
                if (waiter != null) {
                    if (msg.has("error") && !msg.isNull("error")) {
                        val errObj = msg.optJSONObject("error")
                        val errMsg = errObj?.optString("message", "RPC 오류") ?: "RPC 오류"
                        waiter.completeExceptionally(IllegalStateException(errMsg))
                    } else {
                        waiter.complete(msg.opt("result"))
                    }
                }
            }
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "ws opened http=${response.code}")
                if (!opened.isCompleted) opened.complete(webSocket)
                val hello = JSONObject().apply {
                    put("protocol_version", "1.0.0")
                    put("kind", "bot_client")
                    put("capabilities", JSONArray())
                }
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleFrame("text", text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleFrame("bin", bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                httpFailureCode = response?.code ?: 0
                Log.w(TAG, "ws failure stage=$stage http=$httpFailureCode err=${t.message}")
                val err = IllegalStateException(
                    if (httpFailureCode in listOf(401, 403)) "세션 만료 ($httpFailureCode)" else (t.message ?: "연결 실패")
                )
                if (!opened.isCompleted) opened.completeExceptionally(err)
                if (!helloAck.isCompleted) helloAck.completeExceptionally(err)
                pending.values.forEach { if (!it.isCompleted) it.completeExceptionally(err) }
                pending.clear()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "ws closed code=$code reason=$reason")
                val err = IllegalStateException("연결 종료 ($code)")
                if (!helloAck.isCompleted) helloAck.completeExceptionally(err)
                pending.values.forEach { if (!it.isCompleted) it.completeExceptionally(err) }
                pending.clear()
            }
        }

        val ws = client.newWebSocket(req, listener)
        try {
            stage = "ws_open"
            withTimeout(10_000L) { opened.await() }
            stage = "hello_ack"
            withTimeout(10_000L) { helloAck.await() }

            suspend fun rpc(method: String, params: JSONObject): Any? {
                stage = "rpc:$method"
                val id = nextId.incrementAndGet()
                val deferred = CompletableDeferred<Any?>()
                pending[id] = deferred
                val frame = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", method)
                    put("params", params)
                }
                ws.send(frame.toString())
                return withTimeout(12_000L) { deferred.await() }
            }

            val rosterRaw = rpc("bot.roster", JSONObject()) as? JSONObject ?: JSONObject()
            val rosterArr = rosterRaw.optJSONArray("agents") ?: JSONArray()
            Log.i(TAG, "bot.roster count=${rosterArr.length()}")
            val rosterList = mutableListOf<JSONObject>()
            for (i in 0 until rosterArr.length()) {
                rosterArr.optJSONObject(i)?.let { rosterList.add(it) }
            }

            val firstAgentId = rosterList.firstOrNull()?.optString("agentId", "").orEmpty()
            val listedArr = runCatching {
                val cmdRes = rpc(
                    "bot.command",
                    JSONObject().apply {
                        put("agentId", firstAgentId)
                        put("name", "listAgents")
                        put("args", JSONObject())
                    }
                )
                unwrapAgentsArray(cmdRes)
            }.getOrNull()

            if (rosterList.isNotEmpty() && (listedArr == null || listedArr.length() == 0)) {
                Log.w(TAG, "listAgents empty/failed while roster=${rosterList.size}; skipping poll to avoid state flap")
                return@withContext GrokBotPollResult(
                    bots = emptyList(),
                    errorMessage = "listAgents 응답 대기"
                )
            }

            val safeListedArr = listedArr ?: JSONArray()
            val listedById = LinkedHashMap<String, JSONObject>()
            for (i in 0 until safeListedArr.length()) {
                val item = safeListedArr.optJSONObject(i) ?: continue
                val id = item.optString("id", "").ifBlank { item.optString("agentId", "") }
                if (id.isNotBlank()) listedById[id] = item
            }
            val rosterById = LinkedHashMap<String, JSONObject>()
            rosterList.forEach { row ->
                val id = row.optString("agentId", "")
                if (id.isNotBlank()) rosterById[id] = row
            }

            val allIds = LinkedHashSet<String>().apply {
                addAll(listedById.keys)
                addAll(rosterById.keys)
            }

            val bots = allIds.mapNotNull { id ->
                normalizeBot(id, listedById[id], rosterById[id])
            }.sortedByDescending { it.lastActivityMs }

            GrokBotPollResult(bots = bots)
        } catch (e: Exception) {
            Log.w(TAG, "poll error at stage=$stage: ${e.message}")
            val isAuth = httpFailureCode in listOf(401, 403) ||
                (e.message?.contains("401") == true) ||
                (e.message?.contains("403") == true) ||
                (e.message?.contains("세션 만료") == true) ||
                (e.message?.contains("unauthorized", ignoreCase = true) == true)
            GrokBotPollResult(
                bots = emptyList(),
                authError = isAuth,
                errorMessage = "[$stage] ${e.message ?: "상태 조회 실패"}"
            )
        } finally {
            runCatching { ws.close(1000, "done") }
        }
    }

    suspend fun pushToLocalRustServer(payload: JSONObject): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val body = payload.toString().toRequestBody(mediaType)
            val req = Request.Builder()
                .url("http://127.0.0.1:${RustServerBridge.DEFAULT_PORT}/api/grokbot/status")
                .post(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun unwrapAgentsArray(raw: Any?): JSONArray? {
        if (raw == null || raw === JSONObject.NULL) return null
        if (raw is JSONArray) return raw
        if (raw is String) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) return runCatching { JSONArray(trimmed) }.getOrNull()
            if (trimmed.startsWith("{")) return runCatching { unwrapAgentsArray(JSONObject(trimmed)) }.getOrNull()
            return null
        }
        if (raw is JSONObject) {
            raw.optJSONArray("agents")?.let { return it }
            raw.optJSONArray("result")?.let { return it }
            raw.optJSONArray("value")?.let { return it }
            raw.opt("result")?.takeIf { it !== raw }?.let { return unwrapAgentsArray(it) }
        }
        return null
    }

    private fun normalizeBot(id: String, agent: JSONObject?, rosterRow: JSONObject?): GrokBotStatusEntry? {
        val rawName = agent?.optString("name", "").orEmpty()
            .ifBlank { rosterRow?.optString("name", "").orEmpty() }
            .trim()
            .ifBlank { id }
        val knownChar = CHARACTER_MAP[rawName]
        val character = knownChar ?: "default"
        val botId = knownChar ?: sanitizeId(id.ifBlank { rawName })

        val rosterStatus = rosterRow?.optString("status", "").orEmpty().lowercase(Locale.US)
        val isRunning = asBool(agent?.opt("isRunning")) ||
            asBool(agent?.opt("isRunningTurn")) ||
            rosterStatus == "running"
        val isComposing = asBool(agent?.opt("isComposingMessage"))
        val unreadCount = asLong(agent?.opt("unreadCount"))
        val hasUnread = asBool(agent?.opt("hasUnread")) || unreadCount > 0L
        val hasAwaiting = agent?.opt("awaitingUserResponse").let { it != null && it !== JSONObject.NULL }
        val hasHandoff = agent?.opt("boxHandoff").let { it != null && it !== JSONObject.NULL }
        val needsAttention = hasAwaiting || hasHandoff

        val state = when {
            needsAttention -> "needs_you"
            isComposing && !isRunning -> "thinking"
            isRunning || isComposing || rosterStatus == "running" -> "working"
            hasUnread -> "done"
            else -> "idle"
        }

        val activityRaw = agent?.opt("currentActivity")
        val detail = when (activityRaw) {
            is JSONObject -> activityRaw.optString("detail", "").trim()
            is String -> activityRaw.trim()
            else -> ""
        }
        val preview = extractPreview(agent?.opt("lastMessagePreview"))
            .ifBlank { extractPreview(agent?.opt("lastEntry")) }
        val message = (detail.ifBlank { preview })
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)

        val updatedMs = normalizeEpochMs(
            asLong(agent?.opt("updatedAt")).takeIf { it > 0L }
                ?: asLong(rosterRow?.opt("lastTurnAt"))
        )

        return GrokBotStatusEntry(
            botId = botId,
            character = character,
            name = rawName,
            state = state,
            message = message,
            lastActivityMs = updatedMs
        )
    }

    private fun extractPreview(raw: Any?): String {
        if (raw == null || raw === JSONObject.NULL) return ""
        if (raw is String) return raw.trim()
        if (raw is JSONObject) {
            val direct = raw.optString("text", "").ifBlank {
                raw.optString("preview", "").ifBlank {
                    raw.optString("message", "")
                }
            }
            if (direct.isNotBlank() && !direct.startsWith("{")) return direct.trim()
            raw.optJSONObject("text")?.optString("text", "")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        }
        return ""
    }

    private fun asBool(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.equals("true", ignoreCase = true) || v == "1"
        else -> false
    }

    private fun asLong(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun normalizeEpochMs(v: Long): Long = when {
        v <= 0L -> 0L
        v < 1_000_000_000_000L -> v * 1000L
        else -> v
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .take(48)
        return cleaned.ifBlank { "bot" }
    }
}
