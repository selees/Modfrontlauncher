package com.tossfront.launcher.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.ln
import kotlin.math.roundToInt

data class CameraLightReading(
    val cameraId: String,
    val meanLuma: Double,          // 0.0 .. 255.0 (center-weighted Y plane average)
    val exposureNs: Long?,         // SENSOR_EXPOSURE_TIME in nanoseconds (nullable on legacy HAL)
    val iso: Int?,                 // SENSOR_SENSITIVITY (nullable on legacy HAL)
    val aeState: Int?,             // CONTROL_AE_STATE
    val usedExposureNorm: Boolean, // Whether EV-normalized calculation was used
    val normalizedScore: Double,   // 0.0 (pitch dark) .. 100.0 (bright daylight)
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Periodically samples ambient room brightness via a short Camera2 burst (open -> settle -> read Y luma & AE -> close).
 * Designed for devices without a hardware ambient light sensor (e.g., Toss Front 1.5 / RK3399).
 */
class CameraAmbientLightSensor(private val context: Context) {
    private val sampleMutex = Mutex()

    fun availableCameraIds(): List<String> = runCatching {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        cm.cameraIdList.toList()
    }.getOrDefault(emptyList())

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    suspend fun sampleOnce(preferredCameraId: String = "0"): Result<CameraLightReading> = sampleMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!hasCameraPermission()) {
                return@withContext Result.failure(IllegalStateException("카메라 권한이 필요합니다."))
            }

            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return@withContext Result.failure(IllegalStateException("CameraManager를 찾을 수 없습니다."))

            val cameraIds = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
            if (cameraIds.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("사용 가능한 카메라가 없습니다."))
            }

            val cameraId = if (cameraIds.contains(preferredCameraId)) preferredCameraId else cameraIds.first()
            val captureSize = pickSmallestYuvSize(cm, cameraId)

            val thread = HandlerThread("AmbientLightCam-$cameraId").apply { start() }
            val handler = Handler(thread.looper)

            var cameraDevice: CameraDevice? = null
            var captureSession: CameraCaptureSession? = null
            var imageReader: ImageReader? = null

            try {
                val result = withTimeoutOrNull(4500L) {
                    suspendCancellableCoroutine<Result<CameraLightReading>> { cont ->
                        val finished = AtomicBoolean(false)
                        val frameCount = AtomicInteger(0)
                        val lastLuma = AtomicReference<Double?>(null)
                        val lastExposureNs = AtomicReference<Long?>(null)
                        val lastIso = AtomicReference<Int?>(null)
                        val lastAeState = AtomicReference<Int?>(null)

                        fun finishOnce(r: Result<CameraLightReading>) {
                            if (finished.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(r)
                            }
                        }

                        fun tryEmit(force: Boolean) {
                            val luma = lastLuma.get() ?: return
                            val frames = frameCount.get()
                            val ae = lastAeState.get()
                            val aeSettled = ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                                ae == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                                ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED

                            val ready = force || (frames >= 5 && aeSettled) || frames >= 10
                            if (!ready) return

                            val exp = lastExposureNs.get()
                            val iso = lastIso.get()
                            val reading = buildReading(
                                cameraId = cameraId,
                                meanLuma = luma,
                                exposureNs = exp,
                                iso = iso,
                                aeState = ae
                            )
                            Log.i(
                                TAG,
                                "cam=$cameraId frames=$frames luma=${"%.1f".format(luma)} " +
                                    "expNs=$exp iso=$iso ae=$ae norm=${reading.usedExposureNorm} " +
                                    "score=${"%.1f".format(reading.normalizedScore)}"
                            )
                            finishOnce(Result.success(reading))
                        }

                        val reader = ImageReader.newInstance(
                            captureSize.width,
                            captureSize.height,
                            ImageFormat.YUV_420_888,
                            2
                        )
                        imageReader = reader

                        reader.setOnImageAvailableListener({ r ->
                            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                            try {
                                if (!finished.get()) {
                                    val count = frameCount.incrementAndGet()
                                    if (count >= 2) {
                                        lastLuma.set(computeCenterWeightedLuma(img))
                                        tryEmit(force = false)
                                    }
                                }
                            } finally {
                                runCatching { img.close() }
                            }
                        }, handler)

                        // Safety fallback timeout inside capture loop: emit latest valid frame after 2.2s
                        handler.postDelayed({
                            if (!finished.get()) {
                                if (lastLuma.get() != null) {
                                    tryEmit(force = true)
                                } else {
                                    finishOnce(Result.failure(IllegalStateException("카메라 프레임 수신 시간 초과")))
                                }
                            }
                        }, 2200L)

                        @SuppressLint("MissingPermission")
                        fun open() {
                            cm.openCamera(
                                cameraId,
                                object : CameraDevice.StateCallback() {
                                    override fun onOpened(camera: CameraDevice) {
                                        if (finished.get()) {
                                            runCatching { camera.close() }
                                            return
                                        }
                                        cameraDevice = camera
                                        runCatching {
                                            val surface = reader.surface
                                            @Suppress("DEPRECATION")
                                            camera.createCaptureSession(
                                                listOf(surface),
                                                object : CameraCaptureSession.StateCallback() {
                                                    override fun onConfigured(session: CameraCaptureSession) {
                                                        if (finished.get()) {
                                                            runCatching { session.close() }
                                                            return
                                                        }
                                                        captureSession = session
                                                        runCatching {
                                                            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                                addTarget(surface)
                                                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                                                            }.build()

                                                            session.setRepeatingRequest(
                                                                req,
                                                                object : CameraCaptureSession.CaptureCallback() {
                                                                    override fun onCaptureCompleted(
                                                                        session: CameraCaptureSession,
                                                                        request: CaptureRequest,
                                                                        result: TotalCaptureResult
                                                                    ) {
                                                                        if (finished.get()) return
                                                                        result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let {
                                                                            lastExposureNs.set(it)
                                                                        }
                                                                        result.get(CaptureResult.SENSOR_SENSITIVITY)?.let {
                                                                            lastIso.set(it)
                                                                        }
                                                                        result.get(CaptureResult.CONTROL_AE_STATE)?.let {
                                                                            lastAeState.set(it)
                                                                        }
                                                                        tryEmit(force = false)
                                                                    }
                                                                },
                                                                handler
                                                            )
                                                        }.onFailure { err ->
                                                            finishOnce(Result.failure(err))
                                                        }
                                                    }

                                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                                        finishOnce(Result.failure(IllegalStateException("카메라 세션 구성 실패")))
                                                    }
                                                },
                                                handler
                                            )
                                        }.onFailure { err ->
                                            finishOnce(Result.failure(err))
                                        }
                                    }

                                    override fun onDisconnected(camera: CameraDevice) {
                                        runCatching { camera.close() }
                                        finishOnce(Result.failure(IllegalStateException("카메라 연결 해제됨")))
                                    }

                                    override fun onError(camera: CameraDevice, error: Int) {
                                        runCatching { camera.close() }
                                        finishOnce(Result.failure(IllegalStateException("카메라 오류 (code=$error)")))
                                    }
                                },
                                handler
                            )
                        }

                        runCatching { open() }.onFailure { err -> finishOnce(Result.failure(err)) }
                    }
                }

                result ?: Result.failure(IllegalStateException("카메라 조도 측정 시간 초과"))
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching { captureSession?.stopRepeating() }
                runCatching { captureSession?.close() }
                runCatching { cameraDevice?.close() }
                runCatching { imageReader?.close() }
                runCatching { thread.quitSafely() }
            }
        }
    }

    private fun pickSmallestYuvSize(cm: CameraManager, cameraId: String): Size {
        val fallback = Size(320, 240)
        return runCatching {
            val chars = cm.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return fallback
            val sizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return fallback
            sizes
                .filter { it.width >= 160 && it.height >= 120 }
                .minByOrNull { it.width * it.height }
                ?: sizes.minByOrNull { it.width * it.height }
                ?: fallback
        }.getOrDefault(fallback)
    }

    private fun computeCenterWeightedLuma(image: android.media.Image): Double {
        val plane = image.planes.firstOrNull() ?: return 0.0
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer

        val stepX = (width / 40).coerceAtLeast(1)
        val stepY = (height / 30).coerceAtLeast(1)

        var weightedSum = 0.0
        var totalWeight = 0.0
        val limit = buffer.limit()

        var y = 0
        while (y < height) {
            val inCenterY = y in (height / 4)..(height * 3 / 4)
            val rowOffset = y * rowStride
            var x = 0
            while (x < width) {
                val idx = rowOffset + x * pixelStride
                if (idx in 0 until limit) {
                    val luma = buffer.get(idx).toInt() and 0xFF
                    val inCenterX = x in (width / 4)..(width * 3 / 4)
                    val w = if (inCenterX && inCenterY) 2.0 else 1.0
                    weightedSum += luma * w
                    totalWeight += w
                }
                x += stepX
            }
            y += stepY
        }

        return if (totalWeight > 0.0) weightedSum / totalWeight else 0.0
    }

    private fun buildReading(
        cameraId: String,
        meanLuma: Double,
        exposureNs: Long?,
        iso: Int?,
        aeState: Int?
    ): CameraLightReading {
        val hasValidAe = exposureNs != null && exposureNs > 10_000L && iso != null && iso > 0
        val score = if (hasValidAe) {
            // Exposure-normalized ambient luminance proxy:
            //   evProxy = (luma / 255) / (exposureSec * (iso / 100))
            // Typical range: ~0.01 (pitch dark) .. ~0.3 (very dim) .. ~5 (indoor) .. ~60+ (bright daylight)
            val exposureSec = exposureNs!! / 1_000_000_000.0
            val evProxy = ((meanLuma.coerceAtLeast(0.5)) / 255.0) / (exposureSec * (iso!! / 100.0))
            // Map log10-like range [0.02 .. 40.0] -> [0 .. 100]
            val logMin = ln(0.02)
            val logMax = ln(40.0)
            val raw = ((ln(evProxy.coerceAtLeast(0.005)) - logMin) / (logMax - logMin)) * 100.0
            // Also blend in raw luma floor so pitch-black frames with capped AE still score near 0
            val lumaCap = (meanLuma / 45.0).coerceIn(0.0, 1.0)
            (raw * (0.35 + 0.65 * lumaCap)).coerceIn(0.0, 100.0)
        } else {
            // Fallback for HALs that do not report exposure/ISO:
            // Direct gamma-shaped mapping of Y luma [8 .. 170] -> [0 .. 100]
            val norm = ((meanLuma - 8.0) / (170.0 - 8.0)).coerceIn(0.0, 1.0)
            (norm * 100.0).coerceIn(0.0, 100.0)
        }

        return CameraLightReading(
            cameraId = cameraId,
            meanLuma = meanLuma,
            exposureNs = exposureNs,
            iso = iso,
            aeState = aeState,
            usedExposureNorm = hasValidAe,
            normalizedScore = (score * 10.0).roundToInt() / 10.0
        )
    }

    companion object {
        private const val TAG = "CameraAmbientLight"
    }
}

