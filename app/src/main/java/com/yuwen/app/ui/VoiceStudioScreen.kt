package com.yuwen.app.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yuwen.app.data.ChatMessage
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.voice.PcInboxItem
import com.yuwen.app.voice.PcVoiceBridge
import com.yuwen.app.voice.VoicePlayer
import com.yuwen.app.voice.WavUtil
import com.yuwen.app.voice.ZipVoiceLocal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import org.json.JSONObject

/** 24kHz 高清录音会话（比旧版 16kHz 保留更多高频细节，减少克隆电音与发闷）。 */
private class VoiceRecordSession {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private val buffer = ByteArrayOutputStream()
    private var srUsed = 24000
    @Volatile private var running = false

    fun start(): Boolean {
        for (sr in intArrayOf(24000, 16000)) {
            try {
                val minBytes = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBytes <= 0) continue
                val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes * 2, 16384))
                if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
                rec.startRecording()
                srUsed = sr
                buffer.reset()
                record = rec
                running = true
                thread = Thread {
                    val chunk = ByteArray(4096)
                    while (running) {
                        val n = rec.read(chunk, 0, chunk.size)
                        if (n > 0) synchronized(buffer) { buffer.write(chunk, 0, n) }
                    }
                }.apply { isDaemon = true; start() }
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    fun stop(target: File): Float {
        running = false
        try { thread?.join(1000) } catch (_: Exception) {}
        try { record?.stop(); record?.release() } catch (_: Exception) {}
        record = null
        val raw = synchronized(buffer) { buffer.toByteArray() }
        val count = raw.size / 2
        val floats = FloatArray(count)
        for (i in 0 until count) {
            val lo = raw[i * 2].toInt() and 0xFF
            val hi = raw[i * 2 + 1].toInt()
            floats[i] = ((hi shl 8 or lo).toShort()).toFloat() / 32768f
        }
        val (clean, outSr) = WavUtil.prepareRefAudio(floats, srUsed)
        WavUtil.writeWav16(target, clean, outSr)
        return clean.size.toFloat() / outSr.coerceAtLeast(1)
    }
}

fun saveVoiceServerScript(ctx: Context): Boolean {
    return try {
        val bytes = ctx.assets.open("voice_server.py").use { it.readBytes() }
        val resolver = ctx.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val existing = resolver.query(
                collection, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf("voice_server.py"), null
            )?.use { c -> if (c.moveToFirst()) android.content.ContentUris.withAppendedId(collection, c.getLong(0)) else null }
            if (existing != null) {
                resolver.openOutputStream(existing, "wt")?.use { it.write(bytes) } ?: return false
            } else {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "voice_server.py")
                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(collection, cv) ?: return false
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            }
            true
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            File(dir, "voice_server.py").writeBytes(bytes)
            true
        }
    } catch (_: Exception) { false }
}

