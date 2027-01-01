package com.yuwen.app.ui

import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yuwen.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

// ---------------- 酒馆角色卡导入 ----------------

suspend fun importTavernCardFromUri(ctx: android.content.Context, uri: Uri): Result<Pair<CharacterProfile, Int>> = withContext(Dispatchers.IO) {
    runCatching {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("读不到文件内容")
        val jsonText = if (bytes.size > 16 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) {
            TavernCard.extractCardJsonFromPng(bytes) ?: throw IllegalStateException("这张 PNG 里没有找到内嵌角色卡数据（tEXt chara）")
        } else String(bytes, Charsets.UTF_8)
        val (c0, worldList, _) = TavernCard.fromAnyJson(jsonText)
        val c = if (c0.speakerMe.isBlank()) c0.copy(speakerMe = "我") else c0
        SettingsRepo.saveCharacter(c)
        worldList.forEach { SettingsRepo.db.upsertWorldEntry(it.copy(characterId = c.id)) }
        val first = CardFields.read(c)[CardFields.KEY_FIRST].orEmpty().trim()
        if (first.isNotBlank()) {
            SettingsRepo.db.insertMessage(ChatMessage(UUID.randomUUID().toString(), c.id, "assistant", "text", first))
        }
        Pair(c, worldList.size)
    }
}

// ---------------- 表情包图渲染（支持 GIF 动图） ----------------

@Composable
fun StickerImage(path: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    AndroidView(
        modifier = modifier,
        factory = { c ->
            ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                adjustViewBounds = true
            }
        },
        update = { iv ->
            if (iv.tag != path) {
                iv.tag = path
                try {
                    val file = File(path)
                    if (!file.exists()) return@AndroidView
                    if (path.lowercase().endsWith(".gif") && Build.VERSION.SDK_INT >= 28) {
                        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file))
                        iv.setImageDrawable(drawable)
                        if (drawable is android.graphics.drawable.AnimatedImageDrawable) drawable.start()
                    } else {
                        iv.setImageURI(Uri.fromFile(file))
                    }
                } catch (_: Exception) {}
            }
        }
    )
}

// ---------------- 本地表情包库 ----------------

