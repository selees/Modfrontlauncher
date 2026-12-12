package com.tossfront.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.tossfront.launcher.data.HaEntityState
import com.tossfront.launcher.data.KOREA_REGIONS
import com.tossfront.launcher.data.LauncherAlarm
import com.tossfront.launcher.data.LauncherConfig
import com.tossfront.launcher.data.SleepAndAlarmUtils
import com.tossfront.launcher.data.SpotifyClient
import com.tossfront.launcher.data.SpotifySourceMode
import com.tossfront.launcher.data.WeatherSourceMode

private data class EntityPickRequest(
    val title: String,
    val domainFilters: List<String> = emptyList(),
    val onSelect: (String) -> Unit
) {
    constructor(title: String, domainFilter: String?, onSelect: (String) -> Unit) :
        this(title, if (domainFilter != null) listOf(domainFilter) else emptyList(), onSelect)
}

@Composable
fun SettingsScreen(
    config: LauncherConfig,
    uiState: DashboardUiState,
    isDeviceOwner: Boolean,
    onUpdateConfig: ((LauncherConfig) -> LauncherConfig) -> Unit,
    onToggleKioskLock: (Boolean) -> Unit,
    onToggleCameraAutoBrightness: (Boolean) -> Unit,
    onMeasureAmbientNow: () -> Unit,
    onPreviewSleepMode: () -> Unit,
    onAddOrUpdateAlarm: (LauncherAlarm) -> Unit,
    onToggleAlarm: (String, Boolean) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onTestAlarmRing: () -> Unit,
    onClearDeviceOwner: () -> Unit,
    onTestHa: () -> Unit,
    onSearchRegions: (String) -> Unit,
    onRefreshWeather: () -> Unit,
    onScanHaTokenQr: () -> Unit,
    onScanGoogleMapsKeyQr: () -> Unit,
    onScanSpotifyClientIdQr: () -> Unit,
    onGrokLogin: () -> Unit,
    onGrokLogout: () -> Unit,
    onTestGrokBotSfx: (String) -> Unit,
    onSpotifyLogin: () -> Unit,
    onSpotifyLogout: () -> Unit,
    onPickEv6Photo: () -> Unit,
    onResetEv6Photo: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onSaveAndClose: () -> Unit
) {
    var pickRequest by remember { mutableStateOf<EntityPickRequest?>(null) }
    var showRegionDialog by remember { mutableStateOf(false) }
    var editingAlarm by remember { mutableStateOf<LauncherAlarm?>(null) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = 기기·기본 설정, 1 = 설치된 카드팩 설정
    val hasGrokPack = uiState.hasCardCapability("grok_login", "grokbot-status")
    val hasNetworkBarPack = uiState.hasCardCapability("network_bar", "network-bar")
    val hasRoomClimatePack = uiState.hasCardCapability("room_climate", "room-climate")
    val hasEvPack = uiState.hasCardCapability("ev_vehicle", "ev-vehicle")
    val hasWeatherPack = uiState.hasCardCapability("weather", "clock-weather")
    val hasSpotifyPack = uiState.hasCardCapability("spotify_oauth", "spotify-player")
    val hasPrinterPack = uiState.hasCardCapability("printer_3d", "printer-3d")
    val configuredPackCount = listOf(
        hasGrokPack, hasNetworkBarPack, hasRoomClimatePack,
        hasEvPack, hasWeatherPack, hasSpotifyPack, hasPrinterPack
    ).count { it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF080C13))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onSaveAndClose) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "뒤로", tint = Color.White)
                }
                Text(
                    text = "런처 설정",
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Button(
                onClick = onSaveAndClose,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
            ) {
                Text("완료", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }

        HorizontalDivider(color = Color(0x1AFFFFFF))

        // Top 2-tab switcher: Launcher Core vs Installed Card Packs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { selectedTab = 0 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedTab == 0) Color(0xFF0284C7) else Color(0xFF131D2E)
                )
            ) {
                Text(
                    text = "기기 · 기본 설정",
                    color = if (selectedTab == 0) Color.White else Color(0xFF94A3B8),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp
                )
            }
            Button(
                onClick = { selectedTab = 1 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedTab == 1) Color(0xFF0284C7) else Color(0xFF131D2E)
                )
            ) {
                Text(
                    text = if (configuredPackCount > 0) "카드팩 설정 ($configuredPackCount)" else "카드팩 설정",
                    color = if (selectedTab == 1) Color.White else Color(0xFF94A3B8),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            if (selectedTab == 0) {
            // 1. Launcher / Device controls
            SectionTitle("기본 런처 & 기기")
            if (uiState.webStudioUrl.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x1438BDF8), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (uiState.rustServerRunning) {
                            "Rust 내장 웹 스튜디오 실행 중"
                        } else {
                            "Rust 내장 웹 서버 대기 중"
                        },
                        color = if (uiState.rustServerRunning) Color(0xFF34D399) else Color(0xFFFB923C),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiState.webStudioUrl,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "PC/폰 브라우저에서 위 주소로 접속하면 카드 구성·미리보기·카드팩(.zip) 업로드·전체 설정이 가능합니다.",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.5.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenHomeSettings,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("기본 홈 앱 설정", color = Color(0xFF38BDF8))
                }
                OutlinedButton(
                    onClick = onOpenAndroidSettings,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("안드로이드 설정", color = Color(0xFFE2E8F0))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("화면 항상 켜기", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("탁상 대시보드 모드로 화면 꺼짐 방지", color = Color(0xFF94A3B8), fontSize = 12.sp)
                }
                Switch(
                    checked = config.keepScreenOn,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(keepScreenOn = checked) } }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("상단·하단 바 차단 (키오스크 잠금)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = if (isDeviceOwner) {
                            "Device Owner 활성됨 · 홈에서 상태바/내비바 스와이프 차단"
                        } else {
                            "Device Owner 미등록 · ADB로 권한 등록 후 자동 활성화"
                        },
                        color = if (isDeviceOwner) Color(0xFF34D399) else Color(0xFFFB923C),
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = config.kioskLockEnabled,
                    onCheckedChange = { checked -> onToggleKioskLock(checked) }
                )
            }
            if (isDeviceOwner) {
                OutlinedButton(onClick = onClearDeviceOwner) {
                    Text("Device Owner 키오스크 권한 해제", color = Color(0xFFFB923C))
                }
            }
            OutlinedButton(onClick = onRequestLocationPermission) {
                Text("Wi-Fi 이름(SSID) 표시용 위치 권한 허용", color = Color(0xFFCBD5E1))
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // 1.5 Front Camera Auto-Brightness
            SectionTitle("전면 카메라 자동 밝기")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("전면 카메라 조도 감지", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = "조도 센서 대신 전면 카메라로 주변 밝기를 주기 측정해 어두울 때 밝기를 최소화",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = config.cameraAutoBrightnessEnabled,
                    onCheckedChange = onToggleCameraAutoBrightness
                )
            }

            if (config.cameraAutoBrightnessEnabled) {
                val ab = uiState.autoBrightness
                val brightPct = ab.targetBrightness?.let { (it * 100f).roundToInt() }
                val dimPct = (ab.extraDimAlpha * 100f).roundToInt()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x0DFFFFFF), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = buildString {
                            append("상태: ${ab.conditionLabel}")
                            if (brightPct != null) append(" · 화면 밝기 $brightPct%")
                            if (dimPct > 0) append(" · 초저휘도 필터 $dimPct%")
                        },
                        color = Color(0xFF38BDF8),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (ab.statusMessage.isNotBlank()) {
                        Text(
                            text = buildString {
                                append("카메라 ${ab.activeCameraId} · ${ab.statusMessage}")
                                if (ab.lastUpdatedText.isNotBlank()) append(" (${ab.lastUpdatedText})")
                            },
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onMeasureAmbientNow,
                            enabled = !ab.measuring,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                        ) {
                            Text(
                                text = if (ab.measuring) "측정 중..." else "지금 측정",
                                color = Color.White,
                                fontSize = 13.sp
                            )
                        }
                        if (ab.availableCameraIds.size > 1) {
                            ab.availableCameraIds.forEach { camId ->
                                val selected = config.cameraAutoBrightnessCameraId == camId
                                OutlinedButton(
                                    onClick = {
                                        onUpdateConfig { it.copy(cameraAutoBrightnessCameraId = camId) }
                                        onMeasureAmbientNow()
                                    },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (selected) Color(0x2638BDF8) else Color.Transparent
                                    )
                                ) {
                                    Text(
                                        text = "카메라 $camId",
                                        color = if (selected) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                                        fontSize = 12.5.sp
                                    )
                                }
                            }
                        }
                    }
                }

                // Extra Dim (ultra-low brightness filter)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("어두울 때 초저휘도 필터 추가", color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = "최소 백라이트 위로 어둠 필터를 겹쳐 밤에도 눈부심을 최대한 낮춤",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = config.cameraAutoBrightnessExtraDimEnabled,
                        onCheckedChange = { checked ->
                            onUpdateConfig { it.copy(cameraAutoBrightnessExtraDimEnabled = checked) }
                        }
                    )
                }

                if (config.cameraAutoBrightnessExtraDimEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("초저휘도 강도", color = Color(0xFFCBD5E1), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        listOf(35 to "약하게", 55 to "보통", 70 to "최대").forEach { (pct, label) ->
                            val selected = config.cameraAutoBrightnessMaxExtraDimPct == pct
                            OutlinedButton(
                                onClick = {
                                    onUpdateConfig { it.copy(cameraAutoBrightnessMaxExtraDimPct = pct) }
                                },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) Color(0x2638BDF8) else Color.Transparent
                                )
                            ) {
                                Text(
                                    text = "$label($pct%)",
                                    color = if (selected) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                // Sensitivity presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("어둠 감도", color = Color(0xFFCBD5E1), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    listOf(0 to "둔감", 1 to "보통", 2 to "민감").forEach { (level, label) ->
                        val selected = config.cameraAutoBrightnessSensitivity == level
                        OutlinedButton(
                            onClick = {
                                onUpdateConfig { it.copy(cameraAutoBrightnessSensitivity = level) }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) Color(0x2638BDF8) else Color.Transparent
                            )
                        ) {
                            Text(
                                text = label,
                                color = if (selected) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                // Sampling interval presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("측정 주기", color = Color(0xFFCBD5E1), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    listOf(10, 15, 30, 60).forEach { sec ->
                        val selected = config.cameraAutoBrightnessIntervalSec == sec
                        OutlinedButton(
                            onClick = {
                                onUpdateConfig { it.copy(cameraAutoBrightnessIntervalSec = sec) }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) Color(0x2638BDF8) else Color.Transparent
                            )
                        ) {
                            Text(
                                text = "${sec}초",
                                color = if (selected) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // 1.6 Sleep Mode
            SectionTitle("취침 모드 (수면 화면)")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("취침 시간 대시보드 숨기기", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = "설정한 취침 시간에는 수면 화면을 표시 (터치 시 깨어나며 대시보드 복귀)",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = config.sleepModeEnabled,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(sleepModeEnabled = checked) } }
                )
            }
            if (config.sleepModeEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .background(Color(0x0DFFFFFF), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("취침 시작", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(onClick = {
                                onUpdateConfig { it.copy(sleepStartHour = (it.sleepStartHour + 23) % 24) }
                            }) { Text("−", color = Color(0xFF38BDF8), fontSize = 18.sp) }
                            Text(
                                text = SleepAndAlarmUtils.formatHourMinute24(config.sleepStartHour, config.sleepStartMinute),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(onClick = {
                                onUpdateConfig { it.copy(sleepStartHour = (it.sleepStartHour + 1) % 24) }
                            }) { Text("+", color = Color(0xFF38BDF8), fontSize = 18.sp) }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .background(Color(0x0DFFFFFF), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("취침 종료", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(onClick = {
                                onUpdateConfig { it.copy(sleepEndHour = (it.sleepEndHour + 23) % 24) }
                            }) { Text("−", color = Color(0xFF38BDF8), fontSize = 18.sp) }
                            Text(
                                text = SleepAndAlarmUtils.formatHourMinute24(config.sleepEndHour, config.sleepEndMinute),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(onClick = {
                                onUpdateConfig { it.copy(sleepEndHour = (it.sleepEndHour + 1) % 24) }
                            }) { Text("+", color = Color(0xFF38BDF8), fontSize = 18.sp) }
                        }
                    }
                }
                OutlinedButton(onClick = onPreviewSleepMode) {
                    Icon(
                        imageVector = Icons.Rounded.Bedtime,
                        contentDescription = null,
                        tint = Color(0xFFA5B4FC),
                        modifier = Modifier.size(18.dp)
                    )
                    Text("  취침 화면 지금 보기", color = Color(0xFFA5B4FC))
                }
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // 1.7 Alarm Settings
            SectionTitle("알람")
            if (uiState.nextAlarmText.isNotBlank()) {
                Text(
                    text = "다음 예정 알람: ${uiState.nextAlarmText}",
                    color = Color(0xFFFDE68A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            config.alarms.forEach { alarm ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x0DFFFFFF), RoundedCornerShape(12.dp))
                        .clickable { editingAlarm = alarm }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = alarm.formatTimeKr(),
                            color = if (alarm.enabled) Color.White else Color(0xFF64748B),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${alarm.label.ifBlank { "알람" }} · ${alarm.formatDaysKr()}",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.5.sp
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = alarm.enabled,
                            onCheckedChange = { checked -> onToggleAlarm(alarm.id, checked) }
                        )
                        IconButton(onClick = { onDeleteAlarm(alarm.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "삭제",
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        editingAlarm = LauncherAlarm(
                            id = "alarm_${System.currentTimeMillis()}",
                            hour = 8,
                            minute = 15,
                            label = "알람",
                            enabled = true,
                            daysOfWeek = LauncherAlarm.ALL_DAYS
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Text("  알람 추가", color = Color.White)
                }
                OutlinedButton(
                    onClick = onTestAlarmRing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Alarm, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(18.dp))
                    Text("  알람 소리 테스트", color = Color(0xFFFDE68A))
                }
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // 2. Home Assistant (Core connection only)
            SectionTitle("Home Assistant 연결")
            SettingsTextField(
                label = "HA 주소 (예: http://192.168.50.10:8123)",
                value = config.haUrl,
                onValueChange = { v -> onUpdateConfig { it.copy(haUrl = v) } }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = config.haToken,
                    onValueChange = { v -> onUpdateConfig { it.copy(haToken = v) } },
                    label = { Text("장기 액세스 토큰 (QR 스캔 지원)", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0x26FFFFFF),
                        focusedContainerColor = Color(0x0DFFFFFF),
                        unfocusedContainerColor = Color(0x08FFFFFF)
                    ),
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onScanHaTokenQr) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = "QR 스캔",
                        tint = Color(0xFF38BDF8)
                    )
                }
            }
            Text(
                text = "QR에 토큰만 넣거나 {\"url\":\"http://...\",\"token\":\"...\"} 형식으로 넣으면 자동 입력됩니다.",
                color = Color(0xFF64748B),
                fontSize = 11.5.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onTestHa,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0369A1))
                ) {
                    Text("HA 연결 테스트 & 엔티티 불러오기", color = Color.White)
                }
            }
            if (uiState.haStatusMessage.isNotBlank()) {
                Text(
                    text = uiState.haStatusMessage,
                    color = if (uiState.haConnected) Color(0xFF34D399) else Color(0xFFFB923C),
                    fontSize = 13.sp
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF101929), RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "카드팩별 연동 설정은 상단 [카드팩 설정] 탭으로 분리되었습니다.",
                    color = Color(0xFFCBD5E1),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "설치된 카드팩(그록봇 로그인 · 네트워크바 · 실내 온습도 · 전기차 · 날씨 · Spotify · 3D 프린터)만 자동으로 표시됩니다.",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.5.sp
                )
                OutlinedButton(onClick = { selectedTab = 1 }) {
                    Text("카드팩 설정 탭 열기 →", color = Color(0xFF38BDF8))
                }
            }
            } else {
            // TAB 2: INSTALLED CARD PACK SETTINGS (manifest-driven)
            Text(
                text = "설치된 카드팩(${uiState.installedCardPacks.size}개) 중 런처 연동이 필요한 항목만 표시합니다. 카드팩을 삭제하면 해당 설정도 자동으로 숨겨집니다.",
                color = Color(0xFF94A3B8),
                fontSize = 12.sp
            )

            if (configuredPackCount == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF101929), RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "런처 연동 설정이 필요한 카드팩이 아직 없습니다",
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "웹 스튜디오(${uiState.webStudioUrl.ifBlank { "http://<기기IP>:8080/studio" }})에서 카드팩(.zip)을 설치하면 이 화면에 카드별 설정이 자동으로 나타납니다.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
            }

            // Pack: grokbot-status (capability: grok_login)
            if (hasGrokPack) {
                SectionTitle("그록봇 상태 (grokbot-status)")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF101929), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Grok Bot 내장 로그인",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    uiState.grokStatusText.isNotBlank() -> uiState.grokStatusText
                                    config.isGrokLoggedIn -> "로그인됨 · 실시간 봇 상태 동기화 활성"
                                    else -> "런처 안에서 직접 로그인하면 PC 없이 단독으로 봇 상태를 받아옵니다"
                                },
                                color = if (config.isGrokLoggedIn) Color(0xFF34D399) else Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onGrokLogin,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                        ) {
                            Text(
                                text = if (config.isGrokLoggedIn) "Grok 다시 로그인" else "Grok 로그인",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (config.isGrokLoggedIn) {
                            OutlinedButton(onClick = onGrokLogout) {
                                Text("로그아웃", color = Color(0xFFF87171))
                            }
                        }
                    }
                    HorizontalDivider(color = Color(0x18FFFFFF))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("그록봇 상태 효과음", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("작업 시작 · 생각 · 확인 필요 · 완료 · 읽음 시 부드러운 효과음 재생", color = Color(0xFF94A3B8), fontSize = 11.5.sp)
                        }
                        Switch(
                            checked = config.grokBotSoundEnabled,
                            onCheckedChange = { checked -> onUpdateConfig { it.copy(grokBotSoundEnabled = checked) } }
                        )
                    }
                    if (config.grokBotSoundEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("취침 화면 중 효과음 자동 음소거", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                            Switch(
                                checked = config.grokBotSoundMuteInSleep,
                                onCheckedChange = { checked -> onUpdateConfig { it.copy(grokBotSoundMuteInSleep = checked) } }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("working" to "작업", "thinking" to "생각", "needs_you" to "확인!", "done" to "완료").forEach { (st, lbl) ->
                                OutlinedButton(
                                    onClick = { onTestGrokBotSfx(st) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(lbl, color = Color(0xFF7DD3FC), fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = Color(0x18FFFFFF))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("그록봇 상태 LED 연동", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("확인 필요 · 완료 · 작업 · 생각 · 취침 상태에 따라 기기 LED 자동 변경", color = Color(0xFF94A3B8), fontSize = 11.5.sp)
                        }
                        Switch(
                            checked = config.grokBotLedEnabled,
                            onCheckedChange = { checked -> onUpdateConfig { it.copy(grokBotLedEnabled = checked) } }
                        )
                    }
                }
                HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: network-bar (capability: network_bar)
            if (hasNetworkBarPack) {
            SectionTitle("상단 네트워크바 (network-bar)")
            SettingsTextField(
                label = if (uiState.routerLabel.isNotBlank() && config.routerLabel.isBlank()) {
                    "공유기 표시 이름 (비우면 HA 자동: ${uiState.routerLabel})"
                } else {
                    "공유기 표시 이름 (비우면 HA 엔티티에서 자동 가져옴)"
                },
                value = config.routerLabel,
                onValueChange = { v -> onUpdateConfig { it.copy(routerLabel = v) } }
            )
            EntityFieldRow(
                label = "공유기 다운로드 속도 엔티티",
                value = config.routerDownloadEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(routerDownloadEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("다운로드 속도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(routerDownloadEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "공유기 업로드 속도 엔티티",
                value = config.routerUploadEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(routerUploadEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("업로드 속도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(routerUploadEntity = id) }
                    }
                }
            )
            HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: room-climate (capability: room_climate)
            if (hasRoomClimatePack) {
            SectionTitle("실내 온습도 (room-climate)")
            EntityFieldRow(
                label = "방 온도 엔티티",
                value = config.roomTempEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(roomTempEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("방 온도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(roomTempEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "방 습도 엔티티",
                value = config.roomHumidityEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(roomHumidityEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("방 습도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(roomHumidityEntity = id) }
                    }
                }
            )

            HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: ev-vehicle (capability: ev_vehicle)
            if (hasEvPack) {
            SectionTitle("전기차 배터리 (ev-vehicle)")
            SettingsTextField(
                label = "차량 표시 이름",
                value = config.ev6Name,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6Name = v) } }
            )
            EntityFieldRow(
                label = "전기차 고전압 배터리(%) 엔티티",
                value = config.ev6BatteryEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6BatteryEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("전기차 배터리 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(ev6BatteryEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "전기차 충전 상태 엔티티 (binary_sensor 또는 sensor)",
                value = config.ev6ChargingEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6ChargingEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("전기차 충전 상태 엔티티 선택", null) { id ->
                        onUpdateConfig { it.copy(ev6ChargingEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "전기차 주행 가능 거리(km) 엔티티 (선택)",
                value = config.ev6RangeEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6RangeEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("전기차 주행 가능 거리 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(ev6RangeEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "전기차 목표 충전량(%) 엔티티 (선택)",
                value = config.ev6TargetSocEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6TargetSocEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("전기차 목표 충전량 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(ev6TargetSocEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "전기차 남은 충전 시간 엔티티 (선택)",
                value = config.ev6RemainTimeEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(ev6RemainTimeEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("전기차 남은 충전 시간 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(ev6RemainTimeEntity = id) }
                    }
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onPickEv6Photo) {
                    Text("차량 사진 선택", color = Color(0xFF38BDF8))
                }
                if (config.ev6CustomImageUri.isNotBlank()) {
                    OutlinedButton(onClick = onResetEv6Photo) {
                        Text("기본 이미지 복원", color = Color(0xFF94A3B8))
                    }
                }
            }

            HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: clock-weather (capability: weather)
            if (hasWeatherPack) {
            SectionTitle("시계 · 날씨 · 미세먼지 (clock-weather)")
            WeatherSourceMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onUpdateConfig { it.copy(weatherMode = mode) } }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = config.weatherMode == mode,
                        onClick = { onUpdateConfig { it.copy(weatherMode = mode) } }
                    )
                    Text(mode.label, color = Color(0xFFE2E8F0), fontSize = 14.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("선택 지역: ${config.regionName}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "위도 ${"%.4f".format(config.latitude)}, 경도 ${"%.4f".format(config.longitude)}",
                        color = Color(0xFF64748B),
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(onClick = { showRegionDialog = true }) {
                    Text("국내 지역 검색", color = Color(0xFF38BDF8))
                }
            }

            if (config.weatherMode == WeatherSourceMode.GOOGLE_MAPS) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = config.googleMapsApiKey,
                        onValueChange = { v -> onUpdateConfig { it.copy(googleMapsApiKey = v) } },
                        label = { Text("Google Maps API Key (QR 스캔 지원)", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0x26FFFFFF),
                            focusedContainerColor = Color(0x0DFFFFFF),
                            unfocusedContainerColor = Color(0x08FFFFFF)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = onScanGoogleMapsKeyQr) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "QR 스캔",
                            tint = Color(0xFF38BDF8)
                        )
                    }
                }
                Text(
                    text = "Google Cloud에서 Weather API(필수) + Air Quality API(선택, 미활성 시 미세먼지 자동 폴백)를 켜 주세요.",
                    color = Color(0xFF64748B),
                    fontSize = 11.5.sp
                )
            }

            if (config.weatherMode == WeatherSourceMode.KMA_AIRKOREA) {
                SettingsTextField(
                    label = "공공데이터포털 인증키 (기상청 단기예보 + 에어코리아)",
                    value = config.dataGoKrApiKey,
                    onValueChange = { v -> onUpdateConfig { it.copy(dataGoKrApiKey = v) } },
                    isSecret = true
                )
                SettingsTextField(
                    label = "에어코리아 측정소명 (예: 강남구, 종로구, 정자동)",
                    value = config.airKoreaStation,
                    onValueChange = { v -> onUpdateConfig { it.copy(airKoreaStation = v) } }
                )
            }

            if (config.weatherMode == WeatherSourceMode.HOME_ASSISTANT) {
                EntityFieldRow(
                    label = "HA 날씨 엔티티 (weather.*)",
                    value = config.haWeatherEntity,
                    onValueChange = { v -> onUpdateConfig { it.copy(haWeatherEntity = v) } },
                    canPick = uiState.availableHaEntities.isNotEmpty(),
                    onPick = {
                        pickRequest = EntityPickRequest("HA 날씨 엔티티 선택", "weather.") { id ->
                            onUpdateConfig { it.copy(haWeatherEntity = id) }
                        }
                    }
                )
                EntityFieldRow(
                    label = "HA 미세먼지(PM10) 엔티티",
                    value = config.haPm10Entity,
                    onValueChange = { v -> onUpdateConfig { it.copy(haPm10Entity = v) } },
                    canPick = uiState.availableHaEntities.isNotEmpty(),
                    onPick = {
                        pickRequest = EntityPickRequest("미세먼지(PM10) 엔티티 선택", "sensor.") { id ->
                            onUpdateConfig { it.copy(haPm10Entity = id) }
                        }
                    }
                )
                EntityFieldRow(
                    label = "HA 초미세먼지(PM2.5) 엔티티",
                    value = config.haPm25Entity,
                    onValueChange = { v -> onUpdateConfig { it.copy(haPm25Entity = v) } },
                    canPick = uiState.availableHaEntities.isNotEmpty(),
                    onPick = {
                        pickRequest = EntityPickRequest("초미세먼지(PM2.5) 엔티티 선택", "sensor.") { id ->
                            onUpdateConfig { it.copy(haPm25Entity = id) }
                        }
                    }
                )
            }

            HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: spotify-player (capability: spotify_oauth)
            if (hasSpotifyPack) {
            SectionTitle("Spotify 플레이어 (spotify-player)")
            SpotifySourceMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onUpdateConfig { it.copy(spotifyMode = mode) } }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = config.spotifyMode == mode,
                        onClick = { onUpdateConfig { it.copy(spotifyMode = mode) } }
                    )
                    Text(mode.label, color = Color(0xFFE2E8F0), fontSize = 14.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = config.spotifyClientId,
                    onValueChange = { v -> onUpdateConfig { it.copy(spotifyClientId = v) } },
                    label = { Text("Spotify Client ID (직접 로그인용)", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0x26FFFFFF),
                        focusedContainerColor = Color(0x0DFFFFFF),
                        unfocusedContainerColor = Color(0x08FFFFFF)
                    ),
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onScanSpotifyClientIdQr) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = "QR 스캔",
                        tint = Color(0xFF1DB954)
                    )
                }
            }
            SettingsTextField(
                label = "Redirect URI (Spotify Dashboard에 등록한 값과 동일하게)",
                value = config.spotifyRedirectUri,
                onValueChange = { v -> onUpdateConfig { it.copy(spotifyRedirectUri = v) } }
            )
            Text(
                text = "예: ${SpotifyClient.REDIRECT_URI} 또는 http://127.0.0.1:8888/callback (외부 정식 브라우저로 로그인)",
                color = Color(0xFF64748B),
                fontSize = 11.5.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onSpotifyLogin,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1DB954))
                ) {
                    Text(
                        if (config.spotifyAccessToken.isNotBlank()) "Spotify 다시 로그인" else "Spotify 로그인",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (config.spotifyAccessToken.isNotBlank()) {
                    OutlinedButton(onClick = onSpotifyLogout) {
                        Text("로그아웃", color = Color(0xFFFB923C))
                    }
                }
            }
            if (uiState.spotifyAuthNotice.isNotBlank()) {
                Text(uiState.spotifyAuthNotice, color = Color(0xFF34D399), fontSize = 13.sp)
            }

            EntityFieldRow(
                label = "HA Spotify 엔티티 (media_player.*)",
                value = config.haSpotifyEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(haSpotifyEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("HA 미디어 플레이어 선택", "media_player.") { id ->
                        onUpdateConfig { it.copy(haSpotifyEntity = id) }
                    }
                }
            )

            HorizontalDivider(color = Color(0x14FFFFFF))
            }

            // Pack: printer-3d (capability: printer_3d)
            if (hasPrinterPack) {
            SectionTitle("3D 프린터 (printer-3d)")
            SettingsTextField(
                label = "프린터 표시 이름",
                value = config.printerName,
                onValueChange = { v -> onUpdateConfig { it.copy(printerName = v) } }
            )
            EntityFieldRow(
                label = "출력 상태 엔티티 (print_status / current_stage)",
                value = config.printerStatusEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerStatusEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("3D 프린터 상태 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerStatusEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "출력 진행률(%) 엔티티 (print_progress)",
                value = config.printerProgressEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerProgressEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("3D 프린터 진행률 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerProgressEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "남은 출력 시간 엔티티 (remaining_time)",
                value = config.printerRemainTimeEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerRemainTimeEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("3D 프린터 남은 시간 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerRemainTimeEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "노즐 온도(°C) 엔티티 (nozzle_temperature)",
                value = config.printerNozzleTempEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerNozzleTempEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("노즐 온도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerNozzleTempEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "베드 온도(°C) 엔티티 (bed_temperature)",
                value = config.printerBedTempEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerBedTempEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("베드 온도 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerBedTempEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "출력 파일/작업명 엔티티 (선택: task_name)",
                value = config.printerTaskNameEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerTaskNameEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("출력 작업명 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerTaskNameEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "소비전력(W) 엔티티 (선택: 스마트플러그 power)",
                value = config.printerPowerEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerPowerEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest("소비전력 엔티티 선택", "sensor.") { id ->
                        onUpdateConfig { it.copy(printerPowerEntity = id) }
                    }
                }
            )
            EntityFieldRow(
                label = "실시간 카메라 엔티티 (camera.* 또는 image.*)",
                value = config.printerCameraEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerCameraEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest(
                        title = "3D 프린터 카메라 엔티티 선택",
                        domainFilters = listOf("camera.", "image.")
                    ) { id ->
                        onUpdateConfig { it.copy(printerCameraEntity = id) }
                    }
                }
            )
            SettingsTextField(
                label = "WebRTC / go2rtc / 스트림 URL (선택: rtsp://, go2rtc 스트림명, stream.html 등)",
                value = config.printerCameraStreamUrl,
                onValueChange = { v -> onUpdateConfig { it.copy(printerCameraStreamUrl = v) } }
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                listOf(
                    "AUTO" to "자동",
                    "HA_WEBRTC" to "HA WebRTC",
                    "WEB_URL" to "웹/MJPEG",
                    "HA_SNAPSHOT" to "스냅샷"
                ).forEach { (modeKey, modeLabel) ->
                    val selected = config.printerCameraMode.equals(modeKey, ignoreCase = true)
                    OutlinedButton(
                        onClick = { onUpdateConfig { it.copy(printerCameraMode = modeKey) } },
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (selected) Color(0x3338BDF8) else Color.Transparent
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = modeLabel,
                            color = if (selected) Color(0xFF38BDF8) else Color(0xFF94A3B8),
                            fontSize = 11.5.sp,
                            maxLines = 1
                        )
                    }
                }
            }
            Text(
                text = "HA WebRTC(AlexxIT/go2rtc)는 custom:webrtc-camera 카드의 url 값(rtsp://... 또는 go2rtc 스트림명)을 그대로 넣거나, 엔티티를 선택한 뒤 'HA WebRTC' 모드를 고르면 바로 30fps 실시간 재생됩니다.",
                color = Color(0xFF64748B),
                fontSize = 11.5.sp
            )
            EntityFieldRow(
                label = "프린터 조명 엔티티 (light.* 또는 switch.*)",
                value = config.printerLightEntity,
                onValueChange = { v -> onUpdateConfig { it.copy(printerLightEntity = v) } },
                canPick = uiState.availableHaEntities.isNotEmpty(),
                onPick = {
                    pickRequest = EntityPickRequest(
                        title = "3D 프린터 조명 엔티티 선택",
                        domainFilters = listOf("light.", "switch.")
                    ) { id ->
                        onUpdateConfig { it.copy(printerLightEntity = id) }
                    }
                }
            )
            }

            val otherPacks = uiState.installedCardPacks.filter { p ->
                p.id !in setOf(
                    "grokbot-status", "network-bar", "room-climate",
                    "ev-vehicle", "clock-weather", "spotify-player", "printer-3d"
                )
            }
            if (otherPacks.isNotEmpty()) {
                HorizontalDivider(color = Color(0x14FFFFFF))
                SectionTitle("웹 스튜디오에서 설정하는 카드팩")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF101929), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = otherPacks.joinToString(" · ") { it.name },
                        color = Color(0xFFCBD5E1),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "위 카드팩의 세부 Props·엔티티·위젯 데이터는 웹 스튜디오(${uiState.webStudioUrl.ifBlank { "http://<기기IP>:8080/studio" }})의 [카드팩 · 기능별 설정] 탭에서 편집할 수 있습니다.",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.5.sp
                    )
                }
            }
            }

            Spacer(modifier = Modifier.height(28.dp))
        }
    }

    // Alarm Add/Edit Dialog
    val alarmToEdit = editingAlarm
    if (alarmToEdit != null) {
        AlarmEditorDialog(
            initial = alarmToEdit,
            onSave = { updated ->
                onAddOrUpdateAlarm(updated)
                editingAlarm = null
            },
            onDismiss = { editingAlarm = null }
        )
    }

    // Searchable HA Entity Picker Dialog
    val req = pickRequest
    if (req != null) {
        EntityPickerDialog(
            title = req.title,
            entities = uiState.availableHaEntities.filter { entity ->
                req.domainFilters.isEmpty() || req.domainFilters.any { entity.entityId.startsWith(it) }
            },
            onSelect = {
                req.onSelect(it)
                pickRequest = null
            },
            onDismiss = { pickRequest = null }
        )
    }

    // Searchable Korea Region Picker Dialog (local nationwide presets + live Nominatim online search)
    if (showRegionDialog) {
        var regionQuery by remember { mutableStateOf("") }
        val localMatches = remember(regionQuery) {
            val q = regionQuery.trim()
            if (q.isBlank()) KOREA_REGIONS
            else {
                val tokens = q.split(Regex("\\s+")).filter { it.isNotBlank() }
                KOREA_REGIONS.filter { preset ->
                    tokens.all { tok ->
                        preset.name.contains(tok, ignoreCase = true) ||
                            preset.airKoreaStation.contains(tok, ignoreCase = true)
                    }
                }
            }
        }
        val combined = remember(localMatches, uiState.regionSearchResults, regionQuery) {
            if (regionQuery.isBlank()) localMatches
            else {
                val merged = LinkedHashMap<String, com.tossfront.launcher.data.KoreaRegionPreset>()
                localMatches.forEach { merged["${it.name}|${"%.2f".format(it.lat)}"] = it }
                uiState.regionSearchResults.forEach {
                    val k = "${it.name}|${"%.2f".format(it.lat)}"
                    if (!merged.containsKey(k)) merged[k] = it
                }
                merged.values.toList()
            }
        }

        AlertDialog(
            onDismissRequest = {
                onSearchRegions("")
                showRegionDialog = false
            },
            containerColor = Color(0xFF101723),
            title = { Text("국내 지역 검색", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = regionQuery,
                            onValueChange = { regionQuery = it },
                            placeholder = { Text("예: 서울 강남구, 역삼동", color = Color(0xFF64748B), fontSize = 13.sp) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Search, contentDescription = null, tint = Color(0xFF64748B))
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF38BDF8),
                                unfocusedBorderColor = Color(0x26FFFFFF)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { onSearchRegions(regionQuery) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                        ) {
                            Text("검색", color = Color.White)
                        }
                    }

                    if (uiState.regionSearching) {
                        Text("온라인 주소 검색 중...", color = Color(0xFF38BDF8), fontSize = 12.sp)
                    } else if (regionQuery.isNotBlank() && combined.isEmpty()) {
                        Text(
                            "일치하는 기본 목록이 없습니다. 오른쪽 '검색' 버튼을 눌러 전국 읍·면·동을 찾아보세요.",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }

                    LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                        items(combined) { preset ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onUpdateConfig {
                                            it.copy(
                                                regionName = preset.name,
                                                latitude = preset.lat,
                                                longitude = preset.lon,
                                                airKoreaStation = preset.airKoreaStation.ifBlank { it.airKoreaStation }
                                            )
                                        }
                                        onSearchRegions("")
                                        showRegionDialog = false
                                        onRefreshWeather()
                                    }
                                    .padding(vertical = 10.dp, horizontal = 6.dp)
                            ) {
                                Text(preset.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                val sub = if (preset.fullAddress.isNotBlank()) {
                                    preset.fullAddress
                                } else {
                                    "위도 ${"%.4f".format(preset.lat)}, 경도 ${"%.4f".format(preset.lon)}"
                                }
                                Text(
                                    text = sub,
                                    color = Color(0xFF64748B),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HorizontalDivider(color = Color(0x12FFFFFF))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSearchRegions("")
                    showRegionDialog = false
                }) {
                    Text("닫기", color = Color(0xFF38BDF8))
                }
            }
        )
    }
}

