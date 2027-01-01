package com.yuwen.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.watch.ScreenWatchService

/** 由 MainActivity 挂载录屏授权请求入口 */
object WatchBus {
    var onRequestCapture: (() -> Unit)? = null
}

@Composable
fun WatchScreen(onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val chars = SettingsRepo.characters.value
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    LaunchedEffect(Unit) {
        while (true) { overlayOk = Settings.canDrawOverlays(ctx); kotlinx.coroutines.delay(1500) }
    }
    val running by ScreenWatchService.isRunning.collectAsState()
    val status by ScreenWatchService.statusText.collectAsState()
    val comments by ScreenWatchService.comments.collectAsState()

    var charId by remember { mutableStateOf(SettingsRepo.characters.value.firstOrNull()?.id.orEmpty()) }
    var alpha by remember { mutableFloatStateOf(0.55f) }
    var lightText by remember { mutableStateOf(true) }
    var intervalSec by remember { mutableFloatStateOf(20f) }
    var autoScene by remember { mutableStateOf(true) }

    // 把参数写入临时静态持有者，供授权回调启动服务读取
    LaunchedEffect(charId, alpha, lightText, intervalSec, autoScene) {
        WatchParams.charId = charId
        WatchParams.alpha = alpha
        WatchParams.lightText = lightText
        WatchParams.intervalSec = intervalSec.toInt()
        WatchParams.autoScene = autoScene
    }

    ScreenScaffold(title = "一起刷抖音", kicker = "Screen Companion", onBack = onBack) {
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("形态 B：你自己滑，TA 隔着屏幕陪你看", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = p.ink)
                Text("不需要抖音密码，不代滑、不点赞、不碰你抖音账号。开启系统屏幕共享后，TA 在画面换了一条视频或每隔一段时间抽一帧给多模态模型看，用透明悬浮气泡随口说一句。", fontSize = 12.5.sp, color = p.sub, lineHeight = 19.sp)
            }
        }

        SectionHeader("01 · 权限检查", "两个系统开关，缺一不可")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(if (overlayOk) "✓ 悬浮窗权限已开启" else "× 悬浮窗权限未开启", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (overlayOk) p.ink else p.accent)
                        Text("用来把透明气泡画在抖音界面上", fontSize = 11.5.sp, color = p.sub)
                    }
                    if (!overlayOk) SolidButton("去开启", onClick = {
                        try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                        catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    }, small = true)
                }
                Text("第二步「屏幕录制权限」：点下方「开始屏幕共看」时，安卓系统每次都会弹确认框，你点「立即开始 / 允许」即可（系统安全要求）", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)
            }
        }

        SectionHeader("02 · 透明气泡设置", "点一下气泡立刻让它看当前画面；长按气泡结束")
        GlassSurface {
            Column {
                Text("选择谁的口吻来吐槽", fontSize = 13.sp, color = p.ink, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    chars.take(4).forEach { c ->
                        SolidButton(c.name, onClick = { charId = c.id }, small = true, accent = charId == c.id)
                    }
                }
                GlassSlider("气泡不透明度（越低越透明）", alpha, 0.18f..0.92f, { alpha = it }, "${(alpha * 100).toInt()}%")
                ToggleRow("深色半透明底 + 白字", "关闭则为暖纸半透明底 + 黑字，视频暗时更清楚", lightText) { lightText = it }
                GlassSlider("最长多久没说话就补一句", intervalSec, 10f..60f, { intervalSec = it }, "${intervalSec.toInt()} 秒")
                ToggleRow("画面切换到下一条视频时主动开口", "推荐开启；遇到连续快滑会自动合并与限频，不刷屏", autoScene) { autoScene = it }
            }
        }

        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("实时预览：你的气泡大概长这样", fontSize = 11.sp, color = p.faint)
                Box(
                    modifier = Modifier.fillMaxWidth().background(
                        if (lightText) androidx.compose.ui.graphics.Color(0x33161A20) else androidx.compose.ui.graphics.Color(0x44F6F4EF),
                        RoundedCornerShape(18.dp)
                    ).padding(12.dp)
                ) {
                    Column {
                        Text("solace · AI 陪看（点我刷新）", fontSize = 10.sp, color = p.accent)
                        Text("这猫趴着不动的样子，跟你周末一模一样", fontSize = 14.sp, color = if (lightText) androidx.compose.ui.graphics.Color.White else p.ink)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!running) {
                        SolidButton("开始屏幕共看", onClick = {
                            if (!overlayOk) {
                                try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) } catch (_: Exception) {}
                                SettingsRepo.toastMessage.value = "先允许「显示在其他应用上层」，再回来点「开始屏幕共看」"
                            } else {
                                WatchBus.onRequestCapture?.invoke()
                            }
                        }, modifier = Modifier.weight(1f))
                    } else {
                        SolidButton("结束陪看", onClick = { ScreenWatchService.stop(ctx) }, accent = false, modifier = Modifier.weight(1f))
                        SolidButton("让 TA 看一眼当前画面", onClick = { ScreenWatchService.peekNow(ctx) }, modifier = Modifier.weight(1f))
                    }
                }
                Text("状态：${if (running) status else "未开始"}", fontSize = 11.sp, color = p.faint)
            }
        }

        if (comments.isNotEmpty()) {
            SectionHeader("Live", "TA 刚才说过的话")
            comments.take(10).forEach { (ts, text) ->
                GlassSurface(contentPadding = PaddingValues(12.dp)) {
                    Column {
                        Text(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(ts), fontSize = 10.sp, color = p.faint)
                        Text(text, fontSize = 13.5.sp, color = p.ink)
                    }
                }
            }
        }
    }
}

object WatchParams {
    var charId: String = ""
    var alpha: Float = 0.55f
    var lightText: Boolean = true
    var intervalSec: Int = 20
    var autoScene: Boolean = true
}
