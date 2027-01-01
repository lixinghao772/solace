package com.yuwen.app.voice

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.documentfile.provider.DocumentFile
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsZipVoiceModelConfig
import com.yuwen.app.data.CharacterProfile
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

data class PcHealth(val ok: Boolean, val backend: String, val refLoaded: Boolean, val device: String, val raw: String, val singReady: Boolean = false)

data class PcInboxItem(
    val id: String, val title: String, val text: String, val duration: Float,
    val engineLabel: String, val refId: String, val refText: String, val ts: Long, val hasRef: Boolean
)

object PcVoiceBridge {
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val JSON = "application/json; charset=utf-8".toMediaType()
    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun root(url: String) = url.trim().trimEnd('/')

    private fun isLanHost(host: String): Boolean {
        val h = host.lowercase().trim()
        if (h == "localhost" || h.startsWith("127.") || h == "::1" || h == "10.0.2.2") return false
        if (h.endsWith(".local")) return true
        if (Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").matches(h)) return true
        return h.startsWith("192.168.") || h.startsWith("10.")
    }

    /** 手机开着 VPN/代理时，普通 OkHttp 会把局域网请求送进 VPN 隧道绕远路卡十几秒；
     *  这里把局域网请求强制绑定到 Wi-Fi 底层 Network 的 socketFactory 直连电脑，并禁用 HTTP 代理与连接池复用。 */
    private fun clientFor(url: String): Pair<OkHttpClient, Boolean> {
        val ctx = appContext ?: return Pair(http, false)
        val host = try { Uri.parse(root(url)).host.orEmpty() } catch (_: Exception) { "" }
        if (!isLanHost(host)) return Pair(http, false)
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val wifi = cm.allNetworks.firstOrNull { n ->
                val c = cm.getNetworkCapabilities(n)
                c != null && c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
            } ?: return Pair(http, false)
            val dnsImpl = object : okhttp3.Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> = try {
                    wifi.getAllByName(hostname).toList()
                } catch (_: Exception) { okhttp3.Dns.SYSTEM.lookup(hostname) }
            }
            val noProxySelector = object : java.net.ProxySelector() {
                override fun select(uri: java.net.URI?): MutableList<java.net.Proxy> = mutableListOf(java.net.Proxy.NO_PROXY)
                override fun connectFailed(uri: java.net.URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) {}
            }
            val c = http.newBuilder()
                .socketFactory(wifi.socketFactory)
                .dns(dnsImpl)
                .proxy(java.net.Proxy.NO_PROXY)
                .proxySelector(noProxySelector)
                .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
                .connectTimeout(3, TimeUnit.SECONDS)
                .build()
            Pair(c, true)
        } catch (_: Exception) { Pair(http, false) }
    }

    private suspend fun withLanHttp(url: String, block: (OkHttpClient) -> Result<File>): File {
        val (c, usedLan) = clientFor(url)
        val r1 = block(c)
        if (r1.isSuccess || !usedLan) return r1.getOrThrow()
        // Wi-Fi 绑定失败时再兜底普通连接，保证极端网络环境也能通
        return block(http).getOrThrow()
    }

    suspend fun fetchInbox(pcBaseUrl: String): Result<Pair<Boolean, List<PcInboxItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val (cli, _) = clientFor(pcBaseUrl)
            val req = Request.Builder().url(root(pcBaseUrl) + "/solace/inbox").get().header("Connection", "close").build()
            cli.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("电脑返回 HTTP ${r.code}（电脑端需运行 solace Studio 或新版桥脚本）")
                val o = try { JSONObject(body) } catch (_: Exception) { throw IllegalStateException("电脑端不是新版 solace Studio 桌面软件") }
                val arr = o.optJSONArray("items") ?: org.json.JSONArray()
                val list = mutableListOf<PcInboxItem>()
                for (i in 0 until arr.length()) {
                    val it = arr.optJSONObject(i) ?: continue
                    list.add(PcInboxItem(
                        id = it.optString("id"), title = it.optString("title", "电脑推送语音"),
                        text = it.optString("text", ""), duration = it.optDouble("duration", 0.0).toFloat(),
                        engineLabel = it.optString("engine_label", "电脑合成"), refId = it.optString("ref_id", ""),
                        refText = it.optString("ref_text", ""), ts = it.optLong("ts", 0L),
                        hasRef = it.optBoolean("has_ref", false)
                    ))
                }
                Pair(o.optBoolean("studio", true), list)
            }
        }
    }

    suspend fun downloadInboxWav(context: Context, pcBaseUrl: String, itemId: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.filesDir, "received_voice").apply { mkdirs() }
            val out = File(dir, "inbox_${itemId}.wav")
            if (out.exists() && out.length() > 44) return@runCatching out
            val tmp = File(dir, "tmp_${itemId}_${System.currentTimeMillis()}.wav")
            tmp.delete()
            downloadToFile(pcBaseUrl, "/solace/inbox_wav?id=" + java.net.URLEncoder.encode(itemId, "UTF-8"), tmp)
            if (tmp.length() < 44) throw IllegalStateException("电脑返回的音频为空")
            if (!tmp.renameTo(out)) tmp.copyTo(out, overwrite = true)
            out
        }
    }

    suspend fun downloadRefWav(context: Context, pcBaseUrl: String, refId: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.filesDir, "received_voice").apply { mkdirs() }
            val out = File(dir, "ref_${refId}.wav")
            if (out.exists() && out.length() > 44) return@runCatching out
            downloadToFile(pcBaseUrl, "/solace/ref_wav?id=" + java.net.URLEncoder.encode(refId, "UTF-8"), out)
            if (out.length() < 44) throw IllegalStateException("电脑返回的参考音为空")
            out
        }
    }

    private suspend fun downloadToFile(pcBaseUrl: String, apiPath: String, dest: File) {
        suspend fun attempt(c: OkHttpClient) {
            val req = Request.Builder().url(root(pcBaseUrl) + apiPath).get().header("Connection", "close").build()
            c.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("下载失败 HTTP ${r.code}")
                val b = r.body?.bytes() ?: throw IllegalStateException("电脑返回空内容")
                dest.writeBytes(b)
            }
        }
        val (cli, usedLan) = clientFor(pcBaseUrl)
        try { attempt(cli) } catch (e: Exception) {
            if (!usedLan) throw e
            attempt(http)
        }
    }

    suspend fun health(pcBaseUrl: String): Result<PcHealth> = withContext(Dispatchers.IO) {
        runCatching {
            val (cli, _) = clientFor(pcBaseUrl)
            val req = Request.Builder().url(root(pcBaseUrl) + "/health").get().header("Connection", "close").build()
            cli.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("电脑语音服务返回 HTTP ${r.code}（请确认 voice_server.py 已启动）")
                val o = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                PcHealth(true, o.optString("backend", "未知"), o.optBoolean("ref_loaded", false), o.optString("device", ""), body, o.optBoolean("sing_ready", false))
            }
        }
    }

    suspend fun uploadRef(pcBaseUrl: String, wavFile: File, refText: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val b64 = android.util.Base64.encodeToString(wavFile.readBytes(), android.util.Base64.NO_WRAP)
            val json = JSONObject().put("audio_base64", b64).put("ref_text", refText).toString().toRequestBody(JSON)
            val (cli, _) = clientFor(pcBaseUrl)
            val req = Request.Builder().url(root(pcBaseUrl) + "/set_ref").post(json).header("Connection", "close").build()
            cli.newCall(req).execute().use { r ->
                val b = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("上传参考音失败 HTTP ${r.code}：$b")
                b
            }
        }
    }

    suspend fun tts(context: Context, pcBaseUrl: String, text: String, emotion: String, speed: Float): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val json = JSONObject().put("text", text).put("emotion", emotion).put("speed", speed.toDouble()).toString().toRequestBody(JSON)
            val req = Request.Builder().url(root(pcBaseUrl) + "/tts").post(json).header("Connection", "close").build()
            withLanHttp(pcBaseUrl) { cli ->
              runCatching {
              cli.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    val msg = r.body?.string().orEmpty()
                    throw IllegalStateException("电脑合成失败 HTTP ${r.code}：${msg.take(200)}")
                }
                val bytes = r.body?.bytes() ?: throw IllegalStateException("电脑返回空音频")
                require(bytes.size > 44) { "电脑返回的音频太短，可能合成失败" }
                val out = File(context.cacheDir, "voice_pc_${System.currentTimeMillis()}.wav")
                out.writeBytes(bytes)
                out
              }
              }
            }
        }
    }

    /** 电脑显卡 AI 翻唱：上传歌曲/人声干声音频到电脑 voice_server.py 的 /sing 接口换音色。 */
    suspend fun sing(context: Context, pcBaseUrl: String, wavFile: File, pitchSemi: Float): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val b64 = android.util.Base64.encodeToString(wavFile.readBytes(), android.util.Base64.NO_WRAP)
            val json = JSONObject().put("audio_base64", b64).put("pitch", pitchSemi.toDouble()).toString().toRequestBody(JSON)
            val req = Request.Builder().url(root(pcBaseUrl) + "/sing").post(json).header("Connection", "close").build()
            withLanHttp(pcBaseUrl) { cli ->
              runCatching {
              cli.newCall(req).execute().use { r ->
                val bytes = r.body?.bytes() ?: throw IllegalStateException("电脑返回空音频")
                if (!r.isSuccessful) {
                    val msg = try { JSONObject(String(bytes)).optString("error") } catch (_: Exception) { String(bytes) }
                    throw IllegalStateException(msg.take(300).ifBlank { "电脑翻唱失败 HTTP ${r.code}" })
                }
                require(bytes.size > 44) { "电脑返回的翻唱音频无效" }
                val out = File(context.cacheDir, "sing_pc_${System.currentTimeMillis()}.wav")
                out.writeBytes(bytes)
                out
              }
              }
            }
        }
    }
}