@Composable
fun StickerScreen(onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsRepo.dataVersion.intValue
    val stickers = remember(SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getStickers(false) }
    var importUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchTag by remember { mutableStateOf("") }
    var editTarget by remember { mutableStateOf<StickerItem?>(null) }
    var editTagText by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (!uris.isNullOrEmpty()) { importUris = uris; batchTag = "" }
    }

    ScreenScaffold(title = "表情包库", kicker = "Stickers", onBack = onBack) {
        InfoBanner("给 TA 一个本地表情包库：导入图片或动图打上情绪标签（如「委屈」「开心」「无语」），TA 聊天时觉得合适就会直接发这张图，0 Token、0 额外 API。")

        SolidButton("导入图片 / 动图（可多选）", onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth())

        val tags = stickers.map { it.tag }.distinct()
        if (tags.isNotEmpty()) {
            Text("当前标签：${tags.joinToString("、")}", fontSize = 12.sp, color = p.sub, lineHeight = 19.sp)
        }

        val grouped = stickers.groupBy { it.tag.ifBlank { "未标签" } }
        grouped.forEach { (tag, list) ->
            SectionHeader(tag, "$tag · ${list.size} 张")
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                list.forEach { s ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(96.dp).clip(RoundedCornerShape(12.dp)).background(p.surface).clickable { editTarget = s; editTagText = s.tag }.padding(6.dp)) {
                        StickerImage(s.path, Modifier.size(76.dp))
                        Spacer(Modifier.height(3.dp))
                        Text(s.tag, fontSize = 11.sp, color = p.sub, maxLines = 1)
                    }
                }
            }
        }

        if (stickers.isEmpty()) {
            Text("还没有表情包。建议先导入 5～20 张你最常用的微信收藏表情，标签统一好认就行。", fontSize = 13.sp, color = p.faint, modifier = Modifier.padding(vertical = 20.dp))
        }
    }

    if (importUris.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { importUris = emptyList() },
            title = { Text("给这批 ${importUris.size} 张图打标签") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    YuwenTextField(batchTag, { batchTag = it }, label = "情绪标签", placeholder = "例如：委屈 / 开心 / 晚安 / 抱抱", singleLine = true)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("开心", "委屈", "无语", "生气", "抱抱", "晚安", "哭哭", "吃瓜").forEach { t ->
                            FilterChip(selected = batchTag == t, onClick = { batchTag = t }, label = { Text(t, fontSize = 11.sp) })
                        }
                    }
                    Text("导入后也可以在列表里点单张图单独改标签。", fontSize = 11.sp, color = p.sub)
                }
            },
            confirmButton = {
                TextButton(enabled = batchTag.isNotBlank(), onClick = {
                    val tag = batchTag.trim()
                    val uris = importUris
                    importUris = emptyList()
                    scope.launch(Dispatchers.IO) {
                        var ok = 0
                        for (u in uris) {
                            val path = StickerStore.saveFromUri(ctx, u, tag)
                            if (path != null) {
                                SettingsRepo.db.upsertSticker(StickerItem(UUID.randomUUID().toString(), tag, path))
                                ok++
                            }
                        }
                        withContext(Dispatchers.Main) {
                            SettingsRepo.bumpData()
                            SettingsRepo.toastMessage.value = "已导入 $ok 张「$tag」表情包"
                        }
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { importUris = emptyList() }) { Text("取消") } }
        )
    }

    editTarget?.let { s ->
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("编辑表情标签") },
            text = { YuwenTextField(editTagText, { editTagText = it }, label = "标签", singleLine = true) },
            confirmButton = {
                TextButton(enabled = editTagText.isNotBlank(), onClick = {
                    SettingsRepo.db.upsertSticker(s.copy(tag = editTagText.trim()))
                    SettingsRepo.bumpData(); editTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        SettingsRepo.db.deleteSticker(s.id)
                        File(s.path).delete()
                        SettingsRepo.bumpData(); editTarget = null
                    }) { Text("删除这张", color = p.warningInk) }
                    TextButton(onClick = { editTarget = null }) { Text("取消") }
                }
            }
        )
    }
}

// ---------------- 世界书 ----------------

