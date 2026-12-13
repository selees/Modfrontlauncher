package com.tossfront.launcher.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WeatherSourceMode(val label: String) {
    KOREA_AUTO("국내 기상청 모델 (무료·키 불필요)"),
    GOOGLE_MAPS("Google Maps Weather + Air Quality"),
    KMA_AIRKOREA("공공데이터포털 (기상청+에어코리아)"),
    HOME_ASSISTANT("Home Assistant 엔티티")
}

enum class SpotifySourceMode(val label: String) {
    AUTO("자동 (직접 로그인 우선, 미로그인 시 HA)"),
    DIRECT("Spotify 직접 로그인 (OAuth)"),
    HOME_ASSISTANT("Home Assistant 미디어 플레이어")
}

data class KoreaRegionPreset(
    val name: String,
    val lat: Double,
    val lon: Double,
    val airKoreaStation: String,
    val fullAddress: String = ""
)

val KOREA_REGIONS = listOf(
    // 서울
    KoreaRegionPreset("서울 강남구", 37.5172, 127.0473, "강남구"),
    KoreaRegionPreset("서울 종로구", 37.5730, 126.9794, "종로구"),
    KoreaRegionPreset("서울 마포구", 37.5663, 126.9019, "마포구"),
    KoreaRegionPreset("서울 송파구", 37.5145, 127.1059, "송파구"),
    KoreaRegionPreset("서울 영등포구", 37.5264, 126.8963, "영등포구"),
    KoreaRegionPreset("서울 서초구", 37.4837, 127.0324, "서초구"),
    KoreaRegionPreset("서울 강서구", 37.5509, 126.8495, "강서구"),
    KoreaRegionPreset("서울 노원구", 37.6542, 127.0568, "노원구"),
    // 경기 / 인천
    KoreaRegionPreset("경기 성남시", 37.4200, 127.1267, "정자동"),
    KoreaRegionPreset("경기 수원시", 37.2636, 127.0286, "인계동"),
    KoreaRegionPreset("경기 용인시", 37.2411, 127.1776, "김량장동"),
    KoreaRegionPreset("경기 고양시", 37.6584, 126.8320, "행신동"),
    KoreaRegionPreset("경기 화성시", 37.1995, 126.8312, "향남읍"),
    KoreaRegionPreset("경기 부천시", 37.5034, 126.7660, "중동"),
    KoreaRegionPreset("경기 안산시", 37.3219, 126.8309, "고잔동"),
    KoreaRegionPreset("경기 안양시", 37.3943, 126.9568, "안양2동"),
    KoreaRegionPreset("경기 평택시", 36.9921, 127.1129, "비전동"),
    KoreaRegionPreset("경기 파주시", 37.7599, 126.7802, "금촌동"),
    KoreaRegionPreset("인천 남동구", 37.4474, 126.7315, "구월동"),
    KoreaRegionPreset("인천 연수구", 37.4102, 126.6783, "송도"),
    KoreaRegionPreset("인천 부평구", 37.5074, 126.7218, "부평"),
    // 전북 / 전남 / 광주
    KoreaRegionPreset("전북 군산시", 35.9677, 126.7366, "신풍동"),
    KoreaRegionPreset("전북 전주시", 35.8242, 127.1480, "중앙동"),
    KoreaRegionPreset("전북 익산시", 35.9483, 126.9576, "모현동"),
    KoreaRegionPreset("전북 정읍시", 35.5699, 126.8559, "연지동"),
    KoreaRegionPreset("전북 남원시", 35.4164, 127.3905, "죽항동"),
    KoreaRegionPreset("전북 김제시", 35.8036, 126.8807, "요촌동"),
    KoreaRegionPreset("전북 완주군", 35.9047, 127.1620, "봉동읍"),
    KoreaRegionPreset("광주 서구", 35.1520, 126.8895, "농성동"),
    KoreaRegionPreset("전남 목포시", 34.8118, 126.3922, "용당동"),
    KoreaRegionPreset("전남 여수시", 34.7604, 127.6622, "문수동"),
    KoreaRegionPreset("전남 순천시", 34.9506, 127.4872, "장천동"),
    KoreaRegionPreset("전남 광양시", 34.9407, 127.6959, "중동"),
    // 충북 / 충남 / 대전 / 세종
    KoreaRegionPreset("대전 서구", 36.3554, 127.3838, "둔산동"),
    KoreaRegionPreset("세종시", 36.4801, 127.2890, "아름동"),
    KoreaRegionPreset("충북 청주시", 36.6424, 127.4890, "용담동"),
    KoreaRegionPreset("충북 충주시", 36.9910, 127.9259, "칠금동"),
    KoreaRegionPreset("충남 천안시", 36.8151, 127.1139, "성황동"),
    KoreaRegionPreset("충남 아산시", 36.7898, 127.0025, "모종동"),
    KoreaRegionPreset("충남 서산시", 36.7845, 126.4503, "동문동"),
    KoreaRegionPreset("충남 당진시", 36.8936, 126.6283, "당진시청사"),
    // 강원
    KoreaRegionPreset("강원 춘천시", 37.8813, 127.7298, "중앙로"),
    KoreaRegionPreset("강원 원주시", 37.3422, 127.9202, "명륜동"),
    KoreaRegionPreset("강원 강릉시", 37.7519, 128.8761, "옥천동"),
    KoreaRegionPreset("강원 속초시", 38.2070, 128.5918, "금호동"),
    // 부산 / 대구 / 울산 / 경북 / 경남
    KoreaRegionPreset("부산 해운대구", 35.1631, 129.1636, "좌동"),
    KoreaRegionPreset("부산 부산진구", 35.1628, 129.0531, "전포동"),
    KoreaRegionPreset("대구 중구", 35.8694, 128.6062, "수창동"),
    KoreaRegionPreset("대구 수성구", 35.8581, 128.6306, "지산동"),
    KoreaRegionPreset("울산 남구", 35.5438, 129.3301, "신정동"),
    KoreaRegionPreset("경북 포항시", 36.0190, 129.3435, "죽도동"),
    KoreaRegionPreset("경북 경주시", 35.8562, 129.2247, "성건동"),
    KoreaRegionPreset("경북 구미시", 36.1195, 128.3446, "형곡동"),
    KoreaRegionPreset("경북 안동시", 36.5684, 128.7294, "명륜동"),
    KoreaRegionPreset("경남 창원시", 35.2280, 128.6811, "용지동"),
    KoreaRegionPreset("경남 김해시", 35.2285, 128.8894, "동상동"),
    KoreaRegionPreset("경남 진주시", 35.1800, 128.1076, "상대동"),
    KoreaRegionPreset("경남 거제시", 34.8806, 128.6211, "아주동"),
    // 제주
    KoreaRegionPreset("제주 제주시", 33.4996, 126.5312, "이도동"),
    KoreaRegionPreset("제주 서귀포시", 33.2541, 126.5601, "동홍동")
)

