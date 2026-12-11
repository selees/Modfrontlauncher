package com.tossfront.launcher.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay

private val NightTop = Color(0xFF04060A)
private val NightBottom = Color(0xFF020306)
private val ClockColor = Color(0xFFC5CED8)
private val DateColor = Color(0xFF7E8C9C)
private val AlarmAmber = Color(0xFFC6A36A)
private val AlarmText = Color(0xFFC2B49A)
private val Whisper = Color(0xFF5C6B7A)
private val HintColor = Color(0xFF3E4C5A)
private val SettingsTint = Color(0xFF3C4A58)
private val StarColor = Color(0xFFD6E4F0)
private val MoonColor = Color(0xFFD5DEE8)
private val BotBlackFill = Color(0xFF040507)
private val BotGrayRimSleep = Color(0xFF525B68)
private val BotGrayRimWake = Color(0xFF7D8898)
private val BotWhiteEyeSleep = Color(0xFFE6ECF4)
private val BotWhiteEyeWake = Color(0xFFFFFFFF)

private val BreathEasing = CubicBezierEasing(0.37f, 0.0f, 0.63f, 1.0f)

private data class NightStar(
    val x: Float,
    val y: Float,
    val radiusDp: Float,
    val phase: Float,
    val minAlpha: Float,
    val amp: Float,
    val bloom: Boolean
)

private data class SleepBubble(
    val glyph: String,
    val phase: Float,
    val fontSizeSp: Float,
    val baseAlpha: Float,
    val driftX: Float
)

private val Bubbles = listOf(
    SleepBubble(glyph = "Z", phase = 0.00f, fontSizeSp = 26f, baseAlpha = 0.72f, driftX = 0.55f),
    SleepBubble(glyph = "z", phase = 0.34f, fontSizeSp = 18f, baseAlpha = 0.56f, driftX = 0.82f),
    SleepBubble(glyph = "z", phase = 0.66f, fontSizeSp = 13f, baseAlpha = 0.42f, driftX = 1.08f)
)

