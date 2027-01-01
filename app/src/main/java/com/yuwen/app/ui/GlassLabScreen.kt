package com.yuwen.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.yuwen.app.data.SettingsRepo

@Composable
fun GlassLabScreen(onBack: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val s = SettingsRepo.settings.value
    val ctx = LocalContext.current
    val previewBackdrop = rememberLayerBackdrop()

    ScreenScaffold(title = "液态玻璃", onBack = onBack) {
        // 外观深浅色分段器
        GlassSurface {
            val seg = when {
                s.followSystemTheme -> 2
                s.themeIndex == 1 || s.themeIndex == 3 -> 1
                else -> 0
            }
            YuwenSegmented(
                listOf("浅色", "深色", "跟随系统"), seg,
                onSelect = { i ->
                    SettingsRepo.updateSettings {
                        when (i) {
                            0 -> it.copy(followSystemTheme = false, themeIndex = 0)
                            1 -> it.copy(followSystemTheme = false, themeIndex = 1)
                            else -> it.copy(followSystemTheme = true)
                        }
                    }
                }
            )
        }

        SectionHeader("", "实时预览")
        Box(
            modifier = Modifier.fillMaxWidth().height(248.dp).clip(RoundedCornerShape(28.dp)).border(1.dp, p.hairline, RoundedCornerShape(28.dp))
        ) {
            val transition = rememberInfiniteTransition(label = "glassLabBg")
            val t by transition.animateFloat(0f, 6.28318f, infiniteRepeatable(tween(6500, easing = LinearEasing)), label = "t")
            val previewShapes = listOf(
                Triple(Color(0xFF6AA8FF), 0.22f, 0.32f),
                Triple(Color(0xFFFF9E7D), 0.74f, 0.38f),
                Triple(Color(0xFF5FD6B3), 0.45f, 0.74f),
                Triple(Color(0xFFFFD166), 0.20f, 0.82f),
                Triple(Color(0xFFD59BFF), 0.85f, 0.82f)
            )
            Box(modifier = Modifier.fillMaxSize().layerBackdrop(previewBackdrop)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(if (p.isDark) Color(0xFF111114) else Color(0xFFEFF2F6))
                    val w = size.width; val h = size.height
                    previewShapes.forEachIndexed { i, (c, px, py) ->
                        val ox = kotlin.math.sin(t + i * 1.4f) * 46.dp.toPx()
                        val oy = kotlin.math.cos(t * 0.8f + i) * 20.dp.toPx()
                        val center = Offset(w * px + ox, h * py + oy)
                        drawCircle(
                            brush = Brush.radialGradient(listOf(c, c.copy(alpha = 0.15f)), center = center, radius = 120.dp.toPx()),
                            radius = 120.dp.toPx(), center = center
                        )
                    }
                    for (line in 0 until 5) {
                        val lx = ((t * 40 + line * 150) % (w + 200)) - 100f
                        drawRoundRect(
                            color = (if (p.isDark) Color.White else Color.Black).copy(alpha = 0.12f),
                            topLeft = Offset(lx, 30.dp.toPx() + line * 38.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(130.dp.toPx(), 10.dp.toPx()),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx())
                        )
                    }
                }
                Text(
                    "Glass", fontSize = 42.sp, fontWeight = FontWeight.Bold,
                    color = (if (p.isDark) Color.White else Color(0xFF111114)).copy(alpha = 0.82f),
                    modifier = Modifier.offset(x = (28 + 60 * kotlin.math.sin(t)).dp, y = 18.dp)
                )
            }

            // 预览玻璃组件：卡片 + 圆钮 + 迷你 Dock
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassSurface(
                    backdropOverride = previewBackdrop,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(24.dp),
                    tintAlphaOverride = 0.14f,
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Column {
                        Text("液态玻璃", fontSize = 12.sp, color = p.sub, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(3.dp))
                        Text("折射与柔光实时生效", fontSize = 14.sp, color = p.ink, fontWeight = FontWeight.SemiBold)
                    }
                }
                GlassSurface(backdropOverride = previewBackdrop, shape = CircleShape, tintAlphaOverride = 0.12f, contentPadding = PaddingValues(15.dp)) {
                    Text("Aa", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.ink)
                }
            }
        }

        SectionHeader("", "风格预设")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                Triple("纯固态卡", 0f, 0f),
                Triple("薄雾玻璃", 0.50f, 14f),
                Triple("液态玻璃", 0.88f, 24f),
                Triple("水滴通透", 1.00f, 32f)
            ).forEach { (label, strength, ref) ->
                val sel = kotlin.math.abs(s.glassStrength - strength) < 0.06f
                GlassSurface(
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    onClick = {
                        SettingsRepo.updateSettings {
                            it.copy(
                                glassStrength = strength, glassRefraction = ref,
                                glassBlur = if (strength == 0f) 0f else 10f,
                                glassTintAlpha = if (strength == 0f) 0.5f else 0.16f,
                                glassChromatic = strength > 0f, glassDepth = strength > 0f
                            )
                        }
                    },
                    contentAlignment = Alignment.Center,
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Text(
                        label, fontSize = 12.5.sp, maxLines = 1, textAlign = TextAlign.Center,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        color = if (sel) p.ink else p.sub
                    )
                }
            }
        }

        SectionHeader("", "精细调节")
        GlassSurface {
            Column {
                GlassSlider("玻璃强度", s.glassStrength, 0f..1f, { v -> SettingsRepo.updateSettings { it.copy(glassStrength = v) } }, "${(s.glassStrength * 100).toInt()}%")
                GlassSlider("背景模糊", s.glassBlur, 4f..40f, { v -> SettingsRepo.updateSettings { it.copy(glassBlur = v) } }, "${s.glassBlur.toInt()} dp")
                GlassSlider("边缘折射", s.glassRefraction, 0f..40f, { v -> SettingsRepo.updateSettings { it.copy(glassRefraction = v) } }, "${s.glassRefraction.toInt()} dp")
                GlassSlider("底色浓度", s.glassTintAlpha, 0.05f..0.85f, { v -> SettingsRepo.updateSettings { it.copy(glassTintAlpha = v) } }, "${(s.glassTintAlpha * 100).toInt()}%")
                GlassSlider("圆角大小", s.glassCorner, 10f..36f, { v -> SettingsRepo.updateSettings { it.copy(glassCorner = v) } }, "${s.glassCorner.toInt()} dp")
            }
        }
        GlassSurface {
            Column {
                ToggleRow("边缘色散", "玻璃边缘轻微彩虹色折射", s.glassChromatic) { v -> SettingsRepo.updateSettings { it.copy(glassChromatic = v) } }
                HorizontalDivider(color = p.hairline.copy(alpha = 0.6f))
                ToggleRow("立体折射", "中心平、四周边缘弯折", s.glassDepth) { v -> SettingsRepo.updateSettings { it.copy(glassDepth = v) } }
            }
        }

        SectionHeader("", "背景", "默认纯色背景；悬浮玻璃压过文字与卡片时折射最强")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val styles = listOf("纯色背景", "低饱和暖雾", "清透蓝灰", "相册壁纸")
            styles.chunked(2).forEachIndexed { rowIdx, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    pair.forEachIndexed { colIdx, name ->
                        val idx = rowIdx * 2 + colIdx
                        val sel = s.ambientStyle == idx
                        GlassSurface(
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                            onClick = { SettingsRepo.updateSettings { it.copy(ambientStyle = idx) } },
                            tintAlphaOverride = if (sel) 0.42f else null,
                            contentAlignment = Alignment.Center,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(name, fontSize = 13.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, color = if (sel) p.ink else p.sub)
                        }
                    }
                }
            }
        }
        if (s.ambientStyle == 3) {
            val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                if (uri != null) {
                    val path = SettingsRepo.importBackgroundImageToPrivate(ctx, uri, "ambient")
                    if (path != null) SettingsRepo.updateSettings { it.copy(ambientStyle = 3, ambientImagePath = path) }
                    else SettingsRepo.toastMessage.value = "图片读取失败"
                }
            }
            SolidButton("从相册选择底图", onClick = { bgPicker.launch("image/*") }, accent = false, small = true, modifier = Modifier.fillMaxWidth())
            Text("全局底图建议选颜色柔和的照片，聊天背景可在聊天右上角「聊天背景」单独设置。", fontSize = 11.5.sp, color = p.sub)
        }

        SectionHeader("", "主题色")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PALETTES.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    pair.forEach { pal ->
                        val index = PALETTES.indexOf(pal)
                        val sel = !s.followSystemTheme && s.themeIndex == index
                        GlassSurface(
                            modifier = Modifier.weight(1f).height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            onClick = { SettingsRepo.updateSettings { it.copy(themeIndex = index, followSystemTheme = false) } },
                            tintAlphaOverride = if (sel) 0.4f else null,
                            contentAlignment = Alignment.Center,
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                Box(modifier = Modifier.size(16.dp).background(pal.canvas, CircleShape).border(1.dp, pal.hairline, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text(pal.name, fontSize = 12.5.sp, color = p.ink, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GlassSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, valueLabel: String) {
    val p = LocalPalette.current
    val thumbR = with(LocalDensity.current) { 9.dp.toPx() }
    val borderPx = with(LocalDensity.current) { 0.8.dp.toPx() }
    val hairline = p.hairline
    val ink = p.ink
    val sub = p.sub
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 13.5.sp, color = ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                valueLabel,
                fontSize = 12.5.sp, color = sub, fontFamily = YuwenType.Mono,
                textAlign = TextAlign.End, maxLines = 1,
                modifier = Modifier.width(76.dp)
            )
        }
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(range, thumbR) {
                    fun toValue(x: Float): Float {
                        val usable = (size.width - thumbR * 2).coerceAtLeast(1f)
                        val f = ((x - thumbR) / usable).coerceIn(0f, 1f)
                        return range.start + f * (range.endInclusive - range.start)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        onChange(toValue(down.position.x))
                        down.consume()
                        val id = down.id
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == id } ?: break
                            if (!c.pressed) break
                            onChange(toValue(c.position.x))
                            c.consume()
                        }
                    }
                }
        ) {
            val frac = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxSize()) {
                val cy = size.height / 2
                val leftX = thumbR
                val rightX = size.width - thumbR
                val w = (rightX - leftX).coerceAtLeast(1f)
                drawLine(hairline, Offset(leftX, cy), Offset(rightX, cy), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                drawLine(ink, Offset(leftX, cy), Offset(leftX + w * frac, cy), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                val cx = leftX + w * frac
                drawCircle(Color.White, radius = thumbR, center = Offset(cx, cy))
                drawCircle(Color(0xFF111114).copy(alpha = 0.2f), radius = thumbR, center = Offset(cx, cy), style = Stroke(width = borderPx))
            }
        }
    }
}