object ZipVoiceLocal {
    const val ARCHIVE_NAME = "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2"
    const val ARCHIVE_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$ARCHIVE_NAME"
    const val VOCODER_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos_24khz.onnx"
    const val HF_ZIP_MIRROR_URL = "https://hf-mirror.com/zuimengqm/zipvoice-distill-zh-en-emilia/resolve/main/zv-int8.zip"
    const val HF_ZIP_URL = "https://huggingface.co/zuimengqm/zipvoice-distill-zh-en-emilia/resolve/main/zv-int8.zip"

    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).followRedirects(true).build()
    private val lock = Any()
    @Volatile private var ttsInstance: OfflineTts? = null
    @Volatile private var instanceKey: String = ""
    @Volatile var lastInitError: String = ""
    @Volatile var activeProvider: String = "cpu"
    @Volatile var fallbackNote: String = ""

    private fun releaseInstance(inst: OfflineTts?) {
        if (inst == null) return
        try { inst.javaClass.getMethod("release").invoke(inst) } catch (_: Exception) {
            try { inst.javaClass.getMethod("close").invoke(inst) } catch (_: Exception) {}
        }
    }

    /** espeak-ng-data 是 sherpa ZipVoice 前端的硬性依赖（缺失会 native _Exit(-1) 杀进程）。
     *  优先用模型目录内的，缺失则从 App 内置 assets 自动离线解压。 */
    fun ensureEspeakData(context: Context): File {
        val modelDir = modelRoot(context)
        val espeakDir = File(modelDir, "espeak-ng-data")
        if (File(espeakDir, "phondata").length() > 1000 && File(espeakDir, "cmn_dict").length() > 1000) {
            return espeakDir
        }
        espeakDir.mkdirs()
        context.assets.open("espeak-ng-data.zip").use { input ->
            java.util.zip.ZipInputStream(input.buffered()).use { zis ->
                var entry = zis.nextEntry
                val rootCanon = espeakDir.canonicalPath
                while (entry != null) {
                    val out = File(espeakDir, entry.name)
                    if (out.canonicalPath.startsWith(rootCanon)) {
                        if (entry.isDirectory) out.mkdirs()
                        else {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { outStream -> zis.copyTo(outStream) }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        return espeakDir
    }

    private fun buildConfig(dir: File, espeakDir: File, provider: String, threads: Int) = OfflineTtsConfig(
        model = OfflineTtsModelConfig(
            zipvoice = OfflineTtsZipVoiceModelConfig(
                tokens = File(dir, "tokens.txt").absolutePath,
                encoder = File(dir, "encoder.int8.onnx").absolutePath,
                decoder = File(dir, "decoder.int8.onnx").absolutePath,
                vocoder = File(dir, "vocos_24khz.onnx").absolutePath,
                dataDir = espeakDir.absolutePath,
                lexicon = File(dir, "lexicon.txt").absolutePath,
                featScale = 0.1f,
                tShift = 0.5f,
                targetRms = 0.1f,
                guidanceScale = 1.0f
            ),
            numThreads = threads.coerceIn(1, 8),
            debug = false,
            provider = provider
        ),
        maxNumSentences = 4
    )

    private fun createForProvider(dir: File, espeakDir: File, wantProvider: String, threads: Int): Pair<OfflineTts, String> {
        try {
            val inst = OfflineTts(assetManager = null, config = buildConfig(dir, espeakDir, wantProvider, threads))
            return Pair(inst, wantProvider)
        } catch (t: Throwable) {
            if (wantProvider != "cpu") {
                val note = "后端 $wantProvider 初始化失败，已自动回退 CPU：${t.message?.take(100)}"
                fallbackNote = note
                lastInitError = note
                val inst = OfflineTts(assetManager = null, config = buildConfig(dir, espeakDir, "cpu", threads))
                return Pair(inst, "cpu")
            }
            throw t
        }
    }

    private fun modelRoot(context: Context) = File(context.filesDir, "models/zipvoice")

    fun status(context: Context): Triple<Boolean, File, String> {
        val dir = modelRoot(context)
        val needed = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt", "lexicon.txt", "vocos_24khz.onnx")
        val missing = needed.filter { !File(dir, it).exists() || File(dir, it).length() < 100 }
        val sizeMb = if (dir.exists()) dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1048576 else 0
        return Triple(missing.isEmpty(), dir, if (missing.isEmpty()) "已就绪（约 ${sizeMb} MB）" else "缺少 ${missing.size} 个核心文件（已下载 ${sizeMb} MB）")
    }

    private fun downloadTo(url: String, outFile: File, label: String, onProgress: suspend (String, Float) -> Unit) {
        outFile.parentFile?.mkdirs()
        val tmp = File(outFile.parentFile, outFile.name + ".part")
        val req = Request.Builder().url(url).header("User-Agent", "Yuwen-App").get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("下载 $label 失败：HTTP ${r.code}（可尝试填 GitHub 加速前缀，或用「选择已解压文件夹」导入）")
            val total = r.body?.contentLength() ?: -1L
            val body = r.body ?: throw IllegalStateException("空响应")
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var readTotal = 0L; var lastCb = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        if (readTotal - lastCb > 512 * 1024) {
                            lastCb = readTotal
                            val pct = if (total > 0) readTotal.toFloat() / total else 0f
                            kotlinx.coroutines.runBlocking { onProgress("$label：${readTotal / 1048576} MB" + (if (total > 0) " / ${total / 1048576} MB" else ""), pct) }
                        }
                    }
                }
            }
        }
        if (outFile.exists()) outFile.delete()
        tmp.renameTo(outFile)
    }

    suspend fun downloadModel(context: Context, mirrorPrefix: String, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        val dir = modelRoot(context)
        dir.mkdirs()
        val tarFile = File(context.cacheDir, ARCHIVE_NAME)
        val prefix = mirrorPrefix.trim().let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
        downloadTo(prefix + ARCHIVE_URL, tarFile, "下载 ZipVoice 模型包", onProgress)

        onProgress("正在解压模型包（文件较大，请稍候）", 0.5f)
        val prefixDir = "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/"
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(tarFile)))).use { tis ->
            var entry = tis.nextEntry
            val canonicalRoot = dir.canonicalPath
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                val rel = when {
                    name.startsWith(prefixDir) -> name.removePrefix(prefixDir)
                    else -> name
                }
                if (rel.isNotBlank() && !rel.contains("..")) {
                    val out = File(dir, rel)
                    if (entry.isDirectory) out.mkdirs()
                    else if (rel.endsWith(".onnx") || rel.endsWith(".txt") || rel.startsWith("espeak-ng-data/") || rel.startsWith("test_wavs/")) {
                        out.parentFile?.mkdirs()
                        if (out.canonicalPath.startsWith(canonicalRoot)) {
                            out.outputStream().use { tis.copyTo(it) }
                        }
                    }
                }
                entry = tis.nextEntry
            }
        }
        tarFile.delete()
        onProgress("正在下载声码器 vocos_24khz.onnx", 0.88f)
        downloadTo(prefix + VOCODER_URL, File(dir, "vocos_24khz.onnx"), "下载声码器", onProgress)
        val ok = status(context).first
        if (!ok) throw IllegalStateException("解压完成但校验未通过：" + status(context).third)
        onProgress("手机本地克隆模型已就绪", 1f)
    }

    /** 平铺 int8 zip 解压：兼容官方命名（*.int8.onnx）和镜像重命名（*.onnx），只取 5 个核心文件 */
    private fun extractFlatZip(zipFile: File, dir: File, onProgress: suspend (String, Float) -> Unit) {
        val needed = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt", "lexicon.txt", "vocos_24khz.onnx")
        var totalBytes = 0L
        java.util.zip.ZipFile(zipFile).use { zf ->
            val entries = zf.entries().toList()
            entries.forEach { totalBytes += it.size.coerceAtLeast(0L) }
            val doneFlags = mutableSetOf<String>()
            var copied = 0L
            for (entry in entries) {
                val base = entry.name.replace('\\', '/').substringAfterLast('/')
                if (entry.isDirectory || base.isBlank() || base.contains("..")) continue
                val targetName = when {
                    base.startsWith("encoder") && base.endsWith(".onnx") -> "encoder.int8.onnx"
                    base.startsWith("decoder") && base.endsWith(".onnx") -> "decoder.int8.onnx"
                    base == "tokens.txt" -> "tokens.txt"
                    base == "lexicon.txt" -> "lexicon.txt"
                    base.startsWith("vocos") && base.endsWith(".onnx") -> "vocos_24khz.onnx"
                    else -> continue
                }
                val target = File(dir, targetName)
                if (!target.canonicalPath.startsWith(dir.canonicalPath)) continue
                zf.getInputStream(entry).use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }
                doneFlags.add(targetName)
                copied += entry.size.coerceAtLeast(0L)
                val pct = if (totalBytes > 0) (copied.toFloat() / totalBytes).coerceIn(0.05f, 1f) else 0.5f
                kotlinx.coroutines.runBlocking { onProgress("解压 $targetName…", pct) }
            }
            val missing = needed.filter { it !in doneFlags || !File(dir, it).exists() }
            if (missing.isNotEmpty()) throw IllegalStateException("zip 里缺少核心文件：${missing.joinToString("、")}。请使用 ZipVoice 蒸馏版 int8 模型 zip。")
        }
    }

    /** 国内推荐的在线下载方式：直接从 HuggingFace / hf-mirror 拉平铺 int8 zip 并解压 */
    suspend fun downloadModelHfZip(context: Context, mirror: Boolean, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        val dir = modelRoot(context)
        dir.mkdirs()
        val zipFile = File(context.cacheDir, "zv-int8-flat.zip")
        val url = if (mirror) HF_ZIP_MIRROR_URL else HF_ZIP_URL
        downloadTo(url, zipFile, "下载模型整包") { msg, pr -> onProgress(msg, pr * 0.75f) }
        onProgress("正在解压 5 个核心模型文件…", 0.76f)
        extractFlatZip(zipFile, dir) { msg, pr -> onProgress(msg, 0.75f + pr * 0.25f) }
        zipFile.delete()
        if (!status(context).first) throw IllegalStateException("解压后校验未通过：" + status(context).third)
        onProgress("手机本地克隆模型已就绪", 1f)
    }

    /** 从手机本地 .zip 整包导入（支持官方解压打包 zip 或平铺 zip） */
    suspend fun importFromZip(context: Context, zipUri: Uri, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "zv_import_${System.currentTimeMillis()}.zip")
        try {
            context.contentResolver.openInputStream(zipUri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                ?: throw IllegalStateException("无法读取所选 zip 文件")
            if (tmp.length() < 1024) throw IllegalStateException("zip 文件太小，不是有效模型包")
            val dir = modelRoot(context)
            dir.mkdirs()
            onProgress("正在解压本地 zip…", 0.2f)
            extractFlatZip(tmp, dir) { msg, pr -> onProgress(msg, pr) }
            if (!status(context).first) throw IllegalStateException("解压后校验未通过：" + status(context).third)
            onProgress("本地 zip 导入完成", 1f)
        } finally {
            tmp.delete()
        }
    }

    suspend fun importFromTree(context: Context, treeUri: Uri, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: throw IllegalStateException("无法打开所选文件夹")
        val found = mutableMapOf<String, DocumentFile>()
        fun walk(doc: DocumentFile) {
            if (!doc.isDirectory) return
            for (child in doc.listFiles()) {
                val name = child.name ?: continue
                if (child.isDirectory) {
                    if (name == "espeak-ng-data" || name == "test_wavs") found["DIR:$name"] = child
                    else walk(child)
                } else {
                    when {
                        name.startsWith("encoder") && name.endsWith(".onnx") -> found["encoder"] = child
                        name.startsWith("decoder") && name.endsWith(".onnx") -> found["decoder"] = child
                        name == "tokens.txt" -> found["tokens.txt"] = child
                        name == "lexicon.txt" -> found["lexicon.txt"] = child
                        name.startsWith("vocos") && name.endsWith(".onnx") -> found["vocoder"] = child
                    }
                }
            }
        }
        walk(rootDoc)
        val dir = modelRoot(context)
        dir.mkdirs()
        val required = listOf("encoder", "decoder", "tokens.txt", "lexicon.txt")
        val missing = required.filter { !found.containsKey(it) }
        if (missing.isNotEmpty()) throw IllegalStateException("所选文件夹缺少：${missing.joinToString("、")}。请选解压后的 sherpa-onnx-zipvoice-distill-int8-zh-en-emilia 文件夹（声码器 vocos_24khz.onnx 放在同一目录会自动识别）。")

        suspend fun copyDoc(doc: DocumentFile, target: File) {
            onProgress("复制 ${doc.name}（${(doc.length() / 1048576)} MB）", 0.5f)
            context.contentResolver.openInputStream(doc.uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("读取 ${doc.name} 失败")
        }

        copyDoc(found["encoder"]!!, File(dir, "encoder.int8.onnx"))
        copyDoc(found["decoder"]!!, File(dir, "decoder.int8.onnx"))
        copyDoc(found["tokens.txt"]!!, File(dir, "tokens.txt"))
        copyDoc(found["lexicon.txt"]!!, File(dir, "lexicon.txt"))
        val vocTarget = File(dir, "vocos_24khz.onnx")
        if (found["vocoder"] != null) {
            copyDoc(found["vocoder"]!!, vocTarget)
        } else {
            onProgress("模型目录内没有声码器，自动联网下载 vocos_24khz.onnx…", 0.85f)
            downloadTo(VOCODER_URL, vocTarget, "下载声码器", onProgress)
        }
        onProgress("本地模型导入完成", 1f)
    }

    private fun getOrCreateTts(context: Context, provider: String, threads: Int): OfflineTts = synchronized(lock) {
        val key = "$provider|$threads"
        if (ttsInstance != null && instanceKey == key) {
            if (provider != "cpu") activeProvider = activeProvider else activeProvider = "cpu"
            return ttsInstance!!
        }
        val dir = modelRoot(context)
        releaseInstance(ttsInstance)
        ttsInstance = null; instanceKey = ""
        try {
            val espeakDir = ensureEspeakData(context)
            val (inst, usedProvider) = createForProvider(dir, espeakDir, provider, threads)
            ttsInstance = inst; instanceKey = key; activeProvider = usedProvider
            inst
        } catch (e: Throwable) {
            lastInitError = e.message ?: e.toString()
            throw IllegalStateException("本地 ZipVoice 初始化失败：${e.message}（请确认模型文件完整，且在 arm64 真机上运行）")
        }
    }

    private fun runGen(tts: OfflineTts, cleanText: String, refPcm: FloatArray, refSampleRate: Int, refText: String, speed: Float, ctx: Context): File {
        val steps = SettingsRepo.settings.value.ttsNumSteps.coerceIn(4, 16)
        val g = GenerationConfig(
            silenceScale = 0.3f, speed = speed.coerceIn(0.6f, 1.6f),
            referenceAudio = refPcm, referenceSampleRate = refSampleRate, referenceText = refText, numSteps = steps,
            extra = mapOf("min_char_in_sentence" to "20")
        )
        val audio = tts.generateWithConfig(cleanText, g)
        if (audio.samples.isEmpty()) throw IllegalStateException("本地模型返回空音频")
        val polished = WavUtil.polishOutput(audio.samples)
        val out = File(ctx.cacheDir, "voice_local_${System.currentTimeMillis()}_${(100..999).random()}.wav")
        WavUtil.writeWav16(out, polished, audio.sampleRate)
        return out
    }

    suspend fun synthesize(context: Context, text: String, refPcm: FloatArray, refSampleRate: Int, refText: String, speed: Float, providerOverride: String? = null, threadsOverride: Int? = null): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                val clean = com.yuwen.app.data.TextSanitizer.forTts(text).ifBlank { throw IllegalStateException("清洗动作括号/表情后没有可朗读的文字") }
                val wantP = providerOverride ?: SettingsRepo.settings.value.localTtsProvider
                val threads = threadsOverride ?: SettingsRepo.settings.value.localTtsThreads
                val tts = getOrCreateTts(context, wantP, threads)
                try {
                    runGen(tts, clean, refPcm, refSampleRate, refText, speed, context)
                } catch (e: Throwable) {
                    // 若 NNAPI 在运行期算子失败，重建纯 CPU 实例兜底
                    if (wantP != "cpu" && activeProvider != "cpu") {
                        fallbackNote = "运行期 $wantP 算子不兼容，已切回 CPU"
                        getOrCreateTts(context, "cpu", threads)
                        runGen(ttsInstance!!, clean, refPcm, refSampleRate, refText, speed, context)
                    } else throw e
                }
            }
        }

    data class BenchResult(val wantProvider: String, val actualProvider: String, val ok: Boolean, val initMs: Long, val genMs: Long, val audioSec: Float, val error: String = "")

    /** 独立实例测速：先计时加载模型，再计时纯推理（避免首次初始化混淆对比） */
    suspend fun benchmark(context: Context, wantProvider: String, threads: Int, text: String, refPcm: FloatArray, refSampleRate: Int, refText: String, speed: Float): BenchResult =
        withContext(Dispatchers.Default) {
            val clean = com.yuwen.app.data.TextSanitizer.forTts(text).ifBlank { text }
            val dir = modelRoot(context)
            var inst: OfflineTts? = null
            try {
                val t0 = System.currentTimeMillis()
                val espeakDir = ensureEspeakData(context)
                val (created, actual) = createForProvider(dir, espeakDir, wantProvider, threads)
                inst = created
                val initMs = System.currentTimeMillis() - t0
                val t1 = System.currentTimeMillis()
                val g = GenerationConfig(silenceScale = 0.2f, speed = speed.coerceIn(0.6f, 1.6f), referenceAudio = refPcm, referenceSampleRate = refSampleRate, referenceText = refText, numSteps = SettingsRepo.settings.value.ttsNumSteps.coerceIn(4, 16))
                val audio = created.generateWithConfig(clean, g)
                val genMs = System.currentTimeMillis() - t1
                val sec = if (audio.sampleRate > 0) audio.samples.size.toFloat() / audio.sampleRate else 0f
                BenchResult(wantProvider, actual, true, initMs, genMs, sec)
            } catch (e: Throwable) {
                BenchResult(wantProvider, "失败", false, 0, 0, 0f, e.message ?: e.toString())
            } finally {
                releaseInstance(inst)
            }
        }
}

