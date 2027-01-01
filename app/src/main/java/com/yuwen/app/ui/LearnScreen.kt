package com.yuwen.app.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.CharacterProfile
import com.yuwen.app.data.PersonaEngine
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LearnScreen(charId: String) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf("准备显影") }
    var progress by remember { mutableFloatStateOf(0.02f) }
    val realProgress = remember { mutableFloatStateOf(0.02f) }
    var detail by remember { mutableStateOf("正在打开本地档案…") }
    var doneChar by remember { mutableStateOf<CharacterProfile?>(null) }
    var failed by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }
    val started = remember { booleanArrayOf(false) }

    LaunchedEffect(Unit) {
        if (started[0]) return@LaunchedEffect
        started[0] = true
        val c = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
        if (c == null) { stage = "角色不存在"; failed = true; return@LaunchedEffect }
        try {
            val res = PersonaEngine.learn(SettingsRepo.db, SettingsRepo.settings.value, SettingsRepo.apiKey.value, c) { st, pr, dt ->
                realProgress.floatValue = pr
                detail = dt
                if (logs.isEmpty() || logs.last() != "$st · $dt") logs.add("$st · $dt")
            }
            doneChar = res
            realProgress.floatValue = 1f
            SettingsRepo.refreshCharacters()
        } catch (e: Exception) {
            stage = "学习中断"; detail = e.message ?: "未知错误"; failed = true
        }
    }

    LaunchedEffect(Unit) {
        while (progress < 0.999f) {
            kotlinx.coroutines.delay(40)
            val target = if (doneChar != null || failed) 1f else realProgress.floatValue.coerceAtMost(0.92f)
            if (progress < target) {
                val step = maxOf(0.0045f, (target - progress) * 0.05f)
                progress = (progress + step).coerceAtMost(target).coerceAtMost(1f)
            }
            stage = when {
                failed -> stage
                progress < 0.28f -> "碎片沉底 · 收集语气痕迹"
                progress < 0.62f -> "提取语气 · 分析说话节奏"
                progress < 0.88f -> "梳理记忆 · 关联共同片段"
                progress < 0.985f -> "整理人设 · 生成角色卡"
                else -> "完成"
            }
        }
        if (!failed) progress = 1f
    }

    Column(modifier = Modifier.fillMaxSize().background(p.canvas).statusBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("正在学习语气", color = p.sub, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(stage, color = p.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // 人格显影画布：粒子随真实进度在「碎片河→语气波→记忆星图→印章圆环」之间连续形变
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val trans = rememberInfiniteTransition(label = "t")
            val time by trans.animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Restart), label = "tAnim")
            val displayProgress by animateFloatAsState(progress, tween(900), label = "dispP")

            Canvas(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                val cx = size.width / 2f; val cy = size.height / 2f
                val count = 170
                val particles = Array(count) { i ->
                    val f = i / count.toFloat()
                    // 目标 1：碎片河（横向流淌的长河）
                    val r1x = ((f * 2.4f - 1.2f) * size.width * 0.62f)
                    val r1y = sin(f * 12f + time * 2f).toFloat() * 55f + (i % 7 - 3) * 7f
                    // 目标 2：语气抽丝（三条正弦波）
                    val lane = i % 3 - 1
                    val r2x = r1x
                    val r2y = lane * 44f + sin(f * 16f + time * 1.5f + lane) .toFloat() * 24f
                    // 目标 3：记忆星图（五个星簇）
                    val cluster = i % 5
                    val ang = cluster * (2 * Math.PI / 5) + time * 0.08f
                    val baseR = 85f + (i % 4) * 11f
                    val r3x = (cos(ang) * baseR * 1.6).toFloat() + (sin(i * 7.3f + time) * 30).toFloat()
                    val r3y = (sin(ang) * baseR * 1.05).toFloat() + (cos(i * 5.1f + time) * 30).toFloat()
                    // 目标 4：印章圆环
                    val ringA = f * (2 * Math.PI).toFloat() + time * 0.12f
                    val ringR = minOf(size.width, size.height) * 0.31f
                    val r4x = (cos(ringA) * ringR).toFloat()
                    val r4y = (sin(ringA) * ringR).toFloat()

                    fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)
                    val x = when {
                        displayProgress < 0.28f -> mix(r1x * 1.4f, r1x, displayProgress / 0.28f)
                        displayProgress < 0.62f -> mix(r1x, r2x, (displayProgress - 0.28f) / 0.34f)
                        displayProgress < 0.88f -> mix(r2x, r3x, (displayProgress - 0.62f) / 0.26f)
                        else -> mix(r3x, r4x, (displayProgress - 0.88f) / 0.12f)
                    }
                    val y = when {
                        displayProgress < 0.28f -> mix(r1y * 2.4f, r1y, displayProgress / 0.28f)
                        displayProgress < 0.62f -> mix(r1y, r2y, (displayProgress - 0.28f) / 0.34f)
                        displayProgress < 0.88f -> mix(r2y, r3y, (displayProgress - 0.62f) / 0.26f)
                        else -> mix(r3y, r4y, (displayProgress - 0.88f) / 0.12f)
                    }
                    Triple(x, y, f)
                }

                // 星图连线与圆环连线
                if (displayProgress in 0.58f..0.9f) {
                    val lineAlpha = (((displayProgress - 0.58f) / 0.14f) * 0.18f).toFloat().coerceIn(0f, 0.18f)
                    for (i in 0 until count step 3) {
                        val a = particles[i]; val b = particles[(i + 5) % count]
                        if (kotlin.math.hypot((a.first - b.first).toDouble(), (a.second - b.second).toDouble()) < 110) {
                            drawLine(p.accent.copy(alpha = lineAlpha), Offset(cx + a.first, cy + a.second), Offset(cx + b.first, cy + b.second), strokeWidth = 1f)
                        }
                    }
                }

                particles.forEachIndexed { i, pt ->
                    val radius = if (displayProgress > 0.88f) 2.2f else (1.6f + (i % 4) * 0.6f)
                    drawCircle(if (i % 5 == 0) p.accent.copy(alpha = 0.85f) else p.ink.copy(alpha = 0.55f), radius = radius, center = Offset(cx + pt.first, cy + pt.second))
                }

                // 中央字印
                drawCircle(p.accent.copy(alpha = (displayProgress * 0.9f).toFloat()), radius = 46.dp.toPx(), center = Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5f))
            }

            if (displayProgress > 0.86f) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val cName = SettingsRepo.characters.value.firstOrNull { it.id == charId }?.name ?: doneChar?.name ?: ""
                    Text(cName.firstOrNull()?.toString() ?: "余", fontSize = 30.sp, color = p.accent, fontFamily = YuwenType.Serif, fontWeight = FontWeight.Bold)
                }
            }
        }

        GlassSurface(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).navigationBarsPadding(), shape = RoundedCornerShape(26.dp)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shownDetail = if (progress >= 0.985f && !failed) "已完成语气卡与参考句提炼。所有原始聊天只存在这台手机。" else when {
                        failed -> detail
                        progress < 0.28f -> "正在逐条读过聊天碎片，本地统计句长、口头禅与标点习惯…"
                        progress < 0.62f -> "正在把长短句节奏与情绪高低抽成语气丝…"
                        progress < 0.88f -> "正在把共同的记忆片段连成星图…"
                        else -> "正在把语气与记忆收拢成一枚印章…"
                    }
                    Text(shownDetail, color = p.ink, fontSize = 12.5.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
                    Text("${(progress * 100).toInt()}%", color = p.accent, fontSize = 12.sp, fontFamily = YuwenType.Mono)
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp), color = p.ink, trackColor = p.hairline)

                if (doneChar != null && progress >= 0.985f) {
                    val c = doneChar!!
                    Spacer(Modifier.height(12.dp))
                    Text(c.summary, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = p.ink)
                    if (c.catchphrases.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("高频词：" + c.catchphrases.take(8).joinToString(" · "), fontSize = 11.5.sp, color = p.sub)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SolidButton("去跟 TA 聊聊", onClick = {
                            SettingsRepo.dataVersion.intValue // touch
                            SettingsRepo.db.getCharacter(c.id)
                            Nav.stack.clear(); Nav.stack.add(Route("tab_roles")); Nav.go("chat", c.id)
                        }, small = true)
                        SolidButton("补充几句说明", onClick = { Nav.back() }, small = true, accent = false)
                    }
                } else if (failed) {
                    Spacer(Modifier.height(10.dp))
                    SolidButton("返回重试", onClick = { Nav.back() }, small = true, accent = false)
                }
            }
        }
    }
}