@Composable
fun SleepModeScreen(
    timeText: String,
    dateText: String,
    nextAlarmText: String,
    roomTempText: String,
    roomHumidityText: String,
    botStyle: String = "BLACK_ORB",
    showStars: Boolean = true,
    showZzz: Boolean = true,
    brightnessScale: Float = 0.75f,
    onWakePeek: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val motion = rememberInfiniteTransition(label = "sleepMode")
    val breath by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3800, easing = BreathEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )
    val drift by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "drift"
    )
    val twinkle by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "twinkle"
    )

    val stars = remember { nightStars() }
    val showAlarm = nextAlarmText.isNotBlank()
    val climateParts = climateParts(roomTempText, roomHumidityText)

    var wakingUp by remember { mutableStateOf(false) }
    val wakeProgress by animateFloatAsState(
        targetValue = if (wakingUp) 1f else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "wakeProgress"
    )
    val screenFade by animateFloatAsState(
        targetValue = if (wakingUp) 0f else 1f,
        animationSpec = tween(durationMillis = 320, delayMillis = 200, easing = LinearEasing),
        label = "wakeScreenFade"
    )
    LaunchedEffect(wakingUp) {
        if (wakingUp) {
            delay(520L)
            onWakePeek()
        }
    }

    val clampedBrightness = brightnessScale.coerceIn(0.25f, 1.0f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NightBottom)
            .graphicsLayer { alpha = screenFade }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = clampedBrightness }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "그록봇 깨우기",
                    onClick = {
                        if (!wakingUp) wakingUp = true
                    }
                )
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(NightTop, Color(0xFF03050A), NightBottom)
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x14242C38), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.08f),
                        radius = size.width * 0.85f
                    ),
                    radius = size.width * 0.85f,
                    center = Offset(size.width * 0.5f, size.height * 0.08f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x10C4B59A), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.94f),
                        radius = size.width * 0.72f
                    ),
                    radius = size.width * 0.72f,
                    center = Offset(size.width * 0.5f, size.height * 0.94f)
                )

                if (showStars) {
                    val moonCenter = Offset(size.width * 0.80f, size.height * 0.09f)
                    val moonR = 13.dp.toPx()
                    drawCircle(
                        color = MoonColor.copy(alpha = 0.06f + 0.03f * breath),
                        radius = moonR * 2.8f,
                        center = moonCenter
                    )
                    drawArc(
                        color = MoonColor.copy(alpha = 0.26f + 0.06f * breath),
                        startAngle = 305f,
                        sweepAngle = 230f,
                        useCenter = false,
                        topLeft = Offset(moonCenter.x - moonR, moonCenter.y - moonR),
                        size = Size(moonR * 2f, moonR * 2f),
                        style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round)
                    )

                    stars.forEach { star ->
                        val wave = sin((twinkle + star.phase) * 2f * PI.toFloat())
                        val alpha = star.minAlpha + (wave * 0.5f + 0.5f) * star.amp
                        val center = Offset(star.x * size.width, star.y * size.height)
                        val radius = star.radiusDp.dp.toPx()
                        if (star.bloom) {
                            drawCircle(
                                color = StarColor.copy(alpha = alpha * 0.28f),
                                radius = radius * 4.2f,
                                center = center
                            )
                        }
                        drawCircle(
                            color = StarColor.copy(alpha = alpha),
                            radius = radius,
                            center = center
                        )
                    }
                }

                drawRect(
                    brush = Brush.radialGradient(
                        0.0f to Color.Transparent,
                        0.68f to Color.Transparent,
                        1.0f to Color(0x99020306),
                        center = Offset(size.width * 0.5f, size.height * 0.42f),
                        radius = size.maxDimension * 0.78f
                    )
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(28.dp))
                Text(
                    text = timeText,
                    color = ClockColor,
                    fontSize = 68.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = (-1.5).sp,
                    lineHeight = 68.sp,
                    textAlign = TextAlign.Center,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = dateText,
                    color = DateColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = 0.6.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (showAlarm) {
                    Spacer(modifier = Modifier.height(14.dp))
                    AlarmPill(text = nextAlarmText)
                }

                Spacer(modifier = Modifier.weight(0.55f))
                if (botStyle != "MINIMAL_CLOCK") {
                    SleepingGrok(
                        breath = breath,
                        drift = drift,
                        wakeProgress = wakeProgress,
                        botStyle = botStyle,
                        showZzz = showZzz
                    )
                }
                Spacer(modifier = Modifier.weight(0.85f))

                if (climateParts.isNotEmpty()) {
                    Text(
                        text = climateParts.joinToString(separator = "   ·   "),
                        color = Whisper,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 0.3.sp,
                        textAlign = TextAlign.Center,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                Text(
                    text = if (wakingUp) "일어나는 중..." else "화면을 터치하면 깨어나 대시보드로 돌아갑니다",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 44.dp, bottom = 12.dp),
                    color = if (wakingUp) MoonColor else HintColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    lineHeight = 15.sp
                )
            }
        }

        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 4.dp, bottom = 2.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "설정",
                tint = SettingsTint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun AlarmPill(text: String) {
    Row(
        modifier = Modifier
            .widthIn(max = 300.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF10161E))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Alarm,
            contentDescription = null,
            tint = AlarmAmber.copy(alpha = 0.8f),
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            color = AlarmText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
private fun SleepingGrok(
    breath: Float,
    drift: Float,
    wakeProgress: Float,
    botStyle: String = "BLACK_ORB",
    showZzz: Boolean = true
) {
    val hop = sin(wakeProgress * PI.toFloat())
    val asleep = 1f - wakeProgress
    Box(
        modifier = Modifier
            .size(300.dp)
            .semantics { contentDescription = "잠든 그록" }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension * 0.33f
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val shadowRx = radius * 0.78f
            val shadowRy = radius * 0.11f
            val shadowCy = cy + radius * 0.97f
            val contact = (
                0.30f + 0.10f * (1f - breath) * asleep - 0.12f * hop
                ).coerceIn(0.10f, 0.46f)
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = contact), Color.Transparent),
                    center = Offset(cx, shadowCy),
                    radius = shadowRx
                ),
                topLeft = Offset(cx - shadowRx, shadowCy - shadowRy),
                size = Size(shadowRx * 2f, shadowRy * 2f)
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = (
                        (0.5f - breath) * 8f * asleep - 6.5f * hop - 2.5f * wakeProgress
                        ).dp.toPx()
                    val breathe = (breath - 0.5f) * 0.036f
                    val squash = (0.5f - breath) * 0.028f * asleep
                    val perk = 1f + 0.018f * wakeProgress + 0.032f * hop
                    scaleX = (1f + breathe + squash) * perk
                    scaleY = (1f + breathe - squash) * perk
                    rotationZ = (-1.8f + (breath - 0.5f) * 1.4f) * asleep
                }
        ) {
            val radius = size.minDimension * 0.34f
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val isPearl = botStyle == "PEARL_ORB"

            if (isPearl) {
                val highlight = Offset(center.x - radius * 0.34f, center.y - radius * 0.40f)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to Color(0xFFCFD6E0),
                        0.36f to Color(0xFF9AA4B4),
                        0.72f to Color(0xFF4E5766),
                        1.00f to Color(0xFF2A313D),
                        center = highlight,
                        radius = radius * 1.62f
                    ),
                    radius = radius,
                    center = center
                )
            } else {
                // Pure matte black sphere matching official black Grok Bot icon (29580.png)
                drawCircle(
                    color = BotBlackFill,
                    radius = radius,
                    center = center
                )
                // Clean subtle gray circular rim to separate the black orb from the dark night background
                val rimColor = Color(
                    red = lerp(BotGrayRimSleep.red, BotGrayRimWake.red, wakeProgress),
                    green = lerp(BotGrayRimSleep.green, BotGrayRimWake.green, wakeProgress),
                    blue = lerp(BotGrayRimSleep.blue, BotGrayRimWake.blue, wakeProgress),
                    alpha = lerp(0.85f, 1.0f, wakeProgress)
                )
                drawCircle(
                    color = rimColor,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.2.dp.toPx())
                )
            }

            val eyeColor = if (isPearl) {
                Color(0xFF0B0D12)
            } else {
                Color(
                    red = lerp(BotWhiteEyeSleep.red, BotWhiteEyeWake.red, wakeProgress),
                    green = lerp(BotWhiteEyeSleep.green, BotWhiteEyeWake.green, wakeProgress),
                    blue = lerp(BotWhiteEyeSleep.blue, BotWhiteEyeWake.blue, wakeProgress),
                    alpha = 1f
                )
            }
            // Left (nearer) eye — aligned along natural ~-10° head axis when sleeping,
            // morphing to official -18° tilted capsule when waking
            drawGrokEye(
                center = Offset(center.x + radius * 0.07f, center.y - radius * 0.14f),
                sleepTiltDegrees = -10f,
                wakeTiltDegrees = -18f,
                openWidth = radius * 0.175f,
                openHeight = radius * 0.36f,
                eyeColor = eyeColor,
                wake = wakeProgress
            )
            // Right (farther, foreshortened) eye
            drawGrokEye(
                center = Offset(center.x + radius * 0.57f, center.y - radius * 0.23f),
                sleepTiltDegrees = -12f,
                wakeTiltDegrees = -20f,
                openWidth = radius * 0.13f,
                openHeight = radius * 0.32f,
                eyeColor = eyeColor,
                wake = wakeProgress
            )
        }

        if (showZzz) {
            val bubbleGate = (1f - smoothStep((wakeProgress / 0.70f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = 196.dp, y = 8.dp)
                    .size(width = 88.dp, height = 84.dp)
                    .graphicsLayer {
                        alpha = bubbleGate
                        val settle = 0.94f + 0.06f * bubbleGate
                        scaleX = settle
                        scaleY = settle
                    }
            ) {
                Bubbles.forEach { bubble ->
                    val progress = (drift + bubble.phase) % 1f
                    Text(
                        text = bubble.glyph,
                        color = Color(0xFFD5DEE8),
                        fontSize = bubble.fontSizeSp.sp,
                        fontWeight = FontWeight.Light,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .graphicsLayer {
                                translationX = (4f + bubble.driftX * 26f).dp.toPx() * progress
                                translationY = -(76.dp.toPx() * progress)
                                alpha = bubble.baseAlpha * bubbleFade(progress)
                                val grow = 0.86f + 0.22f * progress
                                scaleX = grow
                                scaleY = grow
                                rotationZ = -10f + 16f * progress
                            }
                    )
                }
            }
        }
    }
}

