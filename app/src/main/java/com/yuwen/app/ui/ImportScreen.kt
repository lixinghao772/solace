package com.yuwen.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.ImportParser
import com.yuwen.app.data.OcrImporter
import com.yuwen.app.data.ParsedLine
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun ImportTabContent(onOpenCreate: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val chars = SettingsRepo.characters.value
    SettingsRepo.dataVersion.intValue
    val incoming = SettingsRepo.incomingShares.value

    var targetCharId by remember { mutableStateOf(SettingsRepo.targetCharForImport.value.ifBlank { chars.firstOrNull()?.id.orEmpty() }) }
    LaunchedEffect(chars.size) {
        if (chars.none { it.id == targetCharId }) targetCharId = chars.firstOrNull()?.id.orEmpty()
        if (targetCharId.isNotBlank()) SettingsRepo.targetCharForImport.value = targetCharId
    }
    val targetChar = chars.firstOrNull { it.id == targetCharId }

    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var progressValue by remember { mutableFloatStateOf(0f) }
    var cancelOcr by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var showWechatGuide by remember { mutableStateOf(true) }

    fun displayName(uri: Uri): String {
        var name = "导入文件"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {}
        return name
    }

    suspend fun ingestUris(uris: List<Uri>) {
        if (targetCharId.isBlank()) {
            SettingsRepo.toastMessage.value = "请先新建或选择一个角色，用来接收这批聊天"
            return
        }
        busy = true; cancelOcr = false; statusText = "读取文件中…"
        var totalAdded = 0; var totalSkipped = 0; var batches = 0
        try {
            val zipUris = uris.filter {
                val n = displayName(it).lowercase()
                n.endsWith(".zip") || n.endsWith(".txt") || n.endsWith(".csv") || n.endsWith(".json") || n.endsWith(".log")
            }
            for ((i, u) in zipUris.withIndex()) {
                val name = displayName(u)
                statusText = "解析 $name（${i + 1}/${zipUris.size}）"
                val lines = withContext(Dispatchers.IO) {
                    val bytes = ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: ByteArray(0)
                    ImportParser.parseBytes(name, bytes)
                }
                if (lines.isNotEmpty()) {
                    val r = SettingsRepo.importParsedBatch(targetCharId, name, lines)
                    totalAdded += r.added; totalSkipped += r.skipped; batches++
                }
            }
            val imgs = uris.filter { u -> !zipUris.contains(u) }
            if (imgs.isNotEmpty()) {
                val ocrLines = OcrImporter.recognizeBatch(
                    ctx, imgs,
                    onProgress = { pr ->
                        progressValue = if (pr.total > 0) pr.current.toFloat() / pr.total else 0f
                        statusText = "本地 OCR 识别第 ${pr.current}/${pr.total} 张 · 已得 ${pr.messageCount} 条气泡（0 Token）"
                    },
                    shouldCancel = { cancelOcr }
                )
                if (ocrLines.isNotEmpty()) {
                    val r = SettingsRepo.importParsedBatch(targetCharId, "截图 OCR（${imgs.size} 张）", ocrLines)
                    totalAdded += r.added; totalSkipped += r.skipped; batches++
                }
            }
            statusText = if (batches > 0) "✓ 已暂存 $batches 个批次：新增 $totalAdded 条，跨批重复跳过 $totalSkipped 条。继续导下一批，或在下方指认「谁是 TA」后去学习。" else "没有解析出有效对话。微信分享请用合并转发导出的 ZIP；截图请尽量截到双方头像或气泡左右边界。"
            if (batches > 0) SettingsRepo.toastMessage.value = "新收 $totalAdded 条（去重 $totalSkipped）"
        } catch (e: Exception) {
            statusText = "导入中断：${e.message ?: "读取异常"}"
        } finally { busy = false }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { ingestUris(uris) }
    }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) scope.launch { ingestUris(uris) }
    }

    val batches = remember(targetCharId, SettingsRepo.dataVersion.intValue) { if (targetCharId.isBlank()) emptyList() else SettingsRepo.db.getBatches(targetCharId) }
    val speakers = remember(targetCharId, SettingsRepo.dataVersion.intValue) { if (targetCharId.isBlank()) emptyList() else SettingsRepo.db.getTopSpeakers(targetCharId, 10) }
    val rawTotal = remember(targetCharId, SettingsRepo.dataVersion.intValue) { if (targetCharId.isBlank()) 0 else SettingsRepo.db.countRaw(targetCharId) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 155.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 12.dp, bottom = 4.dp)) {
                Text("导入与学习", color = p.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("微信记录可导可不导：不导也能写角色卡直接聊；想模仿真人语气再导。", color = p.sub, fontSize = 12.5.sp, lineHeight = 18.sp)
            }
        }

        // 接收目标角色选择
        item {
            GlassSurface(contentPadding = PaddingValues(14.dp)) {
                Column {
                    Text("这一批导入到哪个角色", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.ink)
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        chars.forEach { c ->
                            FilterChip(
                                selected = c.id == targetCharId,
                                onClick = { targetCharId = c.id; SettingsRepo.targetCharForImport.value = c.id },
                                label = { Text(c.name, fontSize = 12.5.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.ink, selectedLabelColor = p.canvas, labelColor = p.ink)
                            )
                        }
                        AssistChip(onClick = onOpenCreate, label = { Text("+ 新角色", fontSize = 12.sp) })
                    }
                }
            }
        }

        // 微信外部 App 分享直达的包裹
        if (incoming.isNotEmpty()) {
            items(incoming.size) { idx ->
                val share = incoming[idx]
                GlassSurface(tint = p.accentSoft, tintAlphaOverride = 0.8f) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Inbox, contentDescription = null, tint = p.accent)
                            Spacer(Modifier.width(8.dp))
                            Text("收到微信分享：${share.label}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("解析出 ${share.lines.size} 条消息（接收前已复制进本 App 私有目录，不怕临时权限失效）", fontSize = 12.sp, color = p.sub)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SolidButton("收下这一批（自动去重）", onClick = {
                                if (targetCharId.isBlank()) {
                                    SettingsRepo.toastMessage.value = "请先选或新建一个角色"
                                } else {
                                    val r = SettingsRepo.importParsedBatch(targetCharId, share.label.take(24), share.lines)
                                    SettingsRepo.incomingShares.value = incoming.filterIndexed { i, _ -> i != idx }
                                    SettingsRepo.toastMessage.value = "已收下：新增 ${r.added} 条，重复跳过 ${r.skipped} 条"
                                }
                            }, small = true)
                            SolidButton("忽略", onClick = { SettingsRepo.incomingShares.value = incoming.filterIndexed { i, _ -> i != idx } }, small = true, accent = false)
                        }
                    }
                }
            }
        }

        // 批次胶囊卡片
        if (targetChar != null) {
            item {
                GlassSurface {
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Column {
                                Text("已去重暂存（条）", fontSize = 11.sp, color = p.sub)
                                Text("$rawTotal", fontSize = 34.sp, fontWeight = FontWeight.Light, color = p.ink)
                            }
                            Spacer(Modifier.width(14.dp))
                            Text("共 ${batches.size} 批导入记录\n归属「${targetChar.name}」", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        if (batches.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(batches.take(4).joinToString("   ") { "#${it.label.take(8)} +${it.added}" }, fontSize = 11.sp, color = p.faint)
                        }
                        if (rawTotal > 0) {
                            Spacer(Modifier.height(8.dp))
                            Text("重叠勾选也没关系，相同发言人+时间+内容会自动合并去重。超额勾选后可跨批接着导。", fontSize = 11.5.sp, color = p.sub)
                        }
                    }
                }
            }
        }

        // 操作入口
        item {
            SectionHeader("Import", "选择导入方式", "可以分多次导入同一个角色，回来按「完成并合并」")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassSurface(modifier = Modifier.weight(1f).height(136.dp), onClick = { fileLauncher.launch(arrayOf("*/*")) }, contentPadding = PaddingValues(12.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.FolderZip, contentDescription = null, tint = p.accent)
                        Spacer(Modifier.height(8.dp))
                        Text("导入文件", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = p.ink)
                        Spacer(Modifier.height(4.dp))
                        Text("压缩包或文本\n批量一次导入", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                GlassSurface(modifier = Modifier.weight(1f).height(136.dp), onClick = { imageLauncher.launch("image/*") }, contentPadding = PaddingValues(12.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.Collections, contentDescription = null, tint = p.accent)
                        Spacer(Modifier.height(8.dp))
                        Text("截图识字", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = p.ink)
                        Spacer(Modifier.height(4.dp))
                        Text("相册批量勾图\n本地离线识别", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                GlassSurface(modifier = Modifier.weight(1f).height(136.dp), onClick = { showPasteDialog = true }, contentPadding = PaddingValues(12.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = null, tint = p.accent)
                        Spacer(Modifier.height(8.dp))
                        Text("粘贴文本", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = p.ink)
                        Spacer(Modifier.height(4.dp))
                        Text("直接粘贴记录\n自动整理角色", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }

        if (busy) {
            item {
                GlassSurface {
                    Column {
                        Text(statusText, fontSize = 12.5.sp, color = p.ink, lineHeight = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { progressValue }, modifier = Modifier.fillMaxWidth(), color = p.accent, trackColor = p.hairline)
                        TextButton(onClick = { cancelOcr = true }) { Text("取消识别", fontSize = 12.sp, color = p.accent) }
                    }
                }
            }
        } else if (statusText.isNotBlank()) {
            item { InfoBanner(statusText) }
        }

        // 微信官方区间选择详细引导
        item {
            GlassSurface(onClick = { showWechatGuide = !showWechatGuide }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("微信里怎么导？4 步一批（不用一条条勾）", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = p.ink, modifier = Modifier.weight(1f))
                        Icon(if (showWechatGuide) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, tint = p.sub)
                    }
                    if (showWechatGuide) {
                        Spacer(Modifier.height(10.dp))
                        val steps = listOf(
                            "在微信聊天页长按任意一条消息 → 点「多选」（会自动勾上这条）。",
                            "往上滑动屏幕到想导到的位置，点底部弹出的「选择到这里」——整段几百条一下全选，不用挨个戳。",
                            "点底部「合并转发」（或转发箭头 → 更多）→ 在弹窗里找「其他应用」→ 选「solace」，直接发 ZIP 过来。",
                            "没装微信旧版本找不到「选择到这里」？也可用电脑微信导出 TXT 发给自己再传到手机选入，或用多选截图批量 OCR。"
                        )
                        steps.forEachIndexed { i, t ->
                            Row(modifier = Modifier.padding(vertical = 3.dp)) {
                                Text("0${i + 1}", color = p.accent, fontSize = 12.sp, fontFamily = YuwenType.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.width(26.dp))
                                Text(t, fontSize = 12.5.sp, color = p.ink, lineHeight = 19.sp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("提示：微信原生语音消息不允许转发，ZIP 主要包含文字和图片；想克隆声音请到「音色」页用授权录音或已导出的语音。", fontSize = 11.5.sp, color = p.accent, lineHeight = 17.sp)
                    }
                }
            }
        }

        // 指认发言人
        if (speakers.isNotEmpty() && targetChar != null) {
            item {
                SectionHeader("Who is who", "指认「谁是 TA，谁是你」", "必须指认，不然模型会把你自己说的话学成 TA 的语气")
            }
            if (speakers.any { it.first.startsWith("左侧") || it.first.startsWith("右侧") }) {
                item {
                    GlassSurface {
                        Column {
                            Text("识别到截图气泡位置（微信默认左对方、右自己）", fontSize = 12.5.sp, color = p.ink, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                SolidButton("左气泡是 TA · 右是我", onClick = {
                                    SettingsRepo.saveCharacter(targetChar.copy(speakerTa = "左侧气泡", speakerMe = "右侧气泡"))
                                    SettingsRepo.toastMessage.value = "已按左TA右我设置"
                                }, small = true)
                                SolidButton("反过来", onClick = {
                                    SettingsRepo.saveCharacter(targetChar.copy(speakerTa = "右侧气泡", speakerMe = "左侧气泡"))
                                    SettingsRepo.toastMessage.value = "已按右TA左我设置"
                                }, small = true, accent = false)
                            }
                        }
                    }
                }
            }
            items(speakers.take(8), key = { it.first }) { (sp, count) ->
                val samples = remember(sp, SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getSpeakerSamples(targetChar.id, sp, 2) }
                GlassSurface(contentPadding = PaddingValues(13.dp), tint = if (targetChar.speakerTa == sp) p.accentSoft else null, tintAlphaOverride = if (targetChar.speakerTa == sp) 0.7f else null) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sp, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f))
                            Text("$count 条", fontSize = 11.sp, color = p.sub)
                        }
                        if (samples.isNotEmpty()) Text("“${samples.joinToString(" / ").take(48)}”", fontSize = 11.5.sp, color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val isTa = targetChar.speakerTa == sp
                            val isMe = targetChar.speakerMe == sp
                            SolidButton(if (isTa) "✓ 这是 TA" else "这是 TA", onClick = { SettingsRepo.saveCharacter(targetChar.copy(speakerTa = sp)) }, small = true, accent = isTa)
                            SolidButton(if (isMe) "✓ 这是我" else "这是我", onClick = { SettingsRepo.saveCharacter(targetChar.copy(speakerMe = sp)) }, small = true, accent = false)
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(6.dp))
                val ready = targetChar.speakerTa.isNotBlank()
                SolidButton(
                    text = if (ready) "开始人格显影学习（生成语气卡 + 记忆）" else "请先在上方点一下「这是 TA」",
                    onClick = { if (ready) Nav.go("learn", targetChar.id) },
                    enabled = ready, modifier = Modifier.fillMaxWidth().height(50.dp)
                )
            }
        }
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("粘贴聊天记录") },
            text = {
                Column {
                    Text("支持「昵称: 内容」或带时间的多行格式。", fontSize = 12.sp, color = p.sub)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = pasteText, onValueChange = { pasteText = it }, minLines = 6, maxLines = 10, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = pasteText.isNotBlank(), onClick = {
                    showPasteDialog = false
                    scope.launch {
                        if (targetCharId.isBlank()) { SettingsRepo.toastMessage.value = "请先新建或选择一个角色"; return@launch }
                        val lines = withContext(Dispatchers.Default) { ImportParser.parseText("粘贴文本.txt", pasteText) }
                        if (lines.isEmpty()) { statusText = "没认出格式，试试每行写成「昵称：内容」"; return@launch }
                        val r = SettingsRepo.importParsedBatch(targetCharId, "粘贴文本", lines)
                        statusText = "✓ 粘贴导入完成：新增 ${r.added} 条，重复跳过 ${r.skipped} 条。记得在下方指认谁是 TA。"
                        pasteText = ""
                    }
                }) { Text("解析并暂存") }
            },
            dismissButton = { TextButton(onClick = { showPasteDialog = false }) { Text("取消") } }
        )
    }
}