@Composable
fun VoiceStudioScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { PcVoiceBridge.init(ctx) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val s = SettingsRepo.settings.value
    SettingsRepo.dataVersion.intValue
    val allChars = SettingsRepo.characters.value
    LaunchedEffect(Unit) { SettingsRepo.refreshCharacters() }

    if (!s.voiceWarningAccepted || s.voiceConsentVer < 2) {
        VoiceWarningGate(onPass = { SettingsRepo.recordVoiceConsent() }, onCancel = onBack)
        return
    }

    val initialId = charId.takeIf { id -> id.isNotBlank() && allChars.any { it.id == id } }
        ?: allChars.firstOrNull()?.id.orEmpty()
    var activeCharId by remember { mutableStateOf(initialId) }

    ScreenScaffold(title = "声音克隆与唱歌", onBack = onBack) {
        if (allChars.isEmpty()) {
            InfoBanner("当前还没有角色卡：不影响使用——你可以直接看下方教程、连电脑、录/导入样本和试听效果。只有想让某个角色在聊天里自动发语音条时，才需要先建角色卡。", warning = false)
            SolidButton("去建角色卡（可选）", onClick = { Nav.tab("tab_roles") }, small = true, accent = false)
        } else if (allChars.size > 1) {
            SectionHeader("", "为哪位角色配置声线（也可只试听不绑定）")
            FlowRowChipsSimple(allChars.map { it.id to it.name }, activeCharId) { activeCharId = it }
        }

        val currentChar = allChars.firstOrNull { it.id == activeCharId } ?: allChars.firstOrNull()

        key(currentChar?.id ?: "no_char") {
            var tab by remember { mutableIntStateOf(if (currentChar != null) (if (currentChar.usePcVoice) 0 else 1) else (if (s.ttsPreferPc) 0 else 1)) }
            var tutTab by remember { mutableIntStateOf(0) }
            var pcUrl by remember { mutableStateOf(s.pcBaseUrl) }
            var pcHealthMsg by remember { mutableStateOf("") }
            var pcChecking by remember { mutableStateOf(false) }
            var singReady by remember { mutableStateOf<Boolean?>(null) }
            var busy by remember { mutableStateOf(false) }
            var statusMsg by remember { mutableStateOf("") }

            val lastSampleFile = remember { File(ctx.filesDir, "ref_audio/last_sample.json") }
            val lastSampleObj = remember {
                runCatching { if (lastSampleFile.exists()) JSONObject(lastSampleFile.readText()) else JSONObject() }.getOrDefault(JSONObject())
            }
            var refText by remember { mutableStateOf(currentChar?.refText?.takeIf { it.isNotBlank() } ?: lastSampleObj.optString("text", "")) }
            var refPath by remember { mutableStateOf(currentChar?.refAudioPath?.takeIf { it.isNotBlank() } ?: lastSampleObj.optString("path", "")) }
            fun persistLastSample(path: String, txt: String) {
                runCatching {
                    lastSampleFile.parentFile?.mkdirs()
                    lastSampleFile.writeText(JSONObject().put("path", path).put("text", txt).toString())
                }
            }
            var testSentence by remember { mutableStateOf("今天辛苦啦，早点休息，别老熬夜。") }

            var modelReady by remember { mutableStateOf(ZipVoiceLocal.status(ctx).first) }
            var modelStatusText by remember { mutableStateOf(ZipVoiceLocal.status(ctx).third) }
            var modelProgress by remember { mutableFloatStateOf(0f) }
            var mirrorPrefix by remember { mutableStateOf("") }
            var modelBusy by remember { mutableStateOf(false) }

            var recording by remember { mutableStateOf(false) }
            var recordSec by remember { mutableIntStateOf(0) }
            val recorder = remember { VoiceRecordSession() }

            var singMode by remember { mutableIntStateOf(0) }
            var singSrcPath by remember { mutableStateOf("") }
            var singInfo by remember { mutableStateOf("") }
            var singPitch by remember { mutableFloatStateOf(0f) }
            var singBusy by remember { mutableStateOf(false) }
            var singLyrics by remember { mutableStateOf("风吹过，路口尽头，你还在等我吗。") }
            var singLocalBusy by remember { mutableStateOf(false) }

            var inboxItems by remember { mutableStateOf<List<PcInboxItem>>(emptyList()) }
            var inboxLoading by remember { mutableStateOf(false) }
            var inboxBusyId by remember { mutableStateOf("") }
            var inboxMsg by remember { mutableStateOf("") }
            var sendChooserFor by remember { mutableStateOf("") }
            fun loadPcInbox(manual: Boolean) {
                if (inboxLoading || pcUrl.isBlank()) return
                inboxLoading = true
                scope.launch {
                    val r = PcVoiceBridge.fetchInbox(pcUrl.trim())
                    inboxLoading = false
                    r.onSuccess { (_, list) ->
                        inboxItems = list
                        if (manual) inboxMsg = if (list.isEmpty()) "已连上电脑，但电脑端还没推送过语音（去电脑软件里点「传回手机」）" else "✓ 拉取到 ${list.size} 条电脑推送语音"
                    }.onFailure { e ->
                        if (manual) inboxMsg = "拉取失败：" + (e.message ?: "连不上电脑")
                    }
                }
            }
            LaunchedEffect(Unit) { loadPcInbox(false) }

            val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) {
                    val f = File(ctx.filesDir, "ref_audio/rec_${System.currentTimeMillis()}.wav")
                    if (recorder.start()) { recording = true; recordSec = 0 }
                    else statusMsg = "麦克风启动失败"
                } else statusMsg = "没有麦克风权限，也可改用「导入音频 / 录屏」"
            }

            // 音频或录屏视频导入（OpenDocument 支持同时传 video/* 与 audio/*）
            val refMediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                uri?.let {
                    scope.launch {
                        busy = true
                        statusMsg = "正在提取音轨、重采样 24kHz 并挑出最清晰的人声片段…"
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val (pcm, sr) = WavUtil.decodeAnyAudio(ctx, it)
                                val (clean, cleanSr) = WavUtil.prepareRefAudio(pcm, sr)
                                val out = File(ctx.filesDir, "ref_audio/import_${System.currentTimeMillis()}.wav")
                                WavUtil.writeWav16(out, clean, cleanSr)
                                Pair(out.absolutePath, clean.size.toFloat() / cleanSr)
                            }
                        }
                        busy = false
                        res.onSuccess { (savedPath, sec) ->
                            refPath = savedPath
                            persistLastSample(savedPath, refText)
                            statusMsg = "✓ 已提取并清洗为 ${"%.1f".format(sec)} 秒 24kHz 人声样本。请把这段片段里说的原话一字不差填到下方（如果是截取的片段，请核对片段对应的话）。"
                        }.onFailure { e ->
                            statusMsg = "导入失败：${e.message}（若是无声录屏或加密视频会读不到音轨）"
                        }
                    }
                }
            }

            val singSourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                uri?.let {
                    scope.launch {
                        singBusy = true
                        singInfo = "正在从文件/录屏中提取音轨…"
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val (pcm, sr) = WavUtil.decodeAnyAudio(ctx, it)
                                val maxN = (sr * 30).toInt().coerceAtLeast(sr * 5)
                                val sliced = if (pcm.size > maxN) pcm.copyOfRange(0, maxN) else pcm
                                val resampled = WavUtil.resampleHighQuality(sliced, sr, 24000)
                                val out = File(ctx.filesDir, "ref_audio/sing_src_${System.currentTimeMillis()}.wav")
                                WavUtil.writeWav16(out, resampled, 24000)
                                Pair(out.absolutePath, resampled.size.toFloat() / 24000f)
                            }
                        }
                        singBusy = false
                        res.onSuccess { (p2, sec) -> singSrcPath = p2; singInfo = "已选好歌曲/人声片段（${"%.1f".format(sec)} 秒）" }
                            .onFailure { e -> singInfo = "导入失败：" + (e.message ?: "") }
                    }
                }
            }

            val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
                uri?.let {
                    modelBusy = true; modelStatusText = "正在复制模型文件…"; modelProgress = 0.1f
                    scope.launch {
                        val r = runCatching {
                            ZipVoiceLocal.importFromTree(ctx, it) { msg, pr -> modelStatusText = msg; modelProgress = pr }
                        }
                        modelBusy = false
                        modelReady = ZipVoiceLocal.status(ctx).first
                        modelStatusText = if (r.isSuccess) "本地克隆模型已就绪（含声码器）" else (r.exceptionOrNull()?.message ?: "导入失败")
                    }
                }
            }

            val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                uri?.let {
                    modelBusy = true; modelStatusText = "正在读取 zip…"; modelProgress = 0.05f
                    scope.launch {
                        try {
                            ZipVoiceLocal.importFromZip(ctx, it) { msg, pr -> modelStatusText = msg; modelProgress = pr }
                            modelStatusText = "手机本地克隆模型已就绪"
                        } catch (e: Exception) {
                            modelStatusText = "导入失败：${e.message}"
                        } finally {
                            modelBusy = false
                            modelReady = ZipVoiceLocal.status(ctx).first
                        }
                    }
                }
            }

            // 1. 声线与自然度设置
            GlassSurface {
                Column {
                    if (currentChar != null) {
                        ToggleRow(
                            title = "允许「${currentChar.name}」发语音条",
                            subtitle = "开启后模型会根据聊天页的频率设置发文字或语音",
                            checked = currentChar.voiceEnabled,
                            onChange = { on ->
                                SettingsRepo.saveCharacter(currentChar.copy(voiceEnabled = on, voiceConsentAt = if (on) System.currentTimeMillis() else currentChar.voiceConsentAt, usePcVoice = tab == 0))
                            }
                        )
                    } else {
                        Text("未绑定角色：录音、导入录屏、上传电脑与下方试听都可以直接玩；想让聊天里的 TA 自动发语音条，再去建一张角色卡回来选它即可。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                    GlassSlider("语速调节", s.ttsSpeed, 0.7f..1.4f, { v -> SettingsRepo.updateSettings { it.copy(ttsSpeed = v) } }, "${"%.2f".format(s.ttsSpeed)}x")
                    GlassSlider("音调微调（半音，声线偏粗就调高）", s.ttsPitchSemi, -4f..4f, { v -> SettingsRepo.updateSettings { it.copy(ttsPitchSemi = v) } }, "%+.1f".format(s.ttsPitchSemi))
                    GlassSlider("清晰度步数（越高越少电音）", s.ttsNumSteps.toFloat(), 4f..16f, { v -> SettingsRepo.updateSettings { it.copy(ttsNumSteps = v.toInt()) } }, "${s.ttsNumSteps} 步")
                    Text("新版默认 8 步推理（旧版 4 步易出金属电音），并修复了录音 16kHz 采样和输出削波。步数调高会略慢一点点。", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp)
                }
            }

            // 2. 详细新手教程（手机与电脑都在这）
            SectionHeader("", "怎么用？点这里看一步步教程", "手机不用电脑也能克隆；电脑显卡效果更细腻、还能真翻唱")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YuwenSegmented(options = listOf("手机本地用法", "电脑显卡用法"), selected = tutTab, onSelect = { tutTab = it })
                    val steps = if (tutTab == 0) listOf(
                        "第一步 · 下模型：切到下方「手机本地克隆」标签，点「国内镜像下载」（约 180 MB，只下一次，之后离线可用）。",
                        "第二步 · 给样本：往下找到「参考声线样本」→ 点「麦克风录参考音」录 8～15 秒安静说话；或直接点「导入音频 / 录屏」，手机录屏 MP4 也能直接选，自动抽出人声。",
                        "第三步 · 填原话：把样本里说的那句话一字不差填进「参考音频原话」，原文对不上是最容易出电音和错音的原因。",
                        "第四步 · 保存试听：点「保存到手机本地并启用克隆」→ 在最下方输入一句话点「合成并播放」试听。不满意就调「音调微调」或换更干净的片段。",
                        "第五步 · 聊天发语音：回聊天页，在输入框右侧或右上角菜单把语音频率调成「偶尔 / 优先」，TA 就会用克隆声线说话。"
                    ) else listOf(
                        "电脑说话克隆：推荐直接用电脑桌面软件 solace Studio（带界面调音、一键传回手机，同样监听 8765）；也可单独跑 GPT-SoVITS 整合包的 api_v2.py（默认 127.0.0.1:9880）配合本桥脚本。",
                        "点下方「保存 voice_server.py 到下载目录」，把脚本通过微信/QQ 发到电脑；同文件夹运行 python voice_server.py --port 8765（第一次测通可加 --mock）。",
                        "Windows 防火墙弹窗勾选「专用网络」；手机与电脑连同一个 Wi-Fi；电脑 cmd 运行 ipconfig 查 IPv4 地址（如 192.168.1.8）。",
                        "下方切到「电脑 GPU 声线」，地址填 http://电脑IP:8765 →「测试电脑连接」→ 下面导入/录好参考音点「保存并上传到电脑声卡」。",
                        "电脑翻唱唱歌：电脑还需 RVC（或 so-vits-svc）推理环境。在 voice_server.py 同目录 server_config.json 填 rvc_command（含 {input} {output} {pitch} 的命令）或 rvc_http_url，重启脚本后在「让 TA 唱歌」页使用。"
                    )
                    steps.forEachIndexed { i, t ->
                        Row {
                            Text("${i + 1}.", color = p.accent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(20.dp))
                            Text(t, fontSize = 12.5.sp, color = p.ink, lineHeight = 19.sp)
                        }
                    }
                    if (tutTab == 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SolidButton("保存电脑脚本", onClick = {
                                val ok = saveVoiceServerScript(ctx)
                                SettingsRepo.toastMessage.value = if (ok) "已存到手机 Download/voice_server.py，去文件管理发给电脑即可" else "保存失败"
                            }, small = true, modifier = Modifier.weight(1f))
                            SolidButton("复制启动命令", onClick = {
                                clipboard.setText(AnnotatedString("python voice_server.py --port 8765"))
                                SettingsRepo.toastMessage.value = "已复制：python voice_server.py --port 8765"
                            }, small = true, accent = false, modifier = Modifier.weight(1f))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        SolidButton("完整电脑配置引导", onClick = { Nav.go("pcguide") }, small = true, accent = false, modifier = Modifier.weight(1f))
                        SolidButton("复制脚本下载网址", onClick = {
                            clipboard.setText(AnnotatedString("https://raw.githubusercontent.com/lixinghao772/solace/main/companion/voice_server.py"))
                            SettingsRepo.toastMessage.value = "已复制脚本直链，可在电脑浏览器直接下载"
                        }, small = true, accent = false, modifier = Modifier.weight(1f))
                    }
                }
            }

            // 3. 主功能区三选一
            YuwenSegmented(options = listOf("电脑 GPU 声线", "手机本地克隆", "让 TA 唱歌"), selected = tab, onSelect = { tab = it })

            if (tab == 0) {
                SectionHeader("PC · GPU Bridge", "电脑显卡跑 GPT-SoVITS（说话最像真人）", "样本与声线只经过你自己的电脑，不经第三方云端")
                GlassSurface {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        YuwenTextField(pcUrl, { pcUrl = it }, label = "电脑语音服务地址（http://电脑IP:8765）", placeholder = "http://192.168.1.23:8765", singleLine = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SolidButton("保存地址", onClick = {
                                SettingsRepo.updateSettings { it.copy(pcBaseUrl = pcUrl.trim()) }
                                SettingsRepo.toastMessage.value = "地址已保存"
                            }, small = true, accent = false)
                            SolidButton(if (pcChecking) "连接中…" else "测试电脑连接", onClick = {
                                scope.launch {
                                    pcChecking = true
                                    SettingsRepo.updateSettings { it.copy(pcBaseUrl = pcUrl.trim()) }
                                    val r = PcVoiceBridge.health(pcUrl.trim())
                                    r.onSuccess { h ->
                                        singReady = h.singReady
                                        pcHealthMsg = "✓ 已连上电脑（后端：${h.backend} · 默认参考音：${if (h.refLoaded) "已加载" else "待上传"} · 翻唱后端：${if (h.singReady) "已就绪" else "未配置"}）"
                                    }.onFailure { e ->
                                        singReady = null
                                        pcHealthMsg = "× 连不上：${e.message}\n请确认电脑 voice_server.py 已启动、Windows 防火墙放行 8765、手机与电脑在同一 Wi-Fi。"
                                    }
                                    pcChecking = false
                                }
                            }, small = true, enabled = !pcChecking)
                        }
                        if (pcHealthMsg.isNotBlank()) InfoBanner(pcHealthMsg, warning = !pcHealthMsg.startsWith("✓"))
                    }
                }
            } else if (tab == 1) {
                SectionHeader("手机本地克隆", "只录一次，声线存在手机本地，之后直接离线用这个音色说话")
                GlassSurface {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (modelReady) "✓ 本地克隆模型已就绪" else modelStatusText, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (modelReady) p.accent else p.ink)
                        if (modelBusy) LinearProgressIndicator(progress = { modelProgress }, modifier = Modifier.fillMaxWidth(), color = p.accent)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SolidButton(if (modelBusy) "处理中…" else "国内镜像下载（推荐）", onClick = {
                                if (modelBusy) return@SolidButton
                                modelBusy = true; modelProgress = 0f; modelStatusText = "开始从 hf-mirror 下载…"
                                scope.launch {
                                    try {
                                        ZipVoiceLocal.downloadModelHfZip(ctx, mirror = true) { msg, pr -> modelStatusText = msg; modelProgress = pr }
                                        modelStatusText = "手机本地克隆模型已就绪"
                                    } catch (e: Exception) {
                                        modelStatusText = "下载失败：${e.message}（可重试，或改用本地 zip 导入）"
                                    } finally {
                                        modelBusy = false
                                        modelReady = ZipVoiceLocal.status(ctx).first
                                    }
                                }
                            }, modifier = Modifier.weight(1f), small = true, enabled = !modelBusy)
                            SolidButton("导入本地 zip", onClick = { zipPicker.launch("*/*") }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !modelBusy)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SolidButton("选已解压文件夹", onClick = { treeLauncher.launch(null) }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !modelBusy)
                            SolidButton(if (modelBusy) "处理中…" else "GitHub 原包备用", onClick = {
                                if (modelBusy) return@SolidButton
                                modelBusy = true; modelProgress = 0f; modelStatusText = "开始从 GitHub 下载（较慢）…"
                                scope.launch {
                                    try {
                                        ZipVoiceLocal.downloadModel(ctx, mirrorPrefix) { msg, pr -> modelStatusText = msg; modelProgress = pr }
                                        modelStatusText = "手机本地克隆模型已就绪"
                                    } catch (e: Exception) {
                                        modelStatusText = "下载失败：${e.message}（国内较慢，建议用国内镜像下载）"
                                    } finally {
                                        modelBusy = false
                                        modelReady = ZipVoiceLocal.status(ctx).first
                                    }
                                }
                            }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !modelBusy)
                        }
                        Text("模型包为官方 ZipVoice 蒸馏 int8 与 vocos 24kHz 声码器（约 180 MB）。推理固定走稳定 CPU（NNAPI 实验后端易出杂音已默认关闭）。", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp)
                        GlassSlider("CPU 线程数（推荐 6）", s.localTtsThreads.toFloat(), 2f..8f, { v -> SettingsRepo.updateSettings { it.copy(localTtsThreads = v.toInt()) } }, "${s.localTtsThreads} 线程")
                    }
                }
            }

            // 电脑推送收件箱：桌面端 solace Studio 调好语音一键传回手机
            SectionHeader("From PC", "电脑推送收件箱", "电脑端 solace Studio 调好语音点「传回手机」，在这里一键收进手机")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("电脑地址：$pcUrl", fontSize = 11.5.sp, color = p.sub, modifier = Modifier.weight(1f), maxLines = 1)
                        SolidButton(
                            if (inboxLoading) "拉取中…" else "拉取电脑推送",
                            onClick = { loadPcInbox(true) },
                            small = true, enabled = !inboxLoading
                        )
                    }
                    Text("也可以在电脑上直接选好引擎模型说话，手机开「电脑 GPU 声线」就能实时用电脑大模型聊天发声。", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)
                    if (inboxMsg.isNotBlank()) {
                        Text(inboxMsg, fontSize = 12.sp, color = if (inboxMsg.startsWith("✓")) p.ink else p.accent, lineHeight = 18.sp)
                    }
                    if (sendChooserFor.isNotBlank() && allChars.isNotEmpty()) {
                        Column(Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("选要把这条语音发给哪位角色（会作为 TA 发来的语音条出现在聊天里）：", fontSize = 12.sp, color = p.ink)
                                FlowRowChipsSimple(allChars.map { it.id to it.name }, "") { cid ->
                                    val ch = allChars.firstOrNull { it.id == cid }
                                    val target = inboxItems.firstOrNull { it.id == sendChooserFor }
                                    if (ch != null && target != null) {
                                        scope.launch {
                                            inboxBusyId = target.id
                                            val r = PcVoiceBridge.downloadInboxWav(ctx, pcUrl.trim(), target.id)
                                            r.onSuccess { wavF ->
                                                val dur = kotlin.math.round(target.duration).toInt().coerceAtLeast(1)
                                                SettingsRepo.db.insertMessage(
                                                    ChatMessage(
                                                        id = java.util.UUID.randomUUID().toString(),
                                                        characterId = ch.id, role = "assistant", kind = "voice", text = "",
                                                        audioPath = wavF.absolutePath, durationSec = dur
                                                    )
                                                )
                                                SettingsRepo.bumpData()
                                                inboxMsg = "✓ 已发进「${ch.name}」的聊天对话框，去聊天页就能看到并收听"
                                            }.onFailure { e -> inboxMsg = "发送失败：" + (e.message ?: "") }
                                            inboxBusyId = ""
                                            sendChooserFor = ""
                                        }
                                    }
                                }
                            }
                        }
                    }
                    inboxItems.take(12).forEach { item ->
                        val dt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(item.ts * 1000))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.canvas).padding(10.dp)) {
                            Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("$dt · ${item.engineLabel} · ${"%.1f".format(item.duration)}s" + (if (item.text.isNotBlank()) " · ${item.text}" else ""), fontSize = 11.sp, color = p.sub, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SolidButton(
                                    if (inboxBusyId == item.id) "处理中…" else "播放",
                                    onClick = {
                                        scope.launch {
                                            inboxBusyId = item.id
                                            PcVoiceBridge.downloadInboxWav(ctx, pcUrl.trim(), item.id)
                                                .onSuccess { f -> VoicePlayer.play(f, 0f) }
                                                .onFailure { e -> inboxMsg = "拉取音频失败：" + (e.message ?: "") }
                                            inboxBusyId = ""
                                        }
                                    }, small = true, accent = false, modifier = Modifier.weight(1f), enabled = inboxBusyId.isBlank()
                                )
                                if (allChars.isNotEmpty()) {
                                    SolidButton("发进聊天", onClick = { sendChooserFor = if (sendChooserFor == item.id) "" else item.id }, small = true, modifier = Modifier.weight(1f))
                                }
                                if (item.hasRef) {
                                    SolidButton(
                                        "存为样本",
                                        onClick = {
                                            scope.launch {
                                                inboxBusyId = item.id
                                                val r = PcVoiceBridge.downloadRefWav(ctx, pcUrl.trim(), item.refId)
                                                r.onSuccess { rf ->
                                                    refPath = rf.absolutePath
                                                    if (item.refText.isNotBlank()) refText = item.refText
                                                    persistLastSample(refPath, refText)
                                                    SettingsRepo.saveCharacterSampleOnly(currentChar, refPath, refText.trim())
                                                    inboxMsg = if (currentChar != null) "✓ 参考样本已存入手机并更新给「${currentChar.name}」，也已填到下方样本框" else "✓ 参考样本已填入下方「参考声线样本」框"
                                                }.onFailure { e -> inboxMsg = "保存参考样本失败：" + (e.message ?: "") }
                                                inboxBusyId = ""
                                            }
                                        }, small = true, accent = false, modifier = Modifier.weight(1f), enabled = inboxBusyId.isBlank()
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (tab == 0 || tab == 1) {
                SectionHeader("", "参考声线样本（支持录音、音频文件、手机录屏 MP4）", "8～20 秒安静、单人、无 BGM 的说话声效果最好")
                GlassSurface {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("录屏怎么用：先用手机系统录屏把对方/角色说的一段话录下来（声音要录进去），再点下方「导入音频 / 录屏」直接选这个 MP4。App 会自动提取人声轨、重采样到 24kHz、去静音并挑出最清晰的一段（长录屏自动从人声最饱满处截取约 15 秒）。注意：片段变了，下面的「原话」也要改成这一段真正说的话！", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            if (!recording) {
                                SolidButton("麦克风录参考音", onClick = {
                                    val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (!granted) micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    else {
                                        val f = File(ctx.filesDir, "ref_audio/rec_${System.currentTimeMillis()}.wav")
                                        if (recorder.start()) {
                                            recording = true; recordSec = 0
                                            scope.launch { while (recording) { delay(1000); recordSec++ } }
                                        } else statusMsg = "麦克风启动失败，请检查是否被其他应用占用"
                                    }
                                }, small = true, modifier = Modifier.weight(1f))
                            } else {
                                SolidButton("停止录音（${recordSec}s）", onClick = {
                                    val target = File(ctx.filesDir, "ref_audio/rec_${System.currentTimeMillis()}.wav")
                                    val sec = try { recorder.stop(target) } catch (_: Exception) { 0f }
                                    recording = false
                                    if (sec >= 2f) {
                                        refPath = target.absolutePath
                                        persistLastSample(refPath, refText)
                                        statusMsg = "✓ 已录并清洗为 ${"%.1f".format(sec)} 秒高清参考音，请填写这段录音的原话后保存。"
                                    } else statusMsg = "有效人声太短（不足 2 秒），请安静环境录满 5～15 秒再停"
                                }, small = true, modifier = Modifier.weight(1f))
                            }
                            SolidButton(if (busy) "解码中…" else "导入音频 / 录屏", onClick = { refMediaPicker.launch(arrayOf("audio/*", "video/*")) }, small = true, accent = false, modifier = Modifier.weight(1f), enabled = !busy && !recording)
                        }
                        if (refPath.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("样本：${File(refPath).name}", fontSize = 11.sp, color = p.sub, modifier = Modifier.weight(1f))
                                Text("试听原声", fontSize = 12.sp, color = p.accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { VoicePlayer.play(File(refPath), 0f) }.padding(6.dp))
                            }
                        }
                        YuwenTextField(refText, { refText = it }, label = "这段参考音频里说的原话（一字不差！）", placeholder = "例：那还是三十六年前，一九八七年。", minLines = 2)

                        if (tab == 0) {
                            SolidButton(
                                text = if (busy) "正在上传到电脑…" else "保存并上传到电脑声卡",
                                onClick = {
                                    val srcFile = File(refPath)
                                    if (refPath.isBlank() || !srcFile.exists()) { statusMsg = "请先录一段参考音或选择音频/录屏文件"; return@SolidButton }
                                    if (refText.trim().length < 4) { statusMsg = "请把参考音频的原话填完整（至少 4 个字）"; return@SolidButton }
                                    busy = true; statusMsg = "正在转 24kHz 干净人声并上传电脑…"
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val (pcm, sr) = WavUtil.decodeAnyAudioFile(srcFile)
                                                val (clean, cleanSr) = WavUtil.prepareRefAudio(pcm, sr)
                                                val tmpWav = File(ctx.cacheDir, "upload_${System.currentTimeMillis()}.wav")
                                                WavUtil.writeWav16(tmpWav, clean, cleanSr)
                                                PcVoiceBridge.uploadRef(pcUrl.trim(), tmpWav, refText.trim()).getOrThrow()
                                                val keepDir = File(ctx.filesDir, "ref_audio"); keepDir.mkdirs()
                                                val keepFile = File(keepDir, "ref_${currentChar?.id ?: "global"}.wav")
                                                tmpWav.copyTo(keepFile, overwrite = true)
                                                keepFile.absolutePath
                                            }
                                        }
                                        busy = false
                                        result.onSuccess { savedPath ->
                                            refPath = savedPath
                                            SettingsRepo.updateSettings { it.copy(pcBaseUrl = pcUrl.trim(), ttsPreferPc = true) }
                                            persistLastSample(savedPath, refText.trim())
                                            if (currentChar != null) {
                                                SettingsRepo.saveCharacter(currentChar.copy(refAudioPath = savedPath, refText = refText.trim(), voiceEnabled = true, voiceConsentAt = System.currentTimeMillis(), usePcVoice = true))
                                                statusMsg = "✓ 参考音已上传电脑并绑定给「${currentChar.name}」。点下方「合成并播放」试听效果。"
                                            } else {
                                                statusMsg = "✓ 参考音已上传电脑！当前未绑定角色，点下方「合成并播放」即可直接试听效果。"
                                            }
                                        }.onFailure { e ->
                                            statusMsg = "上传失败：" + (e.message ?: "") + "\n可切到「手机本地克隆」标签存到本机使用。"
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy
                            )
                        } else {
                            SolidButton(
                                text = "保存到手机本地并启用克隆",
                                onClick = {
                                    val srcFile = File(refPath)
                                    if (refPath.isBlank() || !srcFile.exists()) { statusMsg = "请先录参考音或选择音频/录屏文件"; return@SolidButton }
                                    if (refText.trim().length < 4) { statusMsg = "请填写参考音频的准确原话（至少 4 个字）"; return@SolidButton }
                                    busy = true; statusMsg = "正在清洗为标准 24kHz 参考音并保存…"
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val (pcm, sr) = WavUtil.decodeAnyAudioFile(srcFile)
                                                val (clean, cleanSr) = WavUtil.prepareRefAudio(pcm, sr)
                                                val keepDir = File(ctx.filesDir, "ref_audio"); keepDir.mkdirs()
                                                val keepFile = File(keepDir, "ref_${currentChar?.id ?: "global"}_local.wav")
                                                WavUtil.writeWav16(keepFile, clean, cleanSr)
                                                keepFile.absolutePath
                                            }
                                        }
                                        busy = false
                                        result.onSuccess { savedPath ->
                                            refPath = savedPath
                                            persistLastSample(savedPath, refText.trim())
                                            if (currentChar != null) {
                                                SettingsRepo.saveCharacter(currentChar.copy(refAudioPath = savedPath, refText = refText.trim(), voiceEnabled = true, voiceConsentAt = System.currentTimeMillis(), usePcVoice = false))
                                                statusMsg = "✓ 声线已存入手机本地并绑定给「${currentChar.name}」！下方可直接合成试听（若裁剪了片段请核对原话）。"
                                            } else {
                                                statusMsg = if (modelReady) "✓ 样本已存到手机！当前未绑定角色，点下方「合成并播放」即可试听。" else "✓ 样本已存到手机！但手机本地模型还没下载，点下方「手机本地模型」区下载后即可试听（或切「电脑 GPU 声线」用电脑试）。"
                                            }
                                        }.onFailure { e -> statusMsg = "音频处理失败：${e.message}" }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (statusMsg.isNotBlank()) {
                            Text(statusMsg, fontSize = 12.sp, color = if (statusMsg.startsWith("✓")) p.ink else p.accent, lineHeight = 18.sp)
                        }
                    }
                }

                SectionHeader("Voice Test", "合成一句试听")
                GlassSurface {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        YuwenTextField(testSentence, { testSentence = it }, label = "想让 TA 说的一句话")
                        SolidButton(
                            text = if (busy) "正在合成，请稍候…" else "合成并播放",
                            onClick = {
                                if (busy || testSentence.isBlank()) return@SolidButton
                                busy = true
                                scope.launch {
                                    val curS = SettingsRepo.settings.value
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching {
                                            if (tab == 0) {
                                                PcVoiceBridge.tts(ctx, pcUrl.trim(), testSentence, "自然温柔", curS.ttsSpeed).getOrThrow()
                                            } else {
                                                if (!ZipVoiceLocal.status(ctx).first) throw IllegalStateException("手机本地模型还没下载：请先在上方「手机本地模型」区下载，或切到「电脑 GPU 声线」用电脑试听")
                                                val rf = File(refPath)
                                                if (refPath.isBlank() || !rf.exists() || refText.trim().length < 4) throw IllegalStateException("请先录/导入参考样本并填好原话（至少 4 个字）再试听")
                                                val (pcm, sr) = WavUtil.readWavFile(rf)
                                                ZipVoiceLocal.synthesize(ctx, testSentence, pcm, sr, refText.trim(), curS.ttsSpeed).getOrThrow()
                                            }
                                        }
                                    }.fold(
                                        onSuccess = { f -> Result.success(Pair(f, tab == 0)) },
                                        onFailure = { e -> Result.failure(e) }
                                    )
                                    r.onSuccess { result ->
                                        SettingsRepo.toastMessage.value = if (result.second) "合成来源：电脑音色工坊" else "合成来源：手机本地模型（8 步高清润色）"
                                        VoicePlayer.play(result.first, SettingsRepo.settings.value.ttsPitchSemi)
                                    }.onFailure { e -> statusMsg = e.message ?: "语音合成失败" }
                                }
                            },
                            enabled = !busy
                        )
                    }
                }
            } else {
                // 唱歌 Tab
                SectionHeader("Sing", "让 TA 唱歌：电脑保旋律翻唱，或手机本地旋律跟唱")
                GlassSurface {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        YuwenSegmented(options = listOf("电脑 AI 翻唱", "手机本地跟唱"), selected = singMode, onSelect = { singMode = it })
                        Text(
                            if (singMode == 0)
                                "原理：把原唱/人声干声交给电脑 RVC 等翻唱引擎，保留原曲旋律节奏，只把音色换成 TA 的声音。需要先配置翻唱后端（教程见上方「电脑显卡用法」）。"
                            else
                                "原理：纯手机本地用当前已保存的参考声线合成带韵律的歌词（模仿旋律走向的哼唱/吟唱风格），可调音高与速度。适合唱几句清唱短句；想唱完整原曲旋律请用左侧电脑 AI 翻唱。",
                            fontSize = 12.sp, color = p.sub, lineHeight = 18.sp
                        )

                        if (singMode == 0) {
                            YuwenTextField(pcUrl, { pcUrl = it }, label = "电脑服务地址", placeholder = "http://192.168.1.23:8765", singleLine = true)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SolidButton("保存并测连接", onClick = {
                                    scope.launch {
                                        pcChecking = true
                                        SettingsRepo.updateSettings { it.copy(pcBaseUrl = pcUrl.trim()) }
                                        val r = PcVoiceBridge.health(pcUrl.trim())
                                        r.onSuccess { h ->
                                            singReady = h.singReady
                                            pcHealthMsg = "✓ 已连接电脑；翻唱后端状态：" + if (h.singReady) "已就绪，可以翻唱！" else "未配置（请在 server_config.json 配 rvc_command 或 rvc_http_url 后重启脚本）"
                                        }.onFailure { e -> pcHealthMsg = "× 连不上：" + (e.message ?: "") }
                                        pcChecking = false
                                    }
                                }, small = true, modifier = Modifier.weight(1f), enabled = !pcChecking)
                                SolidButton("选歌曲 / 录屏", onClick = { singSourcePicker.launch(arrayOf("audio/*", "video/*")) }, small = true, accent = false, modifier = Modifier.weight(1f), enabled = !singBusy)
                            }
                            if (pcHealthMsg.isNotBlank()) InfoBanner(pcHealthMsg, warning = !pcHealthMsg.startsWith("✓"))
                            if (singInfo.isNotBlank()) Text(singInfo, fontSize = 12.sp, color = p.ink)
                            GlassSlider("翻唱调性升降（半音）", singPitch, -12f..12f, { singPitch = it }, "%+.0f".format(singPitch))
                            Text("男原唱给女声 TA 唱建议 +5～+12 试音；女原唱给男声 TA 唱试 -5～-12。先用 +0 听原调也可以。", fontSize = 11.sp, color = p.sub)
                            SolidButton(
                                text = if (singBusy) "电脑正在换音色翻唱（可能要 10～60 秒）…" else "开始 AI 翻唱并播放",
                                onClick = {
                                    if (singBusy) return@SolidButton
                                    if (singSrcPath.isBlank() || !File(singSrcPath).exists()) { singInfo = "请先点「选歌曲 / 录屏」选一段歌曲或清唱片段"; return@SolidButton }
                                    singBusy = true
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val (pcm, sr) = WavUtil.decodeAnyAudioFile(File(singSrcPath))
                                                val tmp = File(ctx.cacheDir, "sing_up_${System.currentTimeMillis()}.wav")
                                                WavUtil.writeWav16(tmp, pcm, sr)
                                                PcVoiceBridge.sing(ctx, pcUrl.trim(), tmp, singPitch).getOrThrow()
                                            }
                                        }
                                        singBusy = false
                                        r.onSuccess { f ->
                                            singInfo = "✓ 翻唱完成，正在播放（可在聊天里点语音重听）"
                                            VoicePlayer.play(f, 0f)
                                            SettingsRepo.toastMessage.value = "AI 翻唱已完成"
                                        }.onFailure { e -> singInfo = "翻唱失败：" + (e.message ?: "") }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !singBusy
                            )
                        } else {
                            YuwenTextField(singLyrics, { singLyrics = it }, label = "想让 TA 唱的歌词（建议短句、带押韵更自然）", minLines = 3)
                            GlassSlider("音调高低（半音，按唱腔定 key）", singPitch, -12f..12f, { singPitch = it }, "%+.0f".format(singPitch))
                            SolidButton(
                                text = if (singLocalBusy) "正在用 TA 声线唱…" else "手机本地生成并播放",
                                onClick = {
                                    if (singLocalBusy) return@SolidButton
                                    val refFile = File(refPath)
                                    if (!ZipVoiceLocal.status(ctx).first) { singInfo = "手机本地模型还没就绪，请到「手机本地克隆」先下载"; return@SolidButton }
                                    if (refPath.isBlank() || !refFile.exists() || refText.trim().length < 4) {
                                        singInfo = "请先在上方「参考声线样本」里录一段或导入一段音频/录屏，并填好原话再来唱"
                                        return@SolidButton
                                    }
                                    singLocalBusy = true; singInfo = "正在合成唱词…"
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val (pcm, sr) = WavUtil.readWavFile(refFile)
                                                ZipVoiceLocal.synthesize(ctx, singLyrics, pcm, sr, refText.trim(), (s.ttsSpeed * 0.88f).coerceIn(0.6f, 1.5f)).getOrThrow()
                                            }
                                        }
                                        singLocalBusy = false
                                        r.onSuccess { f -> VoicePlayer.play(f, singPitch) }
                                            .onFailure { e -> singInfo = "合成失败：" + (e.message ?: "") }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !singLocalBusy
                            )
                        }
                        if (singInfo.isNotBlank()) Text(singInfo, fontSize = 12.sp, color = if (singInfo.startsWith("✓")) p.ink else p.accent, lineHeight = 18.sp)
                    }
                }
                InfoBanner("法律与平台规则提醒：未经授权翻唱受版权保护的歌曲并上传平台可能侵权；AI 合成声音公开发布请按平台规则标注「AI 合成」，严禁冒充本人进行商业或误导性传播。", warning = true)
            }
        }
    }
}