@Composable
fun WorldBookScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    SettingsRepo.dataVersion.intValue
    val char = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
    if (char == null) { LaunchedEffect(Unit) { onBack() }; return }
    val s = SettingsRepo.settings.value
    val entries = remember(SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getWorldEntries(char.id) }
    var editTarget by remember { mutableStateOf<WorldEntry?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var testInput by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<List<String>>(emptyList()) }

    ScreenScaffold(title = "世界书与情境触发", kicker = "World Book", onBack = onBack, trailing = {
        SolidButton("+ 新建", onClick = { editTarget = null; showEditor = true }, small = true)
    }) {
        GlassSurface {
            ToggleRow("启用世界书触发", "按关键词、粘性轮次、冷却与概率把设定插入对话", s.worldBookEnabled) { v -> SettingsRepo.updateSettings { it.copy(worldBookEnabled = v) } }
        }
        InfoBanner("怎么理解这些参数：\n· 扫描深度：只看最近 N 条消息里有没有关键词。\n· 粘性 Sticky：命中后连续保留几轮，不会聊一句就失忆。\n· 冷却 Cooldown：失效后再冷却几轮不再触发，避免整局刷屏。\n· 插入深度 AT_DEPTH：填 0 放进远处设定区；填 1～3 插到离最新回复最近的位置，TA 更听得进去（适合「今晚别熬夜」这类临时情境）。")

        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("触发模拟测试（不会消耗 Token）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                YuwenTextField(testInput, { testInput = it }, label = "假设用户刚说了这句话", placeholder = "例如：明天要去体检了", singleLine = true)
                SolidButton("看看会命中哪些条目", onClick = {
                    testResult = WorldBookEngine.previewHits(SettingsRepo.db, ctx, char, testInput)
                    if (testResult.isEmpty()) testResult = listOf("没有命中任何条目（常驻条目除外，检查关键词是否一致）")
                }, small = true)
                testResult.forEach { Text("· $it", fontSize = 12.5.sp, color = p.ink, lineHeight = 19.sp) }
            }
        }

        SectionHeader("Entries", "条目（${entries.size}）", "空角色归属的条目为全局条目，所有角色共享")
        entries.forEach { e ->
            GlassSurface(onClick = { editTarget = e; showEditor = true }, contentPadding = PaddingValues(14.dp)) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e.title.ifBlank { "未命名条目" }, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f))
                        TextButton(onClick = { SettingsRepo.db.deleteWorldEntry(e.id); SettingsRepo.bumpData() }) { Text("删除", fontSize = 11.sp, color = p.warningInk) }
                    }
                    Text(if (e.constant) "常驻注入" else "触发词：${e.keys}", fontSize = 12.sp, color = p.accent)
                    Spacer(Modifier.height(4.dp))
                    Text(e.content, fontSize = 13.sp, color = p.ink, maxLines = 3, lineHeight = 19.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        buildString {
                            append("深度 ${e.atDepth} · 扫描 ${e.scanDepth} 条 · Sticky ${e.sticky} · 冷却 ${e.cooldown} · 概率 ${e.probability}%")
                            if (e.characterId.isBlank()) append(" · 全局")
                        },
                        fontSize = 10.5.sp, color = p.faint
                    )
                }
            }
        }
    }

    if (showEditor) {
        val init = editTarget ?: WorldEntry(id = UUID.randomUUID().toString(), characterId = char.id)
        var title by remember { mutableStateOf(init.title) }
        var keys by remember { mutableStateOf(init.keys) }
        var content by remember { mutableStateOf(init.content) }
        var constant by remember { mutableStateOf(init.constant) }
        var scanDepth by remember { mutableFloatStateOf(init.scanDepth.toFloat()) }
        var atDepth by remember { mutableFloatStateOf(init.atDepth.toFloat()) }
        var sticky by remember { mutableFloatStateOf(init.sticky.toFloat()) }
        var cooldown by remember { mutableFloatStateOf(init.cooldown.toFloat()) }
        var prob by remember { mutableFloatStateOf(init.probability.toFloat()) }
        var isGlobal by remember { mutableStateOf(init.characterId.isBlank()) }

        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editTarget == null) "新建世界书条目" else "编辑世界书条目") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YuwenTextField(title, { title = it }, label = "条目标题", singleLine = true)
                    YuwenTextField(keys, { keys = it }, label = "触发关键词（逗号分隔，任一命中即可）", placeholder = "体检,医院,抽血", singleLine = true)
                    YuwenTextField(content, { content = it }, label = "要注入给 TA 的设定内容", minLines = 3)
                    ToggleRow("常驻设定（不需要关键词）", "", constant) { constant = it }
                    GlassSlider("只扫描最近消息条数", scanDepth, 1f..20f, { scanDepth = it }, "${scanDepth.toInt()}")
                    GlassSlider("插入深度 AT_DEPTH（0 = 设定区，1 = 紧贴最新消息）", atDepth, 0f..10f, { atDepth = it }, "${atDepth.toInt()}")
                    GlassSlider("命中后额外保留 Sticky 轮数", sticky, 0f..10f, { sticky = it }, "${sticky.toInt()} 轮")
                    GlassSlider("结束后冷却 Cooldown 轮数", cooldown, 0f..20f, { cooldown = it }, "${cooldown.toInt()} 轮")
                    GlassSlider("触发概率（小癖好可设 30%）", prob, 5f..100f, { prob = it }, "${prob.toInt()}%")
                    ToggleRow("所有角色共享（全局条目）", "关掉则只在「${char.name}」生效", isGlobal) { isGlobal = it }
                }
            },
            confirmButton = {
                TextButton(enabled = content.isNotBlank() && (constant || keys.isNotBlank()), onClick = {
                    SettingsRepo.db.upsertWorldEntry(init.copy(
                        characterId = if (isGlobal) "" else char.id, title = title.trim(), keys = keys.trim(), content = content.trim(),
                        constant = constant, scanDepth = scanDepth.toInt(), atDepth = atDepth.toInt(), sticky = sticky.toInt(),
                        cooldown = cooldown.toInt(), probability = prob.toInt()
                    ))
                    SettingsRepo.bumpData(); showEditor = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showEditor = false }) { Text("取消") } }
        )
    }
}