object VoicePlayer {
    private var refCacheKey: String = ""
    private var refCachePcm: FloatArray? = null
    private var refCacheSr: Int = 24000

    private fun loadRefCached(file: File): Pair<FloatArray, Int> {
        val key = file.absolutePath + "|" + file.lastModified() + "|" + file.length()
        if (refCacheKey == key && refCachePcm != null) return Pair(refCachePcm!!, refCacheSr)
        val pair = WavUtil.readWavFile(file)
        refCacheKey = key; refCachePcm = pair.first; refCacheSr = pair.second
        return pair
    }
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())
    var currentPath: String? = null
        private set
    var playingPath: String? = null
        private set
    var onComplete: (() -> Unit)? = null
    private val listeners = mutableListOf<(String?) -> Unit>()

    fun addListener(l: (String?) -> Unit) { listeners.add(l) }
    fun removeListener(l: (String?) -> Unit) { listeners.remove(l) }

    private fun notifyState(p: String?) {
        playingPath = p
        main.post { listeners.forEach { it(p) } }
    }

    fun play(file: File, pitchSemi: Float = SettingsRepo.settings.value.ttsPitchSemi) {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        val mp = MediaPlayer()
        player = mp
        currentPath = file.absolutePath
        mp.setDataSource(file.absolutePath)
        mp.setOnCompletionListener { notifyState(null); onComplete?.invoke() }
        mp.setOnPreparedListener {
            try {
                val factor = Math.pow(2.0, pitchSemi.coerceIn(-12f, 12f) / 12.0).toFloat()
                it.playbackParams = it.playbackParams.setPitch(factor)
            } catch (_: Exception) {}
            it.start(); notifyState(file.absolutePath)
        }
        mp.prepareAsync()
    }

    fun stop() {
        val p = player
        player = null
        try { p?.stop() } catch (_: Exception) {}
        try { p?.release() } catch (_: Exception) {}
        notifyState(null)
    }

    suspend fun synthesizeSmart(context: Context, settings: com.yuwen.app.data.AppSettings, char: CharacterProfile, text: String, emotion: String): Result<Pair<File, Boolean>> {
        val clean = com.yuwen.app.data.TextSanitizer.forTts(text)
        if (clean.isBlank()) return Result.failure(IllegalStateException("这句话没有需要念出的文字"))
        // 优先电脑 GPU 本地推理；电脑不可达且配置了本地模型时自动降级手机本地 ZipVoice
        if (char.usePcVoice && settings.ttsPreferPc) {
            val pcRes = PcVoiceBridge.tts(context, settings.pcBaseUrl, clean, emotion, settings.ttsSpeed)
            if (pcRes.isSuccess) return pcRes.map { Pair(it, true) }
            // PC 失败降级本地
            if (!ZipVoiceLocal.status(context).first) return Result.failure(IllegalStateException("电脑音色工坊连不上：${pcRes.exceptionOrNull()?.message}\n（手机本地模型尚未就绪，可在「音色」页下载或改手动）"))
        }
        if (ZipVoiceLocal.status(context).first) {
            if (char.refAudioPath.isBlank() || char.refText.isBlank()) {
                return Result.failure(IllegalStateException("手机本地克隆需要参考音频与对应原文，请到「音色」页录入参考声线"))
            }
            val refFile = File(char.refAudioPath)
            if (!refFile.exists()) return Result.failure(IllegalStateException("参考音频文件已不存在"))
            val (pcm, sr) = withContext(Dispatchers.IO) { loadRefCached(refFile) }
            val r = ZipVoiceLocal.synthesize(context, clean, pcm, sr, char.refText, settings.ttsSpeed)
            return r.map { Pair(it, false) }
        }
        return Result.failure(IllegalStateException("尚无可用克隆声线：请打开电脑上的音色工坊并测试连接，或在手机上下载本地克隆模型"))
    }
}
