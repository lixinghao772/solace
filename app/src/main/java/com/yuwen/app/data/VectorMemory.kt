package com.yuwen.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

object VectorMemory {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).followRedirects(true).build()
    private val sessionLock = Mutex()
    private val indexLock = Mutex()
    @Volatile private var session: OrtSession? = null
    @Volatile private var vocab: Map<String, Int>? = null
    @Volatile var lastError: String = ""
    @Volatile var lastDebug: String = ""
    @Volatile private var modelDim: Int = 0
    @Volatile var lastEmbedMs: Long = 0L

    private fun dir(ctx: Context) = File(ctx.filesDir, "models/bge").apply { mkdirs() }

    fun modelFile(ctx: Context) = File(dir(ctx), "model_quantized.onnx")
    fun vocabFile(ctx: Context) = File(dir(ctx), "vocab.txt")

    fun status(ctx: Context): Triple<Boolean, String, Long> {
        val f = modelFile(ctx); val v = vocabFile(ctx)
        val ok = f.exists() && f.length() > 10_000_000 && v.exists() && v.length() > 50_000
        val mb = (if (f.exists()) f.length() else 0) / 1048576
        val info = if (ok) "已就绪（int8 模型 ${mb} MB，纯离线 0 Token）" else "未下载（模型约 24 MB + 词表 1 MB）"
        return Triple(ok, info, f.length())
    }

    private suspend fun downloadFile(url: String, out: File, onProgress: suspend (String, Float) -> Unit, label: String) {
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".part")
        val req = Request.Builder().url(url).header("User-Agent", "Yuwen-App").get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("下载${label}失败 HTTP ${r.code}")
            val total = r.body?.contentLength() ?: -1L
            r.body!!.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024); var read = 0L; var last = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        output.write(buf, 0, n); read += n
                        if (read - last > 1024 * 1024) {
                            last = read
                            onProgress("$label ${read / 1048576} MB" + if (total > 0) " / ${total / 1048576} MB" else "", if (total > 0) read.toFloat() / total else 0f)
                        }
                    }
                }
            }
        }
        if (out.exists()) out.delete()
        tmp.renameTo(out)
    }

    suspend fun download(ctx: Context, mirrorPrefix: String, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        val host = mirrorPrefix.trim().trimEnd('/').ifEmpty { "https://hf-mirror.com" }
        val base = "$host/Xenova/bge-small-zh-v1.5/resolve/main"
        downloadFile("$base/vocab.txt", vocabFile(ctx), onProgress, "中文词表")
        downloadFile("$base/onnx/model_quantized.onnx", modelFile(ctx), onProgress, "向量模型")
        val s = status(ctx)
        if (!s.first) throw IllegalStateException("文件下载后校验未通过：" + s.second)
        lastError = ""
        onProgress("本地向量模型下载完成", 1f)
    }

    suspend fun importFiles(ctx: Context, uris: List<Uri>, onProgress: suspend (String, Float) -> Unit) = withContext(Dispatchers.IO) {
        var gotOnnx = false; var gotVocab = false
        for (u in uris) {
            onProgress("复制模型文件…", 0.5f)
            val headName = runCatching {
                ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull().orEmpty()
            if (headName.endsWith(".txt") || headName.contains("vocab")) {
                ctx.contentResolver.openInputStream(u)?.use { inp -> vocabFile(ctx).outputStream().use { inp.copyTo(it) } }
                    ?: throw IllegalStateException("无法读取词表文件")
                gotVocab = true
            } else {
                ctx.contentResolver.openInputStream(u)?.use { inp -> modelFile(ctx).outputStream().use { inp.copyTo(it) } }
                    ?: throw IllegalStateException("无法读取模型文件")
                gotOnnx = true
            }
        }
        if (!gotOnnx || !gotVocab) throw IllegalStateException("请一次选中两个文件：model_quantized.onnx（或 model.onnx）和 vocab.txt（当前缺 ${if (!gotOnnx) "ONNX 模型 " else ""}${if (!gotVocab) "vocab.txt" else ""}）")
        sessionLock.withLock { session?.close(); session = null; vocab = null }
        onProgress("本地向量模型导入完成", 1f)
    }

    private suspend fun getSession(ctx: Context): OrtSession = sessionLock.withLock {
        session?.let { return it }
        val (ok, msg) = status(ctx)
        if (!ok) throw IllegalStateException("本地向量模型未就绪：$msg")
        val s = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        val created = OrtEnvironment.getEnvironment().createSession(modelFile(ctx).absolutePath, s)
        // 加载词表
        val map = HashMap<String, Int>(24000)
        var idx = 0
        vocabFile(ctx).forEachLine { line ->
            val tok = line.removeSuffix("\r")
            if (tok.isNotEmpty() && !map.containsKey(tok)) map[tok] = idx
            idx++
        }
        vocab = map
        session = created
        created
    }

    // ---- BERT WordPiece 分词（中文逐字 + 英文子词） ----
    private fun basicTokenize(text: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        fun flush() { if (sb.isNotEmpty()) { out.add(sb.toString()); sb.clear() } }
        for (ch in text.lowercase()) {
            when {
                ch.isWhitespace() -> flush()
                ch.code in 0x4E00..0x9FFF -> { flush(); out.add(ch.toString()) }
                ch.isLetterOrDigit() -> sb.append(ch)
                else -> { flush(); out.add(ch.toString()) }
            }
        }
        flush()
        return out
    }

    private fun wordpiece(text: String, v: Map<String, Int>): IntArray {
        val unk = v["[UNK]"] ?: 100
        val ids = ArrayList<Int>()
        ids.add(v["[CLS]"] ?: 101)
        for (w in basicTokenize(text)) {
            if (w.length > 40) { ids.add(unk); continue }
            val sub = mutableListOf<Int>()
            var start = 0; var okAll = true
            while (start < w.length) {
                var end = w.length
                var cur = -1
                while (end > start) {
                    val piece = (if (start > 0) "##" else "") + w.substring(start, end)
                    val id = v[piece]
                    if (id != null) { cur = id; break }
                    end--
                }
                if (cur < 0) { okAll = false; break }
                sub.add(cur); start = end
            }
            if (okAll) ids.addAll(sub) else ids.add(unk)
        }
        ids.add(v["[SEP]"] ?: 102)
        return ids.toIntArray()
    }

    private fun flattenTensor(value: Any?): Triple<List<Int>, FloatArray, Boolean> {
        when (value) {
            is FloatArray -> return Triple(listOf(value.size), value, false)
            is Array<*> -> {
                val dims = ArrayList<Int>()
                var cur: Any? = value
                while (cur is Array<*>) {
                    dims.add(cur.size)
                    cur = cur.firstOrNull()
                }
                val flat = ArrayList<Float>()
                fun walk(o: Any?) {
                    when (o) {
                        is FloatArray -> for (f in o) flat.add(f)
                        is Array<*> -> for (e in o) walk(e)
                        is Float -> flat.add(o)
                    }
                }
                walk(value)
                return Triple(dims, flat.toFloatArray(), dims.size >= 3)
            }
        }
        throw IllegalStateException("未知向量输出类型：${value?.javaClass?.simpleName}")
    }

    suspend fun embed(ctx: Context, text: String): FloatArray? = withContext(Dispatchers.Default) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext null
        try {
            val t0 = System.currentTimeMillis()
            val s = getSession(ctx)
            val v = vocab ?: return@withContext null
            val ids = wordpiece(clean.take(120), v)
            val finalIds = if (ids.size > 128) ids.copyOf(128).apply { this[127] = v["[SEP]"] ?: 102 } else ids
            val len = finalIds.size
            val inputIds = LongArray(len) { finalIds[it].toLong() }
            val mask = LongArray(len) { 1L }
            val types = LongArray(len)
            val shape = longArrayOf(1, len.toLong())
            val env = OrtEnvironment.getEnvironment()
            val tensors = mutableListOf<OnnxTensor>()
            val feed = HashMap<String, OnnxTensor>()
            try {
                for (name in s.inputNames) {
                    val t = when (name) {
                        "input_ids" -> OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), shape)
                        "attention_mask" -> OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
                        "token_type_ids" -> OnnxTensor.createTensor(env, LongBuffer.wrap(types), shape)
                        else -> null
                    }
                    if (t != null) { tensors.add(t); feed[name] = t }
                }
                s.run(feed).use { out ->
                    // 优先 sentence_embedding，否则第一个输出的 [CLS] 向量（bge 标准 CLS 池化）
                    var idx = 0
                    s.outputNames.forEachIndexed { i, n -> if (n.contains("sentence_embedding")) idx = i }
                    val tensor = out[idx]
                    val value = tensor.value
                    fun dimsOf(o: Any?): List<Int> = when (o) {
                        is FloatArray -> listOf(o.size)
                        is Array<*> -> listOf(o.size) + (o.firstOrNull()?.let { dimsOf(it) } ?: emptyList())
                        else -> emptyList()
                    }
                    val shape = dimsOf(value)
                    val flatArr = ArrayList<Float>()
                    fun walkAll(o: Any?) {
                        when (o) {
                            is FloatArray -> for (f in o) flatArr.add(f)
                            is Array<*> -> for (e in o) walkAll(e)
                            is Number -> flatArr.add(o.toFloat())
                        }
                    }
                    walkAll(value)
                    val all = flatArr.toFloatArray()
                    val hidden = if (shape.size == 3) shape[2] else all.size
                    val vec = if (shape.size == 3 && all.size >= hidden) all.copyOfRange(0, hidden) else all
                    modelDim = vec.size
                    var norm = 0.0
                    for (f in vec) norm += f * f
                    norm = sqrt(norm).coerceAtLeast(1e-8)
                    for (i in vec.indices) vec[i] = (vec[i] / norm).toFloat()
                    lastEmbedMs = System.currentTimeMillis() - t0
                    return@withContext vec
                }
            } finally {
                tensors.forEach { runCatching { it.close() } }
            }
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            null
        }
    }

    private fun sha(text: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return md.take(12).joinToString("") { "%02x".format(it) }
    }

    /** 后台增量为聊天原话建向量索引 */
    suspend fun indexRecentMessages(ctx: Context, db: YuwenDb, charId: String, maxPerRun: Int = 200): Int {
        if (!status(ctx).first) return 0
        return indexLock.withLock {
            if (modelDim == 0) embed(ctx, "预热向量模型") ?: return 0
            val haveMap = db.getVectorMap(charId)
            val candidates = db.getAllMessages(charId, 6000)
                .filter { it.role != "notice" && it.kind != "notice" && it.text.trim().length >= 4 }
            val todo = candidates.map { it.text.trim().take(120) to sha(it.text.trim().take(120)) }
                .filter { val old = haveMap[it.second]; old == null || old.second.size != modelDim }
                .distinctBy { it.second }.take(maxPerRun)
            var n = 0
            for ((txt, h) in todo) {
                val vec = embed(ctx, txt) ?: continue
                db.putVector(h, charId, txt, vec)
                n++
            }
            n
        }
    }

    data class Hit(val score: Float, val text: String, val role: String)

    /** 召回与当前话题语义相关、但不在当前滑动窗口内的原始对话片段 */
    suspend fun recall(ctx: Context, db: YuwenDb, charId: String, query: String, excludeRecentN: Int = 12): List<Hit> {
        val settings = SettingsRepo.settings.value
        if (!settings.vectorRecallEnabled || query.trim().length < 2 || !status(ctx).first) return emptyList()
        return withContext(Dispatchers.Default) {
            try {
                val indexed = indexRecentMessages(ctx, db, charId, maxPerRun = 120)
                val q = embed(ctx, "为这个句子生成表示以用于检索相关文章：${query.take(80)}") ?: run { lastDebug = "query embed 返回 null: $lastError"; return@withContext emptyList() }
                val vecMap = db.getVectorMap(charId)
                val recent = db.getRecentMessages(charId, excludeRecentN + 10).filter { it.role != "notice" && it.kind != "notice" }
                val excludeIds = recent.takeLast(excludeRecentN).map { it.id }.toSet()
                val byText = HashMap<String, String>()
                db.getAllMessages(charId, 6000).filter { it.id !in excludeIds && it.role != "notice" && it.text.isNotBlank() }
                    .forEach { byText[it.text.trim().take(120)] = it.role }
                val scored = ArrayList<Hit>()
                for ((_, pair) in vecMap) {
                    val role = byText[pair.first] ?: continue
                    if (excludeIds.contains("__none__")) continue
                    val v = pair.second
                    if (v.size != q.size) continue
                    var dot = 0f
                    for (i in q.indices) dot += q[i] * v[i]
                    if (dot >= settings.vectorThreshold) scored.add(Hit(dot, pair.first, role))
                }
                val topRaw = vecMap.values.mapNotNull { pair ->
                    val role = byText[pair.first] ?: return@mapNotNull null
                    val v = pair.second
                    if (v.size != q.size) return@mapNotNull null
                    var d = 0f
                    for (i in q.indices) d += q[i] * v[i]
                    Hit(d, pair.first, role)
                }.sortedByDescending { it.score }.distinctBy { it.text }.take(3)
                lastDebug = "本次新索引 $indexed 条 · 缓存向量 ${vecMap.size} 条 · 可比对原话 ${byText.size} 条 · 查询向量维度 ${q.size}\n前3原始分：" + topRaw.joinToString(" ; ") { "${"%.3f".format(it.score)} [${it.text.take(24)}]" }
                scored.sortedByDescending { it.score }.distinctBy { it.text }.take(settings.vectorTopK.coerceIn(1, 10))
            } catch (_: Exception) { emptyList() }
        }
    }
}
