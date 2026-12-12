package com.tossfront.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tossfront.launcher.data.KioskController
import com.tossfront.launcher.data.RustServerBridge
import com.tossfront.launcher.ui.AlarmRingingOverlay
import com.tossfront.launcher.ui.AppDrawerSheet
import com.tossfront.launcher.ui.DashboardScreen
import com.tossfront.launcher.ui.DashboardViewModel
import com.tossfront.launcher.ui.GrokLoginWebViewOverlay
import com.tossfront.launcher.ui.PrinterDetailOverlay
import com.tossfront.launcher.ui.QrScannerOverlay
import com.tossfront.launcher.ui.SettingsScreen
import com.tossfront.launcher.ui.SleepModeScreen
import com.tossfront.launcher.ui.SpotifyAuthWebViewOverlay
import com.tossfront.launcher.ui.WebDashboardView
import org.json.JSONObject

private enum class LauncherOverlay {
    NONE, APP_DRAWER, SETTINGS, PRINTER_DETAIL
}

private enum class QrScanTarget {
    NONE, HA_TOKEN, GOOGLE_MAPS_KEY, SPOTIFY_CLIENT_ID
}

class MainActivity : ComponentActivity() {
    private val viewModel: DashboardViewModel by viewModels()
    private var pendingCameraGrantAction: (() -> Unit)? = null
    private var temporaryKioskPause = false
    private var qrScannerActive = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
            viewModel.onUserTouchActivity()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun launchExternalSafely(action: () -> Unit) {
        temporaryKioskPause = true
        KioskController.releaseKiosk(this)
        action()
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshAllNow()
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingCameraGrantAction?.invoke()
        } else {
            Toast.makeText(this, "QR 스캔을 위해 카메라 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
        }
        pendingCameraGrantAction = null
    }