/**
 * Peacefully closed horizontal curved sleeping eye (︶) morphing smoothly
 * into the official tall tilted white capsule eye on wake.
 * [tiltDegrees] is negative so the top of the capsule leans left like the official icon.
 */
private fun DrawScope.drawGrokEye(
    center: Offset,
    sleepTiltDegrees: Float,
    wakeTiltDegrees: Float,
    openWidth: Float,
    openHeight: Float,
    eyeColor: Color,
    wake: Float
) {
    val tiltDegrees = lerp(sleepTiltDegrees, wakeTiltDegrees, smoothStep(wake))
    rotate(degrees = tiltDegrees, pivot = center) {
        val strokeThickness = (openWidth * 0.30f).coerceAtLeast(3.2f)
        if (wake < 0.32f) {
            // Closed sleeping state: calm shallow downward-curved eyelid arc (︶)
            val t = (wake / 0.32f).coerceIn(0f, 1f)
            val arcWidth = lerp(openWidth * 1.42f, openWidth, t)
            val sag = lerp(openWidth * 0.34f, 0f, t)
            val thickness = lerp(strokeThickness, openWidth * 0.52f, t)
            val halfW = (arcWidth - thickness).coerceAtLeast(1f) * 0.5f
            val path = Path().apply {
                moveTo(center.x - halfW, center.y - sag * 0.25f)
                quadraticTo(
                    center.x,
                    center.y + sag * 0.95f,
                    center.x + halfW,
                    center.y - sag * 0.25f
                )
            }
            drawPath(
                path = path,
                color = eyeColor,
                style = Stroke(width = thickness, cap = StrokeCap.Round)
            )
        } else {
            // Opening state: white rounded pill expanding smoothly to the official tall capsule
            val t = smoothStep(((wake - 0.32f) / 0.68f).coerceIn(0f, 1f))
            val curHeight = lerp(openWidth * 0.52f, openHeight, t)
            val curWidth = openWidth
            val corner = (minOf(curWidth, curHeight) * 0.5f)
            drawRoundRect(
                color = eyeColor,
                topLeft = Offset(center.x - curWidth * 0.5f, center.y - curHeight * 0.5f),
                size = Size(curWidth, curHeight),
                cornerRadius = CornerRadius(corner, corner)
            )
        }
    }
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float {
    return start + (stop - start) * fraction
}

private fun smoothStep(fraction: Float): Float {
    val t = fraction.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun bubbleFade(progress: Float): Float {
    val fadeIn = (progress / 0.16f).coerceIn(0f, 1f)
    val fadeOut = ((1f - progress) / 0.36f).coerceIn(0f, 1f)
    return fadeIn * fadeOut
}

private fun climateParts(roomTempText: String, roomHumidityText: String): List<String> {
    if (roomTempText == "--" && roomHumidityText == "--") return emptyList()
    return buildList {
        if (roomTempText != "--" && roomTempText.isNotBlank()) {
            add(if (roomTempText.contains("°")) roomTempText else "${roomTempText}°C")
        }
        if (roomHumidityText != "--" && roomHumidityText.isNotBlank()) {
            add(if (roomHumidityText.contains("%")) roomHumidityText else "${roomHumidityText}%")
        }
    }
}

private fun nightStars(): List<NightStar> {
    val random = Random(7)
    return List(34) { index ->
        NightStar(
            x = 0.06f + random.nextFloat() * 0.88f,
            y = 0.025f + random.nextFloat() * 0.40f,
            radiusDp = if (index % 9 == 0) 1.55f else 0.45f + random.nextFloat() * 0.85f,
            phase = random.nextFloat(),
            minAlpha = 0.04f + random.nextFloat() * 0.06f,
            amp = 0.08f + random.nextFloat() * 0.20f,
            bloom = index % 9 == 0
        )
    }
}
