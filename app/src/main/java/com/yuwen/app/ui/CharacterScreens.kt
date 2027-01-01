package com.yuwen.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.*
import kotlinx.coroutines.launch

fun createCharacterInternal(name: String, relation: String, notes: String, speakerTa: String = "", speakerMe: String = "", firstMes: String = ""): CharacterProfile {
    val id = java.util.UUID.randomUUID().toString()
    val c = CharacterProfile(
        id = id,
        name = name.trim().ifBlank { "未命名" },
        relation = relation.trim(),
        colorSeed = (0..99).random(),
        speakerTa = speakerTa.trim(),
        speakerMe = speakerMe.trim().ifBlank { "我" },
        notes = notes.trim(),
        usePcVoice = SettingsRepo.settings.value.ttsPreferPc
    )
    SettingsRepo.saveCharacter(c)
    val first = firstMes.trim()
    if (first.isNotEmpty()) {
        SettingsRepo.db.insertMessage(ChatMessage(java.util.UUID.randomUUID().toString(), id, "assistant", "text", first))
    }
    return c
}

@Composable
fun AvatarSeal(name: String, colorSeed: Int, size: androidx.compose.ui.unit.Dp = 50.dp) {
    val c = AVATAR_COLORS[(kotlin.math.abs(colorSeed)) % AVATAR_COLORS.size]
    Box(modifier = Modifier.size(size).background(c, CircleShape), contentAlignment = Alignment.Center) {
        Text(name.firstOrNull()?.toString() ?: "s", color = Color.White, fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun RolesTabContent(onOpenCreate: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val chars = SettingsRepo.characters.value
    SettingsRepo.dataVersion.intValue
    val key = SettingsRepo.apiKey.value
    val s = SettingsRepo.settings.value
    var importingCard by remember { mutableStateOf(false) }
    var manageChar by remember { mutableStateOf<CharacterProfile?>(null) }

    val cardPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            importingCard = true
            scope.launch {
                val r = importTavernCardFromUri(ctx, uri)
                importingCard = false
                r.onSuccess { (c, wCount) ->
                    SettingsRepo.toastMessage.value = "已导入角色卡「${c.name}」" + if (wCount > 0) "（含 $wCount 条世界书）" else ""
                    Nav.go("chat", c.id)
                }.onFailure { e -> SettingsRepo.toastMessage.value = "导入失败：${e.message}" }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 0.dp, bottom = 150.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    SolaceWordmark(fontSize = 36.sp, ink = p.ink)
                    Text(if (chars.isEmpty()) "角色与记忆仅保存在本机" else "${chars.size} 个角色 · 本地保存", color = p.sub, fontSize = 13.sp)
                }
                GlassIconButton(
                    icon = if (p.isDark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                    contentDescription = "切换深浅色",
                    onClick = {
                        val nextDark = !p.isDark
                        SettingsRepo.updateSettings { it.copy(themeIndex = if (nextDark) 1 else 0, followSystemTheme = false) }
                    },
                    size = 40.dp
                )
                Spacer(Modifier.width(8.dp))
                GlassIconButton(icon = Icons.Outlined.Add, contentDescription = "新建角色", onClick = onOpenCreate, size = 40.dp)
            }
        }

        if (key.isBlank()) {
            item {
                GlassSurface(onClick = { Nav.go("api") }, shape = RoundedCornerShape(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("接通模型就能开聊", color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text("已内置 GLM-5.4 / DeepSeek V4.1 / Kimi K3.1 最新型号 · Key 只存本机", color = p.sub, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                        Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.sub)
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SolidButton("设定角色卡创建", onClick = onOpenCreate, small = true, accent = false, modifier = Modifier.weight(1f))
                SolidButton(if (importingCard) "正在导入…" else "导入酒馆角色卡", onClick = { if (!importingCard) cardPicker.launch("*/*") }, small = true, accent = false, modifier = Modifier.weight(1f))
            }
            Text("微信聊天记录可导可不导 · 支持 .json 和带内嵌卡的 .png", fontSize = 11.sp, color = p.faint, modifier = Modifier.padding(top = 2.dp))
        }

        if (chars.isEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                GlassSurface(contentPadding = PaddingValues(24.dp), shape = RoundedCornerShape(20.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("从一张角色卡开始，或导入一段旧对话", color = p.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text("两种玩法随你选：直接写好 TA 的人设和开场白开聊；或者导入微信聊天记录，学 TA 真实的语气。", fontSize = 12.5.sp, color = p.sub, lineHeight = 20.sp)
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SolidButton("直接创建", onClick = onOpenCreate, small = true)
                            SolidButton("导入微信记录", onClick = { Nav.tab("tab_import") }, small = true, accent = false)
                        }
                    }
                }
            }
        } else {
            items(chars, key = { it.id }) { c ->
                GlassSurface(
                    onClick = { Nav.go("chat", c.id) },
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(15.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AvatarSeal(c.name, c.colorSeed, 50.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(c.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                                if (c.relation.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(c.relation, fontSize = 11.sp, color = p.sub, modifier = Modifier.background(p.accentSoft, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(c.summary.ifBlank { c.notes.ifBlank { "可直接聊天 · 详情页可补充设定" } }, fontSize = 12.5.sp, color = p.sub, maxLines = 2, lineHeight = 18.sp)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val memLabel = when (c.memoryMode) { 0 -> "记忆关"; 1 -> "只读"; else -> "记忆读写" }
                                TagPill(memLabel)
                                if (c.voiceEnabled) TagPill("声线开")
                                if (c.diaryEnabled) TagPill("日记")
                                if (c.proactiveEnabled) TagPill("主动消息")
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { manageChar = c }, modifier = Modifier.size(42.dp)) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除聊天", tint = p.sub, modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = { Nav.go("char_detail", c.id) }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = "详情", tint = p.faint)
                            }
                        }
                    }
                }
            }
        }
    }

    manageChar?.let { target ->
        AlertDialog(
            onDismissRequest = { manageChar = null },
            title = { Text("删除「${target.name}」？", fontWeight = FontWeight.SemiBold) },
            text = { Text("只清空聊天记录会保留角色与记忆；彻底删除会连同该角色的人设、记忆和日记一起删掉。") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = {
                        SettingsRepo.db.clearMessages(target.id)
                        SettingsRepo.bumpData()
                        manageChar = null
                        SettingsRepo.toastMessage.value = "已清空「${target.name}」的聊天记录"
                    }) { Text("清空聊天记录（保留角色）", color = p.ink) }
                    TextButton(onClick = {
                        SettingsRepo.db.deleteCharacter(target.id)
                        SettingsRepo.refreshCharacters()
                        SettingsRepo.bumpData()
                        manageChar = null
                        SettingsRepo.toastMessage.value = "已删除角色与聊天"
                    }) { Text("彻底删除角色与聊天", color = p.warningInk) }
                }
            },
            dismissButton = { TextButton(onClick = { manageChar = null }) { Text("取消") } }
        )
    }
}

@Composable
fun TagPill(text: String) {
    val p = LocalPalette.current
    Text(text, fontSize = 10.5.sp, color = p.sub, modifier = Modifier.background(p.hairline.copy(alpha = 0.45f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp), maxLines = 1)
}

@Composable
fun CreateCharacterDialog(onDismiss: () -> Unit, onCreated: (CharacterProfile, Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var relation by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var firstMes by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建一个角色") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                YuwenTextField(name, { name = it }, label = "TA 的称呼", placeholder = "例如：阿林 / 妈妈 / 小周", singleLine = true)
                YuwenTextField(relation, { relation = it }, label = "你们的关系（可选）", placeholder = "朋友 / 恋人 / 前任 / 家人", singleLine = true)
                YuwenTextField(notes, { notes = it }, label = "人设 / 性格补充（可选）", placeholder = "TA 嘴硬心软、生气时话变短……")
                YuwenTextField(firstMes, { firstMes = it }, label = "开场白（可选，填了 TA 会先发这句）", placeholder = "例如：刚下班，今天好累……")
                Text("微信记录导入是可选项：可以先直接开聊，随时再去「导入」页补导学习。", fontSize = 11.sp, color = pSub())
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val c = createCharacterInternal(name, relation, notes, firstMes = firstMes)
                    onCreated(c, false)
                }) { Text("直接开聊") }
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val c = createCharacterInternal(name, relation, notes, firstMes = firstMes)
                    onCreated(c, true)
                }) { Text("创建后去导入微信记录", fontSize = 12.sp) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun pSub(): Color = LocalPalette.current.sub

@Composable
fun CharacterDetailScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val chars = SettingsRepo.characters.value
    SettingsRepo.dataVersion.intValue
    val c = chars.firstOrNull { it.id == charId }
    if (c == null) { LaunchedEffect(Unit) { onBack() }; return }
    var name by remember(c.id) { mutableStateOf(c.name) }
    var relation by remember(c.id) { mutableStateOf(c.relation) }
    var notes by remember(c.id) { mutableStateOf(c.notes) }
    var speakerTa by remember(c.id) { mutableStateOf(c.speakerTa) }
    var speakerMe by remember(c.id) { mutableStateOf(c.speakerMe) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmClearRaw by remember { mutableStateOf(false) }
    var rawCount by remember(c.id, SettingsRepo.dataVersion.intValue) { mutableIntStateOf(SettingsRepo.db.countRaw(c.id)) }

    ScreenScaffold(title = c.name, kicker = "Character Profile", onBack = onBack) {
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AvatarSeal(c.name, c.colorSeed, 46.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(c.summary.ifBlank { c.relation.ifBlank { "角色档案" } }, fontSize = 13.sp, color = p.sub)
                        Text("本地原始记录 $rawCount 条 · 长期记忆 ${SettingsRepo.db.getMemories(c.id).size} 条", fontSize = 11.sp, color = p.faint)
                    }
                }
                YuwenTextField(name, { name = it }, label = "显示名字", singleLine = true)
                YuwenTextField(relation, { relation = it }, label = "你们的关系", singleLine = true)
                YuwenTextField(notes, { notes = it }, label = "手写补充设定（优先于 AI 推断）", placeholder = "例：TA 其实不爱回长句；我称呼 TA 宝宝")
                YuwenTextField(speakerTa, { speakerTa = it }, label = "记录里哪个昵称是 TA", singleLine = true)
                YuwenTextField(speakerMe, { speakerMe = it }, label = "记录里哪个昵称是你", singleLine = true)
                SolidButton("保存基础信息", onClick = {
                    SettingsRepo.saveCharacter(c.copy(name = name.trim().ifBlank { c.name }, relation = relation, notes = notes, speakerTa = speakerTa, speakerMe = speakerMe))
                    SettingsRepo.toastMessage.value = "已保存"
                }, modifier = Modifier.fillMaxWidth())
            }
        }

        SectionHeader("Play", "玩法与设定", "角色卡不依赖聊天记录，导入记录只是让它学得更像")
        GlassSurface(onClick = { Nav.go("card_edit", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Badge, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("角色卡设定 / 酒馆卡导出", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text("人设、场景、开场白、示例对话、世界书联动", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }
        GlassSurface(onClick = { Nav.go("world_book", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesomeMotion, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("世界书与情境触发", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text("关键词触发、Sticky/Cooldown、AT_DEPTH 深度注入", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }
        GlassSurface(onClick = { Nav.go("diary", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoStories, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("TA 的日记", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text(if (c.diaryEnabled) "每天自动写日记已开启" else "每天自动写日记已关闭", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }

        SectionHeader("Memory & Voice", "记忆、声线与重学")
        GlassSurface(onClick = { Nav.go("memory", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Bookmarks, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("记忆库 / 滚动摘要 / 黑名单", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text("当前：${when(c.memoryMode){0->"关闭";1->"只读";else->"读写"}}", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }
        GlassSurface(onClick = { Nav.go("voice", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.GraphicEq, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("声音克隆与语音条", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text(if (c.voiceEnabled) "已开启克隆声线（电脑/手机双通道）" else "未开启声线（可开启）", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }
        GlassSurface(onClick = { Nav.go("learn", c.id) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = p.ink)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("导入记录显影学习 / 重新学习", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = p.ink)
                    Text(if (rawCount > 0) "已有 $rawCount 条导入记录可学" else "还没有导入记录（可选，不导也能聊）", fontSize = 12.sp, color = p.sub)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.faint)
            }
        }

        SectionHeader("Export", "导出聊天记录", "导出文件保存在手机 Documents 目录，也可直接分享出去")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SolidButton("导出与 TA 的对话（TXT 可读版）", onClick = { ChatExporter.exportAndOffer(ctx, c, "chat") }, small = true, accent = false, modifier = Modifier.fillMaxWidth())
                SolidButton("导出完整角色档案（JSON，含记忆/日记/世界书）", onClick = { ChatExporter.exportAndOffer(ctx, c, "json") }, small = true, accent = false, modifier = Modifier.fillMaxWidth())
                SolidButton("导出导入的微信原始记录（TXT）", onClick = { ChatExporter.exportAndOffer(ctx, c, "raw") }, small = true, accent = false, modifier = Modifier.fillMaxWidth())
            }
        }

        Spacer(Modifier.height(10.dp))
        SolidButton("清空未学习原文缓存（$rawCount 条）", onClick = { confirmClearRaw = true }, accent = false, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        SolidButton("删除这个角色及其记忆", onClick = { confirmDelete = true }, accent = false, modifier = Modifier.fillMaxWidth())

        if (confirmClearRaw) {
            AlertDialog(
                onDismissRequest = { confirmClearRaw = false },
                title = { Text("清空原始记录缓存？") },
                text = { Text("会删除用于学习的原始聊天与导入批次记录（不影响已生成的聊天和已确认的记忆）。此操作不可恢复。") },
                confirmButton = { TextButton(onClick = { SettingsRepo.db.clearRawMessages(c.id); rawCount = 0; SettingsRepo.bumpData(); confirmClearRaw = false }) { Text("确认清空", color = p.warningInk) } },
                dismissButton = { TextButton(onClick = { confirmClearRaw = false }) { Text("取消") } }
            )
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("彻底删除「${c.name}」？") },
                text = { Text("将同步删除该角色的聊天历史、长期记忆、原始记录、世界书、摘要与日记，不可恢复（可先导出备份）。") },
                confirmButton = { TextButton(onClick = {
                    SettingsRepo.db.deleteCharacter(c.id)
                    SettingsRepo.refreshCharacters(); SettingsRepo.bumpData()
                    confirmDelete = false
                    Nav.back()
                }) { Text("彻底删除", color = p.warningInk) } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
            )
        }
    }
}
