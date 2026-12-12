package com.tossfront.launcher.data

import android.net.Uri
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class SpotifyPlaybackUi(
    val configured: Boolean = false,
    val active: Boolean = false,
    val isPlaying: Boolean = false,
    val trackTitle: String = "",
    val artistName: String = "",
    val albumArtUrl: String = "",
    val albumArtAuthHeader: String? = null,
    val deviceName: String = "",
    val progressMs: Long = 0L,
    val durationMs: Long = 0L,
    val source: String = "" // "DIRECT" or "HA"
)

class SpotifyHttpException(
    val code: Int,
    val retryAfterSec: Long = 0L,
    val responseBody: String = "",
    message: String = "Spotify HTTP $code"
) : IllegalStateException(message)

class SpotifyClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        const val REDIRECT_URI = "frontlauncher://spotify-callback"
        private const val SCOPES =
            "user-read-playback-state user-read-currently-playing user-modify-playback-state"
    }

    fun buildAuthorizeUrl(clientId: String, redirectUri: String = REDIRECT_URI): Pair<String, String> {
        val verifierBytes = ByteArray(64)
        SecureRandom().nextBytes(verifierBytes)
        val verifier = Base64.encodeToString(
            verifierBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        val uri = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirectUri.trim())
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .build()
            .toString()

        return uri to verifier
    }

    data class TokenResult(
        val accessToken: String,
        val refreshToken: String,
        val expiresAtMs: Long
    )

    suspend fun exchangeCode(
        clientId: String,
        code: String,
        codeVerifier: String,
        redirectUri: String = REDIRECT_URI
    ): Result<TokenResult> = withContext(Dispatchers.IO) {
        runCatching {
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", redirectUri.trim())
                .add("code_verifier", codeVerifier)
                .build()
            val req = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(form)
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("Spotify 토큰 교환 실패 (${resp.code}): $body")
                val json = JSONObject(body)
                val access = json.getString("access_token")
                val refresh = json.optString("refresh_token", "")
                val expiresIn = json.optLong("expires_in", 3600L)
                TokenResult(
                    accessToken = access,
                    refreshToken = refresh,
                    expiresAtMs = System.currentTimeMillis() + (expiresIn - 60) * 1000L
                )
            }
        }
    }

    suspend fun refreshAccessToken(
        clientId: String,
        refreshToken: String
    ): Result<TokenResult> = withContext(Dispatchers.IO) {
        runCatching {
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .build()
            val req = Request.Builder()
                .url("https://accounts.spotify.com/api/token")
                .post(form)
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                    Log.w("FrontSpotify", "refreshAccessToken HTTP ${resp.code}: ${body.take(300)}")
                    throw SpotifyHttpException(
                        code = resp.code,
                        retryAfterSec = retryAfter,
                        responseBody = body,
                        message = "Spotify 토큰 갱신 실패 (${resp.code}): ${body.take(160)}"
                    )
                }
                val json = JSONObject(body)
                val access = json.getString("access_token")
                val newRefresh = json.optString("refresh_token", "").ifBlank { refreshToken }
                val expiresIn = json.optLong("expires_in", 3600L)
                TokenResult(
                    accessToken = access,
                    refreshToken = newRefresh,
                    expiresAtMs = System.currentTimeMillis() + (expiresIn - 60) * 1000L
                )
            }
        }
    }

    suspend fun fetchPlaybackState(accessToken: String): Result<SpotifyPlaybackUi> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("https://api.spotify.com/v1/me/player?additional_types=track,episode")
                    .header("Authorization", "Bearer $accessToken")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 204) {
                        return@runCatching SpotifyPlaybackUi(
                            configured = true,
                            active = false,
                            source = "DIRECT"
                        )
                    }
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                        Log.w("FrontSpotify", "fetchPlaybackState HTTP ${resp.code} retryAfter=${retryAfter}s: ${errBody.take(300)}")
                        throw SpotifyHttpException(
                            code = resp.code,
                            retryAfterSec = retryAfter,
                            responseBody = errBody,
                            message = "Spotify HTTP ${resp.code}"
                        )
                    }
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) {
                        return@runCatching SpotifyPlaybackUi(configured = true, active = false, source = "DIRECT")
                    }
                    val json = JSONObject(body)
                    val isPlaying = json.optBoolean("is_playing", false)
                    val progressMs = json.optLong("progress_ms", 0L)
                    val deviceName = json.optJSONObject("device")?.optString("name", "").orEmpty()
                    val item = json.optJSONObject("item")
                    if (item == null) {
                        return@runCatching SpotifyPlaybackUi(
                            configured = true,
                            active = false,
                            deviceName = deviceName,
                            source = "DIRECT"
                        )
                    }
                    val title = item.optString("name", "")
                    val durationMs = item.optLong("duration_ms", 0L)
                    val artistsArr = item.optJSONArray("artists")
                    val artist = if (artistsArr != null && artistsArr.length() > 0) {
                        buildString {
                            for (i in 0 until artistsArr.length()) {
                                if (i > 0) append(", ")
                                append(artistsArr.getJSONObject(i).optString("name", ""))
                            }
                        }
                    } else {
                        item.optJSONObject("show")?.optString("name", "").orEmpty()
                    }
                    val imagesArr = item.optJSONObject("album")?.optJSONArray("images")
                        ?: item.optJSONArray("images")
                    val artUrl = if (imagesArr != null && imagesArr.length() > 0) {
                        imagesArr.getJSONObject(0).optString("url", "")
                    } else ""

                    SpotifyPlaybackUi(
                        configured = true,
                        active = title.isNotBlank(),
                        isPlaying = isPlaying,
                        trackTitle = title,
                        artistName = artist,
                        albumArtUrl = artUrl,
                        deviceName = deviceName,
                        progressMs = progressMs,
                        durationMs = durationMs,
                        source = "DIRECT"
                    )
                }
            }
        }

    suspend fun controlPlayback(accessToken: String, action: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (method, endpoint) = when (action) {
                    "play" -> "PUT" to "https://api.spotify.com/v1/me/player/play"
                    "pause" -> "PUT" to "https://api.spotify.com/v1/me/player/pause"
                    "next" -> "POST" to "https://api.spotify.com/v1/me/player/next"
                    "previous" -> "POST" to "https://api.spotify.com/v1/me/player/previous"
                    else -> return@runCatching
                }
                val builder = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $accessToken")
                val emptyBody = ByteArray(0).toRequestBody(null)
                if (method == "PUT") builder.put(emptyBody) else builder.post(emptyBody)
                http.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 204) {
                        throw IllegalStateException("Spotify control HTTP ${resp.code}")
                    }
                }
            }
        }
}
