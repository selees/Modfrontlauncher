package com.tossfront.launcher.ui

import android.annotation.SuppressLint
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject

private val DetailBgTop = Color(0xFF0B1019)
private val DetailBgMid = Color(0xFF080C13)
private val DetailBgBottom = Color(0xFF06090E)
private val DetailTextSecondary = Color(0xFF94A3B8)
private val DetailTextMuted = Color(0xFF64748B)
private val DetailAccentSky = Color(0xFF38BDF8)
private val DetailAccentGreen = Color(0xFF34D399)
private val DetailAccentOrange = Color(0xFFFB923C)
private val DetailAccentAmber = Color(0xFFFBBF24)

private enum class EffectiveCameraMode {
    NONE, HA_SNAPSHOT, HA_WEBRTC, WEB_URL
}

private fun resolveEffectiveCameraMode(printer: PrinterUiData): EffectiveCameraMode {
    val streamUrl = printer.cameraStreamUrl.trim()
    val entityId = printer.cameraEntityId.trim()
    if (streamUrl.isBlank() && entityId.isBlank()) return EffectiveCameraMode.NONE
    return when (printer.cameraMode.uppercase()) {
        "HA_SNAPSHOT" -> if (entityId.isNotBlank()) EffectiveCameraMode.HA_SNAPSHOT else EffectiveCameraMode.HA_WEBRTC
        "HA_WEBRTC" -> EffectiveCameraMode.HA_WEBRTC
        "WEB_URL" -> if (streamUrl.isNotBlank()) EffectiveCameraMode.WEB_URL else EffectiveCameraMode.HA_SNAPSHOT
        else -> { // AUTO
            if (streamUrl.isBlank()) {
                EffectiveCameraMode.HA_SNAPSHOT
            } else {
                val lower = streamUrl.lowercase()
                val isDirectWeb = (lower.startsWith("http://") || lower.startsWith("https://")) && (
                    lower.contains("stream.html") ||
                        lower.contains("webrtc.html") ||
                        lower.contains(".mjpg") ||
                        lower.contains(".mjpeg") ||
                        lower.contains("camera_proxy_stream") ||
                        lower.contains(":1984/stream") ||
                        lower.contains("/api/v1/printers/")
                    )
                if (isDirectWeb) EffectiveCameraMode.WEB_URL else EffectiveCameraMode.HA_WEBRTC
            }
        }
    }
}