data class AutoBrightnessTarget(
    val screenBrightness: Float,  // 0.01f (hardware min) .. 1.0f (max)
    val extraDimAlpha: Float,     // 0.0f (none) .. 0.75f (dark scrim over UI)
    val label: String
)

/**
 * Converts ambient light score (0..100) into target hardware backlight + extra-dim scrim.
 * Emphasizes lowering brightness maximally when the room is dark.
 */
object AmbientBrightnessMapper {
    fun map(
        ambientScore: Double,
        sensitivity: Int,        // 0=둔감(덜 어두워짐), 1=보통, 2=민감(빠르게 최소 밝기)
        extraDimEnabled: Boolean,
        maxExtraDimPct: Int      // 0..75
    ): AutoBrightnessTarget {
        // Dark threshold: score at or below which hardware backlight hits minimum (0.01f)
        val darkCutoff = when (sensitivity) {
            0 -> 14.0
            2 -> 32.0
            else -> 22.0
        }
        // Bright ceiling: score at or above which hardware backlight reaches full brightness
        val brightCeiling = when (sensitivity) {
            0 -> 78.0
            2 -> 90.0
            else -> 84.0
        }

        val maxDim = (maxExtraDimPct.coerceIn(0, 75) / 100f)

        return when {
            ambientScore <= darkCutoff -> {
                // Dark room: push hardware backlight to absolute minimum (0.01f)
                // and engage extra-dim scrim progressively as it gets even darker.
                val darknessRatio = ((darkCutoff - ambientScore) / darkCutoff.coerceAtLeast(1.0))
                    .coerceIn(0.0, 1.0)
                    .toFloat()
                val extraDim = if (extraDimEnabled) {
                    // Apply at least 40% of maxDim once below darkCutoff, ramping smoothly to 100% of maxDim in pitch dark
                    maxDim * (0.40f + 0.60f * darknessRatio)
                } else {
                    0f
                }
                AutoBrightnessTarget(
                    screenBrightness = 0.01f,
                    extraDimAlpha = extraDim,
                    label = if (darknessRatio > 0.55f) "매우 어두움 (최소 밝기)" else "어두움 (최소 밝기)"
                )
            }

            ambientScore >= brightCeiling -> {
                AutoBrightnessTarget(
                    screenBrightness = 0.95f,
                    extraDimAlpha = 0f,
                    label = "밝음"
                )
            }

            else -> {
                // Smooth curve from darkCutoff -> brightCeiling (0.01f -> 0.95f)
                val t = ((ambientScore - darkCutoff) / (brightCeiling - darkCutoff)).coerceIn(0.0, 1.0)
                // Gentle ease-in so dimly lit rooms still stay comfortably low
                val curved = t * t * 0.35 + t * 0.65
                val brightness = (0.01 + curved * 0.94).toFloat().coerceIn(0.01f, 0.95f)
                val label = when {
                    t < 0.30 -> "약간 어두움"
                    t < 0.70 -> "보통 실내"
                    else -> "밝은 실내"
                }
                AutoBrightnessTarget(
                    screenBrightness = brightness,
                    extraDimAlpha = 0f,
                    label = label
                )
            }
        }
    }
}
