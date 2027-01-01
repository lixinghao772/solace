@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package com.yuwen.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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

private const val SplashDurationMs = 1800

private fun clamp01(v: Float) = v.coerceIn(0f, 1f)
private fun easeOutQuint(u: Float): Float { val x = 1f - clamp01(u); return 1f - x * x * x * x * x }
private fun easeOutSoftBack(u: Float): Float {
    val t = clamp01(u); val c1 = 1.2f; val c3 = c1 + 1f; val x = t - 1f
    return 1f + c3 * x * x * x + c1 * x * x
}

@Composable
fun SolaceWordmark(
    fontSize: TextUnit,
    ink: Color,
    modifier: Modifier = Modifier,
    dotColor: Color = SolaceBlue
) {
    val letters = listOf("s", "o", "l", "a", "c", "e")
    val base = -2.0f
    Row(modifier = modifier.offset(x = (-3f * base / 2f).dp), verticalAlignment = Alignment.Bottom) {
        letters.forEachIndexed { i, ch ->
            Text(
                text = ch, color = ink, fontSize = fontSize,
                fontFamily = SolaceFontMedium, fontWeight = FontWeight.Medium,
                lineHeight = fontSize, maxLines = 1,
                modifier = Modifier.offset(x = (i * base).dp)
            )
        }
        // 自定义几何圆点，大小与圆润感可控
        val d = (fontSize.value * 0.19f).dp
        Box(
            modifier = Modifier
                .offset(x = (6 * base).dp + 1.dp)
                .size(d)
                .graphicsLayer { translationY = (-fontSize.value * 0.11f).dp.toPx() }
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
    LaunchedEffect(fixedProgress) {
        if (fixedProgress != null) {
            progress.snapTo(fixedProgress.coerceIn(0f, 1f))
        } else {
            kotlinx.coroutines.coroutineScope {
                // 墙钟兜底：即使掉帧/休眠导致帧时钟暂停也必定收尾
                launch { kotlinx.coroutines.delay(2100); onFinished() }
                launch {
                    kotlinx.coroutines.delay(120)
                    progress.animateTo(1f, tween(durationMillis = SplashDurationMs - 120, easing = LinearEasing))
                    onFinished()
                }
            }
        }
    }

    BackHandler(enabled = fixedProgress == null) { onFinished() }

    val p = fixedProgress ?: progress.value
    val ink = Color(0xFF141821)
    val exitT = easeOutQuint((p - 0.72f) / 0.28f)
    val overlayAlpha = 1f - exitT

    Box(
        modifier = modifier.fillMaxSize().background(Color.White.copy(alpha = overlayAlpha)),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            listOf("s", "o", "l", "a", "c", "e").forEachIndexed { i, ch ->
                val start = 0.04f + i * 0.035f
                val u = (p - start) / 0.30f
                val e = easeOutQuint(u)
                val alpha = clamp01(u / 0.4f)
                val ty = (28.dp * (1f - e)) - (8.dp * exitT)
                Text(
                    text = ch, color = ink, fontSize = 64.sp,
                    fontFamily = SolaceFontMedium, fontWeight = FontWeight.Medium,
                    lineHeight = 64.sp, maxLines = 1,
                    modifier = Modifier
                        .offset(x = (-i * 2.2f + (1f - e) * (i - 2.5f) * 2.6f).dp)
                        .graphicsLayer { this.alpha = alpha; translationY = ty.toPx() }
                )
            }

            // 灰蓝圆点：主词完成后圆润落定
            val dotU = (p - 0.33f) / 0.20f
            val dotScale = easeOutSoftBack(dotU)
            val dotAlpha = clamp01((p - 0.33f) / 0.05f)
            Box(
                modifier = Modifier
                    .offset(x = (-6 * 2.2f - 1f).dp - (8.dp * exitT / 8f))
                    .size(13.dp)
                    .graphicsLayer {
                        alpha = dotAlpha
                        val sc = dotScale.coerceAtLeast(0.001f)
                        scaleX = sc; scaleY = sc
                        translationY = (-64.sp.value * 0.085f - exitT * 8f).dp.toPx()
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                    }
                    .background(SolaceBlue, CircleShape)
            )
        }
    }
}
