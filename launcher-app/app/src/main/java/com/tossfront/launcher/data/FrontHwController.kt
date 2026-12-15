package com.tossfront.launcher.data

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware bridge only.
 * LED policy and NFC-to-PC behavior live in card packs, which exchange commands
 * through widget storage. This class applies LED commands and moves NFC UID events.
 */
class FrontHwController(
    private val app: Application
) {
    companion object {
        private const val TAG = "FrontHw"
        private const val DISCOVERY_PORT = 17866
        private const val WIDGETS_URL = "http://127.0.0.1:8080/api/widgets"
        private const val NFC_FEATURE_ENABLED = true
    }

    private val dir = File(app.filesDir, "front_hw").apply { mkdirs() }
    private val ledCmd = File(dir, "led.cmd")
    private val ledLast = File(dir, "led.lastcmd")
    private val hwStatusFile = File(dir, "hw.status")
    private val nfcEventFile = File(dir, "nfc.event")
    private val nfcCfg = File(dir, "nfc.cfg")
    private val nfcTarget = File(dir, "nfc.target")
    private val nfcTokenFile = File(dir, "nfc.token")
    private val feedbackReq = File(dir, "feedback.req")
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    @Volatile private var discoveredHost: String = ""
    @Volatile private var lastEventSig: String = ""
    @Volatile private var lastBridgeRequestId: String = ""
    @Volatile private var lastConfigSig: String = ""
    @Volatile private var lastLedSig: String = ""
    @Volatile private var lastStatusSig: String = ""
    @Volatile private var helperStartAtMs = 0L
    @Volatile private var lastResult: String = ""
    private val started = AtomicBoolean(false)
    private var scope: CoroutineScope? = null

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        this.scope = scope
        restoreLastLedCommand()
        if (NFC_FEATURE_ENABLED) {
            scope.launch(Dispatchers.IO) { discoveryLoop() }
        } else {
            runCatching { nfcCfg.writeText("enabled=0\nfeedback=0\nmodel=P2\n") }
        }
        scope.launch(Dispatchers.IO) { bridgeLoop() }
    }

    fun onGrokSfx(state: String) {
        val current = scope ?: return
        current.launch(Dispatchers.IO) {
            publishWidget(
                "front_grok_sfx",
                JSONObject()
                    .put("state", state)
                    .put("at", System.currentTimeMillis())
            )
        }
    }

    private suspend fun bridgeLoop() {
        while (true) {
            runCatching { tickBridge() }.onFailure {
                Log.w(TAG, "hardware bridge tick failed", it)
            }
            delay(500L)
        }
    }

    private suspend fun tickBridge() {
        if (!helperAlive()) tryStartHelper()
        val widgets = fetchWidgets()
        applyLedCommand(widgets.optJSONObject("front_led_cmd"))
        if (NFC_FEATURE_ENABLED) {
            applyNfcConfig(widgets.optJSONObject("front_nfc_config"))
            handleBridgeRequest(widgets.optJSONObject("front_nfc_bridge"))
            publishNfcEvent()
        }
        publishHardwareStatus()
    }

    private fun restoreLastLedCommand() {
        val saved = runCatching { ledLast.readText() }.getOrDefault("")
        if (saved.isNotBlank() && !ledCmd.exists()) {
            runCatching { ledCmd.writeText(saved) }
        }
    }

    private fun applyLedCommand(cmd: JSONObject?) {
        if (cmd == null) return
        val enabled = cmd.optBoolean("enabled", true)
        val state = cmd.optString("state", "idle")
        val r = cmd.optInt("r", 0).coerceIn(0, 255)
        val g = cmd.optInt("g", 0).coerceIn(0, 255)
        val b = cmd.optInt("b", 0).coerceIn(0, 255)
        val mode = cmd.optString("mode", "solid").ifBlank { "solid" }
        val period = cmd.optInt("period", 8).coerceIn(2, 40)
        val text = buildString {
            append("enabled=").append(if (enabled) 1 else 0).append('\n')
            append("state=").append(state).append('\n')
            append("r=").append(r).append('\n')
            append("g=").append(g).append('\n')
            append("b=").append(b).append('\n')
            append("mode=").append(mode).append('\n')
            append("period=").append(period).append('\n')
        }
        val sig = text + cmd.optLong("seq", 0L)
        if (sig == lastLedSig && ledCmd.exists()) return
        lastLedSig = sig
        dir.mkdirs()
        val tmp = File(dir, "led.cmd.tmp")
        runCatching {
            tmp.writeText(text)
            if (ledCmd.exists()) ledCmd.delete()
            tmp.renameTo(ledCmd)
            ledLast.writeText(text)
        }
        if (!helperAlive()) tryDirectLedWrite(enabled, r, g, b)
    }

    private fun applyNfcConfig(cfg: JSONObject?) {
        if (cfg == null) return
        val text = "enabled=${if (cfg.optBoolean("enabled", true)) 1 else 0}\n" +
            "feedback=${if (cfg.optBoolean("feedback", true)) 1 else 0}\n" +
            "model=${cfg.optString("model", "P2").ifBlank { "P2" }}\n"
        if (text == lastConfigSig && nfcCfg.exists()) return
        lastConfigSig = text
        runCatching { nfcCfg.writeText(text) }
    }

    private suspend fun handleBridgeRequest(req: JSONObject?) {
        if (req == null) return
        val requestId = req.optString("requestId").ifBlank { req.optLong("receivedAtMs", 0L).toString() }
        if (requestId.isBlank() || requestId == lastBridgeRequestId) return
        lastBridgeRequestId = requestId
        when (req.optString("op")) {
            "simulate" -> {
                val uid = req.optString("uid", "SIM0TEST01").ifBlank { "SIM0TEST01" }
                val type = req.optString("type", "NFC").ifBlank { "NFC" }
                dir.mkdirs()
                val body = "uid=$uid\ntype=$type\nraw=SIM\nts=${System.currentTimeMillis() / 1000}\nsimulated=1\n"
                runCatching { nfcEventFile.writeText(body) }
                lastEventSig = ""
            }
            "forward" -> forwardTag(req, requestId)
            "ping" -> pingPcListener(req, requestId)
        }
    }

    private suspend fun pingPcListener(req: JSONObject, requestId: String) {
        val host = req.optString("host").trim().ifBlank {
            if (req.optBoolean("autoDiscover", true)) {
                discoveredHost.ifBlank { runCatching { nfcTarget.readText().trim() }.getOrDefault("") }
            } else {
                runCatching { nfcTarget.readText().trim() }.getOrDefault("")
            }
        }
        val port = req.optInt("port", 17865).coerceIn(1, 65535)
        val token = req.optString("token").trim()
        if (host.isBlank()) {
            publishWidget(
                "front_nfc_ping",
                JSONObject()
                    .put("requestId", requestId)
                    .put("ok", false)
                    .put("host", "")
                    .put("port", port)
                    .put("message", "PC 주소가 설정되지 않았고 자동 검색된 PC도 없습니다.")
                    .put("at", System.currentTimeMillis())
            )
            return
        }
        val resObj = withContext(Dispatchers.IO) {
            runCatching {
                val builder = Request.Builder().url("http://$host:$port/api/health").get()
                if (token.isNotBlank()) builder.header("X-Front-Token", token)
                http.newCall(builder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val parsed = runCatching { JSONObject(raw) }.getOrNull()
                    val ok = resp.isSuccessful && (parsed?.optBoolean("ok", true) ?: true)
                    val pcName = parsed?.optString("pcName", "").orEmpty()
                    val tokenOk = parsed?.optBoolean("tokenValid", true) ?: true
                    val cardCount = parsed?.optInt("registeredCount", 0) ?: 0
                    val msg = when {
                        !resp.isSuccessful && resp.code == 403 -> "토큰 불일치 (HTTP 403)"
                        !resp.isSuccessful -> "HTTP ${resp.code} 응답 오류"
                        !tokenOk -> "PC 연결됨 · 공유 토큰 불일치"
                        pcName.isNotBlank() -> "연결됨 · $pcName (등록 카드 ${cardCount}개)"
                        else -> "연결됨 · $host:$port"
                    }
                    JSONObject()
                        .put("requestId", requestId)
                        .put("ok", ok && tokenOk)
                        .put("host", host)
                        .put("port", port)
                        .put("pcName", pcName)
                        .put("tokenValid", tokenOk)
                        .put("registeredCount", cardCount)
                        .put("message", msg)
                        .put("at", System.currentTimeMillis())
                }
            }.getOrElse { err ->
                JSONObject()
                    .put("requestId", requestId)
                    .put("ok", false)
                    .put("host", host)
                    .put("port", port)
                    .put("message", "연결 실패 ($host:$port): ${err.message ?: err.javaClass.simpleName}")
                    .put("at", System.currentTimeMillis())
            }
        }
        publishWidget("front_nfc_ping", resObj)
    }

    private suspend fun forwardTag(req: JSONObject, requestId: String) {
        val uid = req.optString("uid").trim().uppercase()
        val type = req.optString("type", "NFC").ifBlank { "NFC" }
        if (uid.isBlank()) {
            publishResult(requestId, uid, type, false, "UID가 없습니다.")
            return
        }
        val host = req.optString("host").trim().ifBlank {
            if (req.optBoolean("autoDiscover", true)) {
                discoveredHost.ifBlank { runCatching { nfcTarget.readText().trim() }.getOrDefault("") }
            } else {
                runCatching { nfcTarget.readText().trim() }.getOrDefault("")
            }
        }
        if (host.isBlank()) {
            publishResult(requestId, uid, type, false, "PC 주소를 찾지 못했습니다.")
            return
        }
        val token = req.optString("token").trim()
        if (token.isBlank()) {
            publishResult(requestId, uid, type, false, "공유 토큰이 없습니다.")
            return
        }
        val port = req.optInt("port", 17865).coerceIn(1, 65535)
        val payload = JSONObject()
            .put("uid", uid)
            .put("type", type)
            .put("device", "toss-front-1.5")
            .put("ts", System.currentTimeMillis())
            .put("simulated", req.optBoolean("simulated", false))
            .toString()
        var lastError = ""
        repeat(3) { attempt ->
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
                    val httpReq = Request.Builder()
                        .url("http://$host:$port/api/nfc")
                        .header("X-Front-Token", token)
                        .post(body)
                        .build()
                    http.newCall(httpReq).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val parsed = runCatching { JSONObject(text) }.getOrNull()
                        if (resp.isSuccessful) {
                            val summary = parsed?.optString("summary", "").orEmpty()
                            val cardName = parsed?.optString("cardName", "").orEmpty()
                            val matched = parsed?.optBoolean("matched", false) ?: false
                            val label = when {
                                matched && cardName.isNotBlank() && summary.isNotBlank() -> "실행 완료 · $cardName ($summary)"
                                matched && cardName.isNotBlank() -> "실행 완료 · $cardName"
                                !matched -> "미등록 태그 전달 · $uid (PC에서 등록 가능)"
                                else -> "전송 완료 · $uid · $type"
                            }
                            Triple(true, label.take(180), parsed)
                        } else {
                            val errMsg = parsed?.optString("error", "").orEmpty().ifBlank { text }
                            Triple(false, "전송 실패 HTTP ${resp.code} · $errMsg".take(180), parsed)
                        }
                    }
                }.getOrElse { Triple(false, "전송 실패: ${it.message ?: it.javaClass.simpleName}", null) }
            }
            if (result.first) {
                lastResult = result.second
                if (req.optBoolean("feedback", true)) {
                    runCatching { feedbackReq.writeText(System.currentTimeMillis().toString()) }
                }
                publishResult(
                    requestId = requestId,
                    uid = uid,
                    type = type,
                    ok = true,
                    message = result.second,
                    matched = result.third?.optBoolean("matched", false) ?: false,
                    cardName = result.third?.optString("cardName", "").orEmpty()
                )
                return
            }
            lastError = result.second
            delay(400L * (attempt + 1))
        }
        lastResult = lastError.ifBlank { "전송 실패" }
        publishResult(requestId, uid, type, false, lastResult)
    }

    private fun publishResult(
        requestId: String,
        uid: String,
        type: String,
        ok: Boolean,
        message: String,
        matched: Boolean = false,
        cardName: String = ""
    ) {
        publishWidget(
            "front_nfc_result",
            JSONObject()
                .put("requestId", requestId)
                .put("uid", uid)
                .put("type", type)
                .put("ok", ok)
                .put("matched", matched)
                .put("cardName", cardName)
                .put("message", message)
                .put("at", System.currentTimeMillis())
        )
    }

    private fun publishNfcEvent() {
        if (!nfcEventFile.exists()) return
        val text = runCatching { nfcEventFile.readText() }.getOrDefault("")
        if (text.isBlank() || text == lastEventSig) return
        lastEventSig = text
        val map = parseKv(text)
        val uid = map["uid"].orEmpty().trim().uppercase()
        if (uid.isBlank() || uid.startsWith("POLL")) return
        publishWidget(
            "front_nfc_event",
            JSONObject()
                .put("uid", uid)
                .put("type", map["type"].orEmpty().ifBlank { "NFC" })
                .put("simulated", map["simulated"] == "1")
                .put("ts", map["ts"].orEmpty())
                .put("seq", text.hashCode().toString() + "-" + System.currentTimeMillis())
        )
    }

    private fun publishHardwareStatus() {
        val map = readKv(hwStatusFile)
        val helper = readHelperStatus(map)
        val direct = lastDirectError
        val status = JSONObject()
            .put("helperAlive", helper.alive)
            .put("red", helper.red)
            .put("green", helper.green)
            .put("blue", helper.blue)
            .put("nfc", if (NFC_FEATURE_ENABLED) helper.nfc else "disabled")
            .put("nfcError", if (NFC_FEATURE_ENABLED) helper.nfcError else "")
            .put("discoveredHost", if (NFC_FEATURE_ENABLED) discoveredHost else "")
            .put("targetHost", if (NFC_FEATURE_ENABLED) runCatching { nfcTarget.readText().trim() }.getOrDefault("") else "")
            .put("savedToken", if (NFC_FEATURE_ENABLED) runCatching { nfcTokenFile.readText().trim() }.getOrDefault("") else "")
            .put("directError", direct)
            .put("lastResult", lastResult)
            .put(
                "text",
                "LED 브리지 · ${if (helper.alive) "하드웨어 도우미" else "도우미 꺼짐"}" +
                    " · R${helper.red} G${helper.green} B${helper.blue}" +
                    (if (NFC_FEATURE_ENABLED) " · NFC ${helper.nfc.ifBlank { "상태 없음" }}" else " · NFC 비활성화 (1.0.4 예정)") +
                    if (!helper.alive && direct.isNotBlank()) " · LED 실패: $direct" else ""
            )
        val sig = status.toString()
        if (sig == lastStatusSig) return
        lastStatusSig = sig
        publishWidget("front_hw_status", status)
    }

    @Volatile private var lastDirectError: String = ""

    private fun tryDirectLedWrite(enabled: Boolean, r: Int, g: Int, b: Int) {
        val rr = if (enabled) r else 0
        val gg = if (enabled) g else 0
        val bb = if (enabled) b else 0
        try {
            File("/sys/class/leds/red/brightness").writeText(rr.toString())
            File("/sys/class/leds/green/brightness").writeText(gg.toString())
            File("/sys/class/leds/blue/brightness").writeText(bb.toString())
            lastDirectError = ""
        } catch (e: Exception) {
            lastDirectError = e.message ?: e.javaClass.simpleName
        }
    }

    private data class HelperStatus(
        val alive: Boolean,
        val red: String,
        val green: String,
        val blue: String,
        val nfc: String,
        val nfcError: String
    )

    private fun readHelperStatus(map: Map<String, String> = readKv(hwStatusFile)): HelperStatus {
        val heartbeat = map["heartbeat"]?.toLongOrNull() ?: 0L
        val nowSec = System.currentTimeMillis() / 1000L
        val alive = map["helper"] == "1" && heartbeat > 0L && (nowSec - heartbeat) <= 8L
        return HelperStatus(
            alive = alive,
            red = map["red"] ?: "?",
            green = map["green"] ?: "?",
            blue = map["blue"] ?: "?",
            nfc = map["nfc"] ?: "",
            nfcError = map["nfcError"] ?: ""
        )
    }

    private fun helperAlive(): Boolean = readHelperStatus().alive

    private fun tryStartHelper() {
        val now = System.currentTimeMillis()
        if (now - helperStartAtMs < 8000L) return
        helperStartAtMs = now
        val script = "/data/local/tmp/front-hw/front_hw_helper.sh"
        val launch = "if [ -f $script ]; then /system/bin/sh $script >/data/local/tmp/front-hw/helper.stdout 2>&1 & fi"
        val attempts = listOf(
            arrayOf("/system/bin/phh-su", "0", "/system/bin/sh", "-c", launch),
            arrayOf("/system/bin/phh-su", "-c", launch),
            arrayOf("sh", "-c", launch)
        )
        for (cmd in attempts) {
            val result = runCatching {
                val proc = Runtime.getRuntime().exec(cmd)
                val finished = proc.waitFor(1500, TimeUnit.MILLISECONDS)
                val err = proc.errorStream.bufferedReader().readText().trim()
                val out = proc.inputStream.bufferedReader().readText().trim()
                "cmd=${cmd.joinToString(" ")} finished=$finished err=$err out=$out"
            }.getOrElse { "cmd=${cmd.joinToString(" ")} 실패: ${it.message}" }
            Log.i(TAG, "helper start attempt: $result")
            runCatching { File(dir, "helper.start.log").appendText(result + "\n") }
        }
    }

    private suspend fun discoveryLoop() {
        var lock: WifiManager.MulticastLock? = null
        runCatching {
            val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            lock = wifi.createMulticastLock("front-hw-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket(DISCOVERY_PORT).apply {
                soTimeout = 1500
                broadcast = true
                reuseAddress = true
            }
            val buf = ByteArray(512)
            while (true) {
                val packet = DatagramPacket(buf, buf.size)
                val got = runCatching {
                    socket.receive(packet)
                    true
                }.getOrDefault(false)
                if (got) {
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg.startsWith("FRONTPC1")) {
                        val ip = packet.address?.hostAddress.orEmpty()
                        if (ip.isNotBlank() && isLocalAddress(ip)) discoveredHost = ip
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "discovery stopped: ${e.message}")
        } finally {
            runCatching { socket?.close() }
            runCatching { lock?.release() }
        }
    }

    private fun isLocalAddress(ip: String): Boolean {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.") ||
            ip.startsWith("100.") || ip.startsWith("127.") || ip.startsWith("169.254.")
    }

    private fun fetchWidgets(): JSONObject {
        return runCatching {
            val conn = (URL(WIDGETS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 1500
                requestMethod = "GET"
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            JSONObject(body)
        }.getOrDefault(JSONObject())
    }

    private fun publishWidget(key: String, payload: JSONObject) {
        runCatching {
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("http://127.0.0.1:8080/api/widgets/$key")
                .post(body)
                .build()
            http.newCall(req).execute().use { it.body?.string() }
        }.onFailure {
            Log.w(TAG, "widget publish failed: $key", it)
        }
    }

    private fun readKv(file: File): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return parseKv(runCatching { file.readText() }.getOrDefault(""))
    }

    private fun parseKv(text: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        text.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
        return map
    }
}
