package com.yuwen.app.ui

import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop

import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.*
import com.yuwen.app.music.LocalMusicPlayer
import com.yuwen.app.voice.VoicePlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 流式 JSON 扫描：把 segments 数组里已经完整闭合的 {...} 对象逐个挑出来 */
object StreamJsonObjectScanner {
    fun extractClosedObjects(accum: String): List<String> {
        val segIdx = accum.indexOf("\"segments\"")
        if (segIdx < 0) return emptyList()
        val arrStart = accum.indexOf('[', segIdx)
        if (arrStart < 0) return emptyList()
        val objs = mutableListOf<String>()
        var depth = 0
        var inStr = false
        var esc = false
        var objStart = -1
        for (i in arrStart + 1 until accum.length) {
            val ch = accum[i]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> { if (depth == 0) objStart = i; depth++ }
                '}' -> {
                    depth--
                    if (depth == 0 && objStart >= 0) objs.add(accum.substring(objStart, i + 1))
                    if (depth < 0) return objs
                }
                ']' -> if (depth == 0) return objs
            }
        }
        return objs
    }
}

private data class VoiceSynthItem(val seq: Int, val msgId: String, val deferred: Deferred<File?>)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val s = SettingsRepo.settings.value
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    SettingsRepo.dataVersion.intValue
    val char = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: remember(charId) { SettingsRepo.db.getCharacter(charId) }
    if (char == null) { LaunchedEffect(Unit) { onBack() }; return }

    var msgTick by remember { mutableIntStateOf(0) }
    val messages = remember(charId, msgTick) { SettingsRepo.db.getRecentMessages(charId, 200) }
    var input by remember(charId) { mutableStateOf(SettingsRepo.consumeDraft(charId)) }
    LaunchedEffect(charId, SettingsRepo.pendingDraft.value) {
        val d = SettingsRepo.consumeDraft(charId)
        if (d.isNotBlank()) input = if (input.isBlank()) d else "$input\n$d"
    }
    var busy by remember { mutableStateOf(false) }
    var busyHint by remember { mutableStateOf("正在输入…") }
    var failedDraft by remember { mutableStateOf("") }
    var pendingImage by remember { mutableStateOf<String?>(null) }
    var autoVoice by remember { mutableIntStateOf(SettingsRepo.settings.value.autoVoice) }
    var lastReceipt by remember { mutableStateOf<TokenReceipt?>(null) }
    var showReceipt by remember { mutableStateOf(false) }
    var actionMsg by remember { mutableStateOf<ChatMessage?>(null) }
    var playingPath by remember { mutableStateOf<String?>(null) }
    var regeneratingId by remember { mutableStateOf<String?>(null) }

    // 药盒与编辑
    var pillTick by remember { mutableIntStateOf(0) }
    val currentPill = remember(pillTick, SettingsRepo.pendingPills.value) { SettingsRepo.pendingPills.value[charId].orEmpty() }
    var pillFor by remember { mutableStateOf<ChatMessage?>(null) }
    var pillInput by remember { mutableStateOf("") }
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editText by remember { mutableStateOf("") }

    var showTopMenu by remember { mutableStateOf(false) }
    var confirmClearChat by remember { mutableStateOf(false) }
    var showBgDialog by remember { mutableStateOf(false) }
    var showStickerPanel by remember { mutableStateOf(false) }
    var expandedThoughts by remember { mutableStateOf(setOf<String>()) }
    val stickersAll = remember(SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getStickers(enabledOnly = true) }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }
    DisposableEffect(Unit) {
        val listener: (String?) -> Unit = { playingPath = it }
        VoicePlayer.addListener(listener)
        onDispose { VoicePlayer.removeListener(listener); VoicePlayer.stop(); LocalMusicPlayer.setDucking(false) }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            val path = SettingsRepo.importImageToPrivate(ctx, it)
            if (path != null) pendingImage = path else SettingsRepo.toastMessage.value = "图片读取失败"
        }
    }

    fun playVoiceFile(m: ChatMessage) {
        val f = File(m.audioPath)
        if (f.exists()) {
            LocalMusicPlayer.setDucking(SettingsRepo.settings.value.musicDuck)
            VoicePlayer.onComplete = { LocalMusicPlayer.setDucking(false) }
            VoicePlayer.play(f)
        } else SettingsRepo.toastMessage.value = "语音文件已被系统清理，可长按重新合成"
    }

    fun regenerateVoice(m: ChatMessage) {
        if (regeneratingId != null) return
        regeneratingId = m.id
        scope.launch {
            val s = SettingsRepo.settings.value
            val r = withContext(Dispatchers.IO) { VoicePlayer.synthesizeSmart(ctx, s, char, m.text, m.emotion) }
            regeneratingId = null
            r.onSuccess { (file, _) ->
                val d = wavDurationSec(file)
                val updated = m.copy(audioPath = file.absolutePath, durationSec = d)
                SettingsRepo.db.insertMessage(updated)
                msgTick++
                playVoiceFile(updated)
            }.onFailure { e -> SettingsRepo.toastMessage.value = "语音重生成失败：${e.message?.take(80)}" }
        }
    }

    fun insertMsg(m: ChatMessage) {
        SettingsRepo.db.insertMessage(m)
        msgTick++
    }

    fun nextTs(): Long = System.currentTimeMillis()

    /** 发送或重生成一条用户消息；reuseExistingUserMsg 非空表示已存在的 user 消息（重生成时不重复插库） */
    fun send(textRaw: String, forceVoice: Boolean = false, reuseExistingUserMsg: ChatMessage? = null) {
        val text = textRaw.trim()
        if ((text.isEmpty() && pendingImage == null && reuseExistingUserMsg == null) || busy) return
        VoicePlayer.stop()
        LocalMusicPlayer.setDucking(false)
        val s = SettingsRepo.settings.value
        val localImgPath = reuseExistingUserMsg?.imagePath?.ifBlank { pendingImage } ?: pendingImage
        val imgs = localImgPath?.let { listOfNotNull(SettingsRepo.imageToBase64Jpeg(it)) } ?: emptyList()
        pendingImage = null

        var musicEventNote = ""
        if (reuseExistingUserMsg == null && (text.startsWith("放") || text.startsWith("我想听") || text.contains("来一首"))) {
            val q = text.replace(Regex("^(帮我|请|给我)?(放|播放|来|我想听)(一首|点一首|首)?"), "").trim()
            if (q.isNotEmpty()) {
                LocalMusicPlayer.init(ctx)
                val idx = LocalMusicPlayer.findTrack(q)
                if (idx >= 0) {
                    LocalMusicPlayer.playAt(idx)
                    val t = LocalMusicPlayer.state.value.tracks[idx]
                    musicEventNote = "\n（系统实况：你刚刚用本地播放器放起了《${t.title}》${if (t.artist.isNotBlank()) " - ${t.artist}" else ""}，可自然接一句跟这首歌有关的话，不要生硬）"
                }
            }
        }

        val userMsg = reuseExistingUserMsg ?: ChatMessage(
            id = UUID.randomUUID().toString(), characterId = charId, role = "user",
            kind = if (localImgPath != null) "image" else "text",
            text = text.ifBlank { "（发来一张图片）" }, imagePath = localImgPath.orEmpty(), createdAt = System.currentTimeMillis()
        )
        if (reuseExistingUserMsg == null) insertMsg(userMsg)
        input = ""
        ProactiveEngine.onUserActive(ctx)

        if (SettingsRepo.apiKey.value.isBlank()) {
            failedDraft = text
            insertMsg(ChatMessage(
                id = UUID.randomUUID().toString(), characterId = charId, role = "notice", kind = "notice",
                text = "你刚才发的这句话已经存在手机里了，但还没填模型 API Key，所以 TA 暂时没法回话。下面按钮可以 1 分钟领到国内免费多模态 Key；填好后点「重新发这句」即可。", createdAt = nextTs() + 1
            ))
            return
        }

        failedDraft = ""
        busy = true
        busyHint = if (char.voiceEnabled && autoVoice > 0) "正在打字或准备语音…" else "正在输入…"
        val pillUsed = SettingsRepo.pendingPills.value[charId].orEmpty()

        scope.launch {
            var voiceOrder = 0
            val voiceItems = mutableListOf<VoiceSynthItem>()
            val synthSemaphore = Semaphore(2)
            val ttsJobResults = mutableMapOf<Int, Deferred<File?>>()
            val poppedObjects = ArrayList<String>()
            val poppedBubbleMsgs = HashMap<Int, ChatMessage>()
            var tsCursor = System.currentTimeMillis() + 2
            fun allocTs(): Long { tsCursor = maxOf(tsCursor + 2, System.currentTimeMillis()); return tsCursor }
            val firstMsgIdBox = arrayOf<String?>(null)
            val allowVoiceNow = (char.voiceEnabled && (if (forceVoice) 2 else autoVoice) > 0) || forceVoice

            suspend fun emitSegmentObj(objStr: String): Boolean {
                return try {
                    val o = JSONObject(objStr)
                    val typeRaw = o.optString("type", "text")
                    val emo = o.optString("emotion", "")
                    if (typeRaw == "sticker") {
                        val tag = o.optString("tag").ifBlank { o.optString("text") }.trim()
                        val st = if (s.memeEnabled && tag.isNotEmpty()) StickerStore.findForTag(SettingsRepo.db.getStickers(true), tag) else null
                        if (st != null && poppedBubbleMsgs.size < 6) {
                            val m = ChatMessage(UUID.randomUUID().toString(), charId, "assistant", "sticker", st.tag, imagePath = st.path, createdAt = allocTs(), innerThought = "")
                            if (firstMsgIdBox[0] == null) firstMsgIdBox[0] = m.id
                            insertMsg(m); poppedBubbleMsgs[poppedObjects.size] = m
                        }
                        true
                    } else {
                        val rawText = o.optString("text").trim()
                        if (rawText.isEmpty()) return false
                        val tClean = TextSanitizer.cleanDisplay(rawText, s.cleanStageActions)
                        if (tClean.isBlank()) return true
                        if (typeRaw == "voice" && allowVoiceNow) {
                            val ttsText = TextSanitizer.forTts(tClean).ifBlank { tClean }
                            val msgId = UUID.randomUUID().toString()
                            val m = ChatMessage(msgId, charId, "assistant", "voice_pending", tClean, emotion = emo, createdAt = allocTs(), promptTokens = 0)
                            if (firstMsgIdBox[0] == null) firstMsgIdBox[0] = msgId
                            insertMsg(m)
                            poppedBubbleMsgs[poppedObjects.size] = m
                            val seq = voiceOrder++
                            val deferred = scope.async(Dispatchers.IO) {
                                synthSemaphore.withPermit {
                                    busyHint = "正在合成语音…"
                                    val r = VoicePlayer.synthesizeSmart(ctx, SettingsRepo.settings.value, char, ttsText, emo)
                                    r.getOrNull()?.first
                                }
                            }
                            ttsJobResults[seq] = deferred
                            voiceItems.add(VoiceSynthItem(seq, msgId, deferred))
                        } else {
                            val (noTag, tags) = TextSanitizer.extractStickerTags(tClean)
                            if (noTag.isNotBlank()) {
                                val pieces = BubbleSplitter.split(noTag, s.shortBubble, 36)
                                pieces.forEach { piece ->
                                    if (poppedBubbleMsgs.size < 6) {
                                        val m = ChatMessage(UUID.randomUUID().toString(), charId, "assistant", "text", piece, createdAt = allocTs())
                                        if (firstMsgIdBox[0] == null) firstMsgIdBox[0] = m.id
                                        insertMsg(m); poppedBubbleMsgs[poppedObjects.size] = m
                                    }
                                }
                            }
                            tags.forEach { tag ->
                                val st = if (s.memeEnabled) StickerStore.findForTag(SettingsRepo.db.getStickers(true), tag) else null
                                if (st != null && poppedBubbleMsgs.size < 6) {
                                    insertMsg(ChatMessage(UUID.randomUUID().toString(), charId, "assistant", "sticker", st.tag, imagePath = st.path, createdAt = allocTs()))
                                }
                            }
                        }
                        if (s.bubbleTypingDelay && poppedBubbleMsgs.size > 1) delay((300 + tClean.length * 32L).coerceIn(360L, 1500L))
                        true
                    }
                } catch (_: Exception) { false }
            }

            try {
                val effectiveVoice = if (forceVoice) 2 else autoVoice
                val charForPrompt = if (forceVoice) char.copy(voiceEnabled = true) else char
                val bp = PersonaEngine.buildPrompt(SettingsRepo.db, s, charForPrompt, text + musicEventNote, imgs, effectiveVoice, pillText = pillUsed)

                val r = LlmClient.chatStream(s, SettingsRepo.apiKey.value, bp.turns, useLite = false, temperature = 0.88, maxTokens = 1400) { accum ->
                    val closed = StreamJsonObjectScanner.extractClosedObjects(accum)
                    while (poppedObjects.size < closed.size) {
                        val idx = poppedObjects.size
                        val objStr = closed[idx]
                        poppedObjects.add(objStr)
                        val ok = emitSegmentObj(objStr)
                        if (!ok) { poppedObjects.removeAt(idx); break }
                    }
                }

                r.onSuccess { lr ->
                    val promptT = if (lr.promptTokens > 0) lr.promptTokens else bp.receipt.totalPrompt
                    val cost = promptT / 1_000_000.0 * s.priceInPerM + lr.completionTokens / 1_000_000.0 * s.priceOutPerM
                    lastReceipt = bp.receipt.copy(totalPrompt = promptT, completion = lr.completionTokens, costCny = cost)
                    SettingsRepo.clearPill(charId); pillTick++

                    // 剩余未通过流式弹出的段（如兜底纯文本）统一补齐
                    val parsed = PersonaEngine.parseSegments(lr.text, bp.allowVoice, s)
                    if (poppedBubbleMsgs.isEmpty() && poppedObjects.isEmpty()) {
                        parsed.segments.forEachIndexed { idx, seg ->
                            var msg: ChatMessage? = null
                            when (seg.type) {
                                "sticker" -> {
                                    val st = StickerStore.findForTag(SettingsRepo.db.getStickers(true), seg.text)
                                    if (st != null) {
                                        msg = ChatMessage(UUID.randomUUID().toString(), charId, "assistant", "sticker", st.tag, imagePath = st.path, createdAt = allocTs())
                                    }
                                }
                                "voice" -> {
                                    val ttsText = TextSanitizer.forTts(seg.text).ifBlank { seg.text }
                                    val msgId = UUID.randomUUID().toString()
                                    val pm = ChatMessage(msgId, charId, "assistant", "voice_pending", seg.text, emotion = seg.emotion, createdAt = allocTs())
                                    msg = pm
                                    val seq = voiceOrder++
                                    val def = scope.async(Dispatchers.IO) {
                                        synthSemaphore.withPermit { VoicePlayer.synthesizeSmart(ctx, SettingsRepo.settings.value, char, ttsText, seg.emotion).getOrNull()?.first }
                                    }
                                    ttsJobResults[seq] = def
                                    voiceItems.add(VoiceSynthItem(seq, msgId, def))
                                }
                                else -> {
                                    msg = ChatMessage(UUID.randomUUID().toString(), charId, "assistant", "text", seg.text, createdAt = allocTs())
                                }
                            }
                            msg?.let { m ->
                                if (firstMsgIdBox[0] == null) firstMsgIdBox[0] = m.id
                                insertMsg(m)
                                if (idx > 0 && s.bubbleTypingDelay) delay((280 + seg.text.length * 30L).coerceIn(360L, 1400L))
                            }
                        }
                    }

                    // 把内心戏与 Token 回执一起写入本轮第一条气泡（避免后写覆盖先写的 innerThought）
                    val thought = parsed.innerThought
                    val fid = firstMsgIdBox[0]
                    val firstTarget = (if (fid != null) SettingsRepo.db.getRecentMessages(charId, 30).firstOrNull { it.id == fid } else null)
                        ?: poppedBubbleMsgs.values.firstOrNull()?.let { orig ->
                            SettingsRepo.db.getRecentMessages(charId, 30).firstOrNull { it.id == orig.id }
                        }
                    if (firstTarget != null) {
                        SettingsRepo.db.insertMessage(
                            firstTarget.copy(
                                innerThought = thought.ifBlank { firstTarget.innerThought },
                                promptTokens = if (firstTarget.promptTokens == 0) promptT else firstTarget.promptTokens,
                                completionTokens = if (firstTarget.completionTokens == 0) lr.completionTokens else firstTarget.completionTokens
                            )
                        )
                        msgTick++
                    }

                    // 按序号排队播语音（合成并发，播放严格排队）
                    if (voiceItems.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            var completedNotified = false
                            for (item in voiceItems.sortedBy { it.seq }) {
                                busyHint = "正在准备语音…"
                                val f = try { withTimeout(150000) { item.deferred.await() } } catch (_: Exception) { null }
                                val exist = SettingsRepo.db.getRecentMessages(charId, 200).firstOrNull { it.id == item.msgId }
                                if (f != null && f.exists()) {
                                    val updated = (exist ?: ChatMessage(item.msgId, charId, "assistant", "voice", "")).copy(
                                        kind = "voice", audioPath = f.absolutePath, durationSec = wavDurationSec(f)
                                    )
                                    SettingsRepo.db.insertMessage(updated)
                                    msgTick++
                                    busyHint = "正在播放语音…"
                                    LocalMusicPlayer.setDucking(s.musicDuck)
                                    VoicePlayer.play(f)
                                    var waited = 0L
                                    while (waited < 90000) {
                                        delay(200); waited += 200
                                        if (VoicePlayer.playingPath != f.absolutePath && waited > 600) break
                                    }
                                    LocalMusicPlayer.setDucking(false)
                                } else {
                                    val txt = exist ?: ChatMessage(item.msgId, charId, "assistant", "text", poppedObjects.getOrNull(item.seq).orEmpty())
                                    SettingsRepo.db.insertMessage(txt.copy(kind = "text", text = txt.text.ifBlank { "（语音没合成出来）" }))
                                    if (!completedNotified) {
                                        completedNotified = true
                                        SettingsRepo.toastMessage.value = "部分语音未合成，已回退为文字显示（可在音色页检查声线设置）"
                                    }
                                    msgTick++
                                }
                            }
                            busyHint = "正在输入…"
                        }
                    }

                    launch(Dispatchers.IO) {
                        PersonaEngine.maybeExtractMemories(SettingsRepo.db, s, SettingsRepo.apiKey.value, char, Pair(lr.promptTokens, lr.completionTokens))
                    }
                    if (SummaryEngine.needsSummary(SettingsRepo.db, s, char)) {
                        launch(Dispatchers.IO) { SummaryEngine.summarizeNow(SettingsRepo.db, s, SettingsRepo.apiKey.value, char, force = false) }
                    }
                    launch(Dispatchers.Default) { VectorMemory.indexRecentMessages(ctx, SettingsRepo.db, charId, maxPerRun = 60) }
                }.onFailure { e ->
                    // 请求失败时清理未完成的语音占位
                    voiceItems.forEach { it.deferred.cancel() }
                    voiceItems.forEach { item ->
                        SettingsRepo.db.getRecentMessages(charId, 300).firstOrNull { it.id == item.msgId }?.let {
                            SettingsRepo.db.insertMessage(it.copy(kind = "text", text = it.text))
                        }
                    }
                    msgTick++
                    val msg = e.message?.take(140) ?: "模型请求失败"
                    failedDraft = text
                    insertMsg(ChatMessage(id = UUID.randomUUID().toString(), characterId = charId, role = "notice", kind = "notice", text = "模型这次没接上：$msg", createdAt = nextTs() + 1))
                    SettingsRepo.toastMessage.value = msg
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    insertMsg(ChatMessage(id = UUID.randomUUID().toString(), characterId = charId, role = "notice", kind = "notice", text = "出错了：${e.message}", createdAt = nextTs() + 1))
                }
            } finally {
                busy = false
            }
        }
    }

    fun editAndResend(target: ChatMessage, newText: String) {
        if (busy || newText.isBlank()) return
        SettingsRepo.db.rollbackSummaryForCutoff(charId, target.createdAt)
        SettingsRepo.db.deleteMessagesFrom(charId, target.createdAt, includeTarget = true, excludeNotice = true)
        msgTick++
        send(newText)
    }

    fun regenerateAssistant(target: ChatMessage) {
        if (busy) return
        val allBefore = SettingsRepo.db.getAllMessages(charId).filter { it.createdAt <= target.createdAt && it.role != "notice" && it.kind != "notice" }
        val prevUser = allBefore.lastOrNull { it.role == "user" }
        if (prevUser == null) { SettingsRepo.toastMessage.value = "这句前面没有可重答的用户消息"; return }
        SettingsRepo.db.rollbackSummaryForCutoff(charId, target.createdAt)
        SettingsRepo.db.deleteMessagesFrom(charId, target.createdAt, includeTarget = true, excludeNotice = true)
        msgTick++
        send(prevUser.text, reuseExistingUserMsg = prevUser)
    }

    fun sendUserSticker(s: StickerItem) {
        val m = ChatMessage(UUID.randomUUID().toString(), charId, "user", "sticker", s.tag, imagePath = s.path, createdAt = nextTs())
        insertMsg(m)
        showStickerPanel = false
        send("我发了一个「${s.tag}」的表情包", reuseExistingUserMsg = m)
    }

    val chatBgBackdrop = rememberLayerBackdrop()
    val chatContentBackdrop = rememberLayerBackdrop()
    val chatBarBackdrop = rememberCombinedBackdrop(chatBgBackdrop, chatContentBackdrop)

    CompositionLocalProvider(LocalBackdrop provides chatBgBackdrop) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 背景层：供聊天气泡折射采样
        Box(modifier = Modifier.fillMaxSize().layerBackdrop(chatBgBackdrop)) {
            ChatBackground(settings = s, p = p)
        }

        // 消息流全屏贯穿顶栏与底栏下方（顶底悬浮玻璃实时折射滚动的消息）
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Spacer(Modifier.height(66.dp))
            Box(modifier = Modifier.weight(1f).fillMaxWidth().layerBackdrop(chatContentBackdrop)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 86.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("AI 生成内容，非真人本人", fontSize = 10.5.sp, color = p.faint)
                            if (char.catchphrases.isNotEmpty()) {
                                Spacer(Modifier.height(3.dp))
                                Text("口头禅：" + char.catchphrases.take(3).joinToString(" / "), fontSize = 11.sp, color = p.sub)
                            }
                        }
                    }
                    items(messages, key = { it.id }) { m ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (m.role == "notice" || m.kind == "notice") {
                                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp).yuwenGlass(LocalBackdrop.current, RoundedCornerShape(14.dp), tint = p.warningBg, tintAlphaOverride = 0.72f, shadowRadius = 3.dp)) {
                                    Text(m.text, color = p.warningInk, fontSize = 12.sp, lineHeight = 18.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SolidButton("去填免费 API Key", onClick = { Nav.go("api") }, small = true)
                                        SolidButton("重新发这句", onClick = { val prevUser = messages.lastOrNull { it.role == "user" }; if (prevUser != null) send(prevUser.text, reuseExistingUserMsg = prevUser) }, small = true, accent = false)
                                    }
                                }
                                return@items
                            }
                            if (m.innerThought.isNotBlank() && m.role != "user") {
                                val open = expandedThoughts.contains(m.id)
                                Box(
                                    modifier = Modifier.padding(start = 40.dp, bottom = 4.dp).clip(RoundedCornerShape(10.dp))
                                        .background(if (open) p.accentSoft else Color.Transparent)
                                        .clickable { expandedThoughts = if (open) expandedThoughts - m.id else expandedThoughts + m.id }
                                        .padding(horizontal = if (open) 10.dp else 4.dp, vertical = if (open) 8.dp else 2.dp)
                                ) {
                                    Text(
                                        text = if (open) "${m.innerThought}\n（点击收起）" else "内心戏 · 轻触查看",
                                        fontSize = 11.sp, color = if (open) p.ink else p.faint, lineHeight = 16.sp
                                    )
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = if (m.role == "user") Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
                                if (m.role != "user") {
                                    AvatarSeal(char.name, char.colorSeed, 30.dp)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Box(modifier = Modifier.widthIn(max = 272.dp)) {
                                    if (m.kind == "sticker") {
                                        Box(modifier = Modifier.size(124.dp).clip(RoundedCornerShape(14.dp)).clickable { actionMsg = m }) {
                                            StickerImage(m.imagePath, Modifier.fillMaxSize())
                                        }
                                    } else if (m.role == "user") {
                                        Box(
                                            modifier = Modifier
                                                .yuwenGlass(
                                                    LocalBackdrop.current,
                                                    RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp),
                                                    tint = p.userBubble,
                                                    tintAlphaOverride = if (p.isDark) 0.58f else 0.46f,
                                                    shadowRadius = 6.dp,
                                                    isBubble = true
                                                )
                                                .combinedClickable(onClick = { actionMsg = m }, onLongClick = { actionMsg = m })
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Column {
                                                if (m.kind == "image" && m.imagePath.isNotBlank()) LocalImagePreview(m.imagePath)
                                                if (m.text.isNotBlank() && m.kind != "image") Text(m.text, color = p.userInk, fontSize = 15.sp, lineHeight = 21.sp)
                                            }
                                        }
                                    } else {
                                        when (m.kind) {
                                            "voice", "voice_pending" -> {
                                                val active = playingPath == m.audioPath && m.audioPath.isNotBlank()
                                                Column {
                                                    Box(
                                                        modifier = Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp), tint = p.taBubble, isBubble = true, shadowRadius = 8.dp)
                                                            .combinedClickable(
                                                                onClick = { if (m.kind == "voice") { if (active) { VoicePlayer.stop(); LocalMusicPlayer.setDucking(false) } else playVoiceFile(m) } },
                                                                onLongClick = { actionMsg = m }
                                                            )
                                                            .padding(horizontal = 14.dp, vertical = 10.dp)
                                                    ) {
                                                        Column {
                                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                                if (m.kind == "voice_pending") {
                                                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = p.accent)
                                                                } else {
                                                                    Icon(if (active) Icons.Outlined.StopCircle else Icons.Outlined.PlayArrow, contentDescription = "播放", tint = p.accent, modifier = Modifier.size(24.dp))
                                                                }
                                                                Spacer(Modifier.width(8.dp))
                                                                WaveformBars(m.id, active)
                                                                Spacer(Modifier.width(8.dp))
                                                                Text(if (m.kind == "voice_pending") "合成中" else "${m.durationSec}″", fontSize = 12.sp, color = p.sub, fontFamily = YuwenType.Mono)
                                                            }
                                                            Spacer(Modifier.height(4.dp))
                                                            Text(m.text, fontSize = 12.5.sp, color = p.ink, lineHeight = 18.sp)
                                                        }
                                                    }
                                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 6.dp, top = 2.dp)) {
                                                        Text("AI 合成语音" + if (m.emotion.isNotBlank()) " · ${m.emotion}" else "", fontSize = 9.5.sp, color = p.faint)
                                                        Text(" · ${if (regeneratingId == m.id) "重生成中…" else "重生成"}", fontSize = 9.5.sp, color = p.sub, modifier = Modifier.clickable { regenerateVoice(m) })
                                                    }
                                                }
                                            }
                                            "image" -> {
                                                Box(modifier = Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(20.dp), tint = p.taBubble, isBubble = true).clickable { actionMsg = m }.padding(8.dp)) {
                                                    LocalImagePreview(m.imagePath)
                                                }
                                            }
                                            else -> {
                                                Box(
                                                    modifier = Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp), tint = p.taBubble, isBubble = true, shadowRadius = 8.dp)
                                                        .combinedClickable(onClick = { actionMsg = m }, onLongClick = { actionMsg = m })
                                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                                ) {
                                                    Text(m.text, color = p.ink, fontSize = 15.sp, lineHeight = 21.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (busy) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AvatarSeal(char.name, char.colorSeed, 30.dp)
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(16.dp), tint = p.taBubble, isBubble = true, shadowRadius = 6.dp)
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(busyHint, color = p.sub, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 悬浮顶栏：液态玻璃，折射下方滚过的消息
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxWidth()
                .height(50.dp)
                .yuwenGlass(chatBarBackdrop, RoundedCornerShape(26.dp), tint = p.surface, tintAlphaOverride = null, shadowRadius = 0.dp, refractBackdrop = true)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(modifier = Modifier.align(Alignment.CenterStart).padding(start = 2.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = p.ink)
                }
            }
            Column(
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { Nav.go("char_detail", charId) }.padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(char.name, color = p.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(if (busy) busyHint else "在线", color = p.sub, fontSize = 10.sp, maxLines = 1)
            }
            Box(modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp)) {
                IconButton(onClick = { showTopMenu = true }, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.Outlined.MoreHoriz, contentDescription = "更多", tint = p.ink)
                }
                DropdownMenu(expanded = showTopMenu, onDismissRequest = { showTopMenu = false }) {
                    DropdownMenuItem(text = { Text("聊天背景") }, onClick = { showTopMenu = false; showBgDialog = true })
                    DropdownMenuItem(text = { Text("清空当前聊天记录") }, onClick = { confirmClearChat = true })
                    DropdownMenuItem(text = { Text("角色详情与设定") }, onClick = { showTopMenu = false; Nav.go("char_detail", charId) })
                    DropdownMenuItem(text = { Text("记忆库与滚动摘要") }, onClick = { showTopMenu = false; Nav.go("memory", charId) })
                    DropdownMenuItem(text = { Text("TA 的日记") }, onClick = { showTopMenu = false; Nav.go("diary", charId) })
                    DropdownMenuItem(text = { Text("角色卡 / 酒馆卡") }, onClick = { showTopMenu = false; Nav.go("card_edit", charId) })
                    DropdownMenuItem(text = { Text("世界书") }, onClick = { showTopMenu = false; Nav.go("world_book", charId) })
                    DropdownMenuItem(text = { Text("声音克隆与音色") }, onClick = { showTopMenu = false; Nav.go("voice", charId) })
                    DropdownMenuItem(text = { Text("表情包库") }, onClick = { showTopMenu = false; Nav.go("stickers") })
                    DropdownMenuItem(text = { Text("导出聊天记录 .txt") }, onClick = { showTopMenu = false; ChatExporter.exportAndOffer(ctx, char, "chat") })
                    DropdownMenuItem(text = { Text("导出完整备份 .json") }, onClick = { showTopMenu = false; ChatExporter.exportAndOffer(ctx, char, "json") })
                    DropdownMenuItem(text = { Text("Token 小票") }, onClick = { showTopMenu = false; showReceipt = !showReceipt })
                }
            }
        }

        if (confirmClearChat) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmClearChat = false },
                title = { Text("清空当前聊天记录？", fontWeight = FontWeight.SemiBold) },
                text = { Text("只删除聊天消息，保留角色人设与已学记忆。") },
                confirmButton = {
                    TextButton(onClick = {
                        SettingsRepo.db.clearMessages(charId)
                        msgTick++
                        SettingsRepo.bumpData()
                        confirmClearChat = false
                        SettingsRepo.toastMessage.value = "已清空当前聊天记录"
                    }) { Text("清空", color = p.warningInk) }
                },
                dismissButton = { TextButton(onClick = { confirmClearChat = false }) { Text("取消") } }
            )
        }

        if (showReceipt) {
            val rc = lastReceipt
            Box(
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 14.dp, end = 14.dp)
            ) {
                GlassSurface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), backdropOverride = chatBgBackdrop) {
                    Column {
                        Text("本轮 Token 拆解", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                        Spacer(Modifier.height(4.dp))
                        if (rc == null) Text("发一条消息后生成。", fontSize = 12.sp, color = p.sub)
                        else {
                            Text("人格 ${rc.systemTokens} · 记忆 ${rc.memoryTokens} · 历史 ${rc.historyTokens} · 输入 ${rc.userTokens}", fontSize = 11.sp, color = p.sub)
                            Text("合计 ${rc.totalPrompt} / ${rc.completion} tok · ¥${"%.5f".format(rc.costCny)}", fontSize = 11.sp, color = p.ink)
                        }
                    }
                }
            }
        }

        // 底部悬浮输入区（无死白底块，玻璃悬浮在消息之上）
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
        ) {
            if (currentPill.isNotBlank()) {
                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.accentSoft).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("药丸：$currentPill", fontSize = 11.5.sp, color = p.ink, modifier = Modifier.weight(1f), maxLines = 2)
                    Text("取消", fontSize = 11.5.sp, color = p.sub, modifier = Modifier.clickable { SettingsRepo.clearPill(charId); pillTick++ }.padding(start = 10.dp))
                }
            }
            if (showStickerPanel) {
                GlassSurface(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).padding(bottom = 8.dp),
                    shape = RoundedCornerShape(22.dp), backdropOverride = chatBgBackdrop, contentPadding = PaddingValues(12.dp)
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("点一张发给 TA", fontSize = 12.sp, color = p.sub, modifier = Modifier.weight(1f))
                            Text("管理", fontSize = 12.sp, color = p.ink, modifier = Modifier.clickable { showStickerPanel = false; Nav.go("stickers") })
                        }
                        Spacer(Modifier.height(6.dp))
                        if (stickersAll.isEmpty()) Text("表情包库还是空的，点右上角「管理」添加。", fontSize = 12.sp, color = p.faint)
                        else {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                stickersAll.forEach { st ->
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(68.dp).clickable { sendUserSticker(st) }) {
                                        StickerImage(st.path, Modifier.size(54.dp))
                                        Text(st.tag, fontSize = 10.sp, color = p.sub, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (pendingImage != null) {
                Row(modifier = Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.surface.copy(alpha = 0.85f)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    LocalImagePreview(pendingImage!!, size = 48.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("已选图片，发送给 TA 看", fontSize = 11.sp, color = p.sub, modifier = Modifier.weight(1f))
                    Text("移除", fontSize = 11.sp, color = p.accent, modifier = Modifier.clickable { pendingImage = null })
                }
            }
            if (messages.none { it.role != "notice" && it.kind != "notice" }) {
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(listOf("今天有点累", "你在干嘛呢", "突然想你了", "陪我聊会儿")) { q ->
                        Box(
                            modifier = Modifier.yuwenGlass(chatBgBackdrop, RoundedCornerShape(18.dp), tint = p.surface, tintAlphaOverride = 0.4f, shadowRadius = 6.dp)
                                .clickable(enabled = !busy) { send(q) }.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(q, fontSize = 11.5.sp, color = p.ink)
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .yuwenGlass(chatBarBackdrop, RoundedCornerShape(28.dp), tint = p.surface, tintAlphaOverride = null, shadowRadius = 0.dp, refractBackdrop = true)
                    .padding(horizontal = 4.dp, vertical = 3.dp)
            ) {
                IconButton(onClick = { showStickerPanel = !showStickerPanel }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Mood, contentDescription = "发本地表情包", tint = if (showStickerPanel) p.ink else p.sub, modifier = Modifier.size(21.dp))
                }
                IconButton(onClick = { imagePicker.launch("image/*") }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Image, contentDescription = "发图片", tint = p.sub, modifier = Modifier.size(21.dp))
                }
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("发消息给 ${char.name}…", color = p.sub, fontSize = 14.sp) },
                    maxLines = 4,
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent, cursorColor = p.ink
                    ),
                    textStyle = LocalTextStyle.current.copy(color = p.ink, fontSize = 14.5.sp)
                )
                IconButton(
                    onClick = {
                        val next = (autoVoice + 1) % 3; autoVoice = next
                        SettingsRepo.updateSettings { it.copy(autoVoice = next) }
                        SettingsRepo.toastMessage.value = when(next){0->"自动语音已关";1->"自动语音：偶尔发";else->"自动语音：优先发"}
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(if (autoVoice == 0) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp, contentDescription = "自动语音频率", tint = if (autoVoice > 0) p.ink else p.faint, modifier = Modifier.size(20.dp))
                }
                Box(
                    modifier = Modifier.size(38.dp).clip(CircleShape).background(if (!busy) p.ink else p.faint).clickable(enabled = !busy) { send(input, forceVoice = false) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "发送", tint = if (p.isDark) Color(0xFF111114) else Color.White, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
    }

    if (showBgDialog) {
        ChatBackgroundDialog(
            s = s,
            onPickPreset = { idx -> SettingsRepo.updateSettings { it.copy(chatBgPreset = idx) } },
            onPickImage = { path -> SettingsRepo.updateSettings { it.copy(chatBgPreset = 5, chatBgImagePath = path) } },
            onOverlayChange = { v -> SettingsRepo.updateSettings { it.copy(chatBgOverlay = v) } },
            onDismiss = { showBgDialog = false }
        )
    }

    // 长按 TA 气泡直接挂药丸
    pillFor?.let { target ->
        AlertDialog(
            onDismissRequest = { pillFor = null },
            title = { Text("给 ${char.name} 挂一颗纠偏药丸") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("只对下一次回复生效，用完自动消失，不改长期性格。", fontSize = 12.sp, color = p.sub)
                    Text("TA 刚说：${target.text.take(70)}", fontSize = 12.sp, color = p.faint)
                    FlowRowChips(listOf("太油了，正常点说话", "别用书面语/排比句", "说重点，别啰嗦", "语气软一点", "别老撒娇", "多用短句，像微信那样"), onPick = { pillInput = it })
                    YuwenTextField(pillInput, { pillInput = it }, label = "自定义纠偏（也可点上面快捷标签）", minLines = 2)
                }
            },
            confirmButton = {
                TextButton(enabled = pillInput.isNotBlank(), onClick = {
                    SettingsRepo.setPill(charId, pillInput); pillTick++; pillFor = null
                    SettingsRepo.toastMessage.value = "药丸已挂上，下一条回复生效"
                }) { Text("挂上药丸") }
            },
            dismissButton = { TextButton(onClick = { pillFor = null }) { Text("取消") } }
        )
    }

    actionMsg?.let { target ->
        AlertDialog(
            onDismissRequest = { actionMsg = null },
            title = { Text("消息操作") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(target.text.take(120), fontSize = 12.sp, color = p.sub)
                    TextButton(onClick = { clipboard.setText(AnnotatedString(target.text)); actionMsg = null }) { Text("复制文字") }
                    if (target.role == "assistant") {
                        TextButton(onClick = { actionMsg = null; pillFor = target; pillInput = "" }) { Text("挂一颗纠偏药丸（只管下一条）") }
                        TextButton(onClick = { actionMsg = null; regenerateAssistant(target) }) { Text("重新生成这句（删后续重答）") }
                    } else {
                        TextButton(onClick = { actionMsg = null; editTarget = target; editText = target.text }) { Text("编辑这条并从这里重聊", color = p.accent) }
                    }
                    TextButton(onClick = {
                        SettingsRepo.db.upsertMemory(MemoryItem(UUID.randomUUID().toString(), charId, target.text, "片段", pinned = false, source = if (target.role == "user") "用户原话" else "${char.name}原话"))
                        SettingsRepo.toastMessage.value = "已收进长期记忆库"
                        actionMsg = null
                    }) { Text("收进长期记忆库") }
                    TextButton(onClick = {
                        SettingsRepo.db.rollbackSummaryForCutoff(charId, target.createdAt)
                        SettingsRepo.db.deleteMessage(target.id); msgTick++; actionMsg = null
                    }) { Text("删除这条消息", color = p.warningInk) }
                }
            },
            confirmButton = { TextButton(onClick = { actionMsg = null }) { Text("关闭") } }
        )
    }

    editTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("编辑并重聊") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YuwenTextField(editText, { editText = it }, label = "修改你说的话", minLines = 3)
                    Text("将删除这条之后已聊的内容并让 TA 重新回复，滚动摘要也会自动回退到删改前的版本。", fontSize = 11.5.sp, color = p.warningInk)
                }
            },
            confirmButton = {
                TextButton(enabled = editText.isNotBlank(), onClick = { val t = target; editTarget = null; editAndResend(t, editText) }) { Text("保存并重聊") }
            },
            dismissButton = { TextButton(onClick = { editTarget = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun FlowRowChips(items: List<String>, onPick: (String) -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(3).forEach { rowItems ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowItems.forEach { item ->
                    Box(modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(p.accentSoft).clickable { onPick(item) }.padding(horizontal = 6.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
                        Text(item, fontSize = 10.5.sp, color = p.ink, maxLines = 1)
                    }
                }
            }
        }
    }
}

private fun wavDurationSec(file: File): Int = try {
    val (samples, sr) = com.yuwen.app.voice.WavUtil.readWavFile(file)
    maxOf(1, (samples.size.toFloat() / sr.coerceAtLeast(1)).toInt())
} catch (_: Exception) { 3 }

@Composable
fun WaveformBars(seed: String, active: Boolean) {
    val p = LocalPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp), verticalAlignment = Alignment.CenterVertically) {
        val h = seed.hashCode()
        for (i in 0 until 13) {
            val barH = (8 + (kotlin.math.abs(h + i * 31) % 17)).dp
            Box(modifier = Modifier.size(width = 2.5.dp, height = barH).clip(RoundedCornerShape(2.dp)).background(if (active) p.accent else p.sub.copy(alpha = 0.65f)))
        }
    }
}

