package com.yuwen.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import com.yuwen.app.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.BackupManager
import com.yuwen.app.data.ChatExporter
import com.yuwen.app.data.DiaryEngine
import com.yuwen.app.data.ProactiveEngine
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.data.VectorMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun AppearanceSegmented() {
    val p = LocalPalette.current
    val s = SettingsRepo.settings.value
    val selected = when {
        s.followSystemTheme -> 2
        s.themeIndex == 1 || s.themeIndex == 3 -> 1
        else -> 0
    }
    val labels = listOf("浅色", "深色", "跟随系统")
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.hairline.copy(alpha = 0.45f))
            .padding(3.dp)
            .height(38.dp)
    ) {
        val segW = (maxWidth - 6.dp) / 3
        val animOffset by animateDpAsState(
            targetValue = segW * selected,
            animationSpec = tween(360, easing = FastOutSlowInEasing),
            label = "segOffset"
        )
        Box(
            modifier = Modifier
                .offset(x = animOffset)
                .width(segW)
                .fillMaxHeight()
                .shadow(2.dp, RoundedCornerShape(9.dp), ambientColor = androidx.compose.ui.graphics.Color(0x14000000), spotColor = androidx.compose.ui.graphics.Color(0x1F000000))
                .clip(RoundedCornerShape(9.dp))
                .background(p.surface)
        )
        Row(modifier = Modifier.fillMaxSize()) {
            labels.forEachIndexed { i, label ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .clickable {
                            when (i) {
                                0 -> SettingsRepo.updateSettings { it.copy(followSystemTheme = false, themeIndex = 0) }
                                1 -> SettingsRepo.updateSettings { it.copy(followSystemTheme = false, themeIndex = 1) }
                                2 -> SettingsRepo.updateSettings { it.copy(followSystemTheme = true) }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontSize = 13.5.sp,
                        fontWeight = if (selected == i) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected == i) p.ink else p.sub,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
fun NavCard(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val p = LocalPalette.current
    GlassSurface(onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = p.ink, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 14.5.sp, color = p.ink)
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, fontSize = 12.sp, color = p.sub, lineHeight = 17.sp)
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun MeTabContent() {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = SettingsRepo.settings.value
    SettingsRepo.dataVersion.intValue
    val characters = SettingsRepo.characters.value

    // 7 向量召回状态
    var vecStatusTick by remember { mutableIntStateOf(0) }
    val vecStatus = remember(vecStatusTick) { VectorMemory.status(ctx) }
    var vecBusy by remember { mutableStateOf(false) }
    var vecProgress by remember { mutableFloatStateOf(0f) }
    var vecMsg by remember { mutableStateOf("") }
    var vecMirror by remember { mutableStateOf("") }
    var vecTestQuery by remember { mutableStateOf("") }
    var vecTestCharId by remember { mutableStateOf(characters.firstOrNull()?.id ?: "") }
    var vecTestResult by remember { mutableStateOf("") }
    val vecFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            vecBusy = true; vecMsg = "正在导入向量模型文件…"
            scope.launch {
                val r = runCatching { VectorMemory.importFiles(ctx, uris) { msg, pr -> vecMsg = msg; vecProgress = pr } }
                vecBusy = false
                vecStatusTick++
                vecMsg = if (r.isSuccess) "✓ 向量模型已就绪" else (r.exceptionOrNull()?.message ?: "导入失败")
            }
        }
    }

    // 8 主动消息状态
    var proactiveTestBusy by remember { mutableStateOf(false) }
    var proactiveTestMsg by remember { mutableStateOf("") }

    // 9 备份恢复状态
    var backupBusy by remember { mutableStateOf(false) }
    var backupMsg by remember { mutableStateOf("") }
    var confirmRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showReward by remember { mutableStateOf(false) }
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) confirmRestoreUri = uri
    }

    confirmRestoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmRestoreUri = null },
            title = { Text("恢复全量备份？", fontWeight = FontWeight.SemiBold) },
            text = { Text("会把备份里的角色、聊天记录、记忆、世界书、日记、摘要版本和附件合并写入本机。相同 ID 的数据以备份为准，API Key 不受影响。建议先导出一份当前备份再恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestoreUri = null
                    backupBusy = true; backupMsg = "正在恢复备份…"
                    scope.launch {
                        val r = BackupManager.restoreZip(ctx, uri)
                        backupBusy = false
                        backupMsg = r.fold({ "✓ $it" }, { e -> "恢复失败：${e.message}" })
                        SettingsRepo.refreshCharacters()
                    }
                }) { Text("确认恢复") }
            },
            dismissButton = { TextButton(onClick = { confirmRestoreUri = null }) { Text("取消") } }
        )
    }

    if (showReward) {
        AlertDialog(
            onDismissRequest = { showReward = false },
            title = { Text("赞赏支持", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Image(
                        painter = painterResource(id = R.drawable.reward_qr),
                        contentDescription = "微信赞赏码",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("微信扫码，赞赏随意，感谢支持", color = p.sub, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    saveRewardQrToAlbum(ctx)
                }) { Text("保存到相册") }
            },
            dismissButton = {
                TextButton(onClick = { showReward = false }) { Text("关闭") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 155.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 14.dp, bottom = 6.dp)) {
                Text("我的", color = p.ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 外观
        item {
            SectionHeader("", "外观", "")
            GlassSurface {
                Column {
                    AppearanceSegmented()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "重看 solace. 开屏动画",
                        fontSize = 12.5.sp, color = p.accent,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { Nav.go("splash_preview") }.padding(horizontal = 4.dp, vertical = 6.dp)
                    )
                }
            }
        }

        item {
            SectionHeader("", "Token 用量", "每次对话与后台调用自动记账，单价按各模型官方价计算")
            TokenUsageCard(onOpenApi = { Nav.go("api") })
        }

        item {
            GlassSurface(onClick = { showReward = true }, contentPadding = PaddingValues(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("赞赏支持", color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(3.dp))
                        Text("觉得 solace 好用，可以请作者喝杯咖啡", color = p.sub, fontSize = 12.sp)
                    }
                    Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
                }
            }
        }

        item {
            NavCard(
                "声音克隆与音色工坊",
                "克隆声线、导入录屏/音频、让 TA 唱歌（含详细教程）",
                Icons.Outlined.VolumeUp
            ) { Nav.go("voice") }
            Spacer(Modifier.height(8.dp))
            NavCard(
                "模型接口（API Key）",
                if (SettingsRepo.apiKey.value.isBlank()) "未填写 Key · 点这里配置免费模型" else "已配置 ${s.chatModel}（Key 加密存本机）",
                Icons.Outlined.Key
            ) { Nav.go("api") }
            Spacer(Modifier.height(8.dp))
            NavCard(
                "液态玻璃与底纹",
                "玻璃强度 ${(s.glassStrength * 100).toInt()}% · 折射模糊与背景底图",
                Icons.Outlined.WaterDrop
            ) { Nav.go("glass") }
            Spacer(Modifier.height(8.dp))
            val botCfg = com.yuwen.app.reply.ReplyBotStore.state.value
            NavCard(
                "小号自动回复",
                if (!botCfg.running) "自动 / 点一下确认两种模式 · 支持抖音、微信" else if (botCfg.autoSend) "运行中 · 全自动直接发" else "运行中 · 草稿确认模式",
                Icons.Outlined.AutoAwesome
            ) { Nav.go("autoreply") }
            Spacer(Modifier.height(8.dp))
            NavCard("表情包库", "本地贴纸导入与标签自动发送", Icons.Outlined.Face) { Nav.go("stickers") }
            Spacer(Modifier.height(8.dp))
            NavCard("电脑伴侣端", "电脑本地 GPU 克隆声线配置", Icons.Outlined.Computer) { Nav.go("pcguide") }
        }

        // 拟真聊天
        item {
            SectionHeader("", "聊天拟真感", "")
            GlassSurface {
                Column {
                    ToggleRow("短气泡分段连发", "拆成 2～5 条短消息依次发送", s.shortBubble) { v -> SettingsRepo.updateSettings { it.copy(shortBubble = v) } }
                    ToggleRow("模拟打字间隔", "按字数留真人打字间隔", s.bubbleTypingDelay) { v -> SettingsRepo.updateSettings { it.copy(bubbleTypingDelay = v) } }
                    ToggleRow("语音清洗旁白", "括号动作与星号不进语音", s.cleanStageActions) { v -> SettingsRepo.updateSettings { it.copy(cleanStageActions = v) } }
                    ToggleRow("内心戏", "生成没说出口的话，点按展开", s.innerThought) { v -> SettingsRepo.updateSettings { it.copy(innerThought = v) } }
                    ToggleRow("允许发表情包", "匹配标签时自动甩本地贴纸", s.memeEnabled) { v -> SettingsRepo.updateSettings { it.copy(memeEnabled = v) } }
                    GlassSlider("隔多久算「很久没说话」", s.timeReminderGapMin.toFloat(), 15f..360f, { v -> SettingsRepo.updateSettings { it.copy(timeReminderGapMin = v.toInt()) } }, "${s.timeReminderGapMin} 分钟")
                    ToggleRow("滚动摘要", "删改消息自动回退摘要", s.summaryEnabled) { v -> SettingsRepo.updateSettings { it.copy(summaryEnabled = v) } }
                    if (s.summaryEnabled) {
                        GlassSlider("每多少条新消息更新一次摘要", s.summaryEveryMsgs.toFloat(), 8f..60f, { v -> SettingsRepo.updateSettings { it.copy(summaryEveryMsgs = v.toInt()) } }, "${s.summaryEveryMsgs} 条")
                    }
                }
            }
        }

        // 7 本地向量召回
        item {
            SectionHeader("", "本地向量召回原话", "离线模型在手机本地匹配相近语意")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (vecStatus.first) "✓ ${vecStatus.second}" else vecStatus.second, fontSize = 12.5.sp, color = p.ink, fontWeight = FontWeight.Medium)
                    ToggleRow("开启向量召回", "纯本地推理，不上传聊天记录", s.vectorRecallEnabled) { v -> SettingsRepo.updateSettings { it.copy(vectorRecallEnabled = v) } }
                    if (s.vectorRecallEnabled) {
                        GlassSlider("相似度门槛", s.vectorThreshold, 0.25f..0.65f, { v -> SettingsRepo.updateSettings { it.copy(vectorThreshold = v) } }, "%.2f".format(s.vectorThreshold))
                        GlassSlider("每轮最多带几条原话", s.vectorTopK.toFloat(), 1f..8f, { v -> SettingsRepo.updateSettings { it.copy(vectorTopK = v.toInt()) } }, "${s.vectorTopK} 条")
                    }
                    if (vecBusy) LinearProgressIndicator(progress = { vecProgress }, modifier = Modifier.fillMaxWidth(), color = p.ink)
                    YuwenTextField(vecMirror, { vecMirror = it }, label = "下载镜像前缀（可选，默认 hf-mirror.com）", placeholder = "https://hf-mirror.com", singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        SolidButton(if (vecBusy) "处理中…" else "下载向量模型", onClick = {
                            if (vecBusy) return@SolidButton
                            vecBusy = true; vecProgress = 0f; vecMsg = "开始下载向量模型…"
                            scope.launch {
                                try {
                                    VectorMemory.download(ctx, vecMirror) { msg, pr -> vecMsg = msg; vecProgress = pr }
                                    vecMsg = "✓ 向量模型下载完成"
                                } catch (e: Exception) {
                                    vecMsg = "下载失败：${e.message}"
                                } finally {
                                    vecBusy = false; vecStatusTick++
                                }
                            }
                        }, modifier = Modifier.weight(1f), small = true, enabled = !vecBusy)
                        SolidButton("选本地文件导入", onClick = { vecFilePicker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !vecBusy)
                    }
                    if (vecMsg.isNotBlank()) Text(vecMsg, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)

                    if (vecStatus.first && characters.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("测试召回（0 Token，只搜已聊过的原话）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.ink)
                        if (characters.size > 1) {
                            FlowRowChipsSimple(characters.map { it.id to it.name }, vecTestCharId) { vecTestCharId = it }
                        }
                        YuwenTextField(vecTestQuery, { vecTestQuery = it }, label = "输入一句你现在说的话", placeholder = "例如：我又熬夜了 / 想吃上次那家火锅", singleLine = true)
                        SolidButton("测试语义召回", onClick = {
                            if (vecBusy || vecTestQuery.isBlank() || vecTestCharId.isBlank()) return@SolidButton
                            vecBusy = true; vecTestResult = "正在编码并检索（首次需给历史消息建向量索引）…"
                            scope.launch {
                                val hits = VectorMemory.recall(ctx, SettingsRepo.db, vecTestCharId, vecTestQuery.trim())
                                vecBusy = false
                                vecTestResult = if (hits.isEmpty()) {
                                    "已编码并检索（查询编码耗时 ${VectorMemory.lastEmbedMs} ms），但没有超过 ${"%.2f".format(s.vectorThreshold)} 门槛的原话。${if (VectorMemory.lastError.isNotBlank()) "错误：" + VectorMemory.lastError else "可降低门槛或换个更贴近的句子试试"}\n" + VectorMemory.lastDebug
                                } else {
                                    "单句编码耗时约 ${VectorMemory.lastEmbedMs} ms，命中 ${hits.size} 条：\n" +
                                        hits.joinToString("\n") { "· [${"%.2f".format(it.score)}] ${it.text.take(70)}" } + "\n\n" + VectorMemory.lastDebug
                                }
                            }
                        }, small = true, accent = false, enabled = !vecBusy)
                        if (vecTestResult.isNotBlank()) {
                            Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.canvas).padding(10.dp)) {
                                Text(vecTestResult, fontSize = 12.sp, color = p.ink, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }
        }

        // 8 主动消息
        item {
            SectionHeader("", "主动消息")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (characters.isEmpty()) {
                        Text("先创建一个角色，再来开启主动消息。", fontSize = 12.5.sp, color = p.sub)
                    } else {
                        characters.forEach { c ->
                            ToggleRow(
                                "${c.name} 的主动消息",
                                if (c.proactiveEnabled) "已开启 · 未回复上限 ${s.proactiveMaxUnanswered} 条" else "关闭中",
                                c.proactiveEnabled
                            ) { on ->
                                SettingsRepo.saveCharacter(c.copy(proactiveEnabled = on))
                                ProactiveEngine.scheduleNextProactive(ctx, reset = on)
                            }
                        }
                        GlassSlider("主动间隔下限", s.proactiveMinMin.toFloat(), 30f..360f, { v -> SettingsRepo.updateSettings { it.copy(proactiveMinMin = v.toInt(), proactiveMaxMin = maxOf(v.toInt(), it.proactiveMaxMin)) } }, "${s.proactiveMinMin} 分钟")
                        GlassSlider("主动间隔上限", s.proactiveMaxMin.toFloat(), 60f..720f, { v -> SettingsRepo.updateSettings { it.copy(proactiveMaxMin = v.toInt().coerceAtLeast(it.proactiveMinMin)) } }, "${s.proactiveMaxMin} 分钟")
                        GlassSlider("免打扰开始（小时）", s.proactiveQuietStart.toFloat(), 0f..23f, { v -> SettingsRepo.updateSettings { it.copy(proactiveQuietStart = v.toInt()) } }, "${s.proactiveQuietStart}:00")
                        GlassSlider("免打扰结束（小时）", s.proactiveQuietEnd.toFloat(), 0f..23f, { v -> SettingsRepo.updateSettings { it.copy(proactiveQuietEnd = v.toInt()) } }, "${s.proactiveQuietEnd}:00")
                        GlassSlider("最多连续未回复几条就停", s.proactiveMaxUnanswered.toFloat(), 1f..10f, { v -> SettingsRepo.updateSettings { it.copy(proactiveMaxUnanswered = v.toInt()) } }, "${s.proactiveMaxUnanswered} 条")

                        Text("模拟触发一条（选角色）：", fontSize = 12.sp, color = p.sub)
                        FlowRowChipsSimple(characters.map { it.id to it.name }, "") { id ->
                            if (proactiveTestBusy) return@FlowRowChipsSimple
                            proactiveTestBusy = true; proactiveTestMsg = "正在让 TA 决定要不要找你…"
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { runCatching { ProactiveEngine.runProactiveOnce(ctx, testCharId = id) } }
                                proactiveTestBusy = false
                                proactiveTestMsg = r.fold({ "结果：$it" }, { e -> "失败：${e.message}" })
                                SettingsRepo.bumpData()
                            }
                        }
                        if (proactiveTestMsg.isNotBlank()) Text(proactiveTestMsg, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                        Text("一加/小米需在电池设置里允许后台运行。", fontSize = 11.sp, color = p.faint)
                    }
                }
            }
        }

        // 9 全量备份恢复
        item {
            SectionHeader("", "备份与恢复")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (backupBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = p.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        SolidButton(if (backupBusy) "处理中…" else "导出备份包 (.zip)", onClick = {
                            if (backupBusy) return@SolidButton
                            backupBusy = true; backupMsg = "正在打包数据库与附件…"
                            scope.launch {
                                val r = BackupManager.exportZip(ctx)
                                backupBusy = false
                                backupMsg = r.fold(
                                    { f -> "✓ 已导出 ${"%.1f".format(f.length() / 1048576f)} MB，可在弹窗里保存到网盘/电脑/文件" }
                                ) { e -> "导出失败：${e.message}" }
                                r.getOrNull()?.let { f -> ChatExporter.shareFile(ctx, f, "application/zip") }
                            }
                        }, modifier = Modifier.weight(1f), small = true, enabled = !backupBusy)
                        SolidButton("从备份恢复", onClick = { restorePicker.launch("*/*") }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !backupBusy)
                    }
                    if (backupMsg.isNotBlank()) Text(backupMsg, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                    Text("API Key 因存在系统 Keystore 里，不写入备份文件；换新手机后重新填一次 Key 即可。", fontSize = 11.sp, color = p.faint)
                }
            }
        }

        // 省 Token
        item {
            SectionHeader("", "省 Token")
            GlassSurface {
                Column {
                    ToggleRow("开启省 Token 模式", "压缩上下文轮数，减少无关历史灌入", s.tokenSaver) { v -> SettingsRepo.updateSettings { it.copy(tokenSaver = v) } }
                    if (s.tokenSaver) {
                        GlassSlider("每轮携带最近原文轮数", s.maxHistoryTurns.toFloat(), 4f..40f, { v -> SettingsRepo.updateSettings { it.copy(maxHistoryTurns = v.toInt()) } }, "${s.maxHistoryTurns} 轮")
                        GlassSlider("每轮最多读取记忆条数", s.maxMemoriesInPrompt.toFloat(), 0f..15f, { v -> SettingsRepo.updateSettings { it.copy(maxMemoriesInPrompt = v.toInt()) } }, "${s.maxMemoriesInPrompt} 条")
                        GlassSlider("每轮参考语气原句数", s.maxStyleExamples.toFloat(), 1f..10f, { v -> SettingsRepo.updateSettings { it.copy(maxStyleExamples = v.toInt()) } }, "${s.maxStyleExamples} 句")
                    }
                    ToggleRow("杂活交给轻量模型", "日记、摘要、抽记忆用便宜模型，精聊用主模型", s.useLiteForChores) { v -> SettingsRepo.updateSettings { it.copy(useLiteForChores = v) } }
                    Spacer(Modifier.height(6.dp))
                    Text("Token 消耗与按模型估算的花费见页面上方「Token 用量」卡片", fontSize = 11.5.sp, color = p.sub)
                }
            }
        }
    }
}

