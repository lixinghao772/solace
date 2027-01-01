package com.yuwen.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yuwen.app.data.CharacterProfile
import com.yuwen.app.data.SettingsRepo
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

private class VoiceRecordSession {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private val buffer = ByteArrayOutputStream()
    @Volatile private var running = false

    fun start(): Boolean {
        return try {
            val minBytes = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes, 16384))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
            rec.startRecording()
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
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop(target: File): Int {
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
        WavUtil.writeWav16(target, floats, 16000)
        return count / 16000
    }
}

@Composable
fun VoiceStudioScreen(charId: String, onBack: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = SettingsRepo.settings.value
    SettingsRepo.dataVersion.intValue
    val c = SettingsRepo.characters.value.firstOrNull { it.id == charId } ?: SettingsRepo.db.getCharacter(charId)
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { com.yuwen.app.voice.ZipVoiceLocal.ensureEspeakData(ctx) } }
    }
    if (c == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    if (!s.voiceWarningAccepted) {
        VoiceWarningGate(onPass = { SettingsRepo.recordVoiceConsent() })
        return
    }

    var tab by remember { mutableIntStateOf(if (c.usePcVoice) 0 else 1) }
    var pcUrl by remember { mutableStateOf(s.pcBaseUrl) }
    var pcHealthMsg by remember { mutableStateOf("") }
    var pcChecking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }

    var refText by remember(c.id) { mutableStateOf(c.refText) }
    var refPath by remember(c.id) { mutableStateOf(c.refAudioPath) }
    var testSentence by remember { mutableStateOf("今天辛苦啦，早点休息，别老熬夜。") }

    var modelReady by remember { mutableStateOf(ZipVoiceLocal.status(ctx).first) }
    var modelStatusText by remember { mutableStateOf(ZipVoiceLocal.status(ctx).third) }
    var modelProgress by remember { mutableFloatStateOf(0f) }
    var mirrorPrefix by remember { mutableStateOf("") }
    var modelBusy by remember { mutableStateOf(false) }

    var recording by remember { mutableStateOf(false) }
    var recordSec by remember { mutableIntStateOf(0) }
    val recorder = remember { VoiceRecordSession() }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val f = File(ctx.filesDir, "ref_audio/rec_${System.currentTimeMillis()}.wav")
            if (recorder.start()) {
                recording = true; recordSec = 0
            } else statusMsg = "麦克风启动失败"
        } else {
            statusMsg = "没有麦克风权限，无法现场录音（也可改用「从文件选音频」）"
        }
    }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            scope.launch {
                busy = true
                statusMsg = "正在解码所选音频为标准 WAV…"
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val (pcm, sr) = WavUtil.decodeAnyAudio(ctx, it)
                        val out = File(ctx.filesDir, "ref_audio/import_${System.currentTimeMillis()}.wav")
                        WavUtil.writeWav16(out, pcm, sr)
                        Pair(out.absolutePath, pcm.size.toFloat() / sr.coerceAtLeast(1))
                    }
                }
                busy = false
                res.onSuccess { (savedPath, sec) ->
                    refPath = savedPath
                    statusMsg = "参考音频已导入（${"%.1f".format(sec)} 秒）。请填写这段音频里说的原话，再保存。"
                }.onFailure { e ->
                    statusMsg = "导入失败：${e.message}"
                }
            }
        }
    }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let {
            modelBusy = true; modelStatusText = "正在复制模型文件…"; modelProgress = 0.1f
            scope.launch {
                val r = runCatching {
                    ZipVoiceLocal.importFromTree(ctx, it) { msg, pr ->
                        modelStatusText = msg; modelProgress = pr
                    }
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

    ScreenScaffold(title = "声音与音色", onBack = onBack) {
        InfoBanner("红线提醒：严禁在对方不知情的情况下克隆他人声音。每次新建或替换声线，都必须再次确认授权。", warning = true)

        GlassSurface {
            Column {
                ToggleRow(
                    title = "允许「${c.name}」发语音条",
                    subtitle = "开启后模型会根据聊天页的频率设置决定发文字还是语音",
                    checked = c.voiceEnabled,
                    onChange = { on ->
                        if (on) SettingsRepo.saveCharacter(c.copy(voiceEnabled = true, voiceConsentAt = System.currentTimeMillis(), usePcVoice = tab == 0))
                        else SettingsRepo.saveCharacter(c.copy(voiceEnabled = false))
                    }
                )
                GlassSlider("语速调节", s.ttsSpeed, 0.7f..1.4f, { v -> SettingsRepo.updateSettings { it.copy(ttsSpeed = v) } }, "${"%.2f".format(s.ttsSpeed)}x")
                Text("聊天页输入框右侧图标可切换自动语音频率：关闭 / 偶尔 / 优先。", fontSize = 11.sp, color = p.faint)
            }
        }

        YuwenSegmented(
            options = listOf("电脑 GPU 声线", "手机本地克隆"),
            selected = tab,
            onSelect = { tab = it }
        )

        if (tab == 0) {
            SectionHeader("PC · GPU Bridge", "电脑本地跑 GPT-SoVITS，零第三方语音 API", "可导入清洗后的微信语音或授权录音；电脑离线时自动降级")
            GlassSurface {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YuwenTextField(pcUrl, { pcUrl = it }, label = "电脑语音服务地址（IP:端口）", placeholder = "http://192.168.1.23:8765", singleLine = true)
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
                                    pcHealthMsg = "✓ 已连上电脑（后端：${h.backend} · 设备：${h.device} · 默认参考音：${if (h.refLoaded) "已加载" else "待上传"}）"
                                }.onFailure { e ->
                                    pcHealthMsg = "× 连不上：${e.message}\n请确认电脑 voice_server.py 已启动、Windows 防火墙放行 8765、手机与电脑在同一 Wi-Fi。"
                                }
                                pcChecking = false
                            }
                        }, small = true, enabled = !pcChecking)
                    }
                    if (pcHealthMsg.isNotBlank()) InfoBanner(pcHealthMsg, warning = !pcHealthMsg.startsWith("✓"))
                    SolidButton("查看电脑端一步步安装引导", onClick = { Nav.go("pcguide") }, small = true, accent = false)
                }
            }
        } else {
            SectionHeader("手机本地克隆", "声线只需录入一次，保存在手机本地，之后离线直接用这个音色说话，不用重复录音或上传")
            Text("模型与发音词典内置在本地，断网也能合成。骁龙 8 Gen3 实测 CPU 6 线程合成速度已快于实时。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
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
                                    ZipVoiceLocal.downloadModelHfZip(ctx, mirror = true) { msg, pr ->
                                        modelStatusText = msg; modelProgress = pr
                                    }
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
                                    modelStatusText = "下载失败：${e.message}（GitHub 国内较慢，建议改用国内镜像下载）"
                                } finally {
                                    modelBusy = false
                                    modelReady = ZipVoiceLocal.status(ctx).first
                                }
                            }
                        }, modifier = Modifier.weight(1f), small = true, accent = false, enabled = !modelBusy)
                    }
                    Text("推荐「国内镜像下载」：自动拉取 int8 模型与声码器整包并解压（约 180 MB）。手动导入选包含 5 个核心文件的平铺 .zip 或已解压文件夹。", fontSize = 11.sp, color = p.sub, lineHeight = 16.sp)

                    Divider(color = p.hairline, modifier = Modifier.padding(vertical = 4.dp))
                    Text("推理后端", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                    YuwenSegmented(
                        options = listOf("CPU 推理", "NNAPI（未启用）"),
                        selected = if (s.localTtsProvider == "cpu") 0 else 1,
                        onSelect = { idx -> SettingsRepo.updateSettings { it.copy(localTtsProvider = if (idx == 0) "cpu" else "nnapi") } }
                    )
                    GlassSlider("CPU 线程数（推荐 6）", s.localTtsThreads.toFloat(), 2f..8f, { v -> SettingsRepo.updateSettings { it.copy(localTtsThreads = v.toInt()) } }, "${s.localTtsThreads} 线程")
                    Text("当前模型包的 NNAPI 在编译期被关闭（自动回落 CPU）。8 线程会因小核争抢变慢，建议保持 6 线程。", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)

                    var benchBusy by remember { mutableStateOf(false) }
                    var benchText by remember { mutableStateOf("") }
                    SolidButton(
                        text = if (benchBusy) "正在测速，请稍候…" else "一键测速（CPU 线程 4 / 6 / 8）",
                        onClick = {
                            if (benchBusy) return@SolidButton
                            if (!modelReady) { statusMsg = "请先下载或导入本地克隆模型再测速"; return@SolidButton }
                            if (refPath.isBlank() || !File(refPath).exists() || refText.trim().length < 4) {
                                statusMsg = "请先导入或录制参考音频，并填好原话后再测速"
                                return@SolidButton
                            }
                            benchBusy = true; benchText = "正在准备发音词典与参考音…"
                            scope.launch {
                                val out = withContext(Dispatchers.IO) {
                                    runCatching {
                                        ZipVoiceLocal.ensureEspeakData(ctx)
                                        val (pcm, sr) = try { WavUtil.readWavFile(File(refPath)) } catch (_: Exception) { WavUtil.decodeAnyAudioFile(File(refPath)) }
                                        val r4 = ZipVoiceLocal.benchmark(ctx, "cpu", 4, testSentence.ifBlank { "今天辛苦啦，早点休息。" }, pcm, sr, refText.trim(), s.ttsSpeed)
                                        val r6 = ZipVoiceLocal.benchmark(ctx, "cpu", 6, testSentence.ifBlank { "今天辛苦啦，早点休息。" }, pcm, sr, refText.trim(), s.ttsSpeed)
                                        val r8 = ZipVoiceLocal.benchmark(ctx, "cpu", 8, testSentence.ifBlank { "今天辛苦啦，早点休息。" }, pcm, sr, refText.trim(), s.ttsSpeed)
                                        Triple(r4, r6, r8)
                                    }
                                }
                                benchBusy = false
                                out.onSuccess { (a, b, c) ->
                                    fun fmt(r: ZipVoiceLocal.BenchResult): String =
                                        if (!r.ok) "失败：${r.error.take(100)}" else "加载 ${r.initMs} ms · 合成 ${r.genMs} ms · 音频 ${"%.1f".format(r.audioSec)}s · RTF ${"%.2f".format(r.genMs / 1000f / r.audioSec.coerceAtLeast(0.1f))}"
                                    benchText = "4 线程：${fmt(a)}\n\n6 线程：${fmt(b)}\n\n8 线程：${fmt(c)}\n\n（RTF < 1 表示合成比播放快）"
                                }.onFailure { e ->
                                    benchText = "测速失败：${e.message}"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        small = true, accent = false, enabled = !benchBusy
                    )
                    if (benchText.isNotBlank()) {
                        Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.canvas).padding(10.dp)) {
                            Text(benchText, fontSize = 12.sp, color = p.ink, lineHeight = 18.sp)
                        }
                    }
                }
            }
        }

        SectionHeader("", "参考声线样本", "安静无杂音的 5～20 秒录音效果最好")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("推荐本人现场录 5～20 秒安静自然的话；也可导入已获授权的音频（清洗后的微信语音请去掉旁人插话和 BGM）。无论哪种，都必须一字不差填写这段录音里说的原话。", fontSize = 12.5.sp, color = p.sub, lineHeight = 19.sp)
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
                        SolidButton("停止录音（已 ${recordSec}s）", onClick = {
                            val target = File(ctx.filesDir, "ref_audio/rec_${System.currentTimeMillis()}.wav")
                            val sec = try { recorder.stop(target) } catch (_: Exception) { 0 }
                            recording = false
                            if (sec >= 1) {
                                refPath = target.absolutePath
                                statusMsg = "已录制约 $sec 秒参考音，请填写这段录音的原文后保存。"
                            } else statusMsg = "录音时间太短，请至少录满 5 秒"
                        }, small = true, modifier = Modifier.weight(1f))
                    }
                    SolidButton("从文件选音频", onClick = { audioPicker.launch("audio/*") }, small = true, accent = false, modifier = Modifier.weight(1f))
                }
                if (refPath.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已选样本：${File(refPath).name}", fontSize = 11.sp, color = p.sub, modifier = Modifier.weight(1f))
                        Text("试听原声", fontSize = 11.5.sp, color = p.accent, modifier = Modifier.clickable { VoicePlayer.play(File(refPath)) })
                    }
                }
                YuwenTextField(refText, { refText = it }, label = "这段参考音频里说的原话（一字不差）", placeholder = "例：那还是三十六年前，一九八七年。", minLines = 2)

                if (tab == 0) {
                    SolidButton(
                        text = if (busy) "正在上传到电脑…" else "保存并上传到电脑声卡",
                        onClick = {
                            val srcFile = java.io.File(refPath)
                            if (refPath.isBlank() || !srcFile.exists()) {
                                statusMsg = "请先录一段参考音或选择音频文件"
                                return@SolidButton
                            }
                            if (refText.trim().length < 4) {
                                statusMsg = "请把参考音频的原话填完整（至少 4 个字）"
                                return@SolidButton
                            }
                            busy = true
                            statusMsg = "正在统一转成标准 WAV 并上传电脑…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val pair = try {
                                            WavUtil.readWavFile(srcFile)
                                        } catch (e: Exception) {
                                            WavUtil.decodeAnyAudioFile(srcFile)
                                        }
                                        val pcm = pair.first
                                        val rate = pair.second
                                        val tmpWav = java.io.File(ctx.cacheDir, "upload_" + System.currentTimeMillis() + ".wav")
                                        WavUtil.writeWav16(tmpWav, pcm, rate)
                                        PcVoiceBridge.uploadRef(pcUrl.trim(), tmpWav, refText.trim()).getOrThrow()
                                        val keepDir = java.io.File(ctx.filesDir, "ref_audio")
                                        keepDir.mkdirs()
                                        val keepFile = java.io.File(keepDir, "ref_" + c.id + ".wav")
                                        tmpWav.copyTo(keepFile, overwrite = true)
                                        keepFile.absolutePath
                                    }
                                }
                                busy = false
                                result.onSuccess { savedPath ->
                                    refPath = savedPath
                                    SettingsRepo.updateSettings { it.copy(pcBaseUrl = pcUrl.trim()) }
                                    SettingsRepo.saveCharacter(c.copy(refAudioPath = savedPath, refText = refText.trim(), voiceEnabled = true, voiceConsentAt = System.currentTimeMillis(), usePcVoice = true))
                                    statusMsg = "✓ 参考音已上传电脑并保存。点下方「合成并播放」试听效果。"
                                }.onFailure { e ->
                                    statusMsg = "上传失败：" + (e.message ?: "") + "\n可以切到「手机本地克隆模型」标签保存到本机使用。"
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
                            if (!modelReady) {
                                statusMsg = "手机本地模型还没就绪，请先在线下载或导入"
                                return@SolidButton
                            }
                            val srcFile = java.io.File(refPath)
                            if (refPath.isBlank() || !srcFile.exists()) {
                                statusMsg = "请先录参考音或选择音频文件"
                                return@SolidButton
                            }
                            if (refText.trim().length < 4) {
                                statusMsg = "请填写参考音频的准确原话（至少 4 个字）"
                                return@SolidButton
                            }
                            busy = true
                            statusMsg = "正在转换标准 WAV 并保存…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val (pcm, sr) = try { WavUtil.readWavFile(srcFile) } catch (_: Exception) { WavUtil.decodeAnyAudioFile(srcFile) }
                                        val keepDir = java.io.File(ctx.filesDir, "ref_audio")
                                        keepDir.mkdirs()
                                        val keepFile = java.io.File(keepDir, "ref_${c.id}_local.wav")
                                        WavUtil.writeWav16(keepFile, pcm, sr)
                                        keepFile.absolutePath
                                    }
                                }
                                busy = false
                                result.onSuccess { savedPath ->
                                    refPath = savedPath
                                    SettingsRepo.saveCharacter(
                                        c.copy(
                                            refAudioPath = savedPath,
                                            refText = refText.trim(),
                                            voiceEnabled = true,
                                            voiceConsentAt = System.currentTimeMillis(),
                                            usePcVoice = false
                                        )
                                    )
                                    statusMsg = "✓ 声线已存入手机本地，之后直接用这个音色说话即可（仅换声线时需重新录入）"
                                }.onFailure { e -> statusMsg = "音频转换失败：${e.message}" }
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
                            val fresh = SettingsRepo.db.getCharacter(c.id) ?: c
                            val voiceChar = fresh.copy(voiceEnabled = true, usePcVoice = tab == 0)
                            val r = withContext(Dispatchers.IO) {
                                VoicePlayer.synthesizeSmart(ctx, SettingsRepo.settings.value, voiceChar, testSentence, "自然温柔")
                            }
                            busy = false
                            r.onSuccess { result ->
                                val file = result.first
                                val fromPc = result.second
                                SettingsRepo.toastMessage.value = if (fromPc) "合成来源：电脑音色工坊" else "合成来源：手机本地模型"
                                VoicePlayer.play(file)
                            }.onFailure { e ->
                                statusMsg = e.message ?: "语音合成失败"
                            }
                        }
                    },
                    enabled = !busy
                )
            }
        }
    }
}