@Composable
private fun VoiceWarningGate(onPass: () -> Unit, onCancel: () -> Unit) {
    val p = LocalPalette.current
    var check1 by remember { mutableStateOf(false) }
    var check2 by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(5) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            delay(1000)
            countdown--
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(p.canvas).statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("声音克隆使用与责任确认", color = p.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Column(
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(p.warningBg).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("进入前请阅读：未经授权克隆他人声音属于违法行为", color = p.warningInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "1. 知情授权：《民法典》第 1023 条规定对自然人声音的保护参照适用肖像权保护。严禁在对方不知情、未明确同意的情况下偷录、提取或克隆任何人的声音（包括前任、朋友、公众人物、网友等）。仅可克隆你自己的声音，或已获得本人明确知情授权的声音。\n\n" +
                    "2. 禁止用途：严禁用于冒充本人身份、诈骗、造谣、诽谤、欺骗亲友、伪造证据，或绕过人脸/声纹验证。严禁在未取得声音本人单独授权的情况下用于商业广告、带货、直播打赏、收费配音、歌曲售卖或其他营利行为。\n\n" +
                    "3. 标识与责任：AI 合成、翻唱内容在公开发布时必须按平台规则显著标注「AI 合成」。声纹与样本仅保存在你自己的手机或你自己的电脑中；因录制来源、授权瑕疵、合成使用或传播产生的一切法律、民事与平台责任，均由你本人独立承担，与 solace 开发者及平台无关。",
                color = p.warningInk, fontSize = 12.5.sp, lineHeight = 19.sp
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { check1 = !check1 }) {
                Checkbox(checked = check1, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = p.accent))
                Text("我承诺：仅克隆本人声音或已获本人明确知情授权的声音，绝不在对方不知情时克隆。", fontSize = 12.5.sp, color = p.ink, lineHeight = 18.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { check2 = !check2 }) {
                Checkbox(checked = check2, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = p.accent))
                Text("我承诺：不用于冒充诈骗、不未经授权商用或盈利；公开内容标注 AI 合成，并自行承担全部法律责任。", fontSize = 12.5.sp, color = p.ink, lineHeight = 18.sp)
            }
        }
        SolidButton(
            text = if (countdown > 0) "请仔细阅读（${countdown} 秒）" else "同意并进入声音克隆工坊",
            onClick = { if (check1 && check2 && countdown == 0) onPass() },
            enabled = check1 && check2 && countdown == 0,
            modifier = Modifier.fillMaxWidth().height(50.dp)
        )
        TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("不同意，返回", fontSize = 12.sp, color = p.sub)
        }
    }
}
