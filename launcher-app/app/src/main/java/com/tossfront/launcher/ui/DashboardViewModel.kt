package com.tossfront.launcher.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tossfront.launcher.data.AlarmAudioPlayer
import com.tossfront.launcher.data.AlarmScheduler
import com.tossfront.launcher.data.AmbientBrightnessMapper
import com.tossfront.launcher.data.AppRepository
import android.webkit.CookieManager
import com.tossfront.launcher.data.CameraAmbientLightSensor
import com.tossfront.launcher.data.FinanceClient
import com.tossfront.launcher.data.FrontHwController
import com.tossfront.launcher.data.FinanceSnapshotUi
import com.tossfront.launcher.data.GrokBotClient
import com.tossfront.launcher.data.GrokBotSoundPlayer
import com.tossfront.launcher.data.GrokBotStatusEntry
import com.tossfront.launcher.data.SynthNote
import com.tossfront.launcher.data.HaEntityState
import com.tossfront.launcher.data.HomeAssistantClient
import com.tossfront.launcher.data.KoreaRegionPreset
import com.tossfront.launcher.data.KoreaWeatherClient
import com.tossfront.launcher.data.LaunchableApp
import com.tossfront.launcher.data.LauncherAlarm
import com.tossfront.launcher.data.LauncherConfig
import com.tossfront.launcher.data.LoopbackOAuthServer
import com.tossfront.launcher.data.RustServerBridge
import com.tossfront.launcher.data.SettingsStore
import com.tossfront.launcher.data.SleepAndAlarmUtils
import com.tossfront.launcher.data.SpotifyClient
import com.tossfront.launcher.data.SpotifyHttpException
import com.tossfront.launcher.data.SpotifyPlaybackUi
import com.tossfront.launcher.data.SpotifySourceMode
import com.tossfront.launcher.data.WeatherSourceMode
import com.tossfront.launcher.data.WeatherUiData
import com.tossfront.launcher.data.WifiMonitor
import com.tossfront.launcher.data.extractRouterNameFromHa
import com.tossfront.launcher.data.formatNetworkSpeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

data class PrinterUiData(
    val name: String = "3D 프린터",
    val configured: Boolean = false,
    val statusText: String = "대기 중",
    val isPrinting: Boolean = false,
    val isPaused: Boolean = false,
    val isError: Boolean = false,
    val progressPct: Int? = null,
    val remainTimeText: String = "",
    val nozzleTempC: Int? = null,
    val bedTempC: Int? = null,
    val taskName: String = "",
    val powerText: String = "",
    val hasCamera: Boolean = false,
    val cameraEntityId: String = "",
    val cameraMode: String = "AUTO",
    val cameraStreamUrl: String = "",
    val hasLight: Boolean = false,
    val lightOn: Boolean = false,
    val lightToggling: Boolean = false
)

data class PrinterCameraState(
    val frame: Bitmap? = null,
    val isLoading: Boolean = false,
    val lastUpdatedText: String = "",
    val errorMessage: String = ""
)

data class AutoBrightnessUiState(
    val enabled: Boolean = false,
    val measuring: Boolean = false,
    val availableCameraIds: List<String> = emptyList(),
    val activeCameraId: String = "0",
    val lastLuma: Double? = null,
    val lastScore: Double? = null,
    val smoothedScore: Double? = null,
    val targetBrightness: Float? = null,
    val extraDimAlpha: Float = 0f,
    val conditionLabel: String = "대기 중",
    val statusMessage: String = "",
    val lastUpdatedText: String = ""
)

data class InstalledCardPackSummary(
    val id: String,
    val name: String,
    val description: String = "",
    val capabilities: Set<String> = emptySet(),
    val hasSettingsSchema: Boolean = false
)

data class DashboardUiState(
    val timeText: String = "00:00",
    val dateText: String = "",
    val wifiName: String = "Wi-Fi",
    val routerLabel: String = "",
    val downloadSpeedText: String = "--",
    val uploadSpeedText: String = "--",
    val weather: WeatherUiData = WeatherUiData(),
    val roomTempText: String = "--",
    val roomHumidityText: String = "--",
    val roomComfortText: String = "",
    val ev6Name: String = "전기차",
    val ev6BatteryPct: Int? = null,
    val ev6IsCharging: Boolean = false,
    val ev6RangeKm: Int? = null,
    val ev6TargetSocPct: Int? = null,
    val ev6RemainTimeText: String = "",
    val ev6CustomImageUri: String = "",
    val spotify: SpotifyPlaybackUi = SpotifyPlaybackUi(),
    val printer: PrinterUiData = PrinterUiData(),
    val finance: FinanceSnapshotUi = FinanceSnapshotUi(),
    val financeColorStyle: String = "KOREA",
    val grokLoggedIn: Boolean = false,
    val grokBotCount: Int = 0,
    val grokStatusText: String = "",
    val haConnected: Boolean = false,
    val haStatusMessage: String = "",
    val availableHaEntities: List<HaEntityState> = emptyList(),
    val installedApps: List<LaunchableApp> = emptyList(),
    val spotifyAuthNotice: String = "",
    val regionSearchResults: List<KoreaRegionPreset> = emptyList(),
    val regionSearching: Boolean = false,
    val autoBrightness: AutoBrightnessUiState = AutoBrightnessUiState(),
    val isSleepModeActive: Boolean = false,
    val isWithinSleepWindow: Boolean = false,
    val nextAlarmText: String = "",
    val ringingAlarmLabel: String? = null,
    val rustServerRunning: Boolean = false,
    val webStudioUrl: String = "",
    val installedCardPacks: List<InstalledCardPackSummary> = emptyList(),
) {
    fun hasCardCapability(cap: String, fallbackPackId: String? = null): Boolean =
        installedCardPacks.any { cap in it.capabilities || (fallbackPackId != null && it.id == fallbackPackId) }
}

class DashboardViewModel(application: Application) : AndroidViewModel(application) {
    val settingsStore = SettingsStore(application)
    val appRepository = AppRepository(application)
    private val haClient = HomeAssistantClient()
    private val weatherClient = KoreaWeatherClient()
    private val financeClient = FinanceClient()
    private val grokBotClient = GrokBotClient()
    private val grokBotSoundPlayer = GrokBotSoundPlayer()
    private val frontHw = FrontHwController(app = application)
    private val spotifyClient = SpotifyClient()
    private val loopbackOAuthServer = LoopbackOAuthServer()
    private val wifiMonitor = WifiMonitor(application)
    private val ambientLightSensor = CameraAmbientLightSensor(application)
    private val alarmAudioPlayer = AlarmAudioPlayer(application)

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _webUiEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val webUiEvents: SharedFlow<String> = _webUiEvents.asSharedFlow()

    private val _printerCameraState = MutableStateFlow(PrinterCameraState())
    val printerCameraState: StateFlow<PrinterCameraState> = _printerCameraState.asStateFlow()