@Composable
private fun VoiceWarningGate(onPass: () -> Unit) {
    val p = LocalPalette.current
    var checked by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(5) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            delay(1000)
            countdown--
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(p.canvas).statusBarsPadding().navigationBarsPadding().padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("声音克隆授权警示", color = p.ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.warningBg).padding(18.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("严禁在对方不知情的情况下克隆他人声音", color = p.warningInk, fontSize = 17.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
                Text(
                    "《民法典》第 1023 条规定，对自然人声音的保护参照适用肖像权保护。未经本人明确同意，采集、训练、合成或使用可识别的他人声纹，侵害其声音权益，可能承担赔礼道歉、赔偿损失等法律责任。\n\n本功能仅限：\n1. 克隆你自己的声音；或\n2. 已获得声音本人明确、知情授权的声音。\n\n请勿以偷录、隐瞒克隆用途等方式采集他人声音。声纹文件只保存在手机或你自己的电脑上，不上传任何第三方语音平台。",
                    color = p.warningInk, fontSize = 13.sp, lineHeight = 21.sp
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { checked = !checked }) {
            Checkbox(checked = checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = p.accent))
            Text("我郑重承诺：所有克隆声线均已获得声音本人明确授权，绝不在对方不知情时克隆。", fontSize = 13.sp, color = p.ink, lineHeight = 20.sp)
        }
        SolidButton(
            text = if (countdown > 0) "请仔细阅读（" + countdown + " 秒后可继续）" else "我已阅读并确认授权承诺",
            onClick = { if (checked && countdown == 0) onPass() },
            enabled = checked && countdown == 0,
            modifier = Modifier.fillMaxWidth().height(50.dp)
        )
        TextButton(onClick = { Nav.back() }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("暂不开启，返回", fontSize = 12.sp, color = p.sub)
        }
    }
}
