package com.yuwen.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import com.yuwen.app.data.AppSettings
import kotlin.math.max
import kotlin.math.min

data class ChatBgPreset(
    val name: String,
    val lightBase: Long,
    val darkBase: Long,
    val lightBlobs: List<Long>,
    val darkBlobs: List<Long>
)

val CHAT_BG_PRESETS = listOf(
    ChatBgPreset("跟随全局", 0xFFFFFFFF, 0xFF000000, emptyList(), emptyList()),
    ChatBgPreset("纯白", 0xFFFFFFFF, 0xFF000000, emptyList(), emptyList()),
    ChatBgPreset("浅灰", 0xFFF2F3F5, 0xFF0B0B0D, emptyList(), emptyList()),
    ChatBgPreset("浅蓝灰", 0xFFEEF3FA, 0xFF0A111C, emptyList(), emptyList()),
    ChatBgPreset("纯黑", 0xFF000000, 0xFF000000, emptyList(), emptyList()),
    ChatBgPreset("自定义图片", 0xFFFFFFFF, 0xFF000000, emptyList(), emptyList())
)

@Composable
fun rememberFileImage(path: String): ImageBitmap? {
    return remember(path) {
        if (path.isBlank()) null
        else runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
        }.getOrNull()
    }
}

private data class Blob(val x: Float, val y: Float, val r: Float, val color: Color)

/** 全局柔光底纹（画进 bgBackdrop 供全页玻璃采样）。低饱和、高明度，保持 Ins 浅灰白基调。 */
@Composable
fun AmbientBackground(settings: AppSettings, p: YuwenPalette, modifier: Modifier = Modifier) {
    val img = rememberFileImage(if (settings.ambientStyle == 3) settings.ambientImagePath else "")
    Canvas(modifier = modifier.fillMaxSize()) {
        val base = if (p.isDark) Color(0xFF000000) else Color(0xFFFFFFFF)
        drawRect(base)
        if (settings.ambientStyle == 0) return@Canvas
        if (img != null) {
            val scale = max(size.width / img.width, size.height / img.height)
            val w = img.width * scale; val h = img.height * scale
            val dst = androidx.compose.ui.unit.IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt())
            drawImage(img, dstSize = androidx.compose.ui.unit.IntSize(w.toInt(), h.toInt()), dstOffset = dst)
            drawRect(if (p.isDark) Color.Black.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.30f))
            return@Canvas
        }
        val palettes: List<List<Long>> = when (settings.ambientStyle) {
            1 -> listOf(
                listOf(0xFFF6DFD0, 0xFFEDE3F6, 0xFFF9EFE0, 0xFFE9D7CF),
                listOf(0xFF2E211C, 0xFF26202E, 0xFF302822, 0xFF261C20)
            )
            2 -> listOf(
                listOf(0xFFD9E9FA, 0xFFE0F0F2, 0xFFDDE3FA, 0xFFEAF4FA),
                listOf(0xFF162636, 0xFF153033, 0xFF1C2440, 0xFF172C3A)
            )
            else -> listOf(
                listOf(0xFFE1ECFA, 0xFFF8EADF, 0xFFE4F1EB, 0xFFF2E5EC),
                listOf(0xFF1B2738, 0xFF2E241E, 0xFF1A2D28, 0xFF2B1F2B)
            )
        }
        val modeColors: List<Long> = palettes[if (p.isDark) 1 else 0]
        val blobs = modeColors.mapIndexed { i, c: Long ->
            val pos = when (i) {
                0 -> Offset(size.width * 0.18f, size.height * 0.16f)
                1 -> Offset(size.width * 0.92f, size.height * 0.34f)
                2 -> Offset(size.width * 0.12f, size.height * 0.74f)
                else -> Offset(size.width * 0.86f, size.height * 0.90f)
            }
            val r = size.minDimension * if (i % 2 == 0) 0.82f else 0.68f
            Blob(pos.x, pos.y, r, Color(c.toInt()))
        }
        for (b in blobs) {
            drawCircle(
                brush = Brush.radialGradient(listOf(b.color, b.color.copy(alpha = 0f)), center = Offset(b.x, b.y), radius = b.r),
                radius = b.r,
                center = Offset(b.x, b.y)
            )
        }
    }
}