data class LauncherConfig(
    // Home Assistant
    val haUrl: String = "http://homeassistant.local:8123",
    val haToken: String = "",
    val routerLabel: String = "",
    val routerDownloadEntity: String = "",
    val routerUploadEntity: String = "",
    val roomTempEntity: String = "",
    val roomHumidityEntity: String = "",
    val ev6Name: String = "전기차",
    val ev6BatteryEntity: String = "",
    val ev6ChargingEntity: String = "",
    val ev6RangeEntity: String = "",
    val ev6TargetSocEntity: String = "",
    val ev6RemainTimeEntity: String = "",
    val ev6CustomImageUri: String = "",

    // 3D Printer (any printer via Home Assistant)
    val printerName: String = "3D 프린터",
    val printerStatusEntity: String = "",
    val printerProgressEntity: String = "",
    val printerRemainTimeEntity: String = "",
    val printerNozzleTempEntity: String = "",
    val printerBedTempEntity: String = "",
    val printerTaskNameEntity: String = "",
    val printerPowerEntity: String = "",
    val printerCameraEntity: String = "",
    val printerCameraMode: String = "AUTO", // AUTO | HA_WEBRTC | WEB_URL | HA_SNAPSHOT
    val printerCameraStreamUrl: String = "",
    val printerLightEntity: String = "",

    // Korea Weather & Fine Dust
    val weatherMode: WeatherSourceMode = WeatherSourceMode.KOREA_AUTO,
    val regionName: String = "서울 강남구",
    val latitude: Double = 37.5172,
    val longitude: Double = 127.0473,
    val dataGoKrApiKey: String = "",
    val airKoreaStation: String = "강남구",
    val googleMapsApiKey: String = "",
    val haWeatherEntity: String = "",
    val haPm10Entity: String = "",
    val haPm25Entity: String = "",

    // Spotify (Both Direct OAuth PKCE & HA media_player)
    val spotifyMode: SpotifySourceMode = SpotifySourceMode.AUTO,
    val spotifyClientId: String = DEFAULT_SPOTIFY_CLIENT_ID,
    val spotifyRedirectUri: String = SpotifyClient.REDIRECT_URI,
    val spotifyAccessToken: String = "",
    val spotifyRefreshToken: String = "",
    val spotifyExpiresAtMs: Long = 0L,
    val spotifyCodeVerifier: String = "",
    val haSpotifyEntity: String = "",

    // Device / Launcher Behavior
    val keepScreenOn: Boolean = true,
    val kioskLockEnabled: Boolean = true,
    val haPollSeconds: Int = 5,

    // Front Camera Auto-Brightness
    val cameraAutoBrightnessEnabled: Boolean = true,
    val cameraAutoBrightnessCameraId: String = "0",
    val cameraAutoBrightnessIntervalSec: Int = 15,
    val cameraAutoBrightnessSensitivity: Int = 1, // 0=둔감, 1=보통, 2=민감
    val cameraAutoBrightnessExtraDimEnabled: Boolean = true,
    val cameraAutoBrightnessMaxExtraDimPct: Int = 55,

    // Sleep Mode (Bedtime Grok Bot screen, default 00:00 ~ 06:00)
    val sleepModeEnabled: Boolean = true,
    val sleepStartHour: Int = 0,
    val sleepStartMinute: Int = 0,
    val sleepEndHour: Int = 6,
    val sleepEndMinute: Int = 0,
    val sleepBotStyle: String = "BLACK_ORB", // BLACK_ORB | PEARL_ORB | MINIMAL_CLOCK
    val sleepShowStars: Boolean = true,
    val sleepShowZzz: Boolean = true,
    val sleepShowClimate: Boolean = true,
    val sleepShowAlarm: Boolean = true,
    val sleepClockBrightnessPct: Int = 75,   // 25..100
    val sleepPeekDurationSec: Int = 60,      // 15..300

    // Finance (Exchange Rates & Major Stocks via Naver Finance)
    val financeCurrencies: String = "USD,JPY,EUR,CNY",
    val financeStocks: String = "KOSPI,.IXIC,005930,000660",
    val financeColorStyle: String = "KOREA", // KOREA (Red up / Blue down) | GLOBAL (Green up / Red down)

    // Grok Bot In-App Session (strictly internal; never shown or editable manually)
    val grokSessionCookie: String = "",
    val grokBotSoundEnabled: Boolean = true,
    val grokBotSoundMuteInSleep: Boolean = true,
    val grokBotSoundVolumePct: Int = 70,
    val grokBotLedEnabled: Boolean = true,
    val grokBotLedLastState: String = "",
    val nfcPcEnabled: Boolean = false,
    val nfcPcHost: String = "",
    val nfcPcPort: Int = 17865,
    val nfcPcToken: String = "",
    val nfcPcFeedbackEnabled: Boolean = true,
    val nfcPcAutoDiscover: Boolean = true,
    val nfcReaderModel: String = "P2",

    // Alarms (default 08:15 daily)
    val alarms: List<LauncherAlarm> = LauncherAlarm.defaultAlarms()
) {
    val isGrokLoggedIn: Boolean
        get() = grokSessionCookie.isNotBlank()
}