@Composable
fun FlowRowChipsSimple(items: List<Pair<String, String>>, selectedKey: String, onPick: (String) -> Unit) {
    val p = LocalPalette.current
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (k, label) ->
            val active = k == selectedKey
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (active) p.ink else p.canvas)
                    .clickable { onPick(k) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(label, fontSize = 12.sp, color = if (active) p.surface else p.ink)
            }
        }
    }
}

@Composable
fun PcGuideScreen(onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    ScreenScaffold(title = "电脑伴侣端", onBack = onBack) {
        SectionHeader("", "语音克隆在电脑怎么用", "手机只负责聊天，电脑显卡负责出声；用 GPT-SoVITS 说话、用 RVC 等翻唱引擎让 TA 唱歌")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("第一步：拿到电脑桥接脚本（不用装 git）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                Text("点下方按钮把 voice_server.py 存到手机「下载」目录，用微信文件传输助手发到电脑桌面；也可以去 GitHub 仓库的 companion 文件夹直接下载。", fontSize = 12.5.sp, color = p.sub, lineHeight = 19.sp)
                SolidButton("保存 voice_server.py 到手机下载目录", onClick = {
                    val ok = saveVoiceServerScript(ctx)
                    SettingsRepo.toastMessage.value = if (ok) "已保存到 Download/voice_server.py，请到文件管理里发给电脑" else "保存失败"
                }, small = true, modifier = Modifier.fillMaxWidth())
                Text("脚本开源地址：https://github.com/lixinghao772/solace/blob/main/companion/voice_server.py", fontSize = 11.sp, color = p.sub)
            }
        }
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("第二步：跑「说话克隆」（GPT-SoVITS）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                val steps = listOf(
                    "电脑安装 Python 3.10～3.12，并下载启动 GPT-SoVITS 官方包（api_v2.py，默认 http://127.0.0.1:9880）。",
                    "把 voice_server.py 放到一个空文件夹，双击运行或命令行执行：python voice_server.py --port 8765（第一次测通可加 --mock）。",
                    "Windows 弹出防火墙提示时勾选「专用网络」允许；手机与电脑连同一个 Wi-Fi。",
                    "电脑上 Win+R 输入 cmd 回车，输入 ipconfig 找到「IPv4 地址」（例如 192.168.1.8）。",
                    "回到「声音与音色」→ 电脑 GPU 声线，填 http://192.168.1.8:8765，点「测试电脑连接」，再上传参考音保存。"
                )
                steps.forEachIndexed { i, t ->
                    Row {
                        Text("${i + 1}.", color = p.sub, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(22.dp))
                        Text(t, fontSize = 12.5.sp, color = p.ink, lineHeight = 19.sp)
                    }
                }
            }
        }
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("第三步：跑「让 TA 唱歌」（电脑显卡换音色翻唱）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                Text("保原曲旋律的翻唱需要在电脑上跑 RVC（Retrieval-based Voice Conversion）或 so-vits-svc。voice_server.py 支持两种接法（在脚本同目录新建 server_config.json）：\n\n方式 A（推荐最省事）：填 \"rvc_command\" 为你的 RVC/so-vits 命令行模板，支持 {input}（输入歌曲音频路径）、{output}（输出 wav 路径）、{pitch}（半音升降）三个占位符。\n\n方式 B：如果你自己跑了接收 wav 的翻唱 HTTP 服务，填 \"rvc_http_url\" 指向它的地址。", fontSize = 12.5.sp, color = p.sub, lineHeight = 19.sp)
                Text("配置好后重启 voice_server.py，App「声音与音色 → 唱歌」页会自动识别翻唱后端是否就绪。未配置时上传不会假装成功，会明确提示缺哪项配置。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
            }
        }
        SolidButton("打开声音克隆与唱歌工坊", onClick = { Nav.go("voice") }, modifier = Modifier.fillMaxWidth())
        InfoBanner("小号自动回复在手机上本机就能跑，不需要电脑开机。回「我的 → 小号自动回复」开启即可。", warning = false)
    }
}