// ---------------- TA 的日记 ----------------

@Composable
fun DiaryScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsRepo.dataVersion.intValue
    val c = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
    if (c == null) { LaunchedEffect(Unit) { onBack() }; return }
    val s = SettingsRepo.settings.value
    val diaries = remember(SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getDiaries(c.id) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }
    var editDiary by remember { mutableStateOf<DiaryItem?>(null) }
    var editContent by remember { mutableStateOf("") }
    var editTitle by remember { mutableStateOf("") }

    fun triggerManual(date: String) {
        if (busy) return
        busy = true; statusMsg = "正在用杂活模型让 ${c.name} 写 ${date} 的日记…"
        scope.launch {
            val r = DiaryEngine.writeDiary(SettingsRepo.db, SettingsRepo.settings.value, SettingsRepo.apiKey.value, c, date, force = true)
            r.onSuccess { statusMsg = "✓ 已写好《${it.title}》，聊天时 TA 也会记得这天的心情" }
            r.onFailure { statusMsg = "没写成：${it.message}" }
            SettingsRepo.bumpData()
            busy = false
        }
    }

    ScreenScaffold(title = "${c.name} 的日记", kicker = "Diary", onBack = onBack) {
        InfoBanner("每天夜里（默认 23:45）TA 会用便宜的免费杂活模型，按自己的第一人称写一篇当天私密日记。不花主模型 Token；漏写的会在你打开 App 时自动补写。")

        GlassSurface {
            Column {
                ToggleRow("每天自己写日记", "关闭后不再自动写，已有日记仍保留", c.diaryEnabled) { on ->
                    SettingsRepo.saveCharacter(c.copy(diaryEnabled = on))
                    if (on) ProactiveEngine.scheduleDailyDiary(ctx)
                }
                if (c.diaryEnabled) {
                    GlassSlider("每天写日记时间（时）", s.diaryHour.toFloat(), 0f..23f, { h ->
                        SettingsRepo.updateSettings { it.copy(diaryHour = h.toInt()) }
                        ProactiveEngine.scheduleDailyDiary(ctx)
                    }, "${s.diaryHour} 点")
                    GlassSlider("分钟", s.diaryMinute.toFloat(), 0f..55f, { m ->
                        val mm = (m.toInt() / 5 * 5).coerceIn(0, 55)
                        SettingsRepo.updateSettings { it.copy(diaryMinute = mm) }
                        ProactiveEngine.scheduleDailyDiary(ctx)
                    }, "${s.diaryMinute} 分")
                }
            }
        }

        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("手动写 / 补写", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                val today = DiaryEngine.dateStr(System.currentTimeMillis())
                val yest = DiaryEngine.dateStr(System.currentTimeMillis() - 86400000L)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SolidButton(if (busy) "正在写…" else "写今天的日记", onClick = { triggerManual(today) }, small = true, enabled = !busy, modifier = Modifier.weight(1f))
                    SolidButton("补写昨天的", onClick = { triggerManual(yest) }, small = true, accent = false, enabled = !busy, modifier = Modifier.weight(1f))
                }
                if (statusMsg.isNotBlank()) Text(statusMsg, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                if (SettingsRepo.apiKey.value.isBlank()) Text("当前未填 API Key，无法调用模型写日记。", fontSize = 11.5.sp, color = p.warningInk)
            }
        }

        SectionHeader("Pages", "共 ${diaries.size} 篇")
        diaries.forEach { d ->
            GlassSurface {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(d.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                            Text("${DiaryEngine.displayDate(d.date)}" + (if (d.mood.isNotBlank()) " · 心情：${d.mood}" else "") + " · 关联 ${d.msgCount} 条聊天", fontSize = 11.5.sp, color = p.sub)
                        }
                        IconButton(onClick = { editDiary = d; editTitle = d.title; editContent = d.content }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Edit, contentDescription = "编辑", tint = p.sub, modifier = Modifier.size(17.dp))
                        }
                        IconButton(onClick = { SettingsRepo.db.deleteDiary(d.id); SettingsRepo.bumpData() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除", tint = p.faint, modifier = Modifier.size(17.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(d.content, fontSize = 14.sp, color = p.ink, lineHeight = 23.sp)
                }
            }
        }
        if (diaries.isEmpty()) {
            Text("还没有日记。写一篇试试，或者等到每天晚上自动生成。", fontSize = 13.sp, color = p.faint, modifier = Modifier.padding(vertical = 20.dp))
        }
    }

    editDiary?.let { d ->
        AlertDialog(
            onDismissRequest = { editDiary = null },
            title = { Text("修改这篇日记") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    YuwenTextField(editTitle, { editTitle = it }, label = "标题", singleLine = true)
                    YuwenTextField(editContent, { editContent = it }, label = "正文", minLines = 5)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    SettingsRepo.db.upsertDiary(d.copy(title = editTitle.trim(), content = editContent.trim()))
                    SettingsRepo.bumpData(); editDiary = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editDiary = null }) { Text("取消") } }
        )
    }
}