@Composable
fun LocalImagePreview(path: String, size: androidx.compose.ui.unit.Dp? = null) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            try {
                android.graphics.BitmapFactory.decodeFile(path)?.let { b ->
                    val scale = minOf(1f, 600f / maxOf(b.width, b.height))
                    val sb = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
                    sb.asImageBitmap()
                }
            } catch (_: Exception) { null }
        }
    }
    bmp?.let {
        Image(
            bitmap = it, contentDescription = "图片",
            modifier = (if (size != null) Modifier.size(size) else Modifier.fillMaxWidth().heightIn(max = 230.dp)).clip(RoundedCornerShape(12.dp))
        )
    }
}

@Composable
fun MemoryScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsRepo.dataVersion.intValue
    val c = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
    if (c == null) { LaunchedEffect(Unit) { onBack() }; return }
    var tick by remember { mutableIntStateOf(0) }
    val all = remember(c.id, tick, SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getMemories(c.id) }
    val activeSum = remember(c.id, tick, SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getActiveSummary(c.id) }
    val sumHistory = remember(c.id, tick, SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getSummaryHistory(c.id, 12) }
    val blacklist = remember(c.id, tick, SettingsRepo.dataVersion.intValue) { SettingsRepo.db.getMemoryBlacklist(c.id) }
    var sumBusy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var editTarget by remember { mutableStateOf<MemoryItem?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDeleteTarget by remember { mutableStateOf<MemoryItem?>(null) }

    val filtered = all.filter { query.isBlank() || it.content.contains(query, ignoreCase = true) || it.category.contains(query) }

    ScreenScaffold(title = "记忆库", kicker = c.name, onBack = onBack, trailing = { SolidButton("+ 添加", onClick = { showAdd = true }, small = true) }) {
        GlassSurface(contentPadding = PaddingValues(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "关闭", 1 to "只读", 2 to "读写").forEach { (m, label) ->
                    val sel = c.memoryMode == m
                    Box(
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (sel) p.ink else Color.Transparent)
                            .clickable { SettingsRepo.saveCharacter(c.copy(memoryMode = m)); SettingsRepo.toastMessage.value = "记忆模式已切换为「$label」" }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = if (sel) p.canvas else p.sub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        Text(
            when (c.memoryMode) {
                0 -> "关闭：聊天既不读取也不写入长期记忆与滚动摘要。"
                1 -> "只读：聊天时会参考下方记忆，但不会自动新增。"
                else -> "读写：聊天参考相关记忆，每 5 轮自动沉淀事实，攒够聊天自动滚动摘要。"
            }, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp
        )

        // 滚动摘要卡
        SectionHeader("Summary", "滚动摘要（可冻结、删改自动回退）")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleRow("启用滚动摘要", "攒够条数后压缩旧对话为前情摘要，节省 Token", SettingsRepo.settings.value.summaryEnabled) { v ->
                    SettingsRepo.updateSettings { it.copy(summaryEnabled = v) }
                }
                ToggleRow("冻结当前摘要", "开启后不再自动更新，方便你改剧情时不被覆盖", c.summaryFrozen) { v ->
                    SettingsRepo.saveCharacter(c.copy(summaryFrozen = v))
                }
                if (activeSum != null) {
                    Text("当前生效摘要（截至 ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(activeSum.lastMsgTime))}）：", fontSize = 11.sp, color = p.faint)
                    Text(activeSum.content, fontSize = 13.sp, color = p.ink, lineHeight = 20.sp)
                } else Text("还没有摘要。聊满 ${SettingsRepo.settings.value.summaryEveryMsgs} 条新对话后自动生成，或手动点下方按钮。", fontSize = 12.5.sp, color = p.sub)
                SolidButton(if (sumBusy) "正在压缩…" else "立即更新滚动摘要", onClick = {
                    if (sumBusy) return@SolidButton
                    sumBusy = true
                    scope.launch {
                        val r = SummaryEngine.summarizeNow(SettingsRepo.db, SettingsRepo.settings.value, SettingsRepo.apiKey.value, c, force = true)
                        r.onSuccess { SettingsRepo.toastMessage.value = "滚动摘要已更新" }
                        r.onFailure { SettingsRepo.toastMessage.value = it.message ?: "更新失败" }
                        tick++; SettingsRepo.bumpData(); sumBusy = false
                    }
                }, small = true, enabled = !sumBusy)
                if (sumHistory.size > 1) {
                    Text("历史版本（点一下回滚到该版本）：", fontSize = 11.sp, color = p.sub)
                    sumHistory.take(6).forEach { h ->
                        Text(
                            (if (h.active) "● 当前版" else "○ 点我回滚") + " · ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(h.lastMsgTime))} · ${h.content.take(28)}…",
                            fontSize = 11.sp, color = if (h.active) p.ink else p.accent,
                            modifier = Modifier.clickable {
                                SettingsRepo.db.setActiveSummary(c.id, h.id); tick++; SettingsRepo.bumpData()
                                SettingsRepo.toastMessage.value = "已回滚到所选摘要版本"
                            }.padding(vertical = 3.dp)
                        )
                    }
                }
            }
        }

        SectionHeader("Facts", "具体记忆条目（${all.size}）")
        YuwenTextField(query, { query = it }, placeholder = "搜索记忆内容或标签…", singleLine = true)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            filtered.forEach { m ->
                GlassSurface(contentPadding = PaddingValues(14.dp)) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TagPill(m.category)
                            Spacer(Modifier.width(6.dp))
                            if (m.pinned) TagPill("置顶")
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { SettingsRepo.db.upsertMemory(m.copy(pinned = !m.pinned)); tick++ }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.PushPin, contentDescription = "置顶", tint = if (m.pinned) p.accent else p.faint, modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { editTarget = m }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.Edit, contentDescription = "编辑", tint = p.sub, modifier = Modifier.size(17.dp))
                            }
                            IconButton(onClick = { confirmDeleteTarget = m }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除", tint = p.sub, modifier = Modifier.size(17.dp))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(m.content, fontSize = 14.sp, color = p.ink, lineHeight = 21.sp)
                        if (m.source.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text("出处：" + m.source.take(100), fontSize = 11.sp, color = p.faint, maxLines = 2)
                        }
                    }
                }
            }
        }
        if (filtered.isEmpty()) {
            Text(if (all.isEmpty()) "还没有长期记忆。聊天中自动沉淀、手动添加，或在聊天里长按收藏原话都会进这里。" else "没有匹配的记忆。", fontSize = 13.sp, color = p.faint, modifier = Modifier.padding(vertical = 16.dp))
        }

        if (blacklist.isNotEmpty()) {
            SectionHeader("Blacklist", "防复活黑名单（${blacklist.size}）", "删掉的记忆进了这里，后台自动抽取时不会再把它写回来")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    blacklist.forEach { (id, text, _) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text, fontSize = 12.5.sp, color = p.sub, modifier = Modifier.weight(1f))
                            Text("移出", fontSize = 11.5.sp, color = p.accent, modifier = Modifier.clickable { SettingsRepo.db.removeBlacklist(id); tick++ })
                        }
                    }
                }
            }
        }

        if (all.isNotEmpty()) {
            SolidButton("一键清空全部记忆（${all.size} 条，自动加入防复活黑名单）", onClick = { confirmClear = true }, accent = false, modifier = Modifier.fillMaxWidth())
        }

        confirmDeleteTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { confirmDeleteTarget = null },
                title = { Text("删除这条记忆？") },
                text = { Text("删除后会记入「防复活黑名单」，后台自动整理时不会又把这句话抽回来（可随时在黑名单里移出）。") },
                confirmButton = { TextButton(onClick = { SettingsRepo.db.deleteMemory(target.id); confirmDeleteTarget = null; tick++ }) { Text("删除并防复活", color = p.warningInk) } },
                dismissButton = { TextButton(onClick = { confirmDeleteTarget = null }) { Text("取消") } }
            )
        }
        if (showAdd || editTarget != null) {
            val initial = editTarget
            var content by remember(initial) { mutableStateOf(initial?.content ?: "") }
            var category by remember(initial) { mutableStateOf(initial?.category ?: "片段") }
            AlertDialog(
                onDismissRequest = { showAdd = false; editTarget = null },
                title = { Text(if (initial == null) "添加记忆" else "修改记忆") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        YuwenTextField(content, { content = it }, label = "记忆内容", minLines = 2)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("关系", "偏好", "事件", "约定").forEach { tag ->
                                FilterChip(selected = category == tag, onClick = { category = tag }, label = { Text(tag, fontSize = 11.sp) })
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = content.isNotBlank(), onClick = {
                        if (initial == null) SettingsRepo.db.upsertMemory(MemoryItem(UUID.randomUUID().toString(), charId, content.trim(), category, source = "手动添加"))
                        else SettingsRepo.db.upsertMemory(initial.copy(content = content.trim(), category = category))
                        tick++; showAdd = false; editTarget = null
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { showAdd = false; editTarget = null }) { Text("取消") } }
            )
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("确认清空全部记忆？") },
                text = { Text("共 ${all.size} 条长期记忆将从数据库删除并记入黑名单防止自动写回。") },
                confirmButton = { TextButton(onClick = { SettingsRepo.db.clearMemories(c.id); tick++; confirmClear = false }) { Text("彻底删除", color = p.warningInk) } },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
            )
        }
    }
}