const val DEFAULT_SPOTIFY_CLIENT_ID = ""

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("front_launcher_prefs", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<LauncherConfig> = _config.asStateFlow()

    private fun load(): LauncherConfig {
        if (!prefs.getBoolean("prefilled_default_alarm_0815", false)) {
            prefs.edit()
                .putString("alarmsJson", LauncherAlarm.toJson(LauncherAlarm.defaultAlarms()))
                .putBoolean("prefilled_default_alarm_0815", true)
                .apply()
        }
        val weatherMode = runCatching {
            WeatherSourceMode.valueOf(prefs.getString("weatherMode", WeatherSourceMode.KOREA_AUTO.name)!!)
        }.getOrDefault(WeatherSourceMode.KOREA_AUTO)
        val spotifyMode = runCatching {
            SpotifySourceMode.valueOf(prefs.getString("spotifyMode", SpotifySourceMode.AUTO.name)!!)
        }.getOrDefault(SpotifySourceMode.AUTO)

        return LauncherConfig(
            haUrl = prefs.getString("haUrl", "http://homeassistant.local:8123") ?: "http://homeassistant.local:8123",
            haToken = prefs.getString("haToken", "") ?: "",
            routerLabel = prefs.getString("routerLabel", "") ?: "",
            routerDownloadEntity = prefs.getString("routerDownloadEntity", "") ?: "",
            routerUploadEntity = prefs.getString("routerUploadEntity", "") ?: "",
            roomTempEntity = prefs.getString("roomTempEntity", "") ?: "",
            roomHumidityEntity = prefs.getString("roomHumidityEntity", "") ?: "",
            ev6Name = prefs.getString("ev6Name", "전기차") ?: "전기차",
            ev6BatteryEntity = prefs.getString("ev6BatteryEntity", "") ?: "",
            ev6ChargingEntity = prefs.getString("ev6ChargingEntity", "") ?: "",
            ev6RangeEntity = prefs.getString("ev6RangeEntity", "") ?: "",
            ev6TargetSocEntity = prefs.getString("ev6TargetSocEntity", "") ?: "",
            ev6RemainTimeEntity = prefs.getString("ev6RemainTimeEntity", "") ?: "",
            ev6CustomImageUri = prefs.getString("ev6CustomImageUri", "") ?: "",
            printerName = prefs.getString("printerName", "3D 프린터") ?: "3D 프린터",
            printerStatusEntity = prefs.getString("printerStatusEntity", "") ?: "",
            printerProgressEntity = prefs.getString("printerProgressEntity", "") ?: "",
            printerRemainTimeEntity = prefs.getString("printerRemainTimeEntity", "") ?: "",
            printerNozzleTempEntity = prefs.getString("printerNozzleTempEntity", "") ?: "",
            printerBedTempEntity = prefs.getString("printerBedTempEntity", "") ?: "",
            printerTaskNameEntity = prefs.getString("printerTaskNameEntity", "") ?: "",
            printerPowerEntity = prefs.getString("printerPowerEntity", "") ?: "",
            printerCameraEntity = prefs.getString("printerCameraEntity", "") ?: "",
            printerCameraMode = prefs.getString("printerCameraMode", "AUTO") ?: "AUTO",
            printerCameraStreamUrl = prefs.getString("printerCameraStreamUrl", "") ?: "",
            printerLightEntity = prefs.getString("printerLightEntity", "") ?: "",
            weatherMode = weatherMode,
            regionName = prefs.getString("regionName", "서울 강남구") ?: "서울 강남구",
            latitude = java.lang.Double.longBitsToDouble(
                prefs.getLong("latitude", java.lang.Double.doubleToRawLongBits(37.5172))
            ),
            longitude = java.lang.Double.longBitsToDouble(
                prefs.getLong("longitude", java.lang.Double.doubleToRawLongBits(127.0473))
            ),
            dataGoKrApiKey = prefs.getString("dataGoKrApiKey", "") ?: "",
            airKoreaStation = prefs.getString("airKoreaStation", "강남구") ?: "강남구",
            googleMapsApiKey = prefs.getString("googleMapsApiKey", "") ?: "",
            haWeatherEntity = prefs.getString("haWeatherEntity", "") ?: "",
            haPm10Entity = prefs.getString("haPm10Entity", "") ?: "",
            haPm25Entity = prefs.getString("haPm25Entity", "") ?: "",
            spotifyMode = spotifyMode,
            spotifyClientId = prefs.getString("spotifyClientId", DEFAULT_SPOTIFY_CLIENT_ID)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_SPOTIFY_CLIENT_ID,
            spotifyRedirectUri = prefs.getString("spotifyRedirectUri", SpotifyClient.REDIRECT_URI)
                ?.takeIf { it.isNotBlank() } ?: SpotifyClient.REDIRECT_URI,
            spotifyAccessToken = prefs.getString("spotifyAccessToken", "") ?: "",
            spotifyRefreshToken = prefs.getString("spotifyRefreshToken", "") ?: "",
            spotifyExpiresAtMs = prefs.getLong("spotifyExpiresAtMs", 0L),
            spotifyCodeVerifier = prefs.getString("spotifyCodeVerifier", "") ?: "",
            haSpotifyEntity = prefs.getString("haSpotifyEntity", "") ?: "",
            keepScreenOn = prefs.getBoolean("keepScreenOn", true),
            kioskLockEnabled = prefs.getBoolean("kioskLockEnabled", true),
            haPollSeconds = prefs.getInt("haPollSeconds", 5).coerceIn(2, 60),
            cameraAutoBrightnessEnabled = prefs.getBoolean("cameraAutoBrightnessEnabled", true),
            cameraAutoBrightnessCameraId = prefs.getString("cameraAutoBrightnessCameraId", "0") ?: "0",
            cameraAutoBrightnessIntervalSec = prefs.getInt("cameraAutoBrightnessIntervalSec", 15).coerceIn(5, 120),
            cameraAutoBrightnessSensitivity = prefs.getInt("cameraAutoBrightnessSensitivity", 1).coerceIn(0, 2),
            cameraAutoBrightnessExtraDimEnabled = prefs.getBoolean("cameraAutoBrightnessExtraDimEnabled", true),
            cameraAutoBrightnessMaxExtraDimPct = prefs.getInt("cameraAutoBrightnessMaxExtraDimPct", 55).coerceIn(0, 75),
            sleepModeEnabled = prefs.getBoolean("sleepModeEnabled", true),
            sleepStartHour = prefs.getInt("sleepStartHour", 0).coerceIn(0, 23),
            sleepStartMinute = prefs.getInt("sleepStartMinute", 0).coerceIn(0, 59),
            sleepEndHour = prefs.getInt("sleepEndHour", 6).coerceIn(0, 23),
            sleepEndMinute = prefs.getInt("sleepEndMinute", 0).coerceIn(0, 59),
            sleepBotStyle = prefs.getString("sleepBotStyle", "BLACK_ORB") ?: "BLACK_ORB",
            sleepShowStars = prefs.getBoolean("sleepShowStars", true),
            sleepShowZzz = prefs.getBoolean("sleepShowZzz", true),
            sleepShowClimate = prefs.getBoolean("sleepShowClimate", true),
            sleepShowAlarm = prefs.getBoolean("sleepShowAlarm", true),
            sleepClockBrightnessPct = prefs.getInt("sleepClockBrightnessPct", 75).coerceIn(25, 100),
            sleepPeekDurationSec = prefs.getInt("sleepPeekDurationSec", 60).coerceIn(15, 300),
            financeCurrencies = prefs.getString("financeCurrencies", "USD,JPY,EUR,CNY") ?: "USD,JPY,EUR,CNY",
            financeStocks = prefs.getString("financeStocks", "KOSPI,.IXIC,005930,000660") ?: "KOSPI,.IXIC,005930,000660",
            financeColorStyle = prefs.getString("financeColorStyle", "KOREA") ?: "KOREA",
            grokSessionCookie = prefs.getString("grokSessionCookie", "") ?: "",
            grokBotSoundEnabled = prefs.getBoolean("grokBotSoundEnabled", true),
            grokBotSoundMuteInSleep = prefs.getBoolean("grokBotSoundMuteInSleep", true),
            grokBotSoundVolumePct = prefs.getInt("grokBotSoundVolumePct", 70).coerceIn(10, 100),
            grokBotLedEnabled = prefs.getBoolean("grokBotLedEnabled", true),
            grokBotLedLastState = prefs.getString("grokBotLedLastState", "") ?: "",
            nfcPcEnabled = prefs.getBoolean("nfcPcEnabled", false),
            nfcPcHost = prefs.getString("nfcPcHost", "") ?: "",
            nfcPcPort = prefs.getInt("nfcPcPort", 17865).coerceIn(1, 65535),
            nfcPcToken = prefs.getString("nfcPcToken", "") ?: "",
            nfcPcFeedbackEnabled = prefs.getBoolean("nfcPcFeedbackEnabled", true),
            nfcPcAutoDiscover = prefs.getBoolean("nfcPcAutoDiscover", true),
            nfcReaderModel = prefs.getString("nfcReaderModel", "P2") ?: "P2",
            alarms = LauncherAlarm.fromJson(prefs.getString("alarmsJson", null))
        )
    }

    fun update(transform: (LauncherConfig) -> LauncherConfig) {
        val next = transform(_config.value)
        _config.value = next
        prefs.edit()
            .putString("haUrl", next.haUrl.trim())
            .putString("haToken", next.haToken.trim())
            .putString("routerLabel", next.routerLabel.trim())
            .putString("routerDownloadEntity", next.routerDownloadEntity.trim())
            .putString("routerUploadEntity", next.routerUploadEntity.trim())
            .putString("roomTempEntity", next.roomTempEntity.trim())
            .putString("roomHumidityEntity", next.roomHumidityEntity.trim())
            .putString("ev6Name", next.ev6Name.trim().ifEmpty { "전기차" })
            .putString("ev6BatteryEntity", next.ev6BatteryEntity.trim())
            .putString("ev6ChargingEntity", next.ev6ChargingEntity.trim())
            .putString("ev6RangeEntity", next.ev6RangeEntity.trim())
            .putString("ev6TargetSocEntity", next.ev6TargetSocEntity.trim())
            .putString("ev6RemainTimeEntity", next.ev6RemainTimeEntity.trim())
            .putString("ev6CustomImageUri", next.ev6CustomImageUri)
            .putString("printerName", next.printerName.trim().ifEmpty { "3D 프린터" })
            .putString("printerStatusEntity", next.printerStatusEntity.trim())
            .putString("printerProgressEntity", next.printerProgressEntity.trim())
            .putString("printerRemainTimeEntity", next.printerRemainTimeEntity.trim())
            .putString("printerNozzleTempEntity", next.printerNozzleTempEntity.trim())
            .putString("printerBedTempEntity", next.printerBedTempEntity.trim())
            .putString("printerTaskNameEntity", next.printerTaskNameEntity.trim())
            .putString("printerPowerEntity", next.printerPowerEntity.trim())
            .putString("printerCameraEntity", next.printerCameraEntity.trim())
            .putString("printerCameraMode", next.printerCameraMode.trim().ifBlank { "AUTO" })
            .putString("printerCameraStreamUrl", next.printerCameraStreamUrl.trim())
            .putString("printerLightEntity", next.printerLightEntity.trim())
            .putString("weatherMode", next.weatherMode.name)
            .putString("regionName", next.regionName.trim().ifEmpty { "서울 강남구" })
            .putLong("latitude", java.lang.Double.doubleToRawLongBits(next.latitude))
            .putLong("longitude", java.lang.Double.doubleToRawLongBits(next.longitude))
            .putString("dataGoKrApiKey", next.dataGoKrApiKey.trim())
            .putString("airKoreaStation", next.airKoreaStation.trim())
            .putString("googleMapsApiKey", next.googleMapsApiKey.trim())
            .putString("haWeatherEntity", next.haWeatherEntity.trim())
            .putString("haPm10Entity", next.haPm10Entity.trim())
            .putString("haPm25Entity", next.haPm25Entity.trim())
            .putString("spotifyMode", next.spotifyMode.name)
            .putString("spotifyClientId", next.spotifyClientId.trim())
            .putString("spotifyRedirectUri", next.spotifyRedirectUri.trim().ifEmpty { SpotifyClient.REDIRECT_URI })
            .putString("spotifyAccessToken", next.spotifyAccessToken)
            .putString("spotifyRefreshToken", next.spotifyRefreshToken)
            .putLong("spotifyExpiresAtMs", next.spotifyExpiresAtMs)
            .putString("spotifyCodeVerifier", next.spotifyCodeVerifier)
            .putString("haSpotifyEntity", next.haSpotifyEntity.trim())
            .putBoolean("keepScreenOn", next.keepScreenOn)
            .putBoolean("kioskLockEnabled", next.kioskLockEnabled)
            .putInt("haPollSeconds", next.haPollSeconds.coerceIn(2, 60))
            .putBoolean("cameraAutoBrightnessEnabled", next.cameraAutoBrightnessEnabled)
            .putString("cameraAutoBrightnessCameraId", next.cameraAutoBrightnessCameraId.trim().ifBlank { "0" })
            .putInt("cameraAutoBrightnessIntervalSec", next.cameraAutoBrightnessIntervalSec.coerceIn(5, 120))
            .putInt("cameraAutoBrightnessSensitivity", next.cameraAutoBrightnessSensitivity.coerceIn(0, 2))
            .putBoolean("cameraAutoBrightnessExtraDimEnabled", next.cameraAutoBrightnessExtraDimEnabled)
            .putInt("cameraAutoBrightnessMaxExtraDimPct", next.cameraAutoBrightnessMaxExtraDimPct.coerceIn(0, 75))
            .putBoolean("sleepModeEnabled", next.sleepModeEnabled)
            .putInt("sleepStartHour", next.sleepStartHour.coerceIn(0, 23))
            .putInt("sleepStartMinute", next.sleepStartMinute.coerceIn(0, 59))
            .putInt("sleepEndHour", next.sleepEndHour.coerceIn(0, 23))
            .putInt("sleepEndMinute", next.sleepEndMinute.coerceIn(0, 59))
            .putString("sleepBotStyle", next.sleepBotStyle.ifBlank { "BLACK_ORB" })
            .putBoolean("sleepShowStars", next.sleepShowStars)
            .putBoolean("sleepShowZzz", next.sleepShowZzz)
            .putBoolean("sleepShowClimate", next.sleepShowClimate)
            .putBoolean("sleepShowAlarm", next.sleepShowAlarm)
            .putInt("sleepClockBrightnessPct", next.sleepClockBrightnessPct.coerceIn(25, 100))
            .putInt("sleepPeekDurationSec", next.sleepPeekDurationSec.coerceIn(15, 300))
            .putString("financeCurrencies", next.financeCurrencies.trim().ifBlank { "USD,JPY,EUR,CNY" })
            .putString("financeStocks", next.financeStocks.trim().ifBlank { "KOSPI,.IXIC,005930,000660" })
            .putString("financeColorStyle", next.financeColorStyle.trim().ifBlank { "KOREA" })
            .putString("grokSessionCookie", next.grokSessionCookie.trim())
            .putBoolean("grokBotSoundEnabled", next.grokBotSoundEnabled)
            .putBoolean("grokBotSoundMuteInSleep", next.grokBotSoundMuteInSleep)
            .putInt("grokBotSoundVolumePct", next.grokBotSoundVolumePct.coerceIn(10, 100))
            .putBoolean("grokBotLedEnabled", next.grokBotLedEnabled)
            .putString("grokBotLedLastState", next.grokBotLedLastState)
            .putBoolean("nfcPcEnabled", next.nfcPcEnabled)
            .putString("nfcPcHost", next.nfcPcHost.trim())
            .putInt("nfcPcPort", next.nfcPcPort.coerceIn(1, 65535))
            .putString("nfcPcToken", next.nfcPcToken.trim())
            .putBoolean("nfcPcFeedbackEnabled", next.nfcPcFeedbackEnabled)
            .putBoolean("nfcPcAutoDiscover", next.nfcPcAutoDiscover)
            .putString("nfcReaderModel", next.nfcReaderModel.trim().ifBlank { "P2" })
            .putString("alarmsJson", LauncherAlarm.toJson(next.alarms))
            .apply()
    }
}
