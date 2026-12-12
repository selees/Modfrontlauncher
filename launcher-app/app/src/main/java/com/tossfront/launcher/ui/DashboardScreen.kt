package com.tossfront.launcher.ui

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.tossfront.launcher.R
import com.tossfront.launcher.data.DustGrade
import com.tossfront.launcher.data.SpotifyPlaybackUi
import com.tossfront.launcher.data.WeatherKind
import com.tossfront.launcher.data.WeatherUiData

private val BgTop = Color(0xFF0B1019)
private val BgMid = Color(0xFF080C13)
private val BgBottom = Color(0xFF06090E)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextSecondary = Color(0xFF94A3B8)
private val TextMuted = Color(0xFF64748B)
private val AccentSky = Color(0xFF38BDF8)
private val AccentGreen = Color(0xFF34D399)
private val AccentSpotify = Color(0xFF1DB954)
private val AccentOrange = Color(0xFFFB923C)
private val AccentAmber = Color(0xFFFBBF24)
private val AccentIndigo = Color(0xFFA5B4FC)

@Composable
fun DashboardScreen(
    state: DashboardUiState,
    onOpenHa: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrinterDetail: () -> Unit,
    onSpotifyAction: (String) -> Unit,
    onRefreshWeather: () -> Unit,
    onReturnToSleep: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(BgTop, BgMid, BgBottom)
                )
            )
    ) {
        // Unified ambient background glow (seamless, zero card borders)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x1638BDF8), Color.Transparent),
                    center = Offset(size.width * 0.85f, size.height * 0.14f),
                    radius = size.width * 0.65f
                ),
                radius = size.width * 0.65f,
                center = Offset(size.width * 0.85f, size.height * 0.14f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (state.ev6IsCharging) Color(0x1C2563EB) else Color(0x142563EB),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.28f, size.height * 0.50f),
                    radius = size.width * 0.58f
                ),
                radius = size.width * 0.58f,
                center = Offset(size.width * 0.28f, size.height * 0.50f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Top status bar: Wi-Fi + RT-AX57 Download / Upload
            TopStatusBar(
                wifiName = state.wifiName,
                routerLabel = state.routerLabel,
                downloadText = state.downloadSpeedText,
                uploadText = state.uploadSpeedText
            )

            // 2. Header: Left Date/Time + Right Korea Weather/Fine Dust
            HeaderClockWeatherRow(
                timeText = state.timeText,
                dateText = state.dateText,
                nextAlarmText = state.nextAlarmText,
                isWithinSleepWindow = state.isWithinSleepWindow,
                weather = state.weather,
                onClickWeather = onRefreshWeather,
                onClickAlarm = onOpenSettings,
                onClickSleepNow = onReturnToSleep
            )

            // 3. Room Climate Strip: HA Room Temp & Humidity
            RoomClimateStrip(
                tempText = state.roomTempText,
                humidityText = state.roomHumidityText,
                comfortText = state.roomComfortText
            )

            // 4. Compact Seamless EV6 GT-Line Yacht Blue Row
            Ev6Section(
                ev6Name = state.ev6Name,
                batteryPct = state.ev6BatteryPct,
                isCharging = state.ev6IsCharging,
                rangeKm = state.ev6RangeKm,
                targetSocPct = state.ev6TargetSocPct,
                remainTimeText = state.ev6RemainTimeText,
                customImageUri = state.ev6CustomImageUri
            )

            // 5. Split Lower Row: Left 50% Bambu Lab A1 (HA) + Right 50% Compact Spotify
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BambuPrinterPanel(
                    printer = state.printer,
                    onClickPrinter = {
                        if (state.printer.configured) onOpenPrinterDetail() else onOpenSettings()
                    },
                    modifier = Modifier.weight(1f)
                )
                CompactSpotifyPanel(
                    spotify = state.spotify,
                    onAction = onSpotifyAction,
                    onOpenSettings = onOpenSettings,
                    modifier = Modifier.weight(1f)
                )
            }

            // 6. Minimal 3-icon Bottom Dock (HA · 앱 목록 · 설정)
            BottomDock(
                onOpenHa = onOpenHa,
                onOpenApps = onOpenApps,
                onOpenSettings = onOpenSettings
            )
        }
    }
}