    private var latestHaStates: Map<String, HaEntityState> = emptyMap()
    @Volatile
    private var autoBrightnessPaused: Boolean = false
    private var lastSampledCameraId: String = ""
    private var smoothedAmbientScore: Double? = null
    @Volatile
    private var sleepPeekUntilMs: Long = 0L
    @Volatile
    private var lastUserTouchMs: Long = System.currentTimeMillis()
    @Volatile
    private var manualSleepRequestedAtMs: Long = 0L
    private var sleepPreviewActive: Boolean = false
    private var snoozeUntilMs: Long? = null
    private var snoozeLabel: String = "기상 알람"
    private var lastTriggeredMinuteKey: String = ""
    private var lastFinanceConfigKey: String = ""
    private var grokInitialSynced: Boolean = false
    private var grokLastNewestBotId: String = ""
    private val grokLastSent = mutableMapOf<String, Pair<String, Long>>()
    private var spotifyRateLimitUntilMs: Long = 0L

    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA)
    private val dateFmt = DateTimeFormatter.ofPattern("M월 d일 EEEE", Locale.KOREA)
    private val cameraTimeFmt = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.KOREA)

    init {
        val rustDir = application.filesDir.resolve("rust_server").apply { mkdirs() }.absolutePath
        val serverStarted = RustServerBridge.start(
            port = RustServerBridge.DEFAULT_PORT,
            dataDir = rustDir,
            initialConfigJson = configToJsonString(settingsStore.config.value)
        )
        val ip = RustServerBridge.localIpv4Address()
        val studioUrl = "http://$ip:${RustServerBridge.DEFAULT_PORT}/studio"

        _uiState.update {
            it.copy(
                rustServerRunning = serverStarted,
                webStudioUrl = studioUrl,
                autoBrightness = it.autoBrightness.copy(
                    enabled = settingsStore.config.value.cameraAutoBrightnessEnabled,
                    availableCameraIds = ambientLightSensor.availableCameraIds(),
                    activeCameraId = settingsStore.config.value.cameraAutoBrightnessCameraId
                )
            )
        }
        startClockAndTicker()
        startHaPollingLoop()
        startWeatherPollingLoop()
        startFinancePollingLoop()
        startGrokBotPollingLoop()
        startSpotifyPollingLoop()
        startCameraAutoBrightnessLoop()
        if (serverStarted) {
            startRustStateBroadcaster()
            startRustCommandListener()
        }
        refreshInstalledApps()
        refreshInstalledCardPacks()
        observeConfigChanges()
        frontHw.start(viewModelScope)
    }

    private fun observeConfigChanges() {
        viewModelScope.launch {
            settingsStore.config.collect { cfg ->
                if (cfg.cameraAutoBrightnessCameraId != lastSampledCameraId) {
                    smoothedAmbientScore = null
                }
                _uiState.update {
                    val ab = it.autoBrightness
                    val updatedAb = if (!cfg.cameraAutoBrightnessEnabled) {
                        smoothedAmbientScore = null
                        ab.copy(
                            enabled = false,
                            activeCameraId = cfg.cameraAutoBrightnessCameraId,
                            targetBrightness = null,
                            extraDimAlpha = 0f,
                            conditionLabel = "꺼짐",
                            statusMessage = ""
                        )
                    } else {
                        val score = smoothedAmbientScore
                        if (score != null) {
                            val mapped = AmbientBrightnessMapper.map(
                                ambientScore = score,
                                sensitivity = cfg.cameraAutoBrightnessSensitivity,
                                extraDimEnabled = cfg.cameraAutoBrightnessExtraDimEnabled,
                                maxExtraDimPct = cfg.cameraAutoBrightnessMaxExtraDimPct
                            )
                            applySystemBrightnessIfAllowed(mapped.screenBrightness)
                            ab.copy(
                                enabled = true,
                                activeCameraId = cfg.cameraAutoBrightnessCameraId,
                                targetBrightness = mapped.screenBrightness,
                                extraDimAlpha = mapped.extraDimAlpha,
                                conditionLabel = mapped.label
                            )
                        } else {
                            ab.copy(
                                enabled = true,
                                activeCameraId = cfg.cameraAutoBrightnessCameraId
                            )
                        }
                    }
                    val now = ZonedDateTime.now()
                    val nowMs = now.toInstant().toEpochMilli()
                    val inWindow = cfg.sleepModeEnabled && SleepAndAlarmUtils.isWithinSleepWindow(
                        now = now,
                        startHour = cfg.sleepStartHour,
                        startMinute = cfg.sleepStartMinute,
                        endHour = cfg.sleepEndHour,
                        endMinute = cfg.sleepEndMinute
                    )
                    val shouldSleep = computeShouldSleep(inWindow, nowMs, cfg)
                    it.copy(
                        routerLabel = cfg.routerLabel,
                        ev6Name = cfg.ev6Name,
                        ev6CustomImageUri = cfg.ev6CustomImageUri,
                        autoBrightness = updatedAb,
                        isWithinSleepWindow = inWindow,
                        isSleepModeActive = shouldSleep,
                        nextAlarmText = SleepAndAlarmUtils.nextAlarmSummary(cfg.alarms, snoozeUntilMs, now),
                        financeColorStyle = cfg.financeColorStyle,
                        grokLoggedIn = cfg.isGrokLoggedIn
                    )
                }
                val finKey = "${cfg.financeCurrencies}|${cfg.financeStocks}"
                if (lastFinanceConfigKey.isNotEmpty() && finKey != lastFinanceConfigKey) {
                    refreshFinanceNow()
                }
                lastFinanceConfigKey = finKey
                AlarmScheduler.scheduleNext(getApplication(), cfg.alarms, snoozeUntilMs)
                RustServerBridge.syncConfig(configToJsonString(cfg))
                applyHaStates(latestHaStates, cfg)
            }
        }
    }

    private fun startClockAndTicker() {
        viewModelScope.launch {
            while (isActive) {
                val now = ZonedDateTime.now()
                val nowMs = now.toInstant().toEpochMilli()
                val cfg = settingsStore.config.value
                val wifi = wifiMonitor.currentWifiName()

                val inWindow = cfg.sleepModeEnabled && SleepAndAlarmUtils.isWithinSleepWindow(
                    now = now,
                    startHour = cfg.sleepStartHour,
                    startMinute = cfg.sleepStartMinute,
                    endHour = cfg.sleepEndHour,
                    endMinute = cfg.sleepEndMinute
                )
                if (!inWindow && !sleepPreviewActive) {
                    sleepPeekUntilMs = 0L
                }
                val shouldSleep = computeShouldSleep(inWindow, nowMs, cfg)
                val nextAlarm = SleepAndAlarmUtils.nextAlarmSummary(cfg.alarms, snoozeUntilMs, now)

                // Check scheduled alarm or snooze trigger
                checkAlarmTriggers(now, nowMs, cfg)

                _uiState.update { state ->
                    val sp = state.spotify
                    val tickedSp = if (sp.active && sp.isPlaying && sp.durationMs > 0L) {
                        sp.copy(progressMs = (sp.progressMs + 1000L).coerceAtMost(sp.durationMs))
                    } else sp
                    state.copy(
                        timeText = now.format(timeFmt),
                        dateText = now.format(dateFmt),
                        wifiName = wifi,
                        spotify = tickedSp,
                        isWithinSleepWindow = inWindow,
                        isSleepModeActive = shouldSleep,
                        nextAlarmText = nextAlarm
                    )
                }
                delay(1000L)
            }
        }
    }

    private fun checkAlarmTriggers(now: ZonedDateTime, nowMs: Long, cfg: LauncherConfig) {
        if (_uiState.value.ringingAlarmLabel != null) return

        // 1. Check snooze deadline
        val snoozeTarget = snoozeUntilMs
        if (snoozeTarget != null && nowMs >= snoozeTarget) {
            snoozeUntilMs = null
            triggerAlarmRing(snoozeLabel.ifBlank { "스누즈 알람" })
            return
        }

        // 2. Check configured alarms (once per minute per alarm id)
        val todayIsoDay = now.dayOfWeek.value
        val minuteKeyPrefix = "${now.toLocalDate()}_${now.hour}_${now.minute}"
        val matched = cfg.alarms.firstOrNull { alarm ->
            alarm.enabled &&
                alarm.hour == now.hour &&
                alarm.minute == now.minute &&
                alarm.matchesDay(todayIsoDay)
        }
        if (matched != null) {
            val key = "${minuteKeyPrefix}_${matched.id}"
            if (key != lastTriggeredMinuteKey) {
                lastTriggeredMinuteKey = key
                triggerAlarmRing(matched.label.ifBlank { "기상 알람" })
            }
        }
    }

    private fun computeShouldSleep(inWindow: Boolean, nowMs: Long, cfg: LauncherConfig): Boolean {
        if (sleepPreviewActive) return true
        if (!inWindow) return false
        val peekMs = cfg.sleepPeekDurationSec.coerceIn(15, 300) * 1000L
        val touchAwakeUntil = if (lastUserTouchMs > manualSleepRequestedAtMs) {
            lastUserTouchMs + peekMs
        } else {
            0L
        }
        val awakeUntilMs = maxOf(sleepPeekUntilMs, touchAwakeUntil)
        return nowMs >= awakeUntilMs
    }

    fun onUserTouchActivity() {
        val now = System.currentTimeMillis()
        if (_uiState.value.isSleepModeActive) return
        if (now - manualSleepRequestedAtMs < 600L) return
        lastUserTouchMs = now
        val duration = settingsStore.config.value.sleepPeekDurationSec.coerceIn(15, 300) * 1000L
        val target = now + duration
        if (target > sleepPeekUntilMs) {
            sleepPeekUntilMs = target
        }
    }

    fun wakeFromSleepPeek(peekDurationMs: Long? = null) {
        val now = System.currentTimeMillis()
        val duration = peekDurationMs ?: (settingsStore.config.value.sleepPeekDurationSec.coerceIn(15, 300) * 1000L)
        sleepPreviewActive = false
        lastUserTouchMs = now
        sleepPeekUntilMs = now + duration
        _uiState.update { it.copy(isSleepModeActive = false) }
    }

    fun returnToSleepNow() {
        val now = System.currentTimeMillis()
        manualSleepRequestedAtMs = now
        sleepPeekUntilMs = 0L
        val cfg = settingsStore.config.value
        val zdt = ZonedDateTime.now()
        val inWindow = cfg.sleepModeEnabled && SleepAndAlarmUtils.isWithinSleepWindow(
            now = zdt,
            startHour = cfg.sleepStartHour,
            startMinute = cfg.sleepStartMinute,
            endHour = cfg.sleepEndHour,
            endMinute = cfg.sleepEndMinute
        )
        sleepPreviewActive = !inWindow
        _uiState.update { it.copy(isSleepModeActive = true) }
    }

    fun triggerAlarmRing(label: String) {
        val now = System.currentTimeMillis()
        val displayLabel = label.ifBlank { "기상 알람" }
        recordSoundEvent("alarm", "trigger_alarm", displayLabel, null, "played")
        sleepPreviewActive = false
        lastUserTouchMs = now
        sleepPeekUntilMs = now + 5 * 60_000L
        _uiState.update {
            it.copy(
                isSleepModeActive = false,
                ringingAlarmLabel = displayLabel
            )
        }
        alarmAudioPlayer.start(viewModelScope) {
            _uiState.update { it.copy(ringingAlarmLabel = null) }
        }
        AlarmScheduler.scheduleNext(getApplication(), settingsStore.config.value.alarms, snoozeUntilMs)
    }

    fun handleAlarmIntent(alarmId: String?, label: String?) {
        val now = ZonedDateTime.now()
        val key = "${now.toLocalDate()}_${now.hour}_${now.minute}_${alarmId ?: "intent"}"
        if (key == lastTriggeredMinuteKey && _uiState.value.ringingAlarmLabel != null) return
        lastTriggeredMinuteKey = key
        triggerAlarmRing(label?.takeIf { it.isNotBlank() } ?: "기상 알람")
    }

    fun dismissRingingAlarm() {
        recordSoundEvent("alarm", "dismiss_alarm", _uiState.value.ringingAlarmLabel ?: "", null, "stopped")
        alarmAudioPlayer.stop()
        snoozeUntilMs = null
        val cfg = settingsStore.config.value
        val now = ZonedDateTime.now()
        _uiState.update {
            it.copy(
                ringingAlarmLabel = null,
                nextAlarmText = SleepAndAlarmUtils.nextAlarmSummary(cfg.alarms, null, now)
            )
        }
        AlarmScheduler.scheduleNext(getApplication(), cfg.alarms, null)
    }

    fun snoozeRingingAlarm(minutes: Int = 5) {
        val currentLabel = _uiState.value.ringingAlarmLabel ?: "기상 알람"
        alarmAudioPlayer.stop()
        snoozeLabel = currentLabel
        val targetMs = System.currentTimeMillis() + minutes * 60_000L
        snoozeUntilMs = targetMs
        val cfg = settingsStore.config.value
        val now = ZonedDateTime.now()
        _uiState.update {
            it.copy(
                ringingAlarmLabel = null,
                nextAlarmText = SleepAndAlarmUtils.nextAlarmSummary(cfg.alarms, targetMs, now)
            )
        }
        AlarmScheduler.scheduleNext(getApplication(), cfg.alarms, targetMs)
    }

    fun addOrUpdateAlarm(alarm: LauncherAlarm) {
        settingsStore.update { cfg ->
            val exists = cfg.alarms.any { it.id == alarm.id }
            val nextList = if (exists) {
                cfg.alarms.map { if (it.id == alarm.id) alarm else it }
            } else {
                cfg.alarms + alarm
            }.sortedWith(compareBy({ it.hour }, { it.minute }))
            cfg.copy(alarms = nextList)
        }
    }

    fun toggleAlarm(id: String, enabled: Boolean) {
        settingsStore.update { cfg ->
            cfg.copy(alarms = cfg.alarms.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
    }

    fun deleteAlarm(id: String) {
        settingsStore.update { cfg ->
            cfg.copy(alarms = cfg.alarms.filterNot { it.id == id })
        }
    }

    private fun startHaPollingLoop() {
        viewModelScope.launch {
            while (isActive) {
                val cfg = settingsStore.config.value
                if (cfg.haUrl.isNotBlank() && cfg.haToken.isNotBlank()) {
                    pollHomeAssistantOnce(cfg)
                }
                delay(cfg.haPollSeconds * 1000L)
            }
        }
    }

    private fun startWeatherPollingLoop() {
        viewModelScope.launch {
            while (isActive) {
                refreshWeatherNow()
                delay(10 * 60 * 1000L) // Every 10 minutes
            }
        }
    }

    private fun startFinancePollingLoop() {
        viewModelScope.launch {
            delay(800L)
            while (isActive) {
                fetchFinanceOnce()
                delay(60 * 1000L) // Every 60 seconds
            }
        }
    }

    fun refreshFinanceNow() {
        viewModelScope.launch {
            fetchFinanceOnce()
        }
    }

    private fun collectLayoutExtraStockSymbols(): List<String> {
        val out = mutableListOf<String>()
        runCatching {
            val file = File(getApplication<Application>().filesDir, "rust_server/layout.json")
            if (!file.isFile) return@runCatching
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val pages = root.optJSONArray("pages") ?: return@runCatching
            for (pi in 0 until pages.length()) {
                val pg = pages.optJSONObject(pi) ?: continue
                val cards = pg.optJSONArray("cards") ?: continue
                for (ci in 0 until cards.length()) {
                    val card = cards.optJSONObject(ci) ?: continue
                    if (card.optString("type") != "custom:market-stocks") continue
                    val props = card.optJSONObject("props") ?: continue
                    val syms = props.optString("symbols", "").trim()
                    if (syms.isNotBlank()) {
                        syms.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }.forEach { out.add(it) }
                    }
                }
            }
        }
        return out
    }

    private suspend fun fetchFinanceOnce() {
        val cfg = settingsStore.config.value
        val extraSyms = collectLayoutExtraStockSymbols()
        val combinedStocks = buildString {
            append(cfg.financeStocks)
            if (extraSyms.isNotEmpty()) {
                if (isNotBlank()) append(",")
                append(extraSyms.joinToString(","))
            }
        }
        val snapshot = runCatching {
            financeClient.fetchAll(cfg.financeCurrencies, combinedStocks)
        }.getOrNull() ?: return
        _uiState.update {
            it.copy(
                finance = snapshot,
                financeColorStyle = cfg.financeColorStyle
            )
        }
    }

    fun refreshInstalledCardPacks() {
        viewModelScope.launch(Dispatchers.IO) {
            val cardsDir = File(getApplication<Application>().filesDir, "rust_server/cards")
            val overridesDir = File(getApplication<Application>().filesDir, "rust_server/card_overrides")
            val list = mutableListOf<InstalledCardPackSummary>()
            if (cardsDir.isDirectory) {
                cardsDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { dir ->
                    val ovMf = File(File(overridesDir, dir.name), "manifest.json")
                    val mf = if (ovMf.isFile) ovMf else File(dir, "manifest.json")
                    if (!mf.isFile) return@forEach
                    runCatching {
                        val obj = JSONObject(mf.readText(Charsets.UTF_8))
                        val id = obj.optString("id", dir.name).ifBlank { dir.name }
                        val name = obj.optString("name", id).ifBlank { id }
                        val desc = obj.optString("description", "")
                        val caps = mutableSetOf<String>()
                        val capArr = obj.optJSONArray("capabilities")
                        if (capArr != null) {
                            for (i in 0 until capArr.length()) {
                                val c = capArr.optString(i, "").trim()
                                if (c.isNotEmpty()) caps.add(c)
                            }
                        }
                        val schemaArr = obj.optJSONArray("settingsSchema")
                        val hasSchema = schemaArr != null && schemaArr.length() > 0
                        list.add(
                            InstalledCardPackSummary(
                                id = id,
                                name = name,
                                description = desc,
                                capabilities = caps,
                                hasSettingsSchema = hasSchema
                            )
                        )
                    }
                }
            }
            list.sortBy { it.name.lowercase(Locale.KOREA) }
            _uiState.update { it.copy(installedCardPacks = list) }
        }
    }

    private fun startGrokBotPollingLoop() {
        viewModelScope.launch {
            delay(1800L)
            var tick = 0
            while (isActive) {
                if (tick % 3 == 0) {
                    refreshInstalledCardPacks()
                }
                tick++
                val hasGrokPack = _uiState.value.hasCardCapability("grok_login", "grokbot-status")
                val cfg = settingsStore.config.value
                if (hasGrokPack && cfg.isGrokLoggedIn) {
                    pollGrokBotOnce(cfg.grokSessionCookie)
                    delay(5000L)
                } else {
                    if (!hasGrokPack && _uiState.value.grokStatusText.isNotBlank()) {
                        _uiState.update { it.copy(grokStatusText = "") }
                    }
                    delay(4000L)
                }
            }
        }
    }

    fun handleGrokLoginCookie(cookieHeader: String) {
        val trimmed = cookieHeader.trim()
        if (trimmed.isBlank()) return
        grokInitialSynced = false
        grokLastSent.clear()
        grokLastNewestBotId = ""
        settingsStore.update { it.copy(grokSessionCookie = trimmed) }
        _uiState.update { it.copy(grokLoggedIn = true, grokStatusText = "로그인 완료 · 봇 상태 연결 중...") }
        viewModelScope.launch {
            pollGrokBotOnce(trimmed)
        }
    }

    fun logoutGrokBot() {
        grokInitialSynced = false
        grokLastSent.clear()
        grokLastNewestBotId = ""
        settingsStore.update { it.copy(grokSessionCookie = "") }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        _uiState.update {
            it.copy(
                grokLoggedIn = false,
                grokBotCount = 0,
                grokStatusText = "로그아웃됨"
            )
        }
    }

    private suspend fun pollGrokBotOnce(cookieHeader: String) {
        if (cookieHeader.isBlank()) return
        val res = grokBotClient.fetchLiveStatuses(cookieHeader)
        if (res.authError) {
            _uiState.update {
                it.copy(grokStatusText = "세션 만료 · 다시 로그인해 주세요")
            }
            return
        }
        if (res.errorMessage.isNotBlank() && res.bots.isEmpty()) {
            _uiState.update {
                it.copy(grokStatusText = "연결 대기 중 (${res.errorMessage})")
            }
            return
        }
        val bots = res.bots
        if (bots.isEmpty()) {
            _uiState.update {
                it.copy(grokBotCount = 0, grokStatusText = "연결됨 · 등록된 봇 없음")
            }
            return
        }

        val now = System.currentTimeMillis()
        val newest = bots.first()
        val anyActive = bots.any { it.state in GrokBotClient.ACTIVE_STATES }
        val pushedOk = if (!grokInitialSynced) {
            val arr = JSONArray()
            bots.forEach { arr.put(it.toJson()) }
            val ok = grokBotClient.pushToLocalRustServer(
                JSONObject().apply {
                    put("bots", arr)
                    put("replaceAll", true)
                }
            )
            if (ok) {
                grokLastSent.clear()
                bots.forEach { grokLastSent[it.botId] = it.signature() to now }
                grokLastNewestBotId = newest.botId
                grokInitialSynced = true
            }
            ok
        } else {
            val toPush = mutableListOf<GrokBotStatusEntry>()
            for (b in bots) {
                val prev = grokLastSent[b.botId]
                val changed = prev == null || prev.first != b.signature()
                val needsKeepalive = b.state in setOf("working", "thinking", "needs_you") &&
                    (prev == null || now - prev.second >= 30_000L)
                if (changed || needsKeepalive) {
                    toPush.add(b)
                }
            }
            if (toPush.isNotEmpty()) {
                val ok = if (toPush.size == 1 && !anyActive && toPush[0].botId == newest.botId) {
                    grokBotClient.pushToLocalRustServer(toPush[0].toJson())
                } else {
                    val arr = JSONArray()
                    toPush.forEach { arr.put(it.toJson()) }
                    val batchOk = grokBotClient.pushToLocalRustServer(
                        JSONObject().apply {
                            put("bots", arr)
                            put("replaceAll", false)
                        }
                    )
                    if (batchOk && !anyActive && newest.botId != grokLastNewestBotId) {
                        grokBotClient.pushToLocalRustServer(newest.toJson())
                    }
                    batchOk
                }
                if (ok) {
                    toPush.forEach { grokLastSent[it.botId] = it.signature() to now }
                    grokLastNewestBotId = newest.botId
                }
                ok
            } else if (!anyActive && newest.botId != grokLastNewestBotId) {
                val ok = grokBotClient.pushToLocalRustServer(newest.toJson())
                if (ok) {
                    grokLastSent[newest.botId] = newest.signature() to now
                    grokLastNewestBotId = newest.botId
                }
                ok
            } else {
                true
            }
        }

        if (!pushedOk) {
            grokInitialSynced = false
        }
        val activeCount = bots.count { it.state in GrokBotClient.ACTIVE_STATES }
        _uiState.update {
            it.copy(
                grokLoggedIn = true,
                grokBotCount = bots.size,
                grokStatusText = if (activeCount > 0) {
                    "실시간 연결됨 · ${bots.size}개 봇 (${activeCount}명 작업 중)"
                } else {
                    "실시간 연결됨 · ${bots.size}개 봇"
                }
            )
        }
    }

    private fun startSpotifyPollingLoop() {
        viewModelScope.launch {
            while (isActive) {
                pollSpotifyOnce()
                val playing = _uiState.value.spotify.isPlaying
                delay(if (playing) 5000L else 10_000L)
            }
        }
    }

    fun setCameraAutoBrightnessPaused(paused: Boolean) {
        autoBrightnessPaused = paused
    }

    fun measureAmbientBrightnessNow() {
        viewModelScope.launch {
            sampleAmbientBrightnessOnce(forceImmediate = true)
        }
    }

    private fun startCameraAutoBrightnessLoop() {
        viewModelScope.launch {
            delay(1500L)
            while (isActive) {
                val cfg = settingsStore.config.value
                if (cfg.cameraAutoBrightnessEnabled && !autoBrightnessPaused) {
                    sampleAmbientBrightnessOnce(forceImmediate = false)
                    val intervalMs = cfg.cameraAutoBrightnessIntervalSec.coerceIn(5, 120) * 1000L
                    var waited = 0L
                    while (isActive && waited < intervalMs) {
                        val step = 1000L
                        delay(step)
                        waited += step
                        if (!settingsStore.config.value.cameraAutoBrightnessEnabled) break
                    }
                } else {
                    delay(1500L)
                }
            }
        }
    }

    private suspend fun sampleAmbientBrightnessOnce(forceImmediate: Boolean) {
        val cfg = settingsStore.config.value
        if (!cfg.cameraAutoBrightnessEnabled) return
        if (autoBrightnessPaused && !forceImmediate) return

        _uiState.update {
            it.copy(
                autoBrightness = it.autoBrightness.copy(
                    enabled = true,
                    measuring = true,
                    availableCameraIds = ambientLightSensor.availableCameraIds(),
                    activeCameraId = cfg.cameraAutoBrightnessCameraId
                )
            )
        }

        val result = ambientLightSensor.sampleOnce(cfg.cameraAutoBrightnessCameraId)
        result.onSuccess { reading ->
            lastSampledCameraId = reading.cameraId
            val prev = smoothedAmbientScore
            val nextSmoothed = if (prev == null || forceImmediate) {
                reading.normalizedScore
            } else {
                // Darken slightly faster than brighten so lights-off dims promptly without flicker
                val alpha = if (reading.normalizedScore < prev) 0.55 else 0.35
                prev * (1.0 - alpha) + reading.normalizedScore * alpha
            }
            smoothedAmbientScore = nextSmoothed

            val latestCfg = settingsStore.config.value
            if (!latestCfg.cameraAutoBrightnessEnabled) return@onSuccess

            val mapped = AmbientBrightnessMapper.map(
                ambientScore = nextSmoothed,
                sensitivity = latestCfg.cameraAutoBrightnessSensitivity,
                extraDimEnabled = latestCfg.cameraAutoBrightnessExtraDimEnabled,
                maxExtraDimPct = latestCfg.cameraAutoBrightnessMaxExtraDimPct
            )
            applySystemBrightnessIfAllowed(mapped.screenBrightness)

            val updatedAt = ZonedDateTime.now().format(cameraTimeFmt)
            val detail = buildString {
                append("Luma ${"%.0f".format(reading.meanLuma)}")
                if (reading.iso != null && reading.exposureNs != null && reading.exposureNs > 0L) {
                    val expMs = reading.exposureNs / 1_000_000.0
                    append(" · ISO ${reading.iso} · ${"%.1f".format(expMs)}ms")
                }
                append(" · 점수 ${"%.1f".format(nextSmoothed)}")
            }

            _uiState.update {
                it.copy(
                    autoBrightness = it.autoBrightness.copy(
                        enabled = true,
                        measuring = false,
                        activeCameraId = reading.cameraId,
                        lastLuma = reading.meanLuma,
                        lastScore = reading.normalizedScore,
                        smoothedScore = nextSmoothed,
                        targetBrightness = mapped.screenBrightness,
                        extraDimAlpha = mapped.extraDimAlpha,
                        conditionLabel = mapped.label,
                        statusMessage = detail,
                        lastUpdatedText = updatedAt
                    )
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    autoBrightness = it.autoBrightness.copy(
                        measuring = false,
                        statusMessage = err.message ?: "조도 측정 실패"
                    )
                )
            }
        }
    }

    private fun applySystemBrightnessIfAllowed(brightnessFloat: Float) {
        val app = getApplication<Application>()
        if (!Settings.System.canWrite(app)) return
        runCatching {
            val cr = app.contentResolver
            val mode = Settings.System.getInt(
                cr,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            if (mode != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
                Settings.System.putInt(
                    cr,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            }
            val value255 = (brightnessFloat * 255f).roundToInt().coerceIn(1, 255)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, value255)
        }
    }

    fun refreshAllNow() {
        viewModelScope.launch {
            val cfg = settingsStore.config.value
            if (cfg.haUrl.isNotBlank() && cfg.haToken.isNotBlank()) {
                pollHomeAssistantOnce(cfg)
            }
            refreshWeatherNow()
            refreshFinanceNow()
            pollSpotifyOnce()
            refreshInstalledApps()
        }
    }

    fun refreshInstalledApps() {
        viewModelScope.launch {
            val apps = appRepository.loadInstalledApps()
            _uiState.update { it.copy(installedApps = apps) }
        }
    }

    fun testHomeAssistantAndLoadEntities() {
        viewModelScope.launch {
            val cfg = settingsStore.config.value
            _uiState.update { it.copy(haStatusMessage = "연결 확인 중...") }
            val result = haClient.fetchAllStates(cfg.haUrl, cfg.haToken)
            result.onSuccess { map ->
                latestHaStates = map
                applyHaStates(map, cfg)
                _uiState.update {
                    it.copy(
                        haConnected = true,
                        haStatusMessage = "연결 성공 (${map.size}개 엔티티 로드됨)",
                        availableHaEntities = map.values.sortedBy { e -> e.entityId }
                    )
                }
                refreshWeatherNow()
                pollSpotifyOnce()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        haConnected = false,
                        haStatusMessage = "연결 실패: ${err.message ?: "오류"}"
                    )
                }
            }
        }
    }

    private suspend fun pollHomeAssistantOnce(cfg: LauncherConfig) {
        haClient.fetchAllStates(cfg.haUrl, cfg.haToken).onSuccess { map ->
            latestHaStates = map
            applyHaStates(map, cfg)
            _uiState.update {
                it.copy(
                    haConnected = true,
                    availableHaEntities = if (it.availableHaEntities.isEmpty()) {
                        map.values.sortedBy { e -> e.entityId }
                    } else it.availableHaEntities
                )
            }
        }.onFailure {
            _uiState.update { it.copy(haConnected = false) }
        }
    }

    private fun applyHaStates(map: Map<String, HaEntityState>, cfg: LauncherConfig) {
        val dlEntity = map[cfg.routerDownloadEntity]
        val ulEntity = map[cfg.routerUploadEntity]
        val dlText = formatNetworkSpeed(dlEntity)
        val ulText = formatNetworkSpeed(ulEntity)
        val resolvedRouterName = cfg.routerLabel.trim().ifBlank {
            extractRouterNameFromHa(dlEntity, ulEntity)
        }

        val tempVal = map[cfg.roomTempEntity]?.numericState()
        val humiVal = map[cfg.roomHumidityEntity]?.numericState()
        val tempText = tempVal?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
        val humiText = humiVal?.let { "${it.roundToInt()}" } ?: "--"
        val comfort = evaluateRoomComfort(tempVal, humiVal)

        val ev6Bat = map[cfg.ev6BatteryEntity]?.numericState()?.roundToInt()?.coerceIn(0, 100)
        val ev6Chg = map[cfg.ev6ChargingEntity]?.isChargingState() ?: false
        val ev6Range = map[cfg.ev6RangeEntity]?.numericState()?.roundToInt()?.takeIf { it >= 0 }
        val ev6TargetSoc = map[cfg.ev6TargetSocEntity]?.numericState()?.roundToInt()?.takeIf { it in 1..100 }
        val ev6RemainText = formatRemainingChargeTime(map[cfg.ev6RemainTimeEntity])
        val printerUi = buildPrinterUi(map, cfg)

        _uiState.update {
            it.copy(
                routerLabel = resolvedRouterName,
                downloadSpeedText = dlText,
                uploadSpeedText = ulText,
                roomTempText = tempText,
                roomHumidityText = humiText,
                roomComfortText = comfort,
                ev6Name = cfg.ev6Name,
                ev6BatteryPct = ev6Bat,
                ev6IsCharging = ev6Chg,
                ev6RangeKm = ev6Range,
                ev6TargetSocPct = ev6TargetSoc,
                ev6RemainTimeText = ev6RemainText,
                ev6CustomImageUri = cfg.ev6CustomImageUri,
                printer = printerUi
            )
        }
    }

    private fun buildPrinterUi(map: Map<String, HaEntityState>, cfg: LauncherConfig): PrinterUiData {
        val anyConfigured = listOf(
            cfg.printerStatusEntity,
            cfg.printerProgressEntity,
            cfg.printerRemainTimeEntity,
            cfg.printerNozzleTempEntity,
            cfg.printerBedTempEntity,
            cfg.printerTaskNameEntity,
            cfg.printerPowerEntity,
            cfg.printerCameraEntity,
            cfg.printerCameraStreamUrl,
            cfg.printerLightEntity
        ).any { it.isNotBlank() }

        if (!anyConfigured) {
            return PrinterUiData(name = cfg.printerName, configured = false, statusText = "설정 필요")
        }

        val rawStatus = map[cfg.printerStatusEntity]?.state?.trim()?.lowercase(Locale.US).orEmpty()
        val progress = map[cfg.printerProgressEntity]?.numericState()?.roundToInt()?.coerceIn(0, 100)
        val remainText = formatRemainingChargeTime(map[cfg.printerRemainTimeEntity])
        val nozzle = map[cfg.printerNozzleTempEntity]?.numericState()?.roundToInt()
        val bed = map[cfg.printerBedTempEntity]?.numericState()?.roundToInt()
        val powerText = formatPowerConsumption(map[cfg.printerPowerEntity])
        val rawTask = map[cfg.printerTaskNameEntity]?.state?.trim().orEmpty()
        val task = if (rawTask.lowercase(Locale.US) in setOf("", "unknown", "unavailable", "none", "idle")) "" else rawTask

        val lightState = map[cfg.printerLightEntity]?.state?.trim()?.lowercase(Locale.US).orEmpty()
        val lightOn = lightState == "on" || lightState == "true" || lightState == "1"

        val isPrinting = rawStatus in setOf("running", "printing", "active", "prepare", "slicing", "heating") ||
            rawStatus.contains("print") || rawStatus.contains("run")
        val isPaused = rawStatus.contains("pause")
        val isError = rawStatus.contains("fail") || rawStatus.contains("error")
        val statusText = when {
            rawStatus == "running" || rawStatus == "printing" || rawStatus == "active" -> "출력 중"
            rawStatus == "prepare" || rawStatus == "heating" || rawStatus == "slicing" -> "준비 중"
            isPaused -> "일시정지"
            rawStatus == "finish" || rawStatus == "finished" || rawStatus == "complete" -> "출력 완료"
            isError -> "오류"
            rawStatus == "idle" || rawStatus == "init" -> "대기 중"
            rawStatus == "offline" || rawStatus == "unavailable" || rawStatus == "unknown" -> "오프라인"
            rawStatus.isNotBlank() -> rawStatus
            else -> if ((progress ?: 0) in 1..99) "출력 중" else "대기 중"
        }

        return PrinterUiData(
            name = cfg.printerName,
            configured = true,
            statusText = statusText,
            isPrinting = isPrinting,
            isPaused = isPaused,
            isError = isError,
            progressPct = progress,
            remainTimeText = remainText,
            nozzleTempC = nozzle,
            bedTempC = bed,
            taskName = task,
            powerText = powerText,
            hasCamera = cfg.printerCameraEntity.isNotBlank() || cfg.printerCameraStreamUrl.isNotBlank(),
            cameraEntityId = cfg.printerCameraEntity,
            cameraMode = cfg.printerCameraMode,
            cameraStreamUrl = cfg.printerCameraStreamUrl,
            hasLight = cfg.printerLightEntity.isNotBlank(),
            lightOn = lightOn,
            lightToggling = _uiState.value.printer.lightToggling
        )
    }

    private fun formatPowerConsumption(entity: HaEntityState?): String {
        if (entity == null) return ""
        val raw = entity.numericState() ?: return ""
        val unit = entity.unit.trim()
        val unitLower = unit.lowercase(Locale.US)
        return when {
            unitLower == "kw" -> String.format(Locale.US, "%.2f kW", raw)
            unitLower == "mw" -> String.format(Locale.US, "%.0f mW", raw)
            unit.isEmpty() || unitLower == "w" -> {
                if (raw >= 10.0 || raw == 0.0) "${raw.roundToInt()}W"
                else String.format(Locale.US, "%.1fW", raw)
            }
            else -> {
                if (raw >= 10.0) "${raw.roundToInt()} $unit"
                else String.format(Locale.US, "%.1f %s", raw, unit)
            }
        }
    }

    suspend fun fetchPrinterCameraFrameOnce(): Boolean {
        val cfg = settingsStore.config.value
        val cameraEntity = cfg.printerCameraEntity.trim()
        if (cameraEntity.isBlank() || cfg.haUrl.isBlank() || cfg.haToken.isBlank()) {
            _printerCameraState.update {
                it.copy(isLoading = false, errorMessage = "카메라 엔티티가 설정되지 않았습니다.")
            }
            return false
        }
        val entityPictureAttr = latestHaStates[cameraEntity]?.attributes?.optString("entity_picture", "").orEmpty()
        _printerCameraState.update { it.copy(isLoading = it.frame == null) }
        val res = haClient.fetchCameraSnapshot(cfg.haUrl, cfg.haToken, cameraEntity, entityPictureAttr)
        return res.fold(
            onSuccess = { bmp ->
                val ts = ZonedDateTime.now().format(cameraTimeFmt)
                _printerCameraState.update {
                    it.copy(
                        frame = bmp,
                        isLoading = false,
                        lastUpdatedText = ts,
                        errorMessage = ""
                    )
                }
                true
            },
            onFailure = { err ->
                _printerCameraState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "카메라 불러오기 실패"
                    )
                }
                false
            }
        )
    }

    fun refreshPrinterCameraNow() {
        viewModelScope.launch {
            fetchPrinterCameraFrameOnce()
        }
    }

    fun togglePrinterLight() {
        viewModelScope.launch {
            val cfg = settingsStore.config.value
            val lightEntity = cfg.printerLightEntity.trim()
            if (lightEntity.isBlank() || cfg.haUrl.isBlank() || cfg.haToken.isBlank()) return@launch
            val domain = lightEntity.substringBefore('.', "light").ifBlank { "light" }
            val currentlyOn = _uiState.value.printer.lightOn
            val service = if (currentlyOn) "turn_off" else "turn_on"

            _uiState.update { it.copy(printer = it.printer.copy(lightToggling = true)) }
            val res = haClient.callService(cfg.haUrl, cfg.haToken, domain, service, lightEntity)
            if (res.isSuccess) {
                _uiState.update { it.copy(printer = it.printer.copy(lightOn = !currentlyOn)) }
                delay(350L)
                pollHomeAssistantOnce(cfg)
                fetchPrinterCameraFrameOnce()
            }
            _uiState.update { it.copy(printer = it.printer.copy(lightToggling = false)) }
        }
    }

    private fun formatRemainingChargeTime(entity: HaEntityState?): String {
        if (entity == null) return ""
        val raw = entity.numericState() ?: return ""
        val unit = entity.unit.trim().lowercase(Locale.US)
        val totalMinutes = when {
            unit.startsWith("h") -> (raw * 60.0).roundToInt()
            unit.startsWith("s") -> (raw / 60.0).roundToInt()
            else -> raw.roundToInt()
        }
        if (totalMinutes <= 0) return ""
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}시간 ${mins}분 남음"
            hours > 0 -> "${hours}시간 남음"
            else -> "${mins}분 남음"
        }
    }

    private fun evaluateRoomComfort(temp: Double?, humi: Double?): String {
        if (temp == null && humi == null) return ""
        return when {
            humi != null && humi < 35.0 -> "실내 건조"
            humi != null && humi > 65.0 -> "실내 습함"
            temp != null && temp < 19.0 -> "실내 서늘"
            temp != null && temp > 27.0 -> "실내 더움"
            else -> "실내 쾌적"
        }
    }

    fun refreshWeatherNow() {
        viewModelScope.launch {
            val cfg = settingsStore.config.value
            val data = weatherClient.fetchWeather(cfg, latestHaStates)
            _uiState.update { it.copy(weather = data) }
        }
    }

    fun searchKoreaRegions(query: String) {
        viewModelScope.launch {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                _uiState.update { it.copy(regionSearchResults = emptyList(), regionSearching = false) }
                return@launch
            }
            _uiState.update { it.copy(regionSearching = true) }
            val results = weatherClient.searchKoreaRegions(trimmed)
            _uiState.update { it.copy(regionSearchResults = results, regionSearching = false) }
        }
    }

    private data class SpotifyTokenLookup(
        val accessToken: String?,
        val authInvalid: Boolean = false,
        val rateLimitSec: Long = 0L,
        val errorMessage: String = ""
    )

    private suspend fun ensureValidSpotifyAccessToken(
        cfg: LauncherConfig,
        forceRefresh: Boolean = false
    ): SpotifyTokenLookup {
        if (cfg.spotifyAccessToken.isBlank()) {
            return SpotifyTokenLookup(null, authInvalid = true, errorMessage = "토큰 없음")
        }
        val now = System.currentTimeMillis()
        if (!forceRefresh && now < cfg.spotifyExpiresAtMs) {
            return SpotifyTokenLookup(cfg.spotifyAccessToken)
        }
        if (cfg.spotifyRefreshToken.isBlank() || cfg.spotifyClientId.isBlank()) {
            android.util.Log.w("FrontSpotify", "Cannot refresh: refreshTokenBlank=${cfg.spotifyRefreshToken.isBlank()} clientIdBlank=${cfg.spotifyClientId.isBlank()}")
            return SpotifyTokenLookup(null, authInvalid = true, errorMessage = "리프레시 토큰 없음 · 다시 로그인 필요")
        }

        val refreshed = spotifyClient.refreshAccessToken(cfg.spotifyClientId, cfg.spotifyRefreshToken)
        return refreshed.fold(
            onSuccess = { tok ->
                settingsStore.update {
                    it.copy(
                        spotifyAccessToken = tok.accessToken,
                        spotifyRefreshToken = tok.refreshToken,
                        spotifyExpiresAtMs = tok.expiresAtMs
                    )
                }
                android.util.Log.i("FrontSpotify", "Token refreshed successfully")
                SpotifyTokenLookup(tok.accessToken)
            },
            onFailure = { err ->
                val httpErr = err as? SpotifyHttpException
                val invalidAuth = httpErr != null && httpErr.code in listOf(400, 401)
                val retrySec = if (httpErr?.code == 429) httpErr.retryAfterSec.coerceAtLeast(15L) else 0L
                android.util.Log.w("FrontSpotify", "Token refresh failed invalidAuth=$invalidAuth err=${err.message}")
                SpotifyTokenLookup(
                    accessToken = null,
                    authInvalid = invalidAuth,
                    rateLimitSec = retrySec,
                    errorMessage = err.message ?: "토큰 갱신 실패"
                )
            }
        )
    }

    private suspend fun pollSpotifyOnce() {
        val cfg = settingsStore.config.value
        val directLoggedIn = cfg.spotifyAccessToken.isNotBlank()
        val haConfigured = cfg.haSpotifyEntity.isNotBlank() && cfg.haToken.isNotBlank()

        val useDirect = when (cfg.spotifyMode) {
            SpotifySourceMode.DIRECT -> true
            SpotifySourceMode.HOME_ASSISTANT -> false
            SpotifySourceMode.AUTO -> directLoggedIn || !haConfigured
        }

        if (useDirect && directLoggedIn) {
            val now = System.currentTimeMillis()
            if (now < spotifyRateLimitUntilMs) {
                // Keep configured=true while backing off from HTTP 429
                _uiState.update {
                    if (!it.spotify.configured) it.copy(spotify = it.spotify.copy(configured = true, source = "DIRECT")) else it
                }
                return
            }

            var lookup = ensureValidSpotifyAccessToken(cfg, forceRefresh = false)
            if (lookup.rateLimitSec > 0L) {
                spotifyRateLimitUntilMs = now + lookup.rateLimitSec * 1000L
                _uiState.update {
                    it.copy(
                        spotify = if (it.spotify.configured) it.spotify else SpotifyPlaybackUi(configured = true, active = false, source = "DIRECT"),
                        spotifyAuthNotice = "Spotify API 요청 제한 · ${lookup.rateLimitSec}초 후 재시도"
                    )
                }
                return
            }

            var token = lookup.accessToken
            var authInvalid = lookup.authInvalid
            if (token != null) {
                var result = spotifyClient.fetchPlaybackState(token)
                val firstHttpErr = result.exceptionOrNull() as? SpotifyHttpException
                if (firstHttpErr?.code == 401) {
                    android.util.Log.i("FrontSpotify", "Got 401 on playback; forcing token refresh")
                    lookup = ensureValidSpotifyAccessToken(settingsStore.config.value, forceRefresh = true)
                    token = lookup.accessToken
                    authInvalid = lookup.authInvalid
                    if (token != null) {
                        result = spotifyClient.fetchPlaybackState(token)
                    }
                }
                result.onSuccess { playback ->
                    _uiState.update { it.copy(spotify = playback) }
                    return
                }.onFailure { err ->
                    val httpErr = err as? SpotifyHttpException
                    if (httpErr?.code == 429) {
                        val waitSec = httpErr.retryAfterSec.coerceAtLeast(15L)
                        spotifyRateLimitUntilMs = System.currentTimeMillis() + waitSec * 1000L
                        _uiState.update {
                            it.copy(
                                spotify = if (it.spotify.configured) it.spotify else SpotifyPlaybackUi(configured = true, active = false, source = "DIRECT"),
                                spotifyAuthNotice = "Spotify 요청 한도 초과 · ${waitSec}초 후 재시도"
                            )
                        }
                        return
                    }
                    if (httpErr?.code == 401 || httpErr?.code == 403) {
                        authInvalid = true
                        _uiState.update {
                            it.copy(spotifyAuthNotice = "Spotify 인증 만료/거부 (${httpErr.code}) · 다시 로그인 필요")
                        }
                    } else {
                        android.util.Log.w("FrontSpotify", "Transient playback poll error: ${err.message}")
                        // Preserve logged-in state on transient network / 5xx errors
                        _uiState.update {
                            if (!it.spotify.configured) it.copy(spotify = SpotifyPlaybackUi(configured = true, active = false, source = "DIRECT")) else it
                        }
                        return
                    }
                }
            }

            if (authInvalid) {
                if (lookup.errorMessage.isNotBlank()) {
                    _uiState.update { it.copy(spotifyAuthNotice = lookup.errorMessage) }
                }
                if (cfg.spotifyMode == SpotifySourceMode.DIRECT) {
                    _uiState.update { it.copy(spotify = SpotifyPlaybackUi(configured = false, source = "DIRECT")) }
                    return
                }
            } else if (cfg.spotifyMode == SpotifySourceMode.DIRECT) {
                // Transient refresh failure (e.g. offline): keep configured=true
                _uiState.update {
                    if (!it.spotify.configured) it.copy(spotify = SpotifyPlaybackUi(configured = true, active = false, source = "DIRECT")) else it
                }
                return
            }
        }

        if (haConfigured) {
            val entity = latestHaStates[cfg.haSpotifyEntity]
            val playback = buildSpotifyFromHa(entity, cfg)
            _uiState.update { it.copy(spotify = playback) }
            return
        }

        _uiState.update {
            it.copy(spotify = SpotifyPlaybackUi(configured = directLoggedIn, active = false))
        }
    }

    private fun buildSpotifyFromHa(entity: HaEntityState?, cfg: LauncherConfig): SpotifyPlaybackUi {
        if (entity == null) {
            return SpotifyPlaybackUi(configured = true, active = false, source = "HA")
        }
        val state = entity.state.lowercase(Locale.US)
        val isPlaying = state == "playing"
        val isPaused = state == "paused"
        val attrs = entity.attributes
        val title = attrs.optString("media_title", "")
        val artist = attrs.optString("media_artist", "")
        val sourceDev = attrs.optString("source", "")
        val picRel = attrs.optString("entity_picture", "")
        val picUrl = haClient.resolveAbsoluteUrl(cfg.haUrl, picRel)
        val durationSec = attrs.optDouble("media_duration", 0.0)
        val positionSec = attrs.optDouble("media_position", 0.0)

        return SpotifyPlaybackUi(
            configured = true,
            active = (isPlaying || isPaused) && title.isNotBlank(),
            isPlaying = isPlaying,
            trackTitle = title,
            artistName = artist,
            albumArtUrl = picUrl,
            albumArtAuthHeader = if (picUrl.startsWith(cfg.haUrl.trimEnd('/'))) "Bearer ${cfg.haToken}" else null,
            deviceName = sourceDev.ifBlank { "Home Assistant" },
            progressMs = (positionSec * 1000.0).toLong().coerceAtLeast(0L),
            durationMs = (durationSec * 1000.0).toLong().coerceAtLeast(0L),
            source = "HA"
        )
    }

    fun prepareSpotifyAuthUrl(): Pair<String, String>? {
        val cfg = settingsStore.config.value
        val clientId = cfg.spotifyClientId.trim()
        if (clientId.isBlank()) {
            _uiState.update { it.copy(spotifyAuthNotice = "먼저 Spotify Client ID를 입력해 주세요.") }
            return null
        }
        val redirectUri = cfg.spotifyRedirectUri.trim().ifBlank { SpotifyClient.REDIRECT_URI }
        val (url, verifier) = spotifyClient.buildAuthorizeUrl(clientId, redirectUri)
        settingsStore.update { it.copy(spotifyCodeVerifier = verifier) }
        _uiState.update { it.copy(spotifyAuthNotice = "브라우저에서 Spotify 로그인을 진행해 주세요...") }

        // If redirect URI uses loopback (e.g. http://127.0.0.1:8888/callback), listen automatically
        if (redirectUri.startsWith("http://127.0.0.1", ignoreCase = true) ||
            redirectUri.startsWith("http://localhost", ignoreCase = true)
        ) {
            viewModelScope.launch {
                val callbackUri = loopbackOAuthServer.awaitCallback(redirectUri)
                if (callbackUri != null) {
                    handleSpotifyCallback(callbackUri)
                }
            }
        }
        return url to redirectUri
    }

    private fun recordSoundEvent(
        source: String,
        action: String,
        detail: String,
        volumePct: Int? = null,
        outcome: String = "played"
    ) {
        val tsMs = System.currentTimeMillis()
        android.util.Log.i(
            "FrontSoundLog",
            "source=$source action=$action detail=$detail vol=${volumePct ?: -1} outcome=$outcome"
        )
        viewModelScope.launch(Dispatchers.IO) {
            var conn: java.net.HttpURLConnection? = null
            try {
                val body = JSONObject().apply {
                    put("tsMs", tsMs)
                    put("source", source)
                    put("action", action)
                    put("detail", detail.take(160))
                    if (volumePct != null) put("volumePct", volumePct) else put("volumePct", JSONObject.NULL)
                    put("outcome", outcome)
                }.toString()
                val url = java.net.URL("http://127.0.0.1:${RustServerBridge.DEFAULT_PORT}/api/sound/logs")
                conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 1500
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
            } catch (_: Throwable) {
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun playGrokBotSfx(state: String, isTest: Boolean = false) {
        frontHw.onGrokSfx(state)
        val cfg = settingsStore.config.value
        val src = if (isTest) "grokbot_test" else "grokbot"
        if (!isTest) {
            if (!cfg.grokBotSoundEnabled) {
                recordSoundEvent(src, "grokbot_sfx", state, cfg.grokBotSoundVolumePct, "muted_disabled")
                return
            }
            if (cfg.grokBotSoundMuteInSleep && _uiState.value.isSleepModeActive) {
                recordSoundEvent(src, "grokbot_sfx", state, cfg.grokBotSoundVolumePct, "muted_sleep")
                return
            }
        }
        val outcome = grokBotSoundPlayer.playStateSfx(
            state = state,
            volumePct = cfg.grokBotSoundVolumePct,
            bypassDebounce = isTest
        )
        recordSoundEvent(src, "grokbot_sfx", state, cfg.grokBotSoundVolumePct, outcome)
    }

    override fun onCleared() {
        alarmAudioPlayer.stop()
        grokBotSoundPlayer.release()
        loopbackOAuthServer.stop()
        super.onCleared()
    }

    fun handleSpotifyCallback(uri: Uri) {
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            _uiState.update { it.copy(spotifyAuthNotice = "Spotify 로그인 취소/오류: $error") }
            return
        }
        val code = uri.getQueryParameter("code") ?: return
        val cfg = settingsStore.config.value
        if (cfg.spotifyClientId.isBlank() || cfg.spotifyCodeVerifier.isBlank()) return
        val redirectUri = cfg.spotifyRedirectUri.trim().ifBlank { SpotifyClient.REDIRECT_URI }

        viewModelScope.launch {
            _uiState.update { it.copy(spotifyAuthNotice = "Spotify 토큰 발급 중...") }
            spotifyClient.exchangeCode(cfg.spotifyClientId, code, cfg.spotifyCodeVerifier, redirectUri)
                .onSuccess { tok ->
                    settingsStore.update {
                        it.copy(
                            spotifyAccessToken = tok.accessToken,
                            spotifyRefreshToken = tok.refreshToken,
                            spotifyExpiresAtMs = tok.expiresAtMs,
                            spotifyCodeVerifier = ""
                        )
                    }
                    _uiState.update { it.copy(spotifyAuthNotice = "Spotify 로그인 완료!") }
                    pollSpotifyOnce()
                }
                .onFailure { err ->
                    _uiState.update { it.copy(spotifyAuthNotice = "로그인 실패: ${err.message}") }
                }
        }
    }

    fun logoutSpotify() {
        settingsStore.update {
            it.copy(
                spotifyAccessToken = "",
                spotifyRefreshToken = "",
                spotifyExpiresAtMs = 0L,
                spotifyCodeVerifier = ""
            )
        }
        _uiState.update { it.copy(spotifyAuthNotice = "Spotify 로그아웃 완료") }
        viewModelScope.launch { pollSpotifyOnce() }
    }

    fun controlSpotify(action: String) {
        viewModelScope.launch {
            val sp = _uiState.value.spotify
            val cfg = settingsStore.config.value
            if (sp.source == "DIRECT") {
                val token = ensureValidSpotifyAccessToken(cfg).accessToken ?: return@launch
                val apiAction = when (action) {
                    "toggle" -> if (sp.isPlaying) "pause" else "play"
                    else -> action
                }
                spotifyClient.controlPlayback(token, apiAction)
                delay(400L)
                pollSpotifyOnce()
            } else if (sp.source == "HA" && cfg.haSpotifyEntity.isNotBlank()) {
                val service = when (action) {
                    "toggle" -> "media_play_pause"
                    "next" -> "media_next_track"
                    "previous" -> "media_previous_track"
                    else -> return@launch
                }
                haClient.callService(cfg.haUrl, cfg.haToken, "media_player", service, cfg.haSpotifyEntity)
                delay(500L)
                pollHomeAssistantOnce(cfg)
                pollSpotifyOnce()
            }
        }
    }

    private fun startRustStateBroadcaster() {
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.collect { st ->
                val json = stateToJsonString(st, latestHaStates)
                RustServerBridge.pushState(json)
            }
        }
    }

    private fun startRustCommandListener() {
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                val raw = RustServerBridge.waitNextCommand()
                if (raw.isBlank()) {
                    delay(200L)
                    continue
                }
                runCatching { handleRustCommand(JSONObject(raw)) }
            }
        }
    }

    private fun handleRustCommand(cmd: JSONObject) {
        when (cmd.optString("type")) {
            "update_config" -> {
                val obj = cmd.optJSONObject("config") ?: return
                applyWebConfigPatch(obj)
                refreshAllNow()
            }
            "action" -> {
                val action = cmd.optString("action")
                val payloadStr = cmd.opt("payload")?.toString() ?: ""
                when (action) {
                    "open_ha", "open_apps", "open_settings", "open_printer_detail", "open_grok_login" -> {
                        _webUiEvents.tryEmit(action)
                    }
                    "spotify_control" -> controlSpotify(payloadStr)
                    "refresh_weather" -> refreshWeatherNow()
                    "refresh_finance" -> refreshFinanceNow()
                    "refresh_all" -> refreshAllNow()
                    "test_ha" -> testHomeAssistantAndLoadEntities()
                    "measure_ambient" -> measureAmbientBrightnessNow()
                    "preview_sleep", "return_to_sleep" -> returnToSleepNow()
                    "wake_from_sleep" -> wakeFromSleepPeek()
                    "test_alarm" -> triggerAlarmRing("웹 테스트 알람")
                    "grokbot_sfx" -> playGrokBotSfx(payloadStr, isTest = false)
                    "test_grokbot_sfx" -> playGrokBotSfx(payloadStr, isTest = true)
                    "card_play_sound" -> {
                        runCatching {
                            val o = if (payloadStr.trim().startsWith("{")) JSONObject(payloadStr) else JSONObject().put("preset", payloadStr)
                            val cfg = settingsStore.config.value
                            val respectSleep = o.optBoolean("respectSleep", true)
                            val preset = o.optString("preset", "chime")
                            val vol = o.optInt("volume", cfg.grokBotSoundVolumePct).coerceIn(5, 100)
                            if (respectSleep && cfg.grokBotSoundMuteInSleep && _uiState.value.isSleepModeActive) {
                                recordSoundEvent("card", "card_play_sound", preset, vol, "muted_sleep")
                                return
                            }
                            val outcome = grokBotSoundPlayer.playStateSfx(preset, vol, bypassDebounce = true)
                            recordSoundEvent("card", "card_play_sound", preset, vol, outcome)
                        }
                    }
                    "card_play_melody" -> {
                        runCatching {
                            val o = JSONObject(payloadStr)
                            val cfg = settingsStore.config.value
                            val respectSleep = o.optBoolean("respectSleep", true)
                            val vol = o.optInt("volume", cfg.grokBotSoundVolumePct).coerceIn(5, 100)
                            val arr = o.optJSONArray("notes") ?: return
                            if (respectSleep && cfg.grokBotSoundMuteInSleep && _uiState.value.isSleepModeActive) {
                                recordSoundEvent("card", "card_play_melody", "notes=${arr.length()}", vol, "muted_sleep")
                                return
                            }
                            val list = mutableListOf<SynthNote>()
                            for (i in 0 until arr.length().coerceAtMost(16)) {
                                val item = arr.optJSONObject(i) ?: continue
                                val freq = item.optDouble("freq", 0.0)
                                val ms = item.optInt("ms", 100)
                                if (freq >= 110.0 && ms > 0) {
                                    list.add(
                                        SynthNote(
                                            freqHz = freq,
                                            durationMs = ms,
                                            gapAfterMs = item.optInt("gap", 15),
                                            gain = item.optDouble("gain", 0.85)
                                        )
                                    )
                                }
                            }
                            if (list.isNotEmpty()) {
                                grokBotSoundPlayer.playMelody(list, vol)
                                recordSoundEvent("card", "card_play_melody", "notes=${list.size}", vol, "played")
                            }
                        }
                    }
                    "card_play_audio" -> {
                        runCatching {
                            val o = if (payloadStr.trim().startsWith("{")) JSONObject(payloadStr) else JSONObject().put("url", payloadStr)
                            val cfg = settingsStore.config.value
                            val respectSleep = o.optBoolean("respectSleep", true)
                            val url = o.optString("url", "").trim()
                            val vol = o.optInt("volume", cfg.grokBotSoundVolumePct).coerceIn(5, 100)
                            if (respectSleep && cfg.grokBotSoundMuteInSleep && _uiState.value.isSleepModeActive) {
                                recordSoundEvent("card", "card_play_audio", url, vol, "muted_sleep")
                                return
                            }
                            if (url.isNotBlank()) {
                                grokBotSoundPlayer.playAudioUrl(url, vol)
                                recordSoundEvent("card", "card_play_audio", url, vol, "played")
                            }
                        }
                    }
                    "card_stop_audio" -> {
                        grokBotSoundPlayer.stopAudio()
                        recordSoundEvent("card", "card_stop_audio", "", null, "stopped")
                    }
                    "toggle_alarm" -> {
                        runCatching {
                            val o = JSONObject(payloadStr)
                            toggleAlarm(o.getString("id"), o.getBoolean("enabled"))
                        }
                    }
                    "delete_alarm" -> if (payloadStr.isNotBlank()) deleteAlarm(payloadStr)
                    "add_or_update_alarm" -> {
                        runCatching {
                            val o = JSONObject(payloadStr)
                            val daysArr = o.optJSONArray("days")
                            val days = mutableSetOf<Int>()
                            if (daysArr != null) {
                                for (i in 0 until daysArr.length()) {
                                    val d = daysArr.optInt(i, -1)
                                    if (d in 1..7) days.add(d)
                                }
                            }
                            addOrUpdateAlarm(
                                LauncherAlarm(
                                    id = o.optString("id").ifBlank { "alarm_${System.currentTimeMillis()}" },
                                    hour = o.optInt("hour", 8).coerceIn(0, 23),
                                    minute = o.optInt("minute", 15).coerceIn(0, 59),
                                    label = o.optString("label", "알람"),
                                    enabled = o.optBoolean("enabled", true),
                                    daysOfWeek = days.ifEmpty { LauncherAlarm.ALL_DAYS }
                                )
                            )
                        }
                    }
                    "ha_call_service" -> {
                        runCatching {
                            val o = JSONObject(payloadStr)
                            val domain = o.optString("domain")
                            val service = o.optString("service")
                            val entityId = o.optString("entityId")
                            if (domain.isNotBlank() && service.isNotBlank() && entityId.isNotBlank()) {
                                viewModelScope.launch {
                                    val cfg = settingsStore.config.value
                                    if (cfg.haUrl.isNotBlank() && cfg.haToken.isNotBlank()) {
                                        haClient.callService(cfg.haUrl, cfg.haToken, domain, service, entityId)
                                        delay(400L)
                                        pollHomeAssistantOnce(cfg)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun applyWebConfigPatch(o: JSONObject) {
        settingsStore.update { cur ->
            val weatherMode = if (o.has("weatherMode")) {
                runCatching { WeatherSourceMode.valueOf(o.optString("weatherMode")) }.getOrDefault(cur.weatherMode)
            } else cur.weatherMode
            val spotifyMode = if (o.has("spotifyMode")) {
                runCatching { SpotifySourceMode.valueOf(o.optString("spotifyMode")) }.getOrDefault(cur.spotifyMode)
            } else cur.spotifyMode

            cur.copy(
                keepScreenOn = if (o.has("keepScreenOn")) o.optBoolean("keepScreenOn", cur.keepScreenOn) else cur.keepScreenOn,
                kioskLockEnabled = if (o.has("kioskLockEnabled")) o.optBoolean("kioskLockEnabled", cur.kioskLockEnabled) else cur.kioskLockEnabled,
                cameraAutoBrightnessEnabled = if (o.has("cameraAutoBrightnessEnabled")) o.optBoolean("cameraAutoBrightnessEnabled", cur.cameraAutoBrightnessEnabled) else cur.cameraAutoBrightnessEnabled,
                cameraAutoBrightnessExtraDimEnabled = if (o.has("cameraAutoBrightnessExtraDimEnabled")) o.optBoolean("cameraAutoBrightnessExtraDimEnabled", cur.cameraAutoBrightnessExtraDimEnabled) else cur.cameraAutoBrightnessExtraDimEnabled,
                cameraAutoBrightnessMaxExtraDimPct = if (o.has("cameraAutoBrightnessMaxExtraDimPct")) o.optInt("cameraAutoBrightnessMaxExtraDimPct", cur.cameraAutoBrightnessMaxExtraDimPct).coerceIn(0, 75) else cur.cameraAutoBrightnessMaxExtraDimPct,
                cameraAutoBrightnessSensitivity = if (o.has("cameraAutoBrightnessSensitivity")) o.optInt("cameraAutoBrightnessSensitivity", cur.cameraAutoBrightnessSensitivity).coerceIn(0, 2) else cur.cameraAutoBrightnessSensitivity,
                cameraAutoBrightnessIntervalSec = if (o.has("cameraAutoBrightnessIntervalSec")) o.optInt("cameraAutoBrightnessIntervalSec", cur.cameraAutoBrightnessIntervalSec).coerceIn(5, 120) else cur.cameraAutoBrightnessIntervalSec,
                sleepModeEnabled = if (o.has("sleepModeEnabled")) o.optBoolean("sleepModeEnabled", cur.sleepModeEnabled) else cur.sleepModeEnabled,
                sleepStartHour = if (o.has("sleepStartHour")) o.optInt("sleepStartHour", cur.sleepStartHour).coerceIn(0, 23) else cur.sleepStartHour,
                sleepStartMinute = if (o.has("sleepStartMinute")) o.optInt("sleepStartMinute", cur.sleepStartMinute).coerceIn(0, 59) else cur.sleepStartMinute,
                sleepEndHour = if (o.has("sleepEndHour")) o.optInt("sleepEndHour", cur.sleepEndHour).coerceIn(0, 23) else cur.sleepEndHour,
                sleepEndMinute = if (o.has("sleepEndMinute")) o.optInt("sleepEndMinute", cur.sleepEndMinute).coerceIn(0, 59) else cur.sleepEndMinute,
                sleepBotStyle = if (o.has("sleepBotStyle")) o.optString("sleepBotStyle", cur.sleepBotStyle).ifBlank { "BLACK_ORB" } else cur.sleepBotStyle,
                sleepShowStars = if (o.has("sleepShowStars")) o.optBoolean("sleepShowStars", cur.sleepShowStars) else cur.sleepShowStars,
                sleepShowZzz = if (o.has("sleepShowZzz")) o.optBoolean("sleepShowZzz", cur.sleepShowZzz) else cur.sleepShowZzz,
                sleepShowClimate = if (o.has("sleepShowClimate")) o.optBoolean("sleepShowClimate", cur.sleepShowClimate) else cur.sleepShowClimate,
                sleepShowAlarm = if (o.has("sleepShowAlarm")) o.optBoolean("sleepShowAlarm", cur.sleepShowAlarm) else cur.sleepShowAlarm,
                sleepClockBrightnessPct = if (o.has("sleepClockBrightnessPct")) o.optInt("sleepClockBrightnessPct", cur.sleepClockBrightnessPct).coerceIn(25, 100) else cur.sleepClockBrightnessPct,
                sleepPeekDurationSec = if (o.has("sleepPeekDurationSec")) o.optInt("sleepPeekDurationSec", cur.sleepPeekDurationSec).coerceIn(15, 300) else cur.sleepPeekDurationSec,
                haUrl = if (o.has("haUrl")) o.optString("haUrl", cur.haUrl) else cur.haUrl,
                haToken = if (o.has("haToken") && o.optString("haToken").isNotBlank()) o.optString("haToken") else cur.haToken,
                routerLabel = if (o.has("routerLabel")) o.optString("routerLabel", cur.routerLabel) else cur.routerLabel,
                routerDownloadEntity = if (o.has("routerDownloadEntity")) o.optString("routerDownloadEntity", cur.routerDownloadEntity) else cur.routerDownloadEntity,
                routerUploadEntity = if (o.has("routerUploadEntity")) o.optString("routerUploadEntity", cur.routerUploadEntity) else cur.routerUploadEntity,
                roomTempEntity = if (o.has("roomTempEntity")) o.optString("roomTempEntity", cur.roomTempEntity) else cur.roomTempEntity,
                roomHumidityEntity = if (o.has("roomHumidityEntity")) o.optString("roomHumidityEntity", cur.roomHumidityEntity) else cur.roomHumidityEntity,
                ev6Name = if (o.has("ev6Name")) o.optString("ev6Name", cur.ev6Name).trim().ifEmpty { "전기차" } else cur.ev6Name,
                ev6BatteryEntity = if (o.has("ev6BatteryEntity")) o.optString("ev6BatteryEntity", cur.ev6BatteryEntity) else cur.ev6BatteryEntity,
                ev6RangeEntity = if (o.has("ev6RangeEntity")) o.optString("ev6RangeEntity", cur.ev6RangeEntity) else cur.ev6RangeEntity,
                ev6ChargingEntity = if (o.has("ev6ChargingEntity")) o.optString("ev6ChargingEntity", cur.ev6ChargingEntity) else cur.ev6ChargingEntity,
                ev6TargetSocEntity = if (o.has("ev6TargetSocEntity")) o.optString("ev6TargetSocEntity", cur.ev6TargetSocEntity) else cur.ev6TargetSocEntity,
                ev6RemainTimeEntity = if (o.has("ev6RemainTimeEntity")) o.optString("ev6RemainTimeEntity", cur.ev6RemainTimeEntity) else cur.ev6RemainTimeEntity,
                printerName = if (o.has("printerName")) o.optString("printerName", cur.printerName).trim().ifEmpty { "3D 프린터" } else cur.printerName,
                printerStatusEntity = if (o.has("printerStatusEntity")) o.optString("printerStatusEntity", cur.printerStatusEntity) else cur.printerStatusEntity,
                printerProgressEntity = if (o.has("printerProgressEntity")) o.optString("printerProgressEntity", cur.printerProgressEntity) else cur.printerProgressEntity,
                printerRemainTimeEntity = if (o.has("printerRemainTimeEntity")) o.optString("printerRemainTimeEntity", cur.printerRemainTimeEntity) else cur.printerRemainTimeEntity,
                printerNozzleTempEntity = if (o.has("printerNozzleTempEntity")) o.optString("printerNozzleTempEntity", cur.printerNozzleTempEntity) else cur.printerNozzleTempEntity,
                printerBedTempEntity = if (o.has("printerBedTempEntity")) o.optString("printerBedTempEntity", cur.printerBedTempEntity) else cur.printerBedTempEntity,
                printerTaskNameEntity = if (o.has("printerTaskNameEntity")) o.optString("printerTaskNameEntity", cur.printerTaskNameEntity) else cur.printerTaskNameEntity,
                printerPowerEntity = if (o.has("printerPowerEntity")) o.optString("printerPowerEntity", cur.printerPowerEntity) else cur.printerPowerEntity,
                printerCameraEntity = if (o.has("printerCameraEntity")) o.optString("printerCameraEntity", cur.printerCameraEntity) else cur.printerCameraEntity,
                printerCameraMode = if (o.has("printerCameraMode")) o.optString("printerCameraMode", cur.printerCameraMode) else cur.printerCameraMode,
                printerCameraStreamUrl = if (o.has("printerCameraStreamUrl")) o.optString("printerCameraStreamUrl", cur.printerCameraStreamUrl) else cur.printerCameraStreamUrl,
                printerLightEntity = if (o.has("printerLightEntity")) o.optString("printerLightEntity", cur.printerLightEntity) else cur.printerLightEntity,
                weatherMode = weatherMode,
                regionName = if (o.has("regionName")) o.optString("regionName", cur.regionName) else cur.regionName,
                airKoreaStation = if (o.has("airKoreaStation")) o.optString("airKoreaStation", cur.airKoreaStation) else cur.airKoreaStation,
                haWeatherEntity = if (o.has("haWeatherEntity")) o.optString("haWeatherEntity", cur.haWeatherEntity) else cur.haWeatherEntity,
                haPm10Entity = if (o.has("haPm10Entity")) o.optString("haPm10Entity", cur.haPm10Entity) else cur.haPm10Entity,
                haPm25Entity = if (o.has("haPm25Entity")) o.optString("haPm25Entity", cur.haPm25Entity) else cur.haPm25Entity,
                spotifyMode = spotifyMode,
                haSpotifyEntity = if (o.has("haSpotifyEntity")) o.optString("haSpotifyEntity", cur.haSpotifyEntity) else cur.haSpotifyEntity,
                financeCurrencies = if (o.has("financeCurrencies")) o.optString("financeCurrencies", cur.financeCurrencies) else cur.financeCurrencies,
                financeStocks = if (o.has("financeStocks")) o.optString("financeStocks", cur.financeStocks) else cur.financeStocks,
                financeColorStyle = if (o.has("financeColorStyle")) o.optString("financeColorStyle", cur.financeColorStyle).ifBlank { "KOREA" } else cur.financeColorStyle,
                grokBotSoundEnabled = if (o.has("grokBotSoundEnabled")) o.optBoolean("grokBotSoundEnabled", cur.grokBotSoundEnabled) else cur.grokBotSoundEnabled,
                grokBotSoundMuteInSleep = if (o.has("grokBotSoundMuteInSleep")) o.optBoolean("grokBotSoundMuteInSleep", cur.grokBotSoundMuteInSleep) else cur.grokBotSoundMuteInSleep,
                grokBotSoundVolumePct = if (o.has("grokBotSoundVolumePct")) o.optInt("grokBotSoundVolumePct", cur.grokBotSoundVolumePct).coerceIn(10, 100) else cur.grokBotSoundVolumePct,
                grokBotLedEnabled = if (o.has("grokBotLedEnabled")) o.optBoolean("grokBotLedEnabled", cur.grokBotLedEnabled) else cur.grokBotLedEnabled,
                nfcPcEnabled = if (o.has("nfcPcEnabled")) o.optBoolean("nfcPcEnabled", cur.nfcPcEnabled) else cur.nfcPcEnabled,
                nfcPcHost = if (o.has("nfcPcHost")) o.optString("nfcPcHost", cur.nfcPcHost) else cur.nfcPcHost,
                nfcPcPort = if (o.has("nfcPcPort")) o.optInt("nfcPcPort", cur.nfcPcPort).coerceIn(1, 65535) else cur.nfcPcPort,
                nfcPcFeedbackEnabled = if (o.has("nfcPcFeedbackEnabled")) o.optBoolean("nfcPcFeedbackEnabled", cur.nfcPcFeedbackEnabled) else cur.nfcPcFeedbackEnabled,
                nfcPcAutoDiscover = if (o.has("nfcPcAutoDiscover")) o.optBoolean("nfcPcAutoDiscover", cur.nfcPcAutoDiscover) else cur.nfcPcAutoDiscover
            )
        }
    }

    private fun configToJsonString(cfg: LauncherConfig): String {
        val o = JSONObject()
        o.put("keepScreenOn", cfg.keepScreenOn)
        o.put("kioskLockEnabled", cfg.kioskLockEnabled)
        o.put("cameraAutoBrightnessEnabled", cfg.cameraAutoBrightnessEnabled)
        o.put("cameraAutoBrightnessExtraDimEnabled", cfg.cameraAutoBrightnessExtraDimEnabled)
        o.put("cameraAutoBrightnessMaxExtraDimPct", cfg.cameraAutoBrightnessMaxExtraDimPct)
        o.put("cameraAutoBrightnessSensitivity", cfg.cameraAutoBrightnessSensitivity)
        o.put("cameraAutoBrightnessIntervalSec", cfg.cameraAutoBrightnessIntervalSec)
        o.put("sleepModeEnabled", cfg.sleepModeEnabled)
        o.put("sleepStartHour", cfg.sleepStartHour)
        o.put("sleepStartMinute", cfg.sleepStartMinute)
        o.put("sleepEndHour", cfg.sleepEndHour)
        o.put("sleepEndMinute", cfg.sleepEndMinute)
        o.put("sleepBotStyle", cfg.sleepBotStyle)
        o.put("sleepShowStars", cfg.sleepShowStars)
        o.put("sleepShowZzz", cfg.sleepShowZzz)
        o.put("sleepShowClimate", cfg.sleepShowClimate)
        o.put("sleepShowAlarm", cfg.sleepShowAlarm)
        o.put("sleepClockBrightnessPct", cfg.sleepClockBrightnessPct)
        o.put("sleepPeekDurationSec", cfg.sleepPeekDurationSec)
        o.put("haUrl", cfg.haUrl)
        o.put("hasHaToken", cfg.haToken.isNotBlank())
        o.put("routerLabel", cfg.routerLabel)
        o.put("routerDownloadEntity", cfg.routerDownloadEntity)
        o.put("routerUploadEntity", cfg.routerUploadEntity)
        o.put("roomTempEntity", cfg.roomTempEntity)
        o.put("roomHumidityEntity", cfg.roomHumidityEntity)
        o.put("ev6Name", cfg.ev6Name)
        o.put("ev6BatteryEntity", cfg.ev6BatteryEntity)
        o.put("ev6RangeEntity", cfg.ev6RangeEntity)
        o.put("ev6ChargingEntity", cfg.ev6ChargingEntity)
        o.put("ev6TargetSocEntity", cfg.ev6TargetSocEntity)
        o.put("ev6RemainTimeEntity", cfg.ev6RemainTimeEntity)
        o.put("printerName", cfg.printerName)
        o.put("printerStatusEntity", cfg.printerStatusEntity)
        o.put("printerProgressEntity", cfg.printerProgressEntity)
        o.put("printerRemainTimeEntity", cfg.printerRemainTimeEntity)
        o.put("printerNozzleTempEntity", cfg.printerNozzleTempEntity)
        o.put("printerBedTempEntity", cfg.printerBedTempEntity)
        o.put("printerTaskNameEntity", cfg.printerTaskNameEntity)
        o.put("printerPowerEntity", cfg.printerPowerEntity)
        o.put("printerCameraEntity", cfg.printerCameraEntity)
        o.put("printerCameraMode", cfg.printerCameraMode)
        o.put("printerCameraStreamUrl", cfg.printerCameraStreamUrl)
        o.put("printerLightEntity", cfg.printerLightEntity)
        o.put("weatherMode", cfg.weatherMode.name)
        o.put("regionName", cfg.regionName)
        o.put("airKoreaStation", cfg.airKoreaStation)
        o.put("haWeatherEntity", cfg.haWeatherEntity)
        o.put("haPm10Entity", cfg.haPm10Entity)
        o.put("haPm25Entity", cfg.haPm25Entity)
        o.put("spotifyMode", cfg.spotifyMode.name)
        o.put("haSpotifyEntity", cfg.haSpotifyEntity)
        o.put("spotifyLoggedIn", cfg.spotifyAccessToken.isNotBlank())
        o.put("spotifyHasRefreshToken", cfg.spotifyRefreshToken.isNotBlank())
        o.put("financeCurrencies", cfg.financeCurrencies)
        o.put("financeStocks", cfg.financeStocks)
        o.put("financeColorStyle", cfg.financeColorStyle)
        o.put("grokLoggedIn", cfg.isGrokLoggedIn)
        o.put("grokBotSoundEnabled", cfg.grokBotSoundEnabled)
        o.put("grokBotSoundMuteInSleep", cfg.grokBotSoundMuteInSleep)
        o.put("grokBotSoundVolumePct", cfg.grokBotSoundVolumePct)
        o.put("grokBotLedEnabled", cfg.grokBotLedEnabled)
        o.put("nfcPcEnabled", cfg.nfcPcEnabled)
        o.put("nfcPcHost", cfg.nfcPcHost)
        o.put("nfcPcPort", cfg.nfcPcPort)
        o.put("nfcPcFeedbackEnabled", cfg.nfcPcFeedbackEnabled)
        o.put("nfcPcAutoDiscover", cfg.nfcPcAutoDiscover)
        val alarmsArr = JSONArray()
        cfg.alarms.forEach { a ->
            alarmsArr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("hour", a.hour)
                    put("minute", a.minute)
                    put("label", a.label)
                    put("enabled", a.enabled)
                    put("days", JSONArray(a.daysOfWeek.sorted()))
                }
            )
        }
        o.put("alarms", alarmsArr)
        return o.toString()
    }

    private fun stateToJsonString(st: DashboardUiState, haMap: Map<String, HaEntityState>): String {
        val o = JSONObject()
        o.put("appVersion", com.tossfront.launcher.BuildConfig.VERSION_NAME)
        o.put("timeText", st.timeText)
        o.put("dateText", st.dateText)
        o.put("wifiName", st.wifiName)
        o.put("routerLabel", st.routerLabel)
        o.put("downloadSpeedText", st.downloadSpeedText)
        o.put("uploadSpeedText", st.uploadSpeedText)
        o.put("roomTempText", st.roomTempText)
        o.put("roomHumidityText", st.roomHumidityText)
        o.put("roomComfortText", st.roomComfortText)
        o.put("ev6Name", st.ev6Name)
        o.put("ev6BatteryPct", st.ev6BatteryPct ?: JSONObject.NULL)
        o.put("ev6IsCharging", st.ev6IsCharging)
        o.put("ev6RangeKm", st.ev6RangeKm ?: JSONObject.NULL)
        o.put("ev6TargetSocPct", st.ev6TargetSocPct ?: JSONObject.NULL)
        o.put("ev6RemainTimeText", st.ev6RemainTimeText)
        o.put("isWithinSleepWindow", st.isWithinSleepWindow)
        o.put("ambientScore", st.autoBrightness.smoothedScore ?: JSONObject.NULL)
        o.put("ambientCondition", st.autoBrightness.conditionLabel)
        o.put("nextAlarmText", st.nextAlarmText)
        o.put("webStudioUrl", st.webStudioUrl)
        o.put("haConnected", st.haConnected)
        o.put("grokLoggedIn", st.grokLoggedIn)
        o.put("grokBotLedEnabled", settingsStore.config.value.grokBotLedEnabled)
        o.put("grokBotCount", st.grokBotCount)
        o.put("grokStatusText", st.grokStatusText)

        val w = st.weather
        o.put("weather", JSONObject().apply {
            put("locationName", w.locationName)
            put("tempC", w.tempC ?: JSONObject.NULL)
            put("minTempC", w.minTempC ?: JSONObject.NULL)
            put("maxTempC", w.maxTempC ?: JSONObject.NULL)
            put("conditionText", w.conditionText)
            put("kind", w.kind.name)
            put("pm10", w.pm10 ?: JSONObject.NULL)
            put("pm25", w.pm25 ?: JSONObject.NULL)
            put("pm10Grade", w.pm10Grade.name)
            put("pm25Grade", w.pm25Grade.name)
        })

        val p = st.printer
        o.put("printer", JSONObject().apply {
            put("name", p.name)
            put("configured", p.configured)
            put("statusText", p.statusText)
            put("isPrinting", p.isPrinting)
            put("isPaused", p.isPaused)
            put("isError", p.isError)
            put("progressPct", p.progressPct ?: JSONObject.NULL)
            put("remainTimeText", p.remainTimeText)
            put("nozzleTempC", p.nozzleTempC ?: JSONObject.NULL)
            put("bedTempC", p.bedTempC ?: JSONObject.NULL)
            put("taskName", p.taskName)
            put("powerText", p.powerText)
        })

        val sp = st.spotify
        o.put("spotify", JSONObject().apply {
            put("configured", sp.configured)
            put("active", sp.active)
            put("isPlaying", sp.isPlaying)
            put("trackTitle", sp.trackTitle)
            put("artistName", sp.artistName)
            put("deviceName", sp.deviceName)
            put("albumArtUrl", sp.albumArtUrl)
            put("progressMs", sp.progressMs)
            put("durationMs", sp.durationMs)
        })

        val fin = st.finance
        o.put("finance", JSONObject().apply {
            put("updatedAt", fin.updatedAt)
            put("colorStyle", st.financeColorStyle)
            val fxArr = JSONArray()
            fin.exchangeRates.forEach { fx ->
                fxArr.put(JSONObject().apply {
                    put("code", fx.code)
                    put("label", fx.label)
                    put("unitLabel", fx.unitLabel)
                    put("priceText", fx.priceText)
                    put("changeText", fx.changeText)
                    put("ratioText", fx.ratioText)
                    put("direction", fx.direction)
                })
            }
            put("exchangeRates", fxArr)
            val stArr = JSONArray()
            fin.stocks.forEach { s ->
                stArr.put(JSONObject().apply {
                    put("symbol", s.symbol)
                    put("name", s.name)
                    put("market", s.market)
                    put("priceText", s.priceText)
                    put("changeText", s.changeText)
                    put("ratioText", s.ratioText)
                    put("direction", s.direction)
                    put("status", s.status)
                })
            }
            put("stocks", stArr)
        })

        val haObj = JSONObject()
        haMap.forEach { (id, entity) ->
            haObj.put(
                id,
                JSONObject().apply {
                    put("state", entity.state)
                    put("unit", entity.unit)
                    put("friendlyName", entity.friendlyName)
                }
            )
        }
        o.put("haEntities", haObj)
        return o.toString()
    }
}