@Composable
private fun AlarmEditorDialog(
    initial: LauncherAlarm,
    onSave: (LauncherAlarm) -> Unit,
    onDismiss: () -> Unit
) {
    var hour by remember(initial) { mutableStateOf(initial.hour) }
    var minute by remember(initial) { mutableStateOf(initial.minute) }
    var label by remember(initial) { mutableStateOf(initial.label) }
    var days by remember(initial) { mutableStateOf(initial.daysOfWeek) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF101723),
        title = { Text("알람 설정", color = Color.White, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("시", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        TextButton(onClick = { hour = (hour + 1) % 24 }) {
                            Text("▲", color = Color(0xFF38BDF8), fontSize = 18.sp)
                        }
                        Text(
                            text = "%02d".format(hour),
                            color = Color.White,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(onClick = { hour = (hour + 23) % 24 }) {
                            Text("▼", color = Color(0xFF38BDF8), fontSize = 18.sp)
                        }
                    }

                    Text(":", color = Color(0xFF64748B), fontSize = 32.sp, fontWeight = FontWeight.Bold)

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("분", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        Row {
                            TextButton(onClick = { minute = (minute + 5) % 60 }) {
                                Text("+5", color = Color(0xFF38BDF8), fontSize = 14.sp)
                            }
                            TextButton(onClick = { minute = (minute + 1) % 60 }) {
                                Text("+1", color = Color(0xFF38BDF8), fontSize = 14.sp)
                            }
                        }
                        Text(
                            text = "%02d".format(minute),
                            color = Color.White,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row {
                            TextButton(onClick = { minute = (minute + 55) % 60 }) {
                                Text("-5", color = Color(0xFF38BDF8), fontSize = 14.sp)
                            }
                            TextButton(onClick = { minute = (minute + 59) % 60 }) {
                                Text("-1", color = Color(0xFF38BDF8), fontSize = 14.sp)
                            }
                        }
                    }
                }

                SettingsTextField(
                    label = "알람 이름 (예: 기상 알람)",
                    value = label,
                    onValueChange = { label = it }
                )

                Text("반복 요일", color = Color(0xFF94A3B8), fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    (1..7).forEach { day ->
                        val active = days.contains(day)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (active) Color(0x3338BDF8) else Color(0x12FFFFFF)
                                )
                                .clickable {
                                    days = if (active && days.size > 1) days - day else days + day
                                }
                        ) {
                            Text(
                                text = LauncherAlarm.dayShortKr(day),
                                color = if (active) Color(0xFF38BDF8) else Color(0xFF64748B),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val presets = listOf(
                        "매일" to LauncherAlarm.ALL_DAYS,
                        "평일" to setOf(1, 2, 3, 4, 5),
                        "주말" to setOf(6, 7)
                    )
                    presets.forEach { (presetLabel, presetDays) ->
                        val selected = days == presetDays
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(30.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (selected) Color(0x2638BDF8) else Color(0x0DFFFFFF))
                                .clickable { days = presetDays }
                        ) {
                            Text(
                                text = presetLabel,
                                color = if (selected) Color(0xFF7DD3FC) else Color(0xFF94A3B8),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            hour = hour,
                            minute = minute,
                            label = label.trim().ifBlank { "알람" },
                            enabled = true,
                            daysOfWeek = days.ifEmpty { LauncherAlarm.ALL_DAYS }
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
            ) {
                Text("저장", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소", color = Color(0xFF94A3B8))
            }
        }
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = Color(0xFF38BDF8),
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun SettingsTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isSecret: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = Color(0xFF94A3B8), fontSize = 12.sp) },
        singleLine = true,
        visualTransformation = if (isSecret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedBorderColor = Color(0xFF38BDF8),
            unfocusedBorderColor = Color(0x26FFFFFF),
            focusedContainerColor = Color(0x0DFFFFFF),
            unfocusedContainerColor = Color(0x08FFFFFF)
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun EntityFieldRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    canPick: Boolean,
    onPick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label, color = Color(0xFF94A3B8), fontSize = 12.sp) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color(0xFF38BDF8),
                unfocusedBorderColor = Color(0x26FFFFFF),
                focusedContainerColor = Color(0x0DFFFFFF),
                unfocusedContainerColor = Color(0x08FFFFFF)
            ),
            modifier = Modifier.weight(1f)
        )
        if (canPick) {
            OutlinedButton(onClick = onPick) {
                Text("선택", color = Color(0xFF38BDF8))
            }
        }
    }
}

@Composable
private fun EntityPickerDialog(
    title: String,
    entities: List<HaEntityState>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val shown = remember(entities, filter) {
        if (filter.isBlank()) entities
        else entities.filter {
            it.entityId.contains(filter, ignoreCase = true) ||
                it.friendlyName.contains(filter, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF101723),
        title = { Text(title, color = Color.White, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text("검색 (예: ev6, ax57, temp)", color = Color(0xFF64748B)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = Color(0xFF64748B)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0x26FFFFFF)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                    items(shown, key = { it.entityId }) { entity ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(entity.entityId) }
                                .padding(vertical = 8.dp, horizontal = 4.dp)
                        ) {
                            Text(
                                text = entity.friendlyName,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${entity.entityId}  [${entity.state}${if (entity.unit.isNotBlank()) " ${entity.unit}" else ""}]",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        HorizontalDivider(color = Color(0x12FFFFFF))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기", color = Color(0xFF38BDF8))
            }
        }
    )
}