/** 聊天页背景（画进 chatBgBackdrop 供聊天气泡、输入条采样）。 */
@Composable
fun ChatBackgroundDialog(
    s: AppSettings,
    onPickPreset: (Int) -> Unit,
    onPickImage: (String) -> Unit,
    onOverlayChange: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalPalette.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            val path = com.yuwen.app.data.SettingsRepo.importBackgroundImageToPrivate(ctx, uri, "chatbg")
            if (path != null) onPickImage(path)
            else com.yuwen.app.data.SettingsRepo.toastMessage.value = "图片读取失败"
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text("聊天背景", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                CHAT_BG_PRESETS.chunked(3).forEach { chunk ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        chunk.forEachIndexed { col, cp ->
                            val i = CHAT_BG_PRESETS.indexOf(cp)
                            val sel = s.chatBgPreset == i
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).clickableNoIndication { onPickPreset(i) }) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(if (i == 0) Color(0xFFFFFFFF) else Color(cp.lightBase.toInt()))
                                        .then(if (sel) Modifier.border(2.dp, p.ink, androidx.compose.foundation.shape.CircleShape) else Modifier.border(1.dp, p.hairline, androidx.compose.foundation.shape.CircleShape)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (sel) Text("✓", color = p.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(cp.name, fontSize = 10.sp, color = if (sel) p.ink else p.sub, maxLines = 1)
                            }
                        }
                        repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                SolidButton(
                    text = if (s.chatBgPreset == 5) "已用相册图片 · 重新选择" else "从相册选择聊天背景",
                    onClick = { picker.launch("image/*") }, accent = false, small = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                GlassSlider("背景遮罩", s.chatBgOverlay, 0f..0.6f, onOverlayChange, "${(s.chatBgOverlay * 100).toInt()}%")
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("完成", color = p.ink) } }
    )
}

@Composable
private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    return this.clickable(interactionSource = interaction, indication = null, onClick = onClick)
}

@Composable
fun ChatBackground(settings: AppSettings, p: YuwenPalette) {
    val preset = CHAT_BG_PRESETS.getOrElse(settings.chatBgPreset.coerceIn(0, CHAT_BG_PRESETS.lastIndex)) { CHAT_BG_PRESETS[0] }
    val img = rememberFileImage(if (settings.chatBgPreset == 5) settings.chatBgImagePath else "")
    if (preset.name == "跟随全局" && img == null && settings.ambientStyle == 0) {
        Box(modifier = Modifier.fillMaxSize().background(if (p.isDark) Color(0xFF000000) else Color(0xFFFFFFFF)))
        return
    }
    if (preset.name == "跟随全局" && img == null) {
        AmbientBackground(settings = settings, p = p)
        return
    }
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseHex = if (p.isDark) preset.darkBase else preset.lightBase
            drawRect(Color(baseHex.toInt()))
            if (img != null) {
                val scale = max(size.width / img.width, size.height / img.height)
                val w = (img.width * scale).toInt(); val h = (img.height * scale).toInt()
                drawImage(img, dstOffset = androidx.compose.ui.unit.IntOffset(((size.width - w) / 2f).toInt(), ((size.height - h) / 2f).toInt()), dstSize = androidx.compose.ui.unit.IntSize(w, h))
                drawRect(if (p.isDark) Color.Black.copy(alpha = (0.30f + settings.chatBgOverlay).coerceIn(0f, 0.85f)) else Color.White.copy(alpha = settings.chatBgOverlay.coerceIn(0f, 0.85f)))
                return@Canvas
            }
            if (settings.chatBgOverlay > 0.01f) {
                drawRect((if (p.isDark) Color.Black else Color.White).copy(alpha = settings.chatBgOverlay.coerceIn(0f, 0.6f)))
            }
        }
    }
}

