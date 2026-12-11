package com.tossfront.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraManager
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
@Composable
fun QrScannerOverlay(
    title: String,
    subtitle: String,
    onResult: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraIds = remember {
        runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            cm.cameraIdList.toList()
        }.getOrDefault(emptyList())
    }

    var cameraIndex by remember { mutableIntStateOf(0) }
    var cameraError by remember { mutableStateOf("") }
    val scanned = remember { AtomicBoolean(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                val providerFuture = ProcessCameraProvider.getInstance(context)
                providerFuture.addListener({
                    runCatching { providerFuture.get().unbindAll() }
                }, ContextCompat.getMainExecutor(context))
            }
            executor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF06090E))
    ) {
        if (cameraIds.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "사용 가능한 카메라를 찾지 못했습니다.",
                    color = Color(0xFFFB923C),
                    fontSize = 16.sp
                )
            }
        } else {
            val selectedId = cameraIds[cameraIndex % cameraIds.size]
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                },
                update = { previewView ->
                    val providerFuture = ProcessCameraProvider.getInstance(context)
                    providerFuture.addListener({
                        runCatching {
                            val provider = providerFuture.get()
                            provider.unbindAll()

                            val selector = CameraSelector.Builder()
                                .addCameraFilter { infos ->
                                    val matched = infos.filter { info ->
                                        runCatching {
                                            Camera2CameraInfo.from(info).cameraId == selectedId
                                        }.getOrDefault(false)
                                    }
                                    matched.ifEmpty { infos.take(1) }
                                }
                                .build()

                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }

                            @Suppress("DEPRECATION")
                            val analysis = ImageAnalysis.Builder()
                                .setTargetResolution(Size(1280, 720))
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()

                            val reader = MultiFormatReader().apply {
                                setHints(
                                    mapOf(
                                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                                        DecodeHintType.TRY_HARDER to true
                                    )
                                )
                            }

                            analysis.setAnalyzer(executor) { imageProxy ->
                                decodeQrFromImage(imageProxy, reader)?.let { text ->
                                    if (scanned.compareAndSet(false, true)) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            onResult(text)
                                        }
                                    }
                                }
                                imageProxy.close()
                            }

                            provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                            cameraError = ""
                        }.onFailure { err ->
                            cameraError = "카메라 $selectedId 열기 실패: ${err.message ?: "오류"}"
                        }
                    }, ContextCompat.getMainExecutor(context))
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Viewfinder guide frame
        Canvas(modifier = Modifier.fillMaxSize()) {
            val boxSize = size.minDimension * 0.62f
            val left = (size.width - boxSize) / 2f
            val top = (size.height - boxSize) / 2f
            drawRoundRect(
                color = Color(0xFF38BDF8),
                topLeft = Offset(left, top),
                size = androidx.compose.ui.geometry.Size(boxSize, boxSize),
                cornerRadius = CornerRadius(24f, 24f),
                style = Stroke(width = 5f)
            )
        }

        // Top header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x9906090E))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = subtitle,
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.5.sp
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "닫기", tint = Color.White)
            }
        }

        // Bottom camera switcher & error notice
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xB306090E))
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (cameraError.isNotBlank()) {
                Text(
                    text = cameraError,
                    color = Color(0xFFFB923C),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            Text(
                text = "QR 코드를 파란 사각형 안에 맞춰 주세요",
                color = Color(0xFFE2E8F0),
                fontSize = 14.sp
            )

            if (cameraIds.size > 1) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { cameraIndex = (cameraIndex + 1) % cameraIds.size },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = null,
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "  카메라 전환 (현재: ${cameraIds[cameraIndex % cameraIds.size]} / 총 ${cameraIds.size}대)",
                        color = Color.White
                    )
                }
            }
        }
    }
}

@SuppressLint("UnsafeOptInUsageError")
private fun decodeQrFromImage(imageProxy: ImageProxy, reader: MultiFormatReader): String? {
    val plane = imageProxy.planes.firstOrNull() ?: return null
    val width = imageProxy.width
    val height = imageProxy.height
    val rowStride = plane.rowStride
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)

    val yuv = if (rowStride == width) {
        data
    } else {
        val compact = ByteArray(width * height)
        for (row in 0 until height) {
            val srcPos = row * rowStride
            val len = minOf(width, data.size - srcPos)
            if (len > 0) System.arraycopy(data, srcPos, compact, row * width, len)
        }
        compact
    }

    val source = PlanarYUVLuminanceSource(yuv, width, height, 0, 0, width, height, false)

    // Try standard polarity first, then inverted (for dark-mode QR codes on screens)
    val normal = runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.getOrNull()
    reader.reset()
    if (!normal.isNullOrBlank()) return normal

    val inverted = runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text
    }.getOrNull()
    reader.reset()
    return inverted
}