@Composable
private fun TopStatusBar(
    wifiName: String,
    routerLabel: String,
    downloadText: String,
    uploadText: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Wifi,
                contentDescription = "Wi-Fi",
                tint = AccentSky,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = wifiName,
                color = Color(0xFFCBD5E1),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (routerLabel.isNotBlank()) {
                Text(
                    text = routerLabel,
                    color = TextMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "↓ $downloadText",
                color = AccentSky,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
            Text(
                text = "↑ $uploadText",
                color = AccentGreen,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
    }
}

@Composable
private fun HeaderClockWeatherRow(
    timeText: String,
    dateText: String,
    nextAlarmText: String,
    isWithinSleepWindow: Boolean,
    weather: WeatherUiData,
    onClickWeather: () -> Unit,
    onClickAlarm: () -> Unit,
    onClickSleepNow: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Column {
            Text(
                text = timeText,
                color = Color.White,
                fontSize = 74.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-2.5).sp,
                lineHeight = 72.sp,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = dateText,
                color = TextSecondary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium
            )
            if (nextAlarmText.isNotBlank() || isWithinSleepWindow) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (nextAlarmText.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onClickAlarm
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Alarm,
                                contentDescription = "다음 알람",
                                tint = AccentAmber,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = nextAlarmText,
                                color = Color(0xFFFDE68A),
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                    if (isWithinSleepWindow) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x1EA5B4FC))
                                .clickable(onClick = onClickSleepNow)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bedtime,
                                contentDescription = "취침 화면으로",
                                tint = AccentIndigo,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "취침 화면",
                                color = AccentIndigo,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClickWeather
            )
        ) {
            val hiLo = if (weather.minTempC != null && weather.maxTempC != null) {
                " · ${weather.minTempC}°/${weather.maxTempC}°"
            } else ""
            Text(
                text = "${weather.locationName} · ${weather.conditionText}$hiLo",
                color = TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = weatherIcon(weather.kind),
                    contentDescription = weather.conditionText,
                    tint = weatherIconColor(weather.kind),
                    modifier = Modifier.size(38.dp)
                )
                Text(
                    text = weather.tempC?.let { "${it}°" } ?: "--°",
                    color = Color.White,
                    fontSize = 46.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 46.sp,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DustInlineItem(
                    label = "미세",
                    value = weather.pm10,
                    grade = weather.pm10Grade
                )
                DustInlineItem(
                    label = "초미세",
                    value = weather.pm25,
                    grade = weather.pm25Grade
                )
            }
        }
    }
}