// ---------------- 角色卡设定与酒馆导入导出 ----------------

@Composable
fun CardEditScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsRepo.dataVersion.intValue
    val c = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
    if (c == null) { LaunchedEffect(Unit) { onBack() }; return }
    val cf = remember(c.id, c.personaJson) { CardFields.read(c) }

    var name by remember(c.id) { mutableStateOf(c.name) }
    var relation by remember(c.id) { mutableStateOf(c.relation) }
    var desc by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_DESC].orEmpty()) }
    var scenario by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_SCENARIO].orEmpty()) }
    var first by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_FIRST].orEmpty()) }
    var alts by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_ALTS].orEmpty()) }
    var example by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_EXAMPLE].orEmpty()) }
    var post by remember(c.id, c.personaJson) { mutableStateOf(cf[CardFields.KEY_POST].orEmpty()) }
    var taName by remember(c.id) { mutableStateOf(c.speakerMe) }
    var notes by remember(c.id) { mutableStateOf(c.notes) }

    fun save(silent: Boolean = false) {
        val updated = CardFields.apply(c.copy(
            name = name.trim().ifBlank { c.name }, relation = relation.trim(), speakerMe = taName.trim(),
            notes = notes.trim()
        ), mapOf(
            CardFields.KEY_DESC to desc, CardFields.KEY_SCENARIO to scenario, CardFields.KEY_FIRST to first,
            CardFields.KEY_ALTS to alts, CardFields.KEY_EXAMPLE to example, CardFields.KEY_POST to post
        ))
        SettingsRepo.saveCharacter(updated)
        if (!silent) SettingsRepo.toastMessage.value = "角色卡已保存"
    }

    val cardJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val fresh = SettingsRepo.db.getCharacter(charId) ?: c
            runCatching {
                ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(TavernCard.toV2(fresh, SettingsRepo.db).toString(2).toByteArray(Charsets.UTF_8)) }
                SettingsRepo.toastMessage.value = "角色卡 JSON 已导出"
            }.onFailure { SettingsRepo.toastMessage.value = "导出失败：${it.message}" }
        }
    }

    ScreenScaffold(title = "角色卡设定", kicker = "Character Card", onBack = onBack, trailing = {
        SolidButton("保存", onClick = { save() }, small = true)
    }) {
        InfoBanner("不用导入微信聊天记录也能玩：在这里直接写好 TA 的人设、场景与开场白就能开聊。如果导入过聊天记录学习，下面设定仍然优先级最高。支持网上常见的 SillyTavern 酒馆角色卡字段。")

        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                YuwenTextField(name, { name = it }, label = "角色名字", singleLine = true)
                YuwenTextField(relation, { relation = it }, label = "与你的关系", placeholder = "朋友 / 恋人 / 同学 / 同事", singleLine = true)
                YuwenTextField(taName, { taName = it }, label = "怎么称呼你（你的昵称）", placeholder = "例如：阿哲（角色卡里 {{user}} 会替换成它）", singleLine = true)
                YuwenTextField(desc, { desc = it }, label = "身份与性格设定（角色卡核心）", placeholder = "TA 是谁、做什么工作、性格底色、背景经历、你们怎么认识的……可写 {{char}} 和 {{user}}", minLines = 4)
                YuwenTextField(scenario, { scenario = it }, label = "当前场景", placeholder = "例如：深夜十一点，两个人刚加好友一周，正在微信上闲聊", minLines = 2)
                YuwenTextField(notes, { notes = it }, label = "额外补充规则（永远最高优先级）", placeholder = "例：TA 很怕冷场但不爱用表情包；绝不主动说教", minLines = 2)
            }
        }

        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                YuwenTextField(first, { first = it }, label = "开场白 first_mes", placeholder = "新建聊天时 TA 先对你说的第一句话", minLines = 2)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SolidButton("保存并把开场白发出来", onClick = {
                        save(silent = true)
                        val cleanFirst = first.replace("{{char}}", name).replace("{{user}}", taName.ifBlank { "你" }).trim()
                        if (cleanFirst.isNotBlank()) {
                            SettingsRepo.db.insertMessage(ChatMessage(UUID.randomUUID().toString(), c.id, "assistant", "text", cleanFirst))
                            SettingsRepo.toastMessage.value = "开场白已发到聊天页"
                            Nav.back()
                        } else SettingsRepo.toastMessage.value = "先写一句开场白"
                    }, small = true, modifier = Modifier.weight(1f))
                }
                YuwenTextField(alts, { alts = it }, label = "备选开场白（每行一个）", minLines = 2)
                YuwenTextField(example, { example = it }, label = "示例对话（模仿语气参考）", placeholder = "用户：在干嘛\n{{char}}：刚洗完澡，头发滴水呢\n...", minLines = 3)
                YuwenTextField(post, { post = it }, label = "后置指令（放在历史后，离生成最近）", placeholder = "例如：多用短句，不要每句末尾都加语气词。", minLines = 2)
            }
        }

        SectionHeader("Tavern V2", "酒馆角色卡互通", "导出兼容 SillyTavern 的标准卡（含世界书），导入在首页或导入页点「导入角色卡」")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SolidButton("保存并导出角色卡 (.json)", onClick = { save(silent = true); cardJsonLauncher.launch("${name.ifBlank { "角色" }}_角色卡.json") }, accent = false, small = true, modifier = Modifier.fillMaxWidth())
                SolidButton("导出内嵌角色卡图片 (.png)", onClick = {
                    save(silent = true)
                    scope.launch(Dispatchers.IO) {
                        try {
                            val fresh = SettingsRepo.db.getCharacter(charId) ?: c
                            val f = TavernCard.saveCardPngToDocuments(ctx, fresh, SettingsRepo.db)
                            withContext(Dispatchers.Main) { ChatExporter.shareFile(ctx, f, "image/png") }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { SettingsRepo.toastMessage.value = "导出失败：${e.message}" }
                        }
                    }
                }, accent = false, small = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
