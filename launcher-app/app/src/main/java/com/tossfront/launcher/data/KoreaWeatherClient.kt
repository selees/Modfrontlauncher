package com.tossfront.launcher.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

enum class WeatherKind {
    CLEAR, PARTLY_CLOUDY, CLOUDY, FOG, RAIN, SNOW, THUNDER
}

enum class DustGrade(val label: String) {
    GOOD("좋음"),
    MODERATE("보통"),
    BAD("나쁨"),
    VERY_BAD("매우나쁨"),
    UNKNOWN("--")
}

data class WeatherUiData(
    val locationName: String = "서울 강남구",
    val conditionText: String = "맑음",
    val kind: WeatherKind = WeatherKind.CLEAR,
    val tempC: Int? = null,
    val minTempC: Int? = null,
    val maxTempC: Int? = null,
    val pm10: Int? = null,
    val pm25: Int? = null,
    val pm10Grade: DustGrade = DustGrade.UNKNOWN,
    val pm25Grade: DustGrade = DustGrade.UNKNOWN,
    val sourceNote: String = ""
)

class KoreaWeatherClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private var cachedGoogleDailyKey: String = ""
    private var cachedGoogleDailyAtMs: Long = 0L
    private var cachedGoogleMinC: Int? = null
    private var cachedGoogleMaxC: Int? = null

    suspend fun fetchWeather(
        config: LauncherConfig,
        haStates: Map<String, HaEntityState>
    ): WeatherUiData = withContext(Dispatchers.IO) {
        when (config.weatherMode) {
            WeatherSourceMode.HOME_ASSISTANT -> {
                val fromHa = buildFromHomeAssistant(config, haStates)
                if (fromHa.tempC != null) fromHa else fetchOpenMeteoKorea(config)
            }
            WeatherSourceMode.GOOGLE_MAPS -> {
                if (config.googleMapsApiKey.isNotBlank()) {
                    runCatching { fetchGoogleMapsWeather(config) }
                        .getOrElse { fetchOpenMeteoKorea(config) }
                } else {
                    fetchOpenMeteoKorea(config)
                }
            }
            WeatherSourceMode.KMA_AIRKOREA -> {
                if (config.dataGoKrApiKey.isNotBlank()) {
                    runCatching { fetchKmaAndAirKorea(config) }
                        .getOrElse { fetchOpenMeteoKorea(config) }
                } else {
                    fetchOpenMeteoKorea(config)
                }
            }
            WeatherSourceMode.KOREA_AUTO -> fetchOpenMeteoKorea(config)
        }
    }

    private fun buildFromHomeAssistant(
        config: LauncherConfig,
        haStates: Map<String, HaEntityState>
    ): WeatherUiData {
        val weather = haStates[config.haWeatherEntity]
        val pm10Val = haStates[config.haPm10Entity]?.numericState()?.roundToInt()
        val pm25Val = haStates[config.haPm25Entity]?.numericState()?.roundToInt()

        val temp = weather?.attributes?.optDouble("temperature", Double.NaN)
            ?.takeIf { !it.isNaN() }?.roundToInt()
        val condRaw = weather?.state?.lowercase().orEmpty()
        val (kind, text) = mapHaCondition(condRaw)

        return WeatherUiData(
            locationName = config.regionName,
            conditionText = text,
            kind = kind,
            tempC = temp,
            minTempC = null,
            maxTempC = null,
            pm10 = pm10Val,
            pm25 = pm25Val,
            pm10Grade = gradePm10Korea(pm10Val),
            pm25Grade = gradePm25Korea(pm25Val),
            sourceNote = "HA"
        )
    }

    /**
     * Zero-key Korea weather using Open-Meteo KMA Seamless (기상청 수치예보 모델) + Air Quality.
     */
    private fun fetchOpenMeteoKorea(config: LauncherConfig): WeatherUiData {
        var tempC: Int? = null
        var minC: Int? = null
        var maxC: Int? = null
        var wmoCode = 0

        runCatching {
            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${config.latitude}&longitude=${config.longitude}" +
                "&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min" +
                "&models=kma_seamless" +
                "&timezone=Asia%2FSeoul&forecast_days=1"
            val json = getJson(url)
            val current = json.optJSONObject("current")
            if (current != null) {
                val t = current.optDouble("temperature_2m", Double.NaN)
                if (!t.isNaN()) tempC = t.roundToInt()
                wmoCode = current.optInt("weather_code", 0)
            }
            val daily = json.optJSONObject("daily")
            if (daily != null) {
                val mins = daily.optJSONArray("temperature_2m_min")
                val maxs = daily.optJSONArray("temperature_2m_max")
                if (mins != null && mins.length() > 0) minC = mins.optDouble(0).roundToInt()
                if (maxs != null && maxs.length() > 0) maxC = maxs.optDouble(0).roundToInt()
            }
        }

        // Fallback to default Open-Meteo global model if kma_seamless returned null
        if (tempC == null) {
            runCatching {
                val url = "https://api.open-meteo.com/v1/forecast" +
                    "?latitude=${config.latitude}&longitude=${config.longitude}" +
                    "&current=temperature_2m,weather_code" +
                    "&daily=temperature_2m_max,temperature_2m_min" +
                    "&timezone=Asia%2FSeoul&forecast_days=1"
                val json = getJson(url)
                val current = json.optJSONObject("current")
                if (current != null) {
                    val t = current.optDouble("temperature_2m", Double.NaN)
                    if (!t.isNaN()) tempC = t.roundToInt()
                    wmoCode = current.optInt("weather_code", 0)
                }
                val daily = json.optJSONObject("daily")
                if (daily != null) {
                    val mins = daily.optJSONArray("temperature_2m_min")
                    val maxs = daily.optJSONArray("temperature_2m_max")
                    if (mins != null && mins.length() > 0) minC = mins.optDouble(0).roundToInt()
                    if (maxs != null && maxs.length() > 0) maxC = maxs.optDouble(0).roundToInt()
                }
            }
        }

        var pm10: Int? = null
        var pm25: Int? = null
        runCatching {
            val aqUrl = "https://air-quality-api.open-meteo.com/v1/air-quality" +
                "?latitude=${config.latitude}&longitude=${config.longitude}" +
                "&current=pm10,pm2_5&timezone=Asia%2FSeoul"
            val aqJson = getJson(aqUrl)
            val cur = aqJson.optJSONObject("current")
            if (cur != null) {
                val v10 = cur.optDouble("pm10", Double.NaN)
                val v25 = cur.optDouble("pm2_5", Double.NaN)
                if (!v10.isNaN()) pm10 = v10.roundToInt()
                if (!v25.isNaN()) pm25 = v25.roundToInt()
            }
        }

        val (kind, text) = mapWmoCode(wmoCode)
        return WeatherUiData(
            locationName = config.regionName,
            conditionText = text,
            kind = kind,
            tempC = tempC,
            minTempC = minC,
            maxTempC = maxC,
            pm10 = pm10,
            pm25 = pm25,
            pm10Grade = gradePm10Korea(pm10),
            pm25Grade = gradePm25Korea(pm25),
            sourceNote = "기상청(KMA)"
        )
    }

    /**
     * Direct Korean Public Data Portal (공공데이터포털):
     * 1) 기상청 초단기실황 (getUltraSrtNcst) + 단기예보 (getVilageFcst)
     * 2) 에어코리아 측정소 실시간 대기오염정보 (getMsrstnAcctoRltmMesureDnsty)
     */
    private fun fetchKmaAndAirKorea(config: LauncherConfig): WeatherUiData {
        val rawKey = config.dataGoKrApiKey.trim()
        val encodedKey = if (rawKey.contains("%")) rawKey else URLEncoder.encode(rawKey, "UTF-8")
        val (nx, ny) = latLonToKmaGrid(config.latitude, config.longitude)

        // KMA Ultra Short-term Nowcast base time (published at HH:40 each hour; safe fallback -45 min)
        val nowKst = ZonedDateTime.now(ZoneId.of("Asia/Seoul")).minusMinutes(45)
        val baseDate = nowKst.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val baseTime = nowKst.format(DateTimeFormatter.ofPattern("HH00"))

        var tempC: Int? = null
        var pty = 0 // 0=없음, 1=비, 2=비/눈, 3=눈, 5=빗방울, 6=빗방울눈날림, 7=눈날림

        runCatching {
            val ncstUrl = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0/getUltraSrtNcst" +
                "?serviceKey=$encodedKey&numOfRows=10&pageNo=1&dataType=JSON" +
                "&base_date=$baseDate&base_time=$baseTime&nx=$nx&ny=$ny"
            val json = getJson(ncstUrl)
            val items = json.optJSONObject("response")?.optJSONObject("body")
                ?.optJSONObject("items")?.optJSONArray("item")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    when (item.optString("category")) {
                        "T1H" -> tempC = item.optString("obsrValue").toDoubleOrNull()?.roundToInt()
                        "PTY" -> pty = item.optString("obsrValue").toIntOrNull() ?: 0
                    }
                }
            }
        }

        // AirKorea real-time station measurement
        var pm10: Int? = null
        var pm25: Int? = null
        if (config.airKoreaStation.isNotBlank()) {
            runCatching {
                val stEnc = URLEncoder.encode(config.airKoreaStation.trim(), "UTF-8")
                val airUrl = "https://apis.data.go.kr/B552584/ArpltnInforInqireSvc/getMsrstnAcctoRltmMesureDnsty" +
                    "?serviceKey=$encodedKey&returnType=json&numOfRows=1&pageNo=1" +
                    "&stationName=$stEnc&dataTerm=DAILY&ver=1.0"
                val json = getJson(airUrl)
                val items = json.optJSONObject("response")?.optJSONObject("body")
                    ?.optJSONArray("items")
                if (items != null && items.length() > 0) {
                    val item = items.getJSONObject(0)
                    pm10 = item.optString("pm10Value").toIntOrNull()
                    pm25 = item.optString("pm25Value").toIntOrNull()
                }
            }
        }

        // Complement min/max & sky state from KMA Open-Meteo if needed
        val fallback = fetchOpenMeteoKorea(config)
        val finalTemp = tempC ?: fallback.tempC
        val (kind, text) = when (pty) {
            1, 5 -> WeatherKind.RAIN to "비"
            2, 6 -> WeatherKind.SNOW to "비/눈"
            3, 7 -> WeatherKind.SNOW to "눈"
            else -> fallback.kind to fallback.conditionText
        }
        val finalPm10 = pm10 ?: fallback.pm10
        val finalPm25 = pm25 ?: fallback.pm25

        return WeatherUiData(
            locationName = config.regionName,
            conditionText = text,
            kind = kind,
            tempC = finalTemp,
            minTempC = fallback.minTempC,
            maxTempC = fallback.maxTempC,
            pm10 = finalPm10,
            pm25 = finalPm25,
            pm10Grade = gradePm10Korea(finalPm10),
            pm25Grade = gradePm25Korea(finalPm25),
            sourceNote = "기상청·에어코리아"
        )
    }

    /**
     * Google Maps Platform Weather API (currentConditions + hourly-cached 1-day min/max)
     * + Google Air Quality API (PM10/PM2.5, falling back to Open-Meteo AQ if Air Quality API is not enabled).
     */
    private fun fetchGoogleMapsWeather(config: LauncherConfig): WeatherUiData {
        val key = URLEncoder.encode(config.googleMapsApiKey.trim(), "UTF-8")
        val lat = config.latitude
        val lon = config.longitude

        val curUrl = "https://weather.googleapis.com/v1/currentConditions:lookup" +
            "?key=$key&location.latitude=$lat&location.longitude=$lon&languageCode=ko&unitsSystem=METRIC"
        val curJson = getJson(curUrl)

        val tempDeg = curJson.optJSONObject("temperature")?.optDouble("degrees", Double.NaN)
        val tempC = tempDeg?.takeIf { !it.isNaN() }?.roundToInt()
            ?: throw IllegalStateException("Google Weather temperature missing")

        val condObj = curJson.optJSONObject("weatherCondition")
        val condType = condObj?.optString("type", "").orEmpty()
        val condDesc = condObj?.optJSONObject("description")?.optString("text", "").orEmpty()
        val (kind, fallbackText) = mapGoogleWeatherType(condType)
        val conditionText = condDesc.ifBlank { fallbackText }

        // Read min/max from currentConditionsHistory if present, else fetch forecast/days:lookup cached 60 min
        val hist = curJson.optJSONObject("currentConditionsHistory")
        var minC = hist?.optJSONObject("minTemperature")?.optDouble("degrees", Double.NaN)
            ?.takeIf { !it.isNaN() }?.roundToInt()
        var maxC = hist?.optJSONObject("maxTemperature")?.optDouble("degrees", Double.NaN)
            ?.takeIf { !it.isNaN() }?.roundToInt()

        if (minC == null || maxC == null) {
            val cacheKey = "$lat,$lon"
            val now = System.currentTimeMillis()
            if (cachedGoogleDailyKey == cacheKey && (now - cachedGoogleDailyAtMs) < 60 * 60 * 1000L) {
                minC = minC ?: cachedGoogleMinC
                maxC = maxC ?: cachedGoogleMaxC
            } else {
                runCatching {
                    val fcUrl = "https://weather.googleapis.com/v1/forecast/days:lookup" +
                        "?key=$key&location.latitude=$lat&location.longitude=$lon&days=1&languageCode=ko&unitsSystem=METRIC"
                    val fcJson = getJson(fcUrl)
                    val days = fcJson.optJSONArray("forecastDays")
                    if (days != null && days.length() > 0) {
                        val today = days.getJSONObject(0)
                        val dMin = today.optJSONObject("minTemperature")?.optDouble("degrees", Double.NaN)
                        val dMax = today.optJSONObject("maxTemperature")?.optDouble("degrees", Double.NaN)
                        cachedGoogleMinC = dMin?.takeIf { !it.isNaN() }?.roundToInt()
                        cachedGoogleMaxC = dMax?.takeIf { !it.isNaN() }?.roundToInt()
                        cachedGoogleDailyKey = cacheKey
                        cachedGoogleDailyAtMs = now
                        minC = minC ?: cachedGoogleMinC
                        maxC = maxC ?: cachedGoogleMaxC
                    }
                }
            }
        }

        // Google Air Quality API (same API key) for PM10 / PM2.5
        var pm10: Int? = null
        var pm25: Int? = null
        runCatching {
            val aqUrl = "https://airquality.googleapis.com/v1/currentConditions:lookup?key=$key"
            val bodyJson = JSONObject()
                .put("location", JSONObject().put("latitude", lat).put("longitude", lon))
                .put("extraComputations", JSONArray().put("POLLUTANT_CONCENTRATION"))
                .put("languageCode", "ko")
                .toString()
            val req = Request.Builder()
                .url(aqUrl)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val aqJson = JSONObject(resp.body?.string().orEmpty())
                    val pollutants = aqJson.optJSONArray("pollutants")
                    if (pollutants != null) {
                        for (i in 0 until pollutants.length()) {
                            val p = pollutants.getJSONObject(i)
                            val code = p.optString("code", "").lowercase()
                            val value = p.optJSONObject("concentration")?.optDouble("value", Double.NaN)
                            if (value != null && !value.isNaN()) {
                                when (code) {
                                    "pm10" -> pm10 = value.roundToInt()
                                    "pm25" -> pm25 = value.roundToInt()
                                }
                            }
                        }
                    }
                }
            }
        }

        // If Air Quality API is not enabled on the Google key, fall back to Open-Meteo AQ for PM10/PM2.5
        if (pm10 == null && pm25 == null) {
            runCatching {
                val aqUrl = "https://air-quality-api.open-meteo.com/v1/air-quality" +
                    "?latitude=$lat&longitude=$lon&current=pm10,pm2_5&timezone=Asia%2FSeoul"
                val aqJson = getJson(aqUrl)
                val cur = aqJson.optJSONObject("current")
                if (cur != null) {
                    val v10 = cur.optDouble("pm10", Double.NaN)
                    val v25 = cur.optDouble("pm2_5", Double.NaN)
                    if (!v10.isNaN()) pm10 = v10.roundToInt()
                    if (!v25.isNaN()) pm25 = v25.roundToInt()
                }
            }
        }

        return WeatherUiData(
            locationName = config.regionName,
            conditionText = conditionText,
            kind = kind,
            tempC = tempC,
            minTempC = minC,
            maxTempC = maxC,
            pm10 = pm10,
            pm25 = pm25,
            pm10Grade = gradePm10Korea(pm10),
            pm25Grade = gradePm25Korea(pm25),
            sourceNote = "Google Weather"
        )
    }

    private fun mapGoogleWeatherType(type: String): Pair<WeatherKind, String> {
        val t = type.uppercase()
        return when {
            t == "CLEAR" || t == "MOSTLY_CLEAR" -> WeatherKind.CLEAR to "맑음"
            t.contains("THUNDER") -> WeatherKind.THUNDER to "뇌우"
            t.contains("SNOW") || t.contains("SLEET") || t.contains("HAIL") || t.contains("ICE") -> WeatherKind.SNOW to "눈"
            t.contains("RAIN") || t.contains("SHOWER") || t.contains("DRIZZLE") -> WeatherKind.RAIN to "비"
            t.contains("FOG") || t.contains("MIST") || t.contains("HAZE") -> WeatherKind.FOG to "안개"
            t == "PARTLY_CLOUDY" -> WeatherKind.PARTLY_CLOUDY to "구름 조금"
            t.contains("CLOUD") -> WeatherKind.CLOUDY to "흐림"
            else -> WeatherKind.PARTLY_CLOUDY to "맑음"
        }
    }

    private fun getJson(url: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "FrontLauncher/1.0")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty())
        }
    }

    private fun mapWmoCode(code: Int): Pair<WeatherKind, String> = when (code) {
        0 -> WeatherKind.CLEAR to "맑음"
        1, 2 -> WeatherKind.PARTLY_CLOUDY to "구름 조금"
        3 -> WeatherKind.CLOUDY to "흐림"
        45, 48 -> WeatherKind.FOG to "안개"
        51, 53, 55, 56, 57 -> WeatherKind.RAIN to "이슬비"
        61, 63, 65, 66, 67, 80, 81, 82 -> WeatherKind.RAIN to "비"
        71, 73, 75, 77, 85, 86 -> WeatherKind.SNOW to "눈"
        95, 96, 99 -> WeatherKind.THUNDER to "뇌우"
        else -> WeatherKind.PARTLY_CLOUDY to "구름 많음"
    }

    private fun mapHaCondition(state: String): Pair<WeatherKind, String> = when {
        state.contains("sunny") || state.contains("clear") -> WeatherKind.CLEAR to "맑음"
        state.contains("partly") -> WeatherKind.PARTLY_CLOUDY to "구름 조금"
        state.contains("cloud") -> WeatherKind.CLOUDY to "흐림"
        state.contains("fog") -> WeatherKind.FOG to "안개"
        state.contains("snow") -> WeatherKind.SNOW to "눈"
        state.contains("lightning") || state.contains("thunder") -> WeatherKind.THUNDER to "뇌우"
        state.contains("rain") || state.contains("pouring") -> WeatherKind.RAIN to "비"
        else -> WeatherKind.PARTLY_CLOUDY to (state.ifBlank { "맑음" })
    }

    // AirKorea official Korean grading thresholds
    fun gradePm10Korea(value: Int?): DustGrade = when {
        value == null -> DustGrade.UNKNOWN
        value <= 30 -> DustGrade.GOOD
        value <= 80 -> DustGrade.MODERATE
        value <= 150 -> DustGrade.BAD
        else -> DustGrade.VERY_BAD
    }

    fun gradePm25Korea(value: Int?): DustGrade = when {
        value == null -> DustGrade.UNKNOWN
        value <= 15 -> DustGrade.GOOD
        value <= 35 -> DustGrade.MODERATE
        value <= 75 -> DustGrade.BAD
        else -> DustGrade.VERY_BAD
    }

    // KMA LCC DFS grid conversion (lat/lon -> nx, ny)
    private fun latLonToKmaGrid(lat: Double, lon: Double): Pair<Int, Int> {
        val re = 6371.00877 / 5.0
        val degrad = Math.PI / 180.0
        val slat1 = 30.0 * degrad
        val slat2 = 60.0 * degrad
        val olon = 126.0 * degrad
        val olat = 38.0 * degrad

        var sn = tan(Math.PI * 0.25 + slat2 * 0.5) / tan(Math.PI * 0.25 + slat1 * 0.5)
        sn = ln(cos(slat1) / cos(slat2)) / ln(sn)
        var sf = tan(Math.PI * 0.25 + slat1 * 0.5)
        sf = sf.pow(sn) * cos(slat1) / sn
        var ro = tan(Math.PI * 0.25 + olat * 0.5)
        ro = re * sf / ro.pow(sn)

        var ra = tan(Math.PI * 0.25 + lat * degrad * 0.5)
        ra = re * sf / ra.pow(sn)
        var theta = lon * degrad - olon
        if (theta > Math.PI) theta -= 2.0 * Math.PI
        if (theta < -Math.PI) theta += 2.0 * Math.PI
        theta *= sn

        val nx = floor(ra * sin(theta) + 43.0 + 0.5).toInt()
        val ny = floor(ro - ra * cos(theta) + 136.0 + 0.5).toInt()
        return nx to ny
    }

    /**
     * Searches any South Korean city, district, dong, eup, or myeon via Nominatim (no API key needed).
     */
    suspend fun searchKoreaRegions(query: String): List<KoreaRegionPreset> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()
        runCatching {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = "https://nominatim.openstreetmap.org/search" +
                "?q=$encoded&countrycodes=kr&format=json&addressdetails=1&accept-language=ko&limit=12"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "FrontLauncher/1.8 (Android; local-kiosk)")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty())
                val results = mutableListOf<KoreaRegionPreset>()
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val lat = obj.optString("lat").toDoubleOrNull() ?: continue
                    val lon = obj.optString("lon").toDoubleOrNull() ?: continue
                    val displayName = obj.optString("display_name", "")
                    val rawName = obj.optString("name", "")
                    val addr = obj.optJSONObject("address")
                    val shortName = formatShortKoreanPlace(rawName, addr, displayName)
                    val dedupeKey = "$shortName|${"%.3f".format(lat)}|${"%.3f".format(lon)}"
                    if (!seen.add(dedupeKey)) continue

                    val stationGuess = addr?.optString("suburb", "")
                        ?.ifBlank { addr.optString("quarter", "") }
                        ?.ifBlank { addr.optString("borough", "") }
                        ?.ifBlank { addr.optString("city", "") }
                        ?.ifBlank { rawName }
                        .orEmpty()

                    results.add(
                        KoreaRegionPreset(
                            name = shortName,
                            lat = lat,
                            lon = lon,
                            airKoreaStation = stationGuess,
                            fullAddress = displayName
                        )
                    )
                }
                results
            }
        }.getOrDefault(emptyList())
    }

    private fun formatShortKoreanPlace(
        rawName: String,
        addr: JSONObject?,
        displayName: String
    ): String {
        if (addr == null) return rawName.ifBlank { displayName.substringBefore(",") }
        val stateRaw = addr.optString("state", "").ifBlank { addr.optString("province", "") }
        val stateShort = when {
            stateRaw.startsWith("전북") || stateRaw.startsWith("전라북") -> "전북"
            stateRaw.startsWith("전남") || stateRaw.startsWith("전라남") -> "전남"
            stateRaw.startsWith("경북") || stateRaw.startsWith("경상북") -> "경북"
            stateRaw.startsWith("경남") || stateRaw.startsWith("경상남") -> "경남"
            stateRaw.startsWith("충북") || stateRaw.startsWith("충청북") -> "충북"
            stateRaw.startsWith("충남") || stateRaw.startsWith("충청남") -> "충남"
            stateRaw.startsWith("강원") -> "강원"
            stateRaw.startsWith("경기") -> "경기"
            stateRaw.startsWith("제주") -> "제주"
            stateRaw.startsWith("서울") -> "서울"
            stateRaw.startsWith("부산") -> "부산"
            stateRaw.startsWith("대구") -> "대구"
            stateRaw.startsWith("인천") -> "인천"
            stateRaw.startsWith("광주") -> "광주"
            stateRaw.startsWith("대전") -> "대전"
            stateRaw.startsWith("울산") -> "울산"
            stateRaw.startsWith("세종") -> "세종"
            else -> stateRaw
        }
        val city = addr.optString("city", "").ifBlank { addr.optString("county", "") }
        val town = addr.optString("borough", "")
            .ifBlank { addr.optString("suburb", "") }
            .ifBlank { addr.optString("town", "") }
            .ifBlank { addr.optString("village", "") }

        val parts = listOf(stateShort, city, town, rawName)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return when {
            parts.size >= 2 -> parts.take(2).joinToString(" ")
            parts.isNotEmpty() -> parts.first()
            else -> rawName.ifBlank { displayName.substringBefore(",") }
        }
    }
}