@Composable
private fun TokenUsageCard(onOpenApi: () -> Unit) {
    val p = LocalPalette.current
    val tick = SettingsRepo.usageVersion.intValue
    val dtick = SettingsRepo.dataVersion.intValue
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    val sums = remember(tick, dtick) {
        val db = SettingsRepo.db
        Triple(db.tokenLedgerSum(today), db.tokenLedgerSum(null), db.tokenLedgerByModel(null, 5))
    }
    val (daySum, allSum, byModel) = sums

    GlassSurface {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("今日消耗", fontSize = 12.sp, color = p.sub)
                    Text(fmtTokens(daySum.pt + daySum.ct) + " Token", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = p.ink)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("今日估算花费", fontSize = 12.sp, color = p.sub)
                    Text("¥${"%.4f".format(daySum.cost)}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                }
            }
            HorizontalDivider(color = p.hairline.copy(alpha = 0.6f))
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("输入 ${fmtTokens(daySum.pt)}", fontSize = 12.sp, color = p.sub, modifier = Modifier.weight(1f))
                Text("输出 ${fmtTokens(daySum.ct)}", fontSize = 12.sp, color = p.sub, textAlign = TextAlign.End)
            }
            HorizontalDivider(color = p.hairline.copy(alpha = 0.6f))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("累计：输入 ${fmtTokens(allSum.pt)} · 输出 ${fmtTokens(allSum.ct)}", fontSize = 12.5.sp, color = p.ink, modifier = Modifier.weight(1f))
                Text("≈ ¥${"%.4f".format(allSum.cost)}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
            }
            if (byModel.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text("按模型明细（累计）", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = p.sub)
                byModel.forEach { r ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(r.model, fontSize = 11.5.sp, color = p.ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("入 ${fmtTokens(r.pt)} · 出 ${fmtTokens(r.ct)}", fontSize = 10.5.sp, color = p.sub)
                        }
                        Text("¥${"%.4f".format(r.cost)}", fontSize = 11.5.sp, color = p.ink)
                    }
                }
            } else {
                Text("还没有消耗记录。去「模型接口」一键测通或聊一句，这里就会实时显示 Token 数。", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("缓存命中、DeepSeek 空闲半价等优惠账本已自动按时段估算，精确扣费以平台账单为准。", fontSize = 10.5.sp, color = p.faint, modifier = Modifier.weight(1f), lineHeight = 15.sp)
            }
            TextButton(onClick = onOpenApi, contentPadding = PaddingValues(0.dp)) { Text("去模型接口看官方参考单价 →", fontSize = 12.sp, color = p.accent) }
        }
    }
}

private fun fmtTokens(v: Long): String = when {
    v >= 1_000_000 -> "%.2fM".format(v / 1_000_000.0)
    v >= 1_000 -> "%.1fk".format(v / 1_000.0)
    else -> v.toString()
}


private fun saveRewardQrToAlbum(ctx: android.content.Context) {
    try {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "solace_reward_qr.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Solace")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                ctx.resources.openRawResource(R.drawable.reward_qr).use { input -> input.copyTo(out) }
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                ctx.contentResolver.update(uri, values, null, null)
            }
            SettingsRepo.toastMessage.value = "赞赏码已保存到相册（Pictures/Solace）"
        } else {
            SettingsRepo.toastMessage.value = "保存失败，请截图保存"
        }
    } catch (_: Exception) {
        SettingsRepo.toastMessage.value = "保存失败，请截图保存"
    }
}