    private val pickCarPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.settingsStore.update { it.copy(ev6CustomImageUri = uri.toString()) }
        }
    }

    private fun runWithCameraPermission(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingCameraGrantAction = action
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun applyHaTokenQr(raw: String) {
        val text = raw.trim()
        var parsedUrl: String? = null
        var parsedToken = text

        // 1. JSON format: {"url":"http://...", "token":"eyJ..."}
        if (text.startsWith("{")) {
            runCatching {
                val obj = JSONObject(text)
                val tok = obj.optString("token", "").ifBlank { obj.optString("haToken", "") }
                val u = obj.optString("url", "").ifBlank { obj.optString("haUrl", "") }
                if (tok.isNotBlank()) parsedToken = tok.trim()
                if (u.isNotBlank()) parsedUrl = u.trim()
            }
        } else if (text.contains("|") && text.startsWith("http", ignoreCase = true)) {
            // 2. Pipe format: http://192.168.1.10:8123|eyJ...
            val parts = text.split("|", limit = 2)
            if (parts.size == 2) {
                parsedUrl = parts[0].trim()
                parsedToken = parts[1].trim()
            }
        } else if (text.contains("\n") && text.startsWith("http", ignoreCase = true)) {
            // 3. Two-line format: line1=url, line2=token
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size >= 2) {
                parsedUrl = lines[0]
                parsedToken = lines[1]
            }
        }

        viewModel.settingsStore.update { cfg ->
            cfg.copy(
                haUrl = parsedUrl?.takeIf { it.isNotBlank() } ?: cfg.haUrl,
                haToken = parsedToken
            )
        }
        Toast.makeText(
            this,
            if (parsedUrl != null) "HA 주소와 토큰이 입력되었습니다." else "HA 액세스 토큰이 입력되었습니다.",
            Toast.LENGTH_SHORT
        ).show()
        viewModel.testHomeAssistantAndLoadEntities()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveMode()
        window.decorView.setOnSystemUiVisibilityChangeListener { vis ->
            if ((vis and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0) {
                window.decorView.postDelayed({ enableImmersiveMode() }, 120L)
            }
        }
        handleIncomingIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val cameraState by viewModel.printerCameraState.collectAsState()
            val config by viewModel.settingsStore.config.collectAsState()
            var overlay by remember { mutableStateOf(LauncherOverlay.NONE) }
            var qrTarget by remember { mutableStateOf(QrScanTarget.NONE) }
            var spotifyAuthSession by remember { mutableStateOf<Pair<String, String>?>(null) }
            var showGrokLogin by remember { mutableStateOf(false) }
            var isDeviceOwner by remember { mutableStateOf(KioskController.isDeviceOwner(this@MainActivity)) }

            LaunchedEffect(overlay, uiState.isSleepModeActive, showGrokLogin, qrTarget) {
                enableImmersiveMode()
            }

            LaunchedEffect(config.keepScreenOn) {
                if (config.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(config.kioskLockEnabled, isDeviceOwner) {
                if (isDeviceOwner && config.kioskLockEnabled && !temporaryKioskPause) {
                    KioskController.engageKiosk(this@MainActivity)
                } else if (isDeviceOwner && !config.kioskLockEnabled) {
                    KioskController.releaseKiosk(this@MainActivity)
                }
            }

            // Pause camera ambient sampling while QR scanner holds the camera
            LaunchedEffect(qrTarget) {
                val active = qrTarget != QrScanTarget.NONE
                qrScannerActive = active
                viewModel.setCameraAutoBrightnessPaused(active)
            }

            // Handle navigation actions triggered from the embedded Rust Web Dashboard
            LaunchedEffect(Unit) {
                viewModel.webUiEvents.collect { event ->
                    when (event) {
                        "open_ha" -> {
                            launchExternalSafely {
                                viewModel.appRepository.openHomeAssistantOrBrowser(
                                    viewModel.settingsStore.config.value.haUrl
                                )
                            }
                        }
                        "open_apps" -> {
                            viewModel.refreshInstalledApps()
                            overlay = LauncherOverlay.APP_DRAWER
                        }
                        "open_settings" -> {
                            isDeviceOwner = KioskController.isDeviceOwner(this@MainActivity)
                            viewModel.refreshInstalledCardPacks()
                            overlay = LauncherOverlay.SETTINGS
                        }
                        "open_printer_detail" -> {
                            overlay = LauncherOverlay.PRINTER_DETAIL
                        }
                        "open_grok_login" -> {
                            showGrokLogin = true
                        }
                    }
                }
            }

            // Smoothly apply camera-driven screen brightness to Activity window (override to bright while alarm rings)
            val isAlarmRinging = uiState.ringingAlarmLabel != null
            val autoBrightness = uiState.autoBrightness
            val hasAutoTarget = isAlarmRinging || (config.cameraAutoBrightnessEnabled && autoBrightness.targetBrightness != null)
            val desiredWindowBrightness = when {
                isAlarmRinging -> 0.85f
                else -> autoBrightness.targetBrightness ?: 0.5f
            }
            val animatedBrightness by animateFloatAsState(
                targetValue = desiredWindowBrightness,
                animationSpec = tween(durationMillis = 900),
                label = "windowBrightness"
            )
            LaunchedEffect(hasAutoTarget, animatedBrightness) {
                val lp = window.attributes
                val next = if (hasAutoTarget) {
                    animatedBrightness.coerceIn(0.01f, 1.0f)
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                if (lp.screenBrightness != next) {
                    lp.screenBrightness = next
                    window.attributes = lp
                }
            }

            // Extra-dim dark veil only on main dashboard / sleep mode where user isn't editing settings, scanning QR, or waking to alarm
            val desiredExtraDim = if (
                !isAlarmRinging &&
                config.cameraAutoBrightnessEnabled &&
                overlay != LauncherOverlay.SETTINGS &&
                qrTarget == QrScanTarget.NONE &&
                spotifyAuthSession == null &&
                !showGrokLogin
            ) {
                autoBrightness.extraDimAlpha.coerceIn(0f, 0.75f)
            } else {
                0f
            }
            val animatedExtraDim by animateFloatAsState(
                targetValue = desiredExtraDim,
                animationSpec = tween(durationMillis = 900),
                label = "extraDimOverlay"
            )

            // Default home launcher: Back closes overlays, otherwise stays on Home
            BackHandler(enabled = true) {
                when {
                    showGrokLogin -> showGrokLogin = false
                    spotifyAuthSession != null -> spotifyAuthSession = null
                    qrTarget != QrScanTarget.NONE -> qrTarget = QrScanTarget.NONE
                    overlay != LauncherOverlay.NONE -> overlay = LauncherOverlay.NONE
                }
            }

            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(modifier = Modifier.fillMaxSize()) {
                // Always keep base dashboard mounted so opening Settings / Sleep / Overlays never reloads WebView
                val isDashboardVisible = !showGrokLogin &&
                    spotifyAuthSession == null &&
                    qrTarget == QrScanTarget.NONE &&
                    overlay == LauncherOverlay.NONE &&
                    !uiState.isSleepModeActive
                if (uiState.rustServerRunning) {
                    WebDashboardView(
                        url = "http://127.0.0.1:${RustServerBridge.DEFAULT_PORT}/",
                        visible = isDashboardVisible
                    )
                } else {
                    DashboardScreen(
                        state = uiState,
                        onOpenHa = {
                            launchExternalSafely {
                                viewModel.appRepository.openHomeAssistantOrBrowser(config.haUrl)
                            }
                        },
                        onOpenApps = {
                            viewModel.refreshInstalledApps()
                            overlay = LauncherOverlay.APP_DRAWER
                        },
                        onOpenSettings = {
                            isDeviceOwner = KioskController.isDeviceOwner(this@MainActivity)
                            viewModel.refreshInstalledCardPacks()
                            overlay = LauncherOverlay.SETTINGS
                        },
                        onOpenPrinterDetail = {
                            overlay = LauncherOverlay.PRINTER_DETAIL
                        },
                        onSpotifyAction = { action -> viewModel.controlSpotify(action) },
                        onRefreshWeather = { viewModel.refreshWeatherNow() },
                        onReturnToSleep = { viewModel.returnToSleepNow() }
                    )
                }

                val activeSpotifyAuth = spotifyAuthSession
                if (showGrokLogin) {
                    GrokLoginWebViewOverlay(
                        onSessionCaptured = { cookie ->
                            showGrokLogin = false
                            viewModel.handleGrokLoginCookie(cookie)
                            Toast.makeText(
                                this@MainActivity,
                                "Grok Bot 계정이 연동되었습니다.",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onClose = { showGrokLogin = false }
                    )
                } else if (activeSpotifyAuth != null) {
                    SpotifyAuthWebViewOverlay(
                        authUrl = activeSpotifyAuth.first,
                        redirectUri = activeSpotifyAuth.second,
                        onCallbackUri = { uri ->
                            spotifyAuthSession = null
                            viewModel.handleSpotifyCallback(uri)
                        },
                        onClose = { spotifyAuthSession = null }
                    )
                } else if (qrTarget != QrScanTarget.NONE) {
                    val (qrTitle, qrSubtitle) = when (qrTarget) {
                        QrScanTarget.HA_TOKEN -> "HA 액세스 토큰 QR 스캔" to "토큰 QR 또는 {\"url\":\"...\",\"token\":\"...\"} QR을 비춰주세요"
                        QrScanTarget.GOOGLE_MAPS_KEY -> "Google Maps API Key QR 스캔" to "Google Cloud API Key(AIza...) QR을 비춰주세요"
                        else -> "Spotify Client ID QR 스캔" to "Spotify Developer Client ID QR을 비춰주세요"
                    }
                    QrScannerOverlay(
                        title = qrTitle,
                        subtitle = qrSubtitle,
                        onResult = { scannedText ->
                            val target = qrTarget
                            qrTarget = QrScanTarget.NONE
                            when (target) {
                                QrScanTarget.HA_TOKEN -> applyHaTokenQr(scannedText)
                                QrScanTarget.GOOGLE_MAPS_KEY -> {
                                    viewModel.settingsStore.update { it.copy(googleMapsApiKey = scannedText.trim()) }
                                    Toast.makeText(this@MainActivity, "Google Maps API Key가 입력되었습니다.", Toast.LENGTH_SHORT).show()
                                    viewModel.refreshWeatherNow()
                                }
                                QrScanTarget.SPOTIFY_CLIENT_ID -> {
                                    viewModel.settingsStore.update { it.copy(spotifyClientId = scannedText.trim()) }
                                    Toast.makeText(this@MainActivity, "Spotify Client ID가 입력되었습니다.", Toast.LENGTH_SHORT).show()
                                }
                                QrScanTarget.NONE -> Unit
                            }
                        },
                        onClose = { qrTarget = QrScanTarget.NONE }
                    )
                } else {
                    when (overlay) {
                        LauncherOverlay.NONE -> {
                            if (uiState.isSleepModeActive) {
                                SleepModeScreen(
                                    timeText = uiState.timeText,
                                    dateText = uiState.dateText,
                                    nextAlarmText = if (config.sleepShowAlarm) uiState.nextAlarmText else "",
                                    roomTempText = if (config.sleepShowClimate) uiState.roomTempText else "--",
                                    roomHumidityText = if (config.sleepShowClimate) uiState.roomHumidityText else "--",
                                    botStyle = config.sleepBotStyle,
                                    showStars = config.sleepShowStars,
                                    showZzz = config.sleepShowZzz,
                                    brightnessScale = (config.sleepClockBrightnessPct.coerceIn(25, 100) / 100f),
                                    onWakePeek = { viewModel.wakeFromSleepPeek() },
                                    onOpenSettings = {
                                        isDeviceOwner = KioskController.isDeviceOwner(this@MainActivity)
                                        viewModel.refreshInstalledCardPacks()
                                        overlay = LauncherOverlay.SETTINGS
                                    }
                                )
                            }
                        }

                        LauncherOverlay.PRINTER_DETAIL -> {
                            PrinterDetailOverlay(
                                printer = uiState.printer,
                                cameraState = cameraState,
                                haUrl = config.haUrl,
                                haToken = config.haToken,
                                onFetchCameraFrame = { viewModel.fetchPrinterCameraFrameOnce() },
                                onRefreshCameraNow = { viewModel.refreshPrinterCameraNow() },
                                onSwitchCameraMode = { mode ->
                                    viewModel.settingsStore.update { it.copy(printerCameraMode = mode) }
                                },
                                onToggleLight = { viewModel.togglePrinterLight() },
                                onOpenSettings = {
                                    isDeviceOwner = KioskController.isDeviceOwner(this@MainActivity)
                                    overlay = LauncherOverlay.SETTINGS
                                },
                                onClose = { overlay = LauncherOverlay.NONE }
                            )
                        }

                        LauncherOverlay.APP_DRAWER -> {
                            AppDrawerSheet(
                                apps = uiState.installedApps,
                                onLaunch = { pkg ->
                                    overlay = LauncherOverlay.NONE
                                    launchExternalSafely {
                                        viewModel.appRepository.launchApp(pkg)
                                    }
                                },
                                onAppInfo = { pkg ->
                                    launchExternalSafely {
                                        viewModel.appRepository.openAppInfo(pkg)
                                    }
                                },
                                onClose = { overlay = LauncherOverlay.NONE }
                            )
                        }

                        LauncherOverlay.SETTINGS -> {
                            SettingsScreen(
                                config = config,
                                uiState = uiState,
                                isDeviceOwner = isDeviceOwner,
                                onUpdateConfig = { transform -> viewModel.settingsStore.update(transform) },
                                onToggleKioskLock = { enabled ->
                                    viewModel.settingsStore.update { it.copy(kioskLockEnabled = enabled) }
                                    isDeviceOwner = KioskController.isDeviceOwner(this@MainActivity)
                                    if (enabled && isDeviceOwner) {
                                        temporaryKioskPause = false
                                        KioskController.engageKiosk(this@MainActivity)
                                        window.decorView.postDelayed({ enableImmersiveMode() }, 400L)
                                    } else {
                                        KioskController.releaseKiosk(this@MainActivity)
                                    }
                                },
                                onToggleCameraAutoBrightness = { enabled ->
                                    if (enabled) {
                                        runWithCameraPermission {
                                            viewModel.settingsStore.update { it.copy(cameraAutoBrightnessEnabled = true) }
                                            viewModel.measureAmbientBrightnessNow()
                                        }
                                    } else {
                                        viewModel.settingsStore.update { it.copy(cameraAutoBrightnessEnabled = false) }
                                    }
                                },
                                onMeasureAmbientNow = {
                                    runWithCameraPermission {
                                        viewModel.measureAmbientBrightnessNow()
                                    }
                                },
                                onPreviewSleepMode = {
                                    overlay = LauncherOverlay.NONE
                                    viewModel.returnToSleepNow()
                                },
                                onAddOrUpdateAlarm = { alarm -> viewModel.addOrUpdateAlarm(alarm) },
                                onToggleAlarm = { id, enabled -> viewModel.toggleAlarm(id, enabled) },
                                onDeleteAlarm = { id -> viewModel.deleteAlarm(id) },
                                onTestAlarmRing = {
                                    overlay = LauncherOverlay.NONE
                                    viewModel.triggerAlarmRing("테스트 알람")
                                },
                                onClearDeviceOwner = {
                                    if (KioskController.clearDeviceOwner(this@MainActivity)) {
                                        isDeviceOwner = false
                                        Toast.makeText(this@MainActivity, "Device Owner 권한이 해제되었습니다.", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onTestHa = { viewModel.testHomeAssistantAndLoadEntities() },
                                onSearchRegions = { q -> viewModel.searchKoreaRegions(q) },
                                onRefreshWeather = { viewModel.refreshWeatherNow() },
                                onScanHaTokenQr = {
                                    runWithCameraPermission { qrTarget = QrScanTarget.HA_TOKEN }
                                },
                                onScanGoogleMapsKeyQr = {
                                    runWithCameraPermission { qrTarget = QrScanTarget.GOOGLE_MAPS_KEY }
                                },
                                onScanSpotifyClientIdQr = {
                                    runWithCameraPermission { qrTarget = QrScanTarget.SPOTIFY_CLIENT_ID }
                                },
                                onGrokLogin = { showGrokLogin = true },
                                onGrokLogout = {
                                    viewModel.logoutGrokBot()
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Grok Bot 로그아웃 완료",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onTestGrokBotSfx = { state -> viewModel.playGrokBotSfx(state, isTest = true) },
                                onSpotifyLogin = {
                                    viewModel.prepareSpotifyAuthUrl()?.let { session ->
                                        val browserIntent = Intent(
                                            Intent.ACTION_VIEW,
                                            android.net.Uri.parse(session.first)
                                        ).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        val openedExternal = runCatching {
                                            launchExternalSafely { startActivity(browserIntent) }
                                            true
                                        }.getOrDefault(false)
                                        if (!openedExternal) {
                                            spotifyAuthSession = session
                                        }
                                    }
                                },
                                onSpotifyLogout = { viewModel.logoutSpotify() },
                                onPickEv6Photo = {
                                    launchExternalSafely { pickCarPhotoLauncher.launch(arrayOf("image/*")) }
                                },
                                onResetEv6Photo = {
                                    viewModel.settingsStore.update { it.copy(ev6CustomImageUri = "") }
                                },
                                onRequestLocationPermission = {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                    )
                                },
                                onOpenHomeSettings = {
                                    launchExternalSafely { viewModel.appRepository.openDefaultHomeSettings() }
                                },
                                onOpenAndroidSettings = {
                                    launchExternalSafely { viewModel.appRepository.openAndroidSettings() }
                                },
                                onSaveAndClose = {
                                    viewModel.refreshAllNow()
                                    overlay = LauncherOverlay.NONE
                                }
                            )
                        }
                    }
                }

                // Full-screen Alarm Ringing Overlay (above everything)
                val ringingLabel = uiState.ringingAlarmLabel
                if (ringingLabel != null) {
                    AlarmRingingOverlay(
                        timeText = uiState.timeText,
                        dateText = uiState.dateText,
                        alarmLabel = ringingLabel,
                        onSnooze = { viewModel.snoozeRingingAlarm(5) },
                        onDismiss = { viewModel.dismissRingingAlarm() }
                    )
                }

                // Touch-passthrough extra-dim overlay for ultra-low brightness in dark rooms
                if (animatedExtraDim > 0.005f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = animatedExtraDim))
                    )
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        temporaryKioskPause = false
        viewModel.setCameraAutoBrightnessPaused(qrScannerActive)
        if (KioskController.isDeviceOwner(this) && viewModel.settingsStore.config.value.kioskLockEnabled) {
            KioskController.engageKiosk(this)
        }
        enableImmersiveMode()
        window.decorView.postDelayed({ enableImmersiveMode() }, 400L)
    }

    override fun onPause() {
        viewModel.setCameraAutoBrightnessPaused(true)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveMode()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == AlarmTriggerReceiver.ACTION_TRIGGER_ALARM) {
            val id = intent.getStringExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID)
            val label = intent.getStringExtra(AlarmTriggerReceiver.EXTRA_ALARM_LABEL)
            viewModel.handleAlarmIntent(id, label)
            return
        }
        val data = intent?.data ?: return
        if (data.scheme == "frontlauncher" && data.host == "spotify-callback") {
            viewModel.handleSpotifyCallback(data)
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val decor = window.decorView
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        }
        val controller = WindowInsetsControllerCompat(window, decor)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        decor.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }
}