@Composable
private fun DustInlineItem(label: String, value: Int?, grade: DustGrade) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dustGradeColor(grade))
        )
        Text(
            text = "$label ${value?.toString() ?: "--"}",
            color = Color(0xFFCBD5E1),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun RoomClimateStrip(
    tempText: String,
    humidityText: String,
    comfortText: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeviceThermostat,
                    contentDescription = "방 온도",
                    tint = AccentOrange,
                    modifier = Modifier.size(22.dp)
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "방 온도",
                        color = TextMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = tempText,
                            color = TextPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = "°C",
                            color = TextSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 2.dp, bottom = 3.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WaterDrop,
                    contentDescription = "방 습도",
                    tint = AccentSky,
                    modifier = Modifier.size(21.dp)
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "방 습도",
                        color = TextMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = humidityText,
                            color = TextPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = "%",
                            color = TextSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 2.dp, bottom = 3.dp)
                        )
                    }
                }
            }
        }

        if (comfortText.isNotBlank()) {
            Text(
                text = comfortText,
                color = TextMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun Ev6Section(
    ev6Name: String,
    batteryPct: Int?,
    isCharging: Boolean,
    rangeKm: Int?,
    targetSocPct: Int?,
    remainTimeText: String,
    customImageUri: String
) {
    val pctFraction by animateFloatAsState(
        targetValue = ((batteryPct ?: 0) / 100f).coerceIn(0f, 1f),
        label = "ev6Battery"
    )
    val barBrush = when {
        isCharging -> Brush.horizontalGradient(listOf(Color(0xFF059669), AccentGreen, Color(0xFF6EE7B7)))
        (batteryPct ?: 100) <= 20 -> Brush.horizontalGradient(listOf(Color(0xFFDC2626), Color(0xFFF97316)))
        else -> Brush.horizontalGradient(listOf(Color(0xFF1D4ED8), Color(0xFF3B82F6), Color(0xFF60A5FA)))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Left: Transparent EV6 GT-Line Yacht Blue cutout (only car visible on unified canvas)
        Box(
            modifier = Modifier
                .weight(1.28f)
                .height(172.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isCharging) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawOval(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x5034D399), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.86f),
                            radius = size.width * 0.44f
                        ),
                        topLeft = Offset(size.width * 0.12f, size.height * 0.74f),
                        size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.22f)
                    )
                }
            }

            if (customImageUri.isNotBlank()) {
                val customMaskModifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black,
                                    0.65f to Color.Black,
                                    0.90f to Color(0x55000000),
                                    1.0f to Color.Transparent
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.5f),
                                radius = maxOf(size.width, size.height) * 0.54f
                            ),
                            blendMode = BlendMode.DstIn
                        )
                    }
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(Uri.parse(customImageUri))
                        .crossfade(true)
                        .build(),
                    contentDescription = ev6Name,
                    contentScale = ContentScale.Fit,
                    modifier = customMaskModifier
                )
            } else {
                Image(
                    painter = painterResource(id = R.drawable.ev6_yacht_blue),
                    contentDescription = ev6Name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Right: Battery % & Charging Status only
        Column(
            modifier = Modifier.weight(0.92f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = ev6Name,
                    color = Color(0xFFE2E8F0),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.5.sp
                )
                Text(
                    text = "고전압 배터리",
                    color = TextMuted,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = batteryPct?.toString() ?: "--",
                            color = Color.White,
                            fontSize = 46.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 44.sp,
                            letterSpacing = (-1.5).sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = "%",
                            color = TextSecondary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 2.dp, bottom = 5.dp)
                        )
                    }

                    if (rangeKm != null) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            Text(
                                text = rangeKm.toString(),
                                color = Color(0xFFE2E8F0),
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                            Text(
                                text = " km",
                                color = TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(bottom = 2.dp)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color(0x18FFFFFF))
                ) {
                    if (batteryPct != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(pctFraction)
                                .clip(RoundedCornerShape(99.dp))
                                .background(barBrush)
                        )
                    }
                    if (targetSocPct != null) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val x = size.width * (targetSocPct.coerceIn(1, 100) / 100f)
                            drawLine(
                                color = Color(0xCCFFFFFF),
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 3f
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (isCharging) AccentGreen else TextMuted)
                    )
                    val statusLabel = when {
                        isCharging && remainTimeText.isNotBlank() -> "충전 중 · $remainTimeText"
                        isCharging -> "충전 중"
                        else -> "미충전"
                    }
                    Text(
                        text = statusLabel,
                        color = if (isCharging) AccentGreen else TextSecondary,
                        fontSize = 14.sp,
                        fontWeight = if (isCharging) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (targetSocPct != null) {
                    Text(
                        text = "목표 ${targetSocPct}%",
                        color = TextMuted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactSpotifyPanel(
    spotify: SpotifyPlaybackUi,
    onAction: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.clickable(
            enabled = !spotify.configured,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onOpenSettings
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(62.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(76.dp)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                if (spotify.isPlaying) Color(0x401DB954) else Color(0x1638BDF8),
                                Color.Transparent
                            )
                        )
                    )
                }

                if (spotify.active && spotify.albumArtUrl.isNotBlank()) {
                    val reqBuilder = ImageRequest.Builder(LocalContext.current)
                        .data(spotify.albumArtUrl)
                        .crossfade(true)
                    if (!spotify.albumArtAuthHeader.isNullOrBlank()) {
                        reqBuilder.addHeader("Authorization", spotify.albumArtAuthHeader)
                    }
                    AsyncImage(
                        model = reqBuilder.build(),
                        contentDescription = spotify.trackTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(11.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(Color(0xFF132238), Color(0xFF0E2925))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Spotify",
                            tint = if (spotify.configured) AccentSpotify else TextMuted,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = when {
                        !spotify.configured -> "SPOTIFY"
                        spotify.active && spotify.isPlaying -> "SPOTIFY · 재생 중"
                        spotify.active -> "SPOTIFY · 일시정지"
                        else -> "SPOTIFY · 대기"
                    },
                    color = if (spotify.active && spotify.isPlaying) AccentSpotify else TextMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        spotify.active -> spotify.trackTitle
                        !spotify.configured -> "로그인 필요"
                        else -> "재생 중인 곡 없음"
                    },
                    color = if (spotify.active) Color.White else TextSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (spotify.active) spotify.artistName.ifBlank { spotify.deviceName } else "설정에서 연동",
                    color = TextSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (spotify.active) {
            val progressFrac = if (spotify.durationMs > 0L) {
                (spotify.progressMs.toFloat() / spotify.durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color(0x1AFFFFFF))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progressFrac)
                            .clip(RoundedCornerShape(99.dp))
                            .background(
                                Brush.horizontalGradient(listOf(AccentSpotify, Color(0xFF4ADE80)))
                            )
                    )
                }
                Text(
                    text = formatMillis(spotify.progressMs),
                    color = TextMuted,
                    fontSize = 11.sp,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onAction("previous") },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "이전 곡",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(
                    onClick = { onAction("toggle") },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (spotify.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "재생/일시정지",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
                IconButton(
                    onClick = { onAction("next") },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "다음 곡",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun BambuPrinterPanel(
    printer: PrinterUiData,
    onClickPrinter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pctFraction by animateFloatAsState(
        targetValue = ((printer.progressPct ?: 0) / 100f).coerceIn(0f, 1f),
        label = "printerProgress"
    )
    val statusColor = when {
        printer.isPrinting -> AccentGreen
        printer.isPaused -> AccentOrange
        printer.isError -> Color(0xFFEF4444)
        else -> TextSecondary
    }
    val dotColor = when {
        printer.isPrinting -> AccentGreen
        printer.isPaused -> AccentOrange
        printer.isError -> Color(0xFFEF4444)
        else -> TextMuted
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClickPrinter),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier.size(66.dp),
                contentAlignment = Alignment.Center
            ) {
                if (printer.isPrinting) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawOval(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0x4534D399), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.88f),
                                radius = size.width * 0.45f
                            ),
                            topLeft = Offset(size.width * 0.10f, size.height * 0.72f),
                            size = androidx.compose.ui.geometry.Size(size.width * 0.80f, size.height * 0.24f)
                        )
                    }
                }
                Image(
                    painter = painterResource(id = R.drawable.bambu_a1),
                    contentDescription = printer.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = printer.name,
                    color = Color.White,
                    fontSize = 15.sp,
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
                            .size(7.5.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = printer.statusText,
                        color = statusColor,
                        fontSize = 13.sp,
                        fontWeight = if (printer.isPrinting) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val subtitleText = when {
                    !printer.configured -> "설정에서 HA 연동"
                    printer.powerText.isNotBlank() && printer.remainTimeText.isNotBlank() -> printer.remainTimeText
                    printer.taskName.isNotBlank() -> printer.taskName
                    else -> ""
                }
                if (subtitleText.isNotBlank()) {
                    Text(
                        text = subtitleText,
                        color = TextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (printer.configured) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = printer.progressPct?.toString() ?: "--",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "%",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 2.dp, bottom = 2.dp)
                    )
                }
                if (printer.powerText.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(bottom = 1.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = "소비전력",
                            tint = AccentAmber,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = printer.powerText,
                            color = AccentAmber,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                } else if (printer.remainTimeText.isNotBlank()) {
                    Text(
                        text = printer.remainTimeText,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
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
                                    Brush.horizontalGradient(listOf(Color(0xFFD97706), AccentOrange))
                                } else {
                                    Brush.horizontalGradient(listOf(Color(0xFF059669), AccentGreen, Color(0xFF6EE7B7)))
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
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "노즐", color = TextMuted, fontSize = 12.sp)
                    Text(
                        text = printer.nozzleTempC?.let { "${it}°" } ?: "--°",
                        color = AccentOrange,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "베드", color = TextMuted, fontSize = 12.sp)
                    Text(
                        text = printer.bedTempC?.let { "${it}°" } ?: "--°",
                        color = AccentSky,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomDock(
    onOpenHa: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        DockButton(
            icon = Icons.Rounded.Home,
            label = "HA",
            tint = AccentSky,
            onClick = onOpenHa
        )
        DockButton(
            icon = Icons.Rounded.Apps,
            label = "앱 목록",
            tint = AccentIndigo,
            onClick = onOpenApps
        )
        DockButton(
            icon = Icons.Rounded.Settings,
            label = "설정",
            tint = TextSecondary,
            onClick = onOpenSettings
        )
    }
}

@Composable
private fun DockButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(28.dp)
        )
        Text(
            text = label,
            color = TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun weatherIcon(kind: WeatherKind): ImageVector = when (kind) {
    WeatherKind.CLEAR -> Icons.Rounded.WbSunny
    WeatherKind.PARTLY_CLOUDY -> Icons.Rounded.WbCloudy
    WeatherKind.CLOUDY -> Icons.Rounded.Cloud
    WeatherKind.FOG -> Icons.Rounded.Cloud
    WeatherKind.RAIN -> Icons.Rounded.WaterDrop
    WeatherKind.SNOW -> Icons.Rounded.AcUnit
    WeatherKind.THUNDER -> Icons.Rounded.Thunderstorm
}

private fun weatherIconColor(kind: WeatherKind): Color = when (kind) {
    WeatherKind.CLEAR -> Color(0xFFFBBF24)
    WeatherKind.PARTLY_CLOUDY -> Color(0xFFE2E8F0)
    WeatherKind.CLOUDY -> Color(0xFF94A3B8)
    WeatherKind.FOG -> Color(0xFF94A3B8)
    WeatherKind.RAIN -> AccentSky
    WeatherKind.SNOW -> Color(0xFFBAE6FD)
    WeatherKind.THUNDER -> Color(0xFFF59E0B)
}

private fun dustGradeColor(grade: DustGrade): Color = when (grade) {
    DustGrade.GOOD -> AccentSky
    DustGrade.MODERATE -> AccentGreen
    DustGrade.BAD -> AccentOrange
    DustGrade.VERY_BAD -> Color(0xFFEF4444)
    DustGrade.UNKNOWN -> TextMuted
}

private fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
