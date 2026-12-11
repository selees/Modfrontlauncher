package com.tossfront.launcher.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class HaEntityState(
    val entityId: String,
    val state: String,
    val friendlyName: String,
    val unit: String,
    val attributes: JSONObject
) {
    fun numericState(): Double? = state.toDoubleOrNull()

    fun isChargingState(): Boolean {
        val v = state.trim().lowercase(Locale.US)
        if (v in setOf("on", "true", "1", "charging", "fast_charging", "slow_charging", "plugged", "충전중", "충전 중")) {
            return true
        }
        val chargingAttr = attributes.optString("charging", "").lowercase(Locale.US)
        return chargingAttr == "true" || chargingAttr == "on"
    }
}

class HomeAssistantClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    suspend fun fetchAllStates(baseUrl: String, token: String): Result<Map<String, HaEntityState>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = normalizeBaseUrl(baseUrl)
                require(url.isNotEmpty()) { "HA URL이 비어 있습니다." }
                require(token.isNotBlank()) { "HA 장기 액세스 토큰이 비어 있습니다." }

                val req = Request.Builder()
                    .url("$url/api/states")
                    .header("Authorization", "Bearer ${token.trim()}")
                    .header("Content-Type", "application/json")
                    .get()
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HA HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    val arr = JSONArray(body)
                    val map = LinkedHashMap<String, HaEntityState>(arr.length())
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val entityId = obj.optString("entity_id", "")
                        if (entityId.isEmpty()) continue
                        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
                        map[entityId] = HaEntityState(
                            entityId = entityId,
                            state = obj.optString("state", ""),
                            friendlyName = attrs.optString("friendly_name", entityId),
                            unit = attrs.optString("unit_of_measurement", ""),
                            attributes = attrs
                        )
                    }
                    map
                }
            }
        }

    suspend fun callService(
        baseUrl: String,
        token: String,
        domain: String,
        service: String,
        entityId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeBaseUrl(baseUrl)
            require(url.isNotEmpty() && token.isNotBlank() && entityId.isNotBlank())
            val payload = JSONObject().put("entity_id", entityId).toString()
            val req = Request.Builder()
                .url("$url/api/services/$domain/$service")
                .header("Authorization", "Bearer ${token.trim()}")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HA service HTTP ${resp.code}")
                }
            }
        }
    }

    fun resolveAbsoluteUrl(baseUrl: String, relativeOrAbsolute: String): String {
        if (relativeOrAbsolute.startsWith("http://") || relativeOrAbsolute.startsWith("https://")) {
            return relativeOrAbsolute
        }
        val base = normalizeBaseUrl(baseUrl)
        if (base.isEmpty() || relativeOrAbsolute.isBlank()) return ""
        return if (relativeOrAbsolute.startsWith("/")) {
            "$base$relativeOrAbsolute"
        } else {
            "$base/$relativeOrAbsolute"
        }
    }

    suspend fun fetchCameraSnapshot(
        baseUrl: String,
        token: String,
        entityId: String,
        entityPictureAttr: String = ""
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeBaseUrl(baseUrl)
            require(url.isNotEmpty() && token.isNotBlank() && entityId.isNotBlank()) {
                "HA 주소, 토큰 또는 카메라 엔티티가 비어 있습니다."
            }
            val ts = System.currentTimeMillis()
            val primaryUrl = when {
                entityId.startsWith("image.") -> "$url/api/image_proxy/$entityId?t=$ts"
                entityId.startsWith("camera.") -> "$url/api/camera_proxy/$entityId?t=$ts"
                entityPictureAttr.isNotBlank() -> {
                    val abs = resolveAbsoluteUrl(url, entityPictureAttr)
                    if (abs.contains("?")) "$abs&t=$ts" else "$abs?t=$ts"
                }
                else -> "$url/api/camera_proxy/$entityId?t=$ts"
            }

            fun requestBitmap(targetUrl: String): Bitmap {
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("Authorization", "Bearer ${token.trim()}")
                    .get()
                    .build()
                return http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("카메라 HTTP ${resp.code}")
                    }
                    val bytes = resp.body?.bytes() ?: throw IllegalStateException("빈 이미지 응답")
                    if (bytes.isEmpty()) throw IllegalStateException("빈 이미지 응답")
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: throw IllegalStateException("이미지 디코딩 실패")
                }
            }

            try {
                requestBitmap(primaryUrl)
            } catch (primaryErr: Exception) {
                val fallbackUrl = if (entityPictureAttr.isNotBlank()) {
                    val abs = resolveAbsoluteUrl(url, entityPictureAttr)
                    if (abs.contains("?")) "$abs&t=$ts" else "$abs?t=$ts"
                } else ""
                if (fallbackUrl.isNotBlank() && fallbackUrl != primaryUrl) {
                    requestBitmap(fallbackUrl)
                } else {
                    throw primaryErr
                }
            }
        }
    }
}

fun formatNetworkSpeed(entity: HaEntityState?): String {
    if (entity == null) return "--"
    val rawVal = entity.numericState() ?: return "--"
    val unit = entity.unit.trim()
    val unitLower = unit.lowercase(Locale.US)

    // Convert to Mbps if unit is bytes/sec or bits/sec so router speeds display cleanly
    val mbps = when {
        unitLower in setOf("mbps", "mbit/s", "mb/s") && !unit.contains("B/") -> rawVal
        unitLower == "kbps" || unitLower == "kbit/s" -> rawVal / 1000.0
        unitLower == "bps" || unitLower == "bit/s" -> rawVal / 1_000_000.0
        unit == "MB/s" || unit == "MiB/s" -> rawVal * 8.0
        unit == "KB/s" || unit == "kB/s" || unit == "KiB/s" -> (rawVal * 8.0) / 1000.0
        unit == "B/s" -> (rawVal * 8.0) / 1_000_000.0
        unit.isEmpty() -> rawVal
        else -> {
            val formatted = if (rawVal >= 100) String.format(Locale.US, "%.0f", rawVal)
            else String.format(Locale.US, "%.1f", rawVal)
            return "$formatted $unit"
        }
    }

    return when {
        mbps < 1.0 && mbps > 0.0 -> String.format(Locale.US, "%.0f Kbps", mbps * 1000.0)
        mbps >= 100.0 -> String.format(Locale.US, "%.0f Mbps", mbps)
        else -> String.format(Locale.US, "%.1f Mbps", mbps)
    }
}

private val ROUTER_SUFFIX_REGEX = Regex(
    """(?i)[\s_\-]*(wan[\s_\-]*)?(download|upload|rx|tx|receive|transmit|down|up|inbound|outbound|in|out|throughput|bandwidth|rate|speed|다운로드|업로드|수신|송신|속도|트래픽)([\s_\-]*(speed|rate|throughput|속도|mbps|kbps|b/s))*\s*$"""
)

fun extractRouterNameFromHa(downloadEntity: HaEntityState?, uploadEntity: HaEntityState?): String {
    val candidate = downloadEntity?.friendlyName?.takeIf { it.isNotBlank() }
        ?: uploadEntity?.friendlyName?.takeIf { it.isNotBlank() }
        ?: return ""

    var cleaned = candidate.trim()
    // Strip known trailing speed/direction words repeatedly (e.g. "MyRouter Download Speed" -> "MyRouter")
    repeat(3) {
        val next = cleaned.replace(ROUTER_SUFFIX_REGEX, "").trim(' ', '-', '_', ':')
        if (next == cleaned || next.isBlank()) return@repeat
        cleaned = next
    }
    return cleaned.ifBlank { candidate.trim() }
}