@Composable
fun PrinterDetailOverlay(
    printer: PrinterUiData,
    cameraState: PrinterCameraState,
    haUrl: String = "",
    haToken: String = "",
    onFetchCameraFrame: suspend () -> Boolean,
    onRefreshCameraNow: () -> Unit,
    onSwitchCameraMode: (String) -> Unit = {},
    onToggleLight: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit
) {
    val effectiveMode = remember(printer.cameraMode, printer.cameraStreamUrl, printer.cameraEntityId) {
        resolveEffectiveCameraMode(printer)
    }
    var streamReloadKey by remember { mutableIntStateOf(0) }

    // Poll live snapshot frames only when in HA_SNAPSHOT mode
    LaunchedEffect(effectiveMode, printer.cameraEntityId) {
        if (effectiveMode == EffectiveCameraMode.HA_SNAPSHOT && printer.cameraEntityId.isNotBlank()) {
            while (isActive) {
                val ok = onFetchCameraFrame()
                delay(if (ok) 1000L else 3000L)
            }
        }
    }

    val pctFraction by animateFloatAsState(
        targetValue = ((printer.progressPct ?: 0) / 100f).coerceIn(0f, 1f),
        label = "detailPrinterProgress"
    )
    val statusColor = when {
        printer.isPrinting -> DetailAccentGreen
        printer.isPaused -> DetailAccentOrange
        printer.isError -> Color(0xFFEF4444)
        else -> DetailTextSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(DetailBgTop, DetailBgMid, DetailBgBottom)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // 1. Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "닫기",
                        tint = Color.White
                    )
                }
                Column {
                    Text(
                        text = printer.name,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = if (printer.taskName.isNotBlank()) {
                                "${printer.statusText} · ${printer.taskName}"
                            } else {
                                printer.statusText
                            },
                            color = statusColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "프린터 설정",
                    tint = DetailTextSecondary
                )
            }
        }

        // 2. Live Camera Feed (16:10) — Supports HA Snapshot, HA WebRTC (AlexxIT / go2rtc), and Direct Stream URL
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0E1522)),
            contentAlignment = Alignment.Center
        ) {
            when (effectiveMode) {
                EffectiveCameraMode.NONE -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideocamOff,
                            contentDescription = null,
                            tint = DetailTextMuted,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "실시간 카메라(엔티티 또는 WebRTC URL)가 설정되지 않았습니다",
                            color = DetailTextSecondary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        OutlinedButton(onClick = onOpenSettings) {
                            Text("설정에서 카메라 등록", color = DetailAccentSky)
                        }
                    }
                }

                EffectiveCameraMode.HA_WEBRTC -> {
                    val target = printer.cameraStreamUrl.trim().ifBlank { printer.cameraEntityId.trim() }
                    PrinterWebRtcView(
                        haUrl = haUrl,
                        haToken = haToken,
                        streamTarget = target,
                        reloadKey = streamReloadKey,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                EffectiveCameraMode.WEB_URL -> {
                    PrinterDirectWebCameraView(
                        streamUrl = printer.cameraStreamUrl.trim(),
                        haUrl = haUrl,
                        haToken = haToken,
                        reloadKey = streamReloadKey,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                EffectiveCameraMode.HA_SNAPSHOT -> {
                    val bmp = cameraState.frame
                    if (bmp != null) {
                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = "3D 프린터 실시간 카메라",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (cameraState.isLoading) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                color = DetailAccentSky,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "카메라 연결 중...",
                                color = DetailTextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(20.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VideocamOff,
                                contentDescription = null,
                                tint = DetailAccentOrange,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = cameraState.errorMessage.ifBlank { "카메라 영상을 불러올 수 없습니다" },
                                color = DetailTextSecondary,
                                fontSize = 13.5.sp
                            )
                            OutlinedButton(onClick = onRefreshCameraNow) {
                                Text("다시 시도", color = DetailAccentSky)
                            }
                        }
                    }
                }
            }

            // Top overlay badges inside camera view
            if (effectiveMode != EffectiveCameraMode.NONE) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0x9906090E))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        effectiveMode == EffectiveCameraMode.HA_WEBRTC -> DetailAccentGreen
                                        effectiveMode == EffectiveCameraMode.WEB_URL -> DetailAccentSky
                                        cameraState.errorMessage.isBlank() && cameraState.frame != null -> DetailAccentGreen
                                        else -> DetailAccentOrange
                                    }
                                )
                        )
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = when (effectiveMode) {
                                EffectiveCameraMode.HA_WEBRTC -> "WEBRTC · LIVE"
                                EffectiveCameraMode.WEB_URL -> "STREAM · LIVE"
                                EffectiveCameraMode.HA_SNAPSHOT -> if (cameraState.lastUpdatedText.isNotBlank()) {
                                    "LIVE · ${cameraState.lastUpdatedText}"
                                } else "LIVE"
                                EffectiveCameraMode.NONE -> ""
                            },
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Quick 1-tap switcher between WebRTC & Snapshot when entity is available
                        if (printer.cameraEntityId.isNotBlank() || printer.cameraStreamUrl.isNotBlank()) {
                            val nextMode = when (effectiveMode) {
                                EffectiveCameraMode.HA_SNAPSHOT -> "HA_WEBRTC"
                                EffectiveCameraMode.HA_WEBRTC -> if (printer.cameraEntityId.isNotBlank()) "HA_SNAPSHOT" else "WEB_URL"
                                EffectiveCameraMode.WEB_URL -> "HA_WEBRTC"
                                EffectiveCameraMode.NONE -> "HA_WEBRTC"
                            }
                            val switchLabel = when (nextMode) {
                                "HA_WEBRTC" -> "WebRTC로 전환"
                                "WEB_URL" -> "웹 URL로 전환"
                                else -> "스냅샷으로 전환"
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(Color(0x9906090E))
                                    .clickable { onSwitchCameraMode(nextMode) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = switchLabel,
                                    color = DetailAccentSky,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(0x9906090E))
                                .clickable {
                                    if (effectiveMode == EffectiveCameraMode.HA_SNAPSHOT) {
                                        onRefreshCameraNow()
                                    } else {
                                        streamReloadKey++
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "새로고침",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (effectiveMode == EffectiveCameraMode.HA_SNAPSHOT && cameraState.frame != null && cameraState.errorMessage.isNotBlank()) {
                    Text(
                        text = "재연결 중 · ${cameraState.errorMessage}",
                        color = DetailAccentOrange,
                        fontSize = 11.5.sp,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xB306090E))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // 3. Light ON/OFF Toggle Button
        val lightContainerColor = when {
            !printer.hasLight -> Color(0xFF151E2E)
            printer.lightOn -> Color(0xFF422D0C)
            else -> Color(0xFF131B2A)
        }
        val lightContentColor = when {
            !printer.hasLight -> DetailTextSecondary
            printer.lightOn -> DetailAccentAmber
            else -> Color(0xFFE2E8F0)
        }
        Button(
            onClick = {
                if (printer.hasLight) onToggleLight() else onOpenSettings()
            },
            enabled = !printer.lightToggling,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = lightContainerColor,
                contentColor = lightContentColor,
                disabledContainerColor = lightContainerColor.copy(alpha = 0.6f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (printer.lightToggling) {
                        CircularProgressIndicator(
                            color = lightContentColor,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Lightbulb,
                            contentDescription = "프린터 조명",
                            tint = lightContentColor,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column {
                        Text(
                            text = when {
                                !printer.hasLight -> "프린터 조명 설정 필요"
                                printer.lightOn -> "프린터 조명 켜짐"
                                else -> "프린터 조명 꺼짐"
                            },
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                !printer.hasLight -> "탭하여 설정에서 조명 엔티티(light/switch) 선택"
                                printer.lightOn -> "탭하여 조명 끄기"
                                else -> "탭하여 조명 켜기"
                            },
                            color = if (printer.lightOn) DetailAccentAmber else DetailTextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(
                            when {
                                !printer.hasLight -> Color(0x22FFFFFF)
                                printer.lightOn -> DetailAccentAmber
                                else -> Color(0x24FFFFFF)
                            }
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = when {
                            !printer.hasLight -> "설정"
                            printer.lightOn -> "ON"
                            else -> "OFF"
                        },
                        color = if (printer.hasLight && printer.lightOn) Color.Black else Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // 4. Progress + Power + Temps Summary
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = printer.progressPct?.toString() ?: "--",
                            color = Color.White,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 36.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = "%",
                            color = DetailTextSecondary,
                            fontSize = 16.sp,
                            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp)
                        )
                    }

                    if (printer.powerText.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(bottom = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = "소비전력",
                                tint = DetailAccentAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = printer.powerText,
                                color = DetailAccentAmber,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }

                if (printer.remainTimeText.isNotBlank()) {
                    Text(
                        text = printer.remainTimeText,
                        color = DetailTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 5.dp),
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color(0x18FFFFFF))
            ) {
                if (printer.progressPct != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(pctFraction)
                            .clip(RoundedCornerShape(99.dp))
                            .background(
                                if (printer.isPaused) {
                                    Brush.horizontalGradient(listOf(Color(0xFFD97706), DetailAccentOrange))
                                } else {
                                    Brush.horizontalGradient(listOf(Color(0xFF059669), DetailAccentGreen, Color(0xFF6EE7B7)))
                                }
                            )
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("노즐 온도", color = DetailTextMuted, fontSize = 13.5.sp)
                        Text(
                            text = printer.nozzleTempC?.let { "${it}°C" } ?: "--°C",
                            color = DetailAccentOrange,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("베드 온도", color = DetailTextMuted, fontSize = 13.5.sp)
                        Text(
                            text = printer.bedTempC?.let { "${it}°C" } ?: "--°C",
                            color = DetailAccentSky,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        OutlinedButton(
            onClick = onClose,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("대시보드로 돌아가기", color = Color(0xFFCBD5E1), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PrinterWebRtcView(
    haUrl: String,
    haToken: String,
    streamTarget: String,
    reloadKey: Int,
    modifier: Modifier = Modifier
) {
    val html = remember(haUrl, haToken, streamTarget, reloadKey) {
        buildHaWebRtcPlayerHtml(haUrl = haUrl, haToken = haToken, streamTarget = streamTarget)
    }
    val baseOrigin = remember(haUrl) {
        val clean = haUrl.trim().trimEnd('/')
        if (clean.startsWith("http://") || clean.startsWith("https://")) "$clean/" else "https://localhost/"
    }
    var webViewRef: WebView? = remember { null }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.loadUrl("about:blank")
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(0xFF0E1522.toInt())
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                webViewClient = WebViewClient()
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                        Log.d("PrinterWebRTC", "${msg.message()} (L${msg.lineNumber()})")
                        return true
                    }
                }
                webViewRef = this
                tag = reloadKey
                loadDataWithBaseURL(baseOrigin, html, "text/html", "utf-8", null)
            }
        },
        update = { wv ->
            val keySig = "$baseOrigin|$streamTarget|$reloadKey"
            if (wv.tag != keySig) {
                wv.tag = keySig
                wv.loadDataWithBaseURL(baseOrigin, html, "text/html", "utf-8", null)
            }
        }
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PrinterDirectWebCameraView(
    streamUrl: String,
    haUrl: String,
    haToken: String,
    reloadKey: Int,
    modifier: Modifier = Modifier
) {
    var webViewRef: WebView? = remember { null }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.loadUrl("about:blank")
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    val lower = streamUrl.lowercase()
    val isMjpegLike = lower.contains(".mjpg") || lower.contains(".mjpeg") ||
        lower.contains("camera_proxy_stream") || lower.contains("/snapshot") || lower.contains("/frame")

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(0xFF0E1522.toInt())
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
                webViewRef = this
            }
        },
        update = { wv ->
            val keySig = "$streamUrl|$reloadKey"
            if (wv.tag != keySig) {
                wv.tag = keySig
                if (isMjpegLike) {
                    val safeUrl = JSONObject.quote(streamUrl)
                    val mjpegHtml = """
                        <!doctype html><html><head><meta charset="utf-8"><style>
                        *{margin:0;padding:0;box-sizing:border-box}
                        html,body{width:100%;height:100%;overflow:hidden;background:#0E1522;display:flex;align-items:center;justify-content:center}
                        img{width:100%;height:100%;object-fit:cover}
                        </style></head><body><img id="m" />
                        <script>
                        var u = $safeUrl;
                        var img = document.getElementById('m');
                        function load(){ img.src = u + (u.indexOf('?')>=0?'&':'?') + '_t=' + Date.now(); }
                        img.onerror = function(){ setTimeout(load, 2500); };
                        load();
                        </script></body></html>
                    """.trimIndent()
                    val origin = haUrl.trim().trimEnd('/').takeIf { it.startsWith("http") }?.plus("/")
                    wv.loadDataWithBaseURL(origin, mjpegHtml, "text/html", "utf-8", null)
                } else {
                    val headers = mutableMapOf<String, String>()
                    val cleanHa = haUrl.trim().trimEnd('/')
                    if (cleanHa.isNotBlank() && haToken.isNotBlank() && streamUrl.startsWith(cleanHa)) {
                        headers["Authorization"] = "Bearer $haToken"
                    }
                    wv.loadUrl(streamUrl, headers)
                }
            }
        }
    )
}

private fun buildHaWebRtcPlayerHtml(
    haUrl: String,
    haToken: String,
    streamTarget: String
): String {
    val cfgJson = JSONObject().apply {
        put("haUrl", haUrl.trim().trimEnd('/'))
        put("haToken", haToken.trim())
        put("target", streamTarget.trim())
    }.toString()

    return """
<!doctype html>
<html lang="ko">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body {
    width: 100%; height: 100%; overflow: hidden;
    background: #0E1522; color: #CBD5E1;
    font-family: -apple-system, BlinkMacSystemFont, sans-serif;
  }
  video {
    width: 100%; height: 100%; object-fit: cover; display: block;
    background: #0E1522;
  }
  #status {
    position: fixed; inset: 0; display: flex; flex-direction: column;
    align-items: center; justify-content: center; text-align: center;
    padding: 20px; background: rgba(14,21,34,0.88);
    transition: opacity 0.25s ease;
  }
  #status.playing { opacity: 0; pointer-events: none; }
  .spin {
    width: 28px; height: 28px; border-radius: 50%;
    border: 3px solid rgba(56,189,248,0.22); border-top-color: #38BDF8;
    animation: sp 0.9s linear infinite; margin-bottom: 10px;
  }
  @keyframes sp { to { transform: rotate(360deg); } }
  #msg { font-size: 13px; color: #94A3B8; line-height: 1.45; max-width: 90%; word-break: break-all; }
</style>
</head>
<body>
  <video id="v" autoplay playsinline muted></video>
  <div id="status"><div class="spin"></div><div id="msg">WebRTC 카메라 연결 중...</div></div>
  <script>
    const CFG = $cfgJson;
    const video = document.getElementById("v");
    const statusBox = document.getElementById("status");
    const msgEl = document.getElementById("msg");
    let activePc = null;
    let activeWs = null;
    let haWs = null;
    let reconnectTimer = null;
    let fallbackTimer = null;
    let startedPlaying = false;

    function setMsg(text) {
      msgEl.textContent = text;
      statusBox.classList.remove("playing");
    }

    function markPlaying() {
      startedPlaying = true;
      clearTimeout(fallbackTimer);
      statusBox.classList.add("playing");
    }

    video.addEventListener("playing", markPlaying);
    video.addEventListener("loadeddata", () => {
      video.play().catch(() => {});
    });

    function cleanup() {
      clearTimeout(reconnectTimer);
      clearTimeout(fallbackTimer);
      startedPlaying = false;
      if (activePc) { try { activePc.close(); } catch (_) {} activePc = null; }
      if (activeWs) { try { activeWs.close(); } catch (_) {} activeWs = null; }
      if (haWs) { try { haWs.close(); } catch (_) {} haWs = null; }
      video.srcObject = null;
    }

    function scheduleRetry(reason, delayMs) {
      setMsg(reason);
      clearTimeout(reconnectTimer);
      reconnectTimer = setTimeout(startStream, delayMs || 4500);
    }

    function toWsOrigin(httpUrl) {
      return httpUrl.replace(/^https:\/\//i, "wss://").replace(/^http:\/\//i, "ws://").replace(/\/+$/, "");
    }

    function runGo2rtcWebRtc(wsUrl, allowMseFallback) {
      return new Promise((resolve, reject) => {
        let settled = false;
        const fail = (err) => {
          if (settled) return;
          settled = true;
          reject(new Error(err || "WebRTC 연결 실패"));
        };

        const ws = new WebSocket(wsUrl);
        activeWs = ws;
        const pc = new RTCPeerConnection({
          iceServers: [{ urls: "stun:stun.l.google.com:19302" }]
        });
        activePc = pc;

        pc.addTransceiver("video", { direction: "recvonly" });
        pc.addTransceiver("audio", { direction: "recvonly" });

        pc.ontrack = (ev) => {
          if (ev.streams && ev.streams[0]) {
            video.srcObject = ev.streams[0];
          } else {
            const ms = new MediaStream();
            ms.addTrack(ev.track);
            video.srcObject = ms;
          }
          video.play().catch(() => {});
          if (!settled) { settled = true; resolve(); }
        };

        pc.onicecandidate = (ev) => {
          if (ev.candidate && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: "webrtc/candidate", value: ev.candidate.candidate }));
          }
        };

        pc.onconnectionstatechange = () => {
          if (pc.connectionState === "failed" || pc.connectionState === "disconnected") {
            if (!startedPlaying) fail("WebRTC ICE 연결 실패");
            else scheduleRetry("연결 끊김 · 재연결 중...", 3000);
          }
        };

        ws.onopen = async () => {
          setMsg("WebRTC 스트림 협상 중...");
          try {
            const offer = await pc.createOffer();
            await pc.setLocalDescription(offer);
            ws.send(JSON.stringify({ type: "webrtc/offer", value: offer.sdp }));
          } catch (e) {
            fail("Offer 생성 실패: " + e.message);
          }
        };

        ws.onmessage = async (ev) => {
          if (typeof ev.data !== "string") return;
          let msg;
          try { msg = JSON.parse(ev.data); } catch (_) { return; }
          if (msg.type === "webrtc/answer" && msg.value) {
            try {
              await pc.setRemoteDescription(new RTCSessionDescription({ type: "answer", sdp: msg.value }));
            } catch (e) {
              fail("SDP Answer 오류: " + e.message);
            }
          } else if (msg.type === "webrtc/candidate" && msg.value) {
            try {
              await pc.addIceCandidate({ candidate: msg.value, sdpMid: "0" });
            } catch (_) {}
          } else if (msg.type === "error") {
            fail(msg.value || "스트림 오류");
          }
        };

        ws.onerror = () => fail("WebRTC WebSocket 오류");
        ws.onclose = () => {
          if (!startedPlaying && !settled) fail("스트림 연결 종료됨");
        };

        fallbackTimer = setTimeout(() => {
          if (!startedPlaying && !settled) {
            if (allowMseFallback) fail("WebRTC 응답 시간 초과");
            else fail("스트림 영상 대기 시간 초과");
          }
        }, 6500);
      });
    }

    function runGo2rtcMse(wsUrl) {
      return new Promise((resolve, reject) => {
        if (!window.MediaSource) { reject(new Error("MSE 미지원")); return; }
        setMsg("MSE 스트림으로 자동 전환 중...");
        const ws = new WebSocket(wsUrl);
        ws.binaryType = "arraybuffer";
        activeWs = ws;
        const ms = new MediaSource();
        video.src = URL.createObjectURL(ms);
        let sb = null;
        const queue = [];

        function flush() {
          if (!sb || sb.updating || !queue.length) return;
          try { sb.appendBuffer(queue.shift()); } catch (_) {}
        }

        ms.addEventListener("sourceopen", () => {
          ws.onopen = () => {
            const codecs = ["avc1.640029", "avc1.4D401F", "avc1.42E01E", "mp4a.40.2"]
              .filter(c => MediaSource.isTypeSupported('video/mp4; codecs="' + c + '"'))
              .join(",");
            ws.send(JSON.stringify({ type: "mse", value: codecs || "avc1.640029,mp4a.40.2" }));
          };
          if (ws.readyState === WebSocket.OPEN) ws.onopen();
        });

        ws.onmessage = (ev) => {
          if (typeof ev.data === "string") {
            try {
              const msg = JSON.parse(ev.data);
              if (msg.type === "mse" && msg.value && !sb) {
                sb = ms.addSourceBuffer(msg.value);
                sb.mode = "segments";
                sb.addEventListener("updateend", flush);
                resolve();
              } else if (msg.type === "error") {
                reject(new Error(msg.value || "MSE 오류"));
              }
            } catch (_) {}
          } else {
            queue.push(new Uint8Array(ev.data));
            flush();
            video.play().catch(() => {});
          }
        };
        ws.onerror = () => reject(new Error("MSE 소켓 오류"));
        ws.onclose = () => { if (!startedPlaying) reject(new Error("MSE 종료")); };
      });
    }

    async function connectHaWs() {
      return new Promise((resolve, reject) => {
        const ws = new WebSocket(toWsOrigin(CFG.haUrl) + "/api/websocket");
        haWs = ws;
        ws.onmessage = (ev) => {
          const msg = JSON.parse(ev.data);
          if (msg.type === "auth_required") {
            ws.send(JSON.stringify({ type: "auth", access_token: CFG.haToken }));
          } else if (msg.type === "auth_ok") {
            resolve(ws);
          } else if (msg.type === "auth_invalid") {
            reject(new Error("HA 토큰 인증 실패"));
          }
        };
        ws.onerror = () => reject(new Error("HA WebSocket 연결 실패"));
      });
    }

    function haWsCall(ws, payload) {
      return new Promise((resolve, reject) => {
        const id = Math.floor(Math.random() * 100000) + 10;
        const onMsg = (ev) => {
          const msg = JSON.parse(ev.data);
          if (msg.id === id) {
            ws.removeEventListener("message", onMsg);
            if (msg.success) resolve(msg.result);
            else reject(new Error((msg.error && msg.error.message) || "HA WS 호출 실패"));
          }
        };
        ws.addEventListener("message", onMsg);
        ws.send(JSON.stringify(Object.assign({ id }, payload)));
      });
    }

    async function runHaCoreWebRtc(ws, entityId) {
      setMsg("HA 기본 WebRTC 연결 중...");
      const pc = new RTCPeerConnection({ iceServers: [{ urls: "stun:stun.l.google.com:19302" }] });
      activePc = pc;
      pc.addTransceiver("video", { direction: "recvonly" });
      pc.addTransceiver("audio", { direction: "recvonly" });
      pc.ontrack = (ev) => {
        video.srcObject = ev.streams && ev.streams[0] ? ev.streams[0] : new MediaStream([ev.track]);
        video.play().catch(() => {});
      };
      const offer = await pc.createOffer();
      await pc.setLocalDescription(offer);

      const subId = Math.floor(Math.random() * 100000) + 500;
      let sessionId = null;
      pc.onicecandidate = (ev) => {
        if (ev.candidate && sessionId && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({
            id: Math.floor(Math.random() * 100000) + 900,
            type: "camera/webrtc/candidate",
            entity_id: entityId,
            session_id: sessionId,
            candidate: ev.candidate.toJSON()
          }));
        }
      };

      return new Promise((resolve, reject) => {
        const onMsg = async (ev) => {
          const msg = JSON.parse(ev.data);
          if (msg.id === subId && msg.type === "event" && msg.event) {
            const e = msg.event;
            if (e.type === "session") sessionId = e.session_id;
            else if (e.type === "answer" && e.answer) {
              try {
                await pc.setRemoteDescription({ type: "answer", sdp: e.answer });
                resolve();
              } catch (err) { reject(err); }
            } else if (e.type === "candidate" && e.candidate) {
              try { await pc.addIceCandidate(e.candidate); } catch (_) {}
            } else if (e.type === "error") {
              reject(new Error(e.message || "HA WebRTC 오류"));
            }
          } else if (msg.id === subId && msg.type === "result" && !msg.success) {
            reject(new Error((msg.error && msg.error.message) || "camera/webrtc/offer 실패"));
          }
        };
        ws.addEventListener("message", onMsg);
        ws.send(JSON.stringify({
          id: subId,
          type: "camera/webrtc/offer",
          entity_id: entityId,
          offer: offer.sdp
        }));
      });
    }

    async function startStream() {
      cleanup();
      const target = (CFG.target || "").trim();
      if (!target) {
        setMsg("카메라 스트림 URL 또는 엔티티를 설정해 주세요.");
        return;
      }

      // Case 1: Direct go2rtc ws:// or wss:// URL
      if (/^wss?:\/\//i.test(target)) {
        try {
          await runGo2rtcWebRtc(target, true);
        } catch (err) {
          try {
            cleanup();
            await runGo2rtcMse(target);
          } catch (err2) {
            scheduleRetry("스트림 연결 실패: " + (err2.message || err.message), 5000);
          }
        }
        return;
      }

      if (!CFG.haUrl || !CFG.haToken) {
        setMsg("Home Assistant 주소 및 토큰을 먼저 설정해 주세요.");
        return;
      }

      try {
        setMsg("Home Assistant 인증 중...");
        const ws = await connectHaWs();
        const isEntity = target.startsWith("camera.");

        // Case 2: AlexxIT WebRTC Camera (/api/webrtc/ws via signed path)
        try {
          const signed = await haWsCall(ws, { type: "auth/sign_path", path: "/api/webrtc/ws" });
          const paramKey = isEntity ? "entity" : "url";
          const sep = signed.path.indexOf("?") >= 0 ? "&" : "?";
          const fullWsUrl = toWsOrigin(CFG.haUrl) + signed.path + sep + paramKey + "=" + encodeURIComponent(target);
          try {
            await runGo2rtcWebRtc(fullWsUrl, true);
            return;
          } catch (webrtcErr) {
            // Try MSE on the same signed AlexxIT go2rtc proxy if WebRTC ICE failed
            if (activePc) { try { activePc.close(); } catch (_) {} activePc = null; }
            if (activeWs) { try { activeWs.close(); } catch (_) {} activeWs = null; }
            try {
              await runGo2rtcMse(fullWsUrl);
              return;
            } catch (_) {
              if (!isEntity) throw webrtcErr;
            }
          }
        } catch (alexErr) {
          if (!isEntity) throw alexErr;
        }

        // Case 3: Fallback to HA Core Native WebRTC for camera.* entities
        if (isEntity) {
          await runHaCoreWebRtc(ws, target);
        }
      } catch (e) {
        scheduleRetry("WebRTC 연결 대기 중 (" + (e.message || "오프라인") + ")", 5000);
      }
    }

    window.addEventListener("beforeunload", cleanup);
    startStream();
  </script>
</body>
</html>
    """.trimIndent()
}
