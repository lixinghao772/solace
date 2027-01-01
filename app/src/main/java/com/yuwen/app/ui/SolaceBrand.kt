@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package com.yuwen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.R
import kotlinx.coroutines.launch

val SolaceBlue = Color(0xFF6E93C8)

val SolaceFontMedium = FontFamily(
    Font(resId = R.font.outfit_wght, weight = FontWeight.Medium, style = FontStyle.Normal, loadingStrategy = FontLoadingStrategy.Blocking, variationSettings = FontVariation.Settings(FontVariation.weight(540)))
)
val SolaceFontBold = FontFamily(
    Font(resId = R.font.outfit_wght, weight = FontWeight.Bold, style = FontStyle.Normal, loadingStrategy = FontLoadingStrategy.Blocking, variationSettings = FontVariation.Settings(FontVariation.weight(720)))
)

private const val SplashDurationMs = 2300L

private fun clamp01(v: Float) = v.coerceIn(0f, 1f)
private fun easeOutQuint(u: Float): Float { val x = 1f - clamp01(u); return 1f - x * x * x * x * x }
private fun easeOutSoftBack(u: Float): Float {
    val t = clamp01(u); val c1 = 1.35f; val c3 = c1 + 1f; val x = t - 1f
    return 1f + c3 * x * x * x + c1 * x * x
}

/** 统一把自定义圆点放在文字基线上（Row Bottom 距基线约 0.258 倍字号，故向上平移补偿）。 */
private fun dotBaselineOffset(fontSize: TextUnit): Dp = (-fontSize.value * 0.258f).dp

@Composable
fun SolaceWordmark(
    fontSize: TextUnit,
    ink: Color,
    modifier: Modifier = Modifier,
    dotColor: Color = SolaceBlue
) {
    val base = -2.0f
    Row(modifier = modifier.offset(x = (-3f * base / 2f).dp), verticalAlignment = Alignment.Bottom) {
        listOf("s", "o", "l", "a", "c", "e").forEachIndexed { i, ch ->
            Text(
                text = ch, color = ink, fontSize = fontSize,
                fontFamily = SolaceFontMedium, fontWeight = FontWeight.Medium,
                lineHeight = fontSize, maxLines = 1,
                modifier = Modifier.offset(x = (i * base).dp)
            )
        }
        val d = (fontSize.value * 0.19f).dp
        Box(
            modifier = Modifier
                .offset(x = (6 * base).dp + 2.dp)
                .size(d)
                .graphicsLayer { translationY = dotBaselineOffset(fontSize).toPx() }
                .background(dotColor, CircleShape)
        )
    }
}

@Composable
fun SolaceSplashOverlay(
    modifier: Modifier = Modifier,
    fixedProgress: Float? = null,
    onFinished: () -> Unit
) {
    val progress = remember { Animatable(0f) }
    val finished = remember { androidx.compose.runtime.mutableStateOf(false) }
    fun finishOnce() {
        if (!finished.value) { finished.value = true; onFinished() }
    }

    LaunchedEffect(fixedProgress) {
        if (fixedProgress != null) {
            progress.snapTo(fixedProgress.coerceIn(0f, 1f))
        } else {
            kotlinx.coroutines.coroutineScope {
                launch { kotlinx.coroutines.delay(SplashDurationMs + 1600L); finishOnce() }
                launch {
                    progress.animateTo(1f, tween(durationMillis = SplashDurationMs.toInt(), easing = LinearEasing))
                    finishOnce()
                }
            }
        }
    }

    BackHandler(enabled = fixedProgress == null) { finishOnce() }

    val p = fixedProgress ?: progress.value
    val ink = Color(0xFF141821)
    val exitT = easeOutQuint((p - 0.80f) / 0.20f)
    val overlayAlpha = 1f - exitT

    Box(
        modifier = modifier.fillMaxSize().background(Color.White.copy(alpha = overlayAlpha)),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.graphicsLayer {
                alpha = overlayAlpha
                translationY = (-8f * exitT).dp.toPx()
            }
        ) {
            listOf("s", "o", "l", "a", "c", "e").forEachIndexed { i, ch ->
                val start = 0.015f + i * 0.020f
                val u = (p - start) / 0.19f
                val e = easeOutQuint(u)
                val alpha = clamp01(u / 0.45f)
                val ty = (24.dp * (1f - e))
                Text(
                    text = ch, color = ink, fontSize = 64.sp,
                    fontFamily = SolaceFontMedium, fontWeight = FontWeight.Medium,
                    lineHeight = 64.sp, maxLines = 1,
                    modifier = Modifier
                        .offset(x = (-i * 2.2f + (1f - e) * (i - 2.5f) * 2.0f).dp)
                        .graphicsLayer { this.alpha = alpha; translationY = ty.toPx() }
                )
            }

            val dotU = (p - 0.20f) / 0.13f
            val dotScale = easeOutSoftBack(dotU).coerceAtLeast(0.001f)
            val dotAlpha = clamp01((p - 0.20f) / 0.03f)
            Box(
                modifier = Modifier
                    .offset(x = (-6 * 2.2f).dp)
                    .size(13.dp)
                    .graphicsLayer {
                        alpha = dotAlpha
                        scaleX = dotScale; scaleY = dotScale
                        translationY = dotBaselineOffset(64.sp).toPx()
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                    }
                    .background(SolaceBlue, CircleShape)
            )
        }
    }
}

@Composable
fun SplashPreviewScreen(onBack: () -> Unit) {
    var fixed by remember { androidx.compose.runtime.mutableStateOf<Float?>(null) }
    var runKey by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    Box(modifier = Modifier.fillMaxSize().background(Color.White)) {
        androidx.compose.runtime.key(runKey) {
            SolaceSplashOverlay(fixedProgress = fixed, onFinished = {})
        }
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SolidButton("重播完整动画", onClick = { fixed = null; runKey++ }, small = true)
            SolidButton("看蓝点定稿", onClick = { fixed = 0.50f }, small = true, accent = false)
            SolidButton("返回", onClick = onBack, small = true, accent = false)
        }
    }
}
