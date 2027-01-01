package com.yuwen.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32

// ---------------- 角色卡扩展字段（存 personaJson 的扩展键，不破坏已有语气卡字段） ----------------

object CardFields {
    const val KEY_DESC = "cardDesc"
    const val KEY_SCENARIO = "scenario"
    const val KEY_FIRST = "firstMes"
    const val KEY_ALTS = "altGreetings"
    const val KEY_EXAMPLE = "mesExample"
    const val KEY_POST = "postHistory"

    fun read(char: CharacterProfile): Map<String, String> {
        val o = try { JSONObject(char.personaJson) } catch (_: Exception) { JSONObject() }
        val alts = o.optJSONArray(KEY_ALTS)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
        val userName = char.speakerMe.ifBlank { "你" }
        fun r(s: String) = s.replace("{{char}}", char.name).replace("{{user}}", userName)
        return mapOf(
            KEY_DESC to r(o.optString(KEY_DESC, "")),
            KEY_SCENARIO to r(o.optString(KEY_SCENARIO, "")),
            KEY_FIRST to r(o.optString(KEY_FIRST, "")),
            KEY_ALTS to alts.joinToString("\n"),
            KEY_EXAMPLE to r(o.optString(KEY_EXAMPLE, "")),
            KEY_POST to r(o.optString(KEY_POST, ""))
        )
    }

    fun apply(char: CharacterProfile, fields: Map<String, String>): CharacterProfile {
        val o = try { JSONObject(char.personaJson) } catch (_: Exception) { JSONObject() }
        o.put(KEY_DESC, fields[KEY_DESC].orEmpty().trim())
        o.put(KEY_SCENARIO, fields[KEY_SCENARIO].orEmpty().trim())
        o.put(KEY_FIRST, fields[KEY_FIRST].orEmpty().trim())
        val alts = fields[KEY_ALTS].orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        o.put(KEY_ALTS, JSONArray(alts))
        o.put(KEY_EXAMPLE, fields[KEY_EXAMPLE].orEmpty().trim())
        o.put(KEY_POST, fields[KEY_POST].orEmpty().trim())
        return char.copy(personaJson = o.toString())
    }
}

// ---------------- 文本清洗与短气泡拆分 ----------------

object TextSanitizer {
    private val thinkRegex = Regex("<think>([\\s\\S]*?)</think>", RegexOption.IGNORE_CASE)
    private val stickerTagRegex = Regex("""\[(?:表情|贴纸|sticker|meme)\s*[:：]\s*([^\]\n]{1,24})\]""", RegexOption.IGNORE_CASE)
    private val starBlockRegex = Regex("""\*[^*\n]{1,80}\*""")

    fun extractThink(raw: String): Pair<String, String> {
        val thoughts = thinkRegex.findAll(raw).map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.joinToString("\n")
        val stripped = raw.replace(thinkRegex, "").trim()
        return Pair(thoughts, stripped)
    }

    fun extractStickerTags(text: String): Pair<String, List<String>> {
        val tags = mutableListOf<String>()
        val cleaned = stickerTagRegex.replace(text) { m -> tags.add(m.groupValues[1].trim()); "" }
        return cleaned.trim() to tags
    }

    fun cleanDisplay(text: String, washStars: Boolean): String {
        var t = thinkRegex.replace(text, "")
        t = stickerTagRegex.replace(t, "")
        if (washStars) {
            t = t.replace(starBlockRegex, "")
            t = t.replace("**", "").replace("*", "")
        }
        t = t.replace(Regex("[ \\t]{2,}"), " ")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }

    fun forTts(text: String): String {
        var t = extractThink(text).second
        t = stickerTagRegex.replace(t, "")
        t = t.replace(Regex("""\*[^*\n]{0,80}\*"""), " ")
        t = t.replace("*", "")
        t = t.replace(Regex("https?://\\S+"), " ")
        // 去掉简短的动作/神态括号旁白，例如（轻笑）、(叹气)、（小声说）
        t = t.replace(Regex("[（(][^（）()\\n]{1,28}[)）]"), " ")
        t = t.replace(Regex("\\[[^\\[\\]\\n]{1,20}\\]"), " ")
        val sb = StringBuilder()
        for (ch in t) {
            val c = ch.code
            val isEmoji = c >= 0x1F000 || c in 0x2600..0x27BF || c == 0xFE0F || c == 0x200D || c == 0x200B || c in 0x2190..0x21FF && false
            if (!isEmoji) sb.append(ch)
        }
        t = sb.toString()
        t = t.replace(Regex("[#>`\"'“”‘’`~]"), "")
        t = t.replace(Regex("\\s+"), " ").trim()
        t = t.trim('，', '。', '、', ',', '.', '-', '—')
        return if (t.length < 1) "" else t
    }
}

object BubbleSplitter {
    /** 把长段文字拆成 2-5 条适合微信连发的短句气泡 */
    fun split(text: String, enabled: Boolean, maxChars: Int = 34): List<String> {
        val clean = text.trim()
        if (!enabled || clean.isEmpty()) return listOf(clean)
        val lines = clean.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2) {
            val merged = mutableListOf<String>()
            for (l in lines) {
                val prev = merged.lastOrNull()
                if (prev != null && prev.length + l.length <= maxChars && prev.length < 6 && !prev.endsWith("？")) {
                    merged[merged.lastIndex] = "$prev，$l"
                } else merged.add(l)
            }
            return capCount(merged, 5)
        }
        if (clean.length <= maxChars) return listOf(clean)
        val parts = splitKeepDelimiter(clean)
        val out = mutableListOf<String>()
        for (p in parts) {
            if (p.isBlank()) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.length + p.length <= maxChars) {
                out[out.lastIndex] = prev + p
            } else if (p.length > maxChars) {
                var rem = p
                while (rem.length > maxChars) {
                    val cut = softCutIndex(rem, maxChars)
                    out.add(rem.substring(0, cut).trim())
                    rem = rem.substring(cut).trim()
                }
                if (rem.isNotEmpty()) out.add(rem)
            } else out.add(p)
        }
        return capCount(out, 5)
    }

    private fun capCount(list: List<String>, maxN: Int): List<String> {
        val clean = list.filter { it.isNotBlank() }
        if (clean.size <= maxN) return clean
        val out = clean.toMutableList()
        while (out.size > maxN) {
            // 合并最短的一对相邻段
            var bestI = 0
            var bestLen = Int.MAX_VALUE
            for (i in 0 until out.size - 1) {
                val sum = out[i].length + out[i + 1].length
                if (sum < bestLen) { bestLen = sum; bestI = i }
            }
            val a = out[bestI]; val b = out[bestI + 1]
            val sep = if (a.endsWith("。") || a.endsWith("！") || a.endsWith("？") || a.endsWith("~")) " " else "，"
            out[bestI] = a + sep + b
            out.removeAt(bestI + 1)
        }
        return out
    }

    private fun splitKeepDelimiter(s: String): List<String> {
        val res = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in s) {
            sb.append(ch)
            if (ch in listOf('。', '！', '？', '!', '?', '…', '~', '～', '\n')) {
                res.add(sb.toString()); sb.clear()
            }
        }
        if (sb.isNotEmpty()) res.add(sb.toString())
        return res
    }

    private fun softCutIndex(s: String, maxChars: Int): Int {
        val window = s.substring(0, maxChars.coerceAtMost(s.length))
        val idx = maxOf(window.lastIndexOf('，'), maxOf(window.lastIndexOf('、'), maxOf(window.lastIndexOf(' '), window.lastIndexOf('；'))))
        return if (idx >= maxChars / 3) idx + 1 else maxChars.coerceAtMost(s.length)
    }
}

// ---------------- 本地表情包库 ----------------

object StickerStore {
    fun saveFromUri(ctx: Context, uri: Uri, tag: String): String? {
        return try {
            val dir = File(ctx.filesDir, "stickers").apply { mkdirs() }
            val head = ByteArray(6)
            var isGif = false
            ctx.contentResolver.openInputStream(uri)?.use { inp ->
                val n = inp.read(head)
                if (n >= 4) {
                    val sig = String(head, 0, 4, Charsets.US_ASCII)
                    isGif = sig == "GIF8"
                }
            }
            val id = UUID.randomUUID().toString().take(12)
            if (isGif) {
                val out = File(dir, "st_$id.gif")
                ctx.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { inp.copyTo(it) } }
                    ?: return null
                return out.absolutePath
            }
            val raw = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
            val scale = minOf(1f, 480f / maxOf(raw.width, raw.height))
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
            val out = File(dir, "st_$id.png")
            out.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 92, it) }
            out.absolutePath
        } catch (_: Exception) { null }
    }

    fun findForTag(stickers: List<StickerItem>, rawTag: String): StickerItem? {
        val tag = rawTag.trim().trim('[', ']').replace(Regex("^(表情|贴纸)\\s*[:：]"), "").trim()
        if (tag.isEmpty() || stickers.isEmpty()) return null
        val byTag = stickers.filter { it.tag.equals(tag, ignoreCase = true) }
        if (byTag.isNotEmpty()) return byTag.random()
        val fuzzy = stickers.filter { it.tag.contains(tag, ignoreCase = true) || tag.contains(it.tag, ignoreCase = true) && it.tag.isNotBlank() }
        if (fuzzy.isNotEmpty()) return fuzzy.random()
        return null
    }
}

// ---------------- 世界书引擎 ----------------

data class WorldResult(
    val systemTexts: List<String>,
    val depthInjections: List<Pair<Int, String>>, // Pair(atDepth, content)
    val hitTitles: List<String>
)

object WorldBookEngine {
    private const val PREF = "yuwen_world_runtime_v1"

    private fun loadRt(context: Context, charId: String): JSONObject {
        return try {
            JSONObject(context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(charId, "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
    }

    private fun saveRt(context: Context, charId: String, rt: JSONObject) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(charId, rt.toString()).apply()
    }

    fun clearRuntimeForTest(context: Context, charId: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(charId).apply()
    }

    fun evaluate(db: YuwenDb, context: Context, char: CharacterProfile, queryText: String, commit: Boolean = true): WorldResult {
        if (!SettingsRepo.settings.value.worldBookEnabled) return WorldResult(emptyList(), emptyList(), emptyList())
        val entries = db.getWorldEntries(char.id).filter { it.enabled && (it.constant || it.keys.isNotBlank()) }
        val rt = loadRt(context, char.id)
        val sysTexts = mutableListOf<String>()
        val depthList = mutableListOf<Pair<Int, String>>()
        val hits = mutableListOf<String>()

        for (e in entries.sortedByDescending { it.priority }) {
            val st = rt.optJSONObject(e.id)
            var stickyLeft = st?.optInt("s", 0) ?: 0
            var cooldownLeft = st?.optInt("c", 0) ?: 0

            val recent = db.getRecentMessages(char.id, e.scanDepth.coerceIn(1, 40)).filter { it.role != "notice" && it.kind != "notice" }
            val scanPool = (recent.map { it.text } + queryText).joinToString("\n")
            val keys = e.keys.split(Regex("[,，、;；\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            val keywordHit = e.constant || keys.isEmpty() || keys.any { k -> scanPool.contains(k, ignoreCase = true) }

            var triggered = false
            when {
                e.constant -> {
                    if (cooldownLeft > 0) { cooldownLeft-- } else {
                        val probOk = e.probability >= 100 || (0 until 100).random() < e.probability
                        if (probOk) { triggered = true; cooldownLeft = e.cooldown }
                    }
                }
                cooldownLeft > 0 -> { cooldownLeft-- }
                stickyLeft > 0 -> {
                    triggered = true
                    stickyLeft--
                    if (keywordHit && e.sticky > 0) stickyLeft = e.sticky
                    if (stickyLeft <= 0) { stickyLeft = 0; cooldownLeft = e.cooldown }
                }
                keywordHit -> {
                    val probOk = e.probability >= 100 || (0 until 100).random() < e.probability
                    if (probOk) {
                        triggered = true
                        stickyLeft = maxOf(0, e.sticky - 1)
                        if (stickyLeft == 0) cooldownLeft = e.cooldown
                    }
                }
            }

            val next = JSONObject().put("s", stickyLeft).put("c", cooldownLeft)
            rt.put(e.id, next)
            if (triggered && e.content.isNotBlank()) {
                hits.add(e.title.ifBlank { e.keys.take(12).ifBlank { "常驻设定" } })
                val label = if (e.title.isNotBlank()) "【${e.title}】" else ""
                if (e.atDepth > 0) depthList.add(Pair(e.atDepth, "$label${e.content}"))
                else sysTexts.add("$label${e.content}")
            }
        }
        if (commit) saveRt(context, char.id, rt)
        return WorldResult(sysTexts, depthList, hits)
    }

    /** 预览模式：只告诉你哪些条目会命中，不改变 sticky/cooldown 计数 */
    fun previewHits(db: YuwenDb, context: Context, char: CharacterProfile, fakeInput: String): List<String> {
        val entries = db.getWorldEntries(char.id).filter { it.enabled }
        val recent = db.getRecentMessages(char.id, 10).filter { it.role != "notice" }
        val rt = loadRt(context, char.id)
        val out = mutableListOf<String>()
        for (e in entries) {
            val scanPool = (recent.takeLast(e.scanDepth.coerceIn(1, 10)).map { it.text } + fakeInput).joinToString("\n")
            val keys = e.keys.split(Regex("[,，、;；\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            val keywordHit = e.constant || keys.isEmpty() || keys.any { scanPool.contains(it, ignoreCase = true) }
            val st = rt.optJSONObject(e.id)
            val cd = st?.optInt("c", 0) ?: 0
            val sl = st?.optInt("s", 0) ?: 0
            when {
                e.constant -> out.add("【常驻】${e.title}")
                cd > 0 && keywordHit -> out.add("【冷却中·剩 ${cd} 轮】${e.title}")
                sl > 0 -> out.add("【Sticky 保留中·剩 ${sl} 轮】${e.title}")
                keywordHit -> out.add("【关键词命中${if (e.probability < 100) "（概率 ${e.probability}%）" else ""}】${e.title}")
            }
        }
        return out
    }
}

// ---------------- 滚动摘要 ----------------

object SummaryEngine {
    fun countNewMessages(db: YuwenDb, charId: String): Int {
        val cur = db.getActiveSummary(charId)
        val recent = db.getAllMessages(charId, 5000).filter { it.role != "notice" && it.kind != "notice" }
        if (cur == null) return recent.size
        return recent.count { it.createdAt > cur.lastMsgTime }
    }

    fun needsSummary(db: YuwenDb, settings: AppSettings, char: CharacterProfile): Boolean {
        if (!settings.summaryEnabled || char.summaryFrozen || char.memoryMode == 0) return false
        return countNewMessages(db, char.id) >= settings.summaryEveryMsgs.coerceIn(6, 200)
    }

    suspend fun summarizeNow(db: YuwenDb, settings: AppSettings, apiKey: String, char: CharacterProfile, force: Boolean = false): Result<String> {
        if (apiKey.isBlank()) return Result.failure(IllegalStateException("请先填写模型 API Key"))
        if (char.summaryFrozen) return Result.failure(IllegalStateException("摘要已冻结，先解冻再更新"))
        val cur = db.getActiveSummary(char.id)
        val all = db.getAllMessages(char.id, 20000).filter { it.role != "notice" && it.kind != "notice" && it.text.isNotBlank() }
        val newMsgs = if (cur == null) all.takeLast(80) else all.filter { it.createdAt > cur.lastMsgTime }.takeLast(100)
        if (newMsgs.isEmpty()) return Result.success(cur?.content ?: "")
        if (!force && cur != null && newMsgs.size < settings.summaryEveryMsgs.coerceIn(6, 200)) {
            return Result.failure(IllegalStateException("新增对话只有 ${newMsgs.size} 条，还没攒够一轮（${settings.summaryEveryMsgs} 条），省 Token 先不更新"))
        }
        val lastMsg = newMsgs.last()
        val dialog = newMsgs.takeLast(100).joinToString("\n") {
            (if (it.role == "user") (char.speakerMe.ifBlank { "用户" }) else char.name) + ": " + it.text.take(160)
        }.take(12000)
        val prompt = buildString {
            append("你是对话剧情整理助手。请把「旧摘要」和「新对话片段」合并压缩成一份不超过 320 字的剧情/关系滚动摘要。\n")
            append("要求：保留关键事实、重要约定、争吵或和解的情绪走向、未解决的话头、重要称呼与细节；去掉寒暄流水账；只写有依据的内容绝不编造；用第三人称（用角色名和「用户」指代）。\n")
            append("只输出摘要正文纯文本，不要标题、不要 JSON、不要 markdown。\n\n")
            if (cur != null && cur.content.isNotBlank()) append("【旧摘要】\n${cur.content}\n\n")
            append("【新对话片段】\n$dialog")
        }
        val r = LlmClient.chat(settings, apiKey, listOf(LlmTurn("user", prompt)), useLite = settings.useLiteForChores, temperature = 0.2, maxTokens = 900, disableThinking = true)
        return r.map { lr ->
            val text = lr.text.trim().removePrefix("摘要：").trim()
            val saved = SummaryVersion(
                id = UUID.randomUUID().toString(), characterId = char.id, content = text,
                lastMessageId = lastMsg.id, lastMsgTime = lastMsg.createdAt, msgCount = newMsgs.size, active = true
            )
            db.insertSummaryVersion(saved)
            text
        }
    }
}

// ---------------- 导出聊天记录 ----------------

object ChatExporter {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    fun buildChatTxt(char: CharacterProfile, msgs: List<ChatMessage>): String {
        val clean = msgs.filter { it.role != "notice" && it.kind != "notice" }
        val sb = StringBuilder("\uFEFF")
        sb.append("solace · 与「${char.name}」的聊天记录\n")
        sb.append("导出时间：${fmt.format(Date())} · 共 ${clean.size} 条（AI 角色对话，非真人本人记录）\n")
        sb.append("────────────────────────────\n\n")
        for (m in clean) {
            val who = if (m.role == "user") (char.speakerMe.ifBlank { "我" }) else char.name
            val body = when (m.kind) {
                "voice" -> "[语音] ${m.text}"
                "sticker" -> "[表情包] ${if (m.text.isNotBlank()) m.text else m.imagePath}"
                "image" -> "[图片] ${m.text}"
                else -> m.text
            }
            sb.append("[${fmt.format(Date(m.createdAt))}] $who：$body\n")
        }
        return sb.toString()
    }

    fun buildRawImportTxt(db: YuwenDb, char: CharacterProfile): String {
        val raw = db.getAllRaw(char.id, 100000)
        val sb = StringBuilder("\uFEFF")
        sb.append("导入的原始聊天记录 · 角色档案：${char.name}\n")
        sb.append("共 ${raw.size} 条（TA=${char.speakerTa.ifBlank { "未指认" }}，我=${char.speakerMe.ifBlank { "未指认" }}）\n")
        sb.append("────────────────────────────\n\n")
        for (line in raw) {
            val t = if (line.timestamp > 0) fmt.format(Date(line.timestamp)) else "时间未知"
            sb.append("[$t] ${line.sender}：${line.content}\n")
        }
        return sb.toString()
    }

    fun buildBackupJson(db: YuwenDb, char: CharacterProfile): String {
        val o = JSONObject()
        o.put("app", "Yuwen/solace"); o.put("version", 2); o.put("exportedAt", System.currentTimeMillis())
        o.put("character", char.toJson())
        val msgs = JSONArray()
        db.getAllMessages(char.id).forEach { m ->
            msgs.put(JSONObject().apply {
                put("role", m.role); put("kind", m.kind); put("text", m.text); put("imagePath", m.imagePath)
                put("durationSec", m.durationSec); put("emotion", m.emotion); put("createdAt", m.createdAt)
            })
        }
        o.put("messages", msgs)
        o.put("memories", JSONArray(db.getMemories(char.id).map { it.content }))
        o.put("world", JSONArray(db.getWorldEntries(char.id).map { JSONObject().put("title", it.title).put("keys", it.keys).put("content", it.content) }))
        o.put("diaries", JSONArray(db.getDiaries(char.id).map { JSONObject().put("date", it.date).put("title", it.title).put("content", it.content) }))
        return o.toString(2)
    }

    fun saveToDocuments(ctx: Context, fileName: String, content: String): File {
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
        val dir = File(base, "exports").apply { mkdirs() }
        val safe = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val out = File(dir, safe)
        out.writeText(content, Charsets.UTF_8)
        return out
    }

    fun shareFile(ctx: Context, file: File, mime: String) {
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = mime
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(android.content.Intent.createChooser(send, "分享 / 保存到其它位置").apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            SettingsRepo.toastMessage.value = "调起分享失败：${e.message}（文件已保存在 ${file.absolutePath}）"
        }
    }

    fun exportAndOffer(ctx: Context, char: CharacterProfile, kind: String) {
        val stamp = SimpleDateFormat("MMdd_HHmm", Locale.getDefault()).format(Date())
        try {
            val (file, mime) = when (kind) {
                "raw" -> Pair(saveToDocuments(ctx, "${char.name}_导入原话_$stamp.txt", buildRawImportTxt(SettingsRepo.db, char)), "text/plain")
                "json" -> Pair(saveToDocuments(ctx, "${char.name}_聊天与角色备份_$stamp.json", buildBackupJson(SettingsRepo.db, char)), "application/json")
                else -> Pair(saveToDocuments(ctx, "${char.name}_聊天记录_$stamp.txt", buildChatTxt(char, SettingsRepo.db.getAllMessages(char.id))), "text/plain")
            }
            SettingsRepo.toastMessage.value = "已导出：${file.name}"
            shareFile(ctx, file, mime)
        } catch (e: Exception) {
            SettingsRepo.toastMessage.value = "导出失败：${e.message}"
        }
    }
}

// ---------------- 酒馆角色卡（SillyTavern V2/V3，JSON + PNG tEXt 内嵌） ----------------

object TavernCard {
    fun toV2(char: CharacterProfile, db: YuwenDb): JSONObject {
        val cf = CardFields.read(char)
        val worldArr = JSONArray()
        db.getWorldEntries(char.id).forEach { e ->
            worldArr.put(JSONObject().apply {
                put("name", e.title); put("keys", JSONArray(e.keys.split(Regex("[,，、]")).map { it.trim() }.filter { it.isNotEmpty() }))
                put("content", e.content); put("constant", e.constant); put("enabled", e.enabled)
                put("probability", e.probability); put("priority", e.priority); put("insertion_order", e.priority)
            })
        }
        val alts = cf[CardFields.KEY_ALTS].orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val data = JSONObject().apply {
            put("name", char.name)
            put("description", cf[CardFields.KEY_DESC].orEmpty().ifBlank { char.notes })
            put("personality", char.summary)
            put("scenario", cf[CardFields.KEY_SCENARIO])
            put("first_mes", cf[CardFields.KEY_FIRST].orEmpty().ifBlank { "在吗？我是${char.name}。" })
            put("mes_example", cf[CardFields.KEY_EXAMPLE])
            put("creator_notes", "由「solace」导出。注意：本角色可以是 AI 角色或基于真人聊天痕迹生成的模仿角色。")
            put("system_prompt", "")
            put("post_history_instructions", cf[CardFields.KEY_POST])
            put("alternate_greetings", JSONArray(alts))
            put("character_book", JSONObject().put("name", char.name + "的世界书").put("entries", worldArr))
            put("extensions", JSONObject().put("yuwen", char.toJson()))
        }
        return JSONObject().apply {
            put("spec", "chara_card_v2")
            put("spec_version", "2.0")
            put("data", data)
        }
    }

    fun fromAnyJson(raw: String): Triple<CharacterProfile, List<WorldEntry>, Boolean> {
        val root = JSONObject(raw)
        val d = if (root.has("spec") && root.optJSONObject("data") != null) root.optJSONObject("data")!! else root
        val extYw = d.optJSONObject("extensions")?.optJSONObject("yuwen") ?: root.optJSONObject("extensions")?.optJSONObject("yuwen")
        val char: CharacterProfile
        if (extYw != null && extYw.has("personaJson")) {
            val restored = CharacterProfile.fromJson(extYw)
            char = restored.copy(
                id = UUID.randomUUID().toString(),
                name = d.optString("name", restored.name).ifBlank { restored.name },
                notes = d.optString("description", restored.notes).ifBlank { restored.notes }
            )
        } else {
            val name = d.optString("name", "导入角色").ifBlank { "导入角色" }
            val desc = d.optString("description", "")
            val scenario = d.optString("scenario", "")
            val first = d.optString("first_mes", d.optString("firstMes", "")).replace("{{char}}", name).replace("{{user}}", "你")
            val altsArr = d.optJSONArray("alternate_greetings")
            val alts = altsArr?.let { a -> (0 until a.length()).map { a.optString(it).replace("{{char}}", name).replace("{{user}}", "你") } } ?: emptyList()
            val example = d.optString("mes_example", d.optString("mesExample", "")).replace("{{char}}", name).replace("{{user}}", "你")
            val post = d.optString("post_history_instructions", "")
            val pers = d.optString("personality", "")
            val summary = d.optString("personality", pers).lineSequence().firstOrNull { it.isNotBlank() }?.take(40) ?: ""
            val base = CharacterProfile(
                id = UUID.randomUUID().toString(), name = name, colorSeed = (0..99).random(),
                notes = desc, summary = summary, personaJson = JSONObject().apply {
                    put("toneSummary", summary)
                    if (desc.isNotBlank()) put("styleRules", JSONArray(listOf("严格按角色描述的身份与性格说话：$desc")))
                }.toString()
            )
            char = CardFields.apply(base, mapOf(
                CardFields.KEY_DESC to desc, CardFields.KEY_SCENARIO to scenario,
                CardFields.KEY_FIRST to first, CardFields.KEY_ALTS to alts.joinToString("\n"),
                CardFields.KEY_EXAMPLE to example, CardFields.KEY_POST to post
            ))
        }
        val worldList = mutableListOf<WorldEntry>()
        val book = d.optJSONObject("character_book") ?: root.optJSONObject("character_book")
        val entriesArr = book?.optJSONArray("entries")
        if (entriesArr != null) {
            for (i in 0 until entriesArr.length()) {
                val e = entriesArr.optJSONObject(i) ?: continue
                val keysArr = e.optJSONArray("keys") ?: e.optJSONArray("key")
                val keys = when {
                    keysArr != null -> (0 until keysArr.length()).map { keysArr.optString(it) }.filter { it.isNotBlank() }.joinToString(",")
                    else -> e.optString("keys", e.optString("key", ""))
                }
                val content = e.optString("content").ifBlank { continue }
                worldList.add(WorldEntry(
                    id = UUID.randomUUID().toString(), characterId = char.id,
                    title = e.optString("name", e.optString("comment", "")),
                    keys = keys, content = content, constant = e.optBoolean("constant", false),
                    probability = e.optInt("probability", 100), enabled = e.optBoolean("enabled", true),
                    priority = e.optInt("priority", e.optInt("insertion_order", 0))
                ))
            }
        }
        return Triple(char, worldList, extYw != null)
    }

    // ---- PNG tEXt chunk 编解码 ----
    private val PNG_SIG = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    fun extractCardJsonFromPng(bytes: ByteArray): String? {
        if (bytes.size < 16 || !bytes.copyOfRange(0, 8).contentEquals(PNG_SIG)) return null
        var pos = 8
        var fallback: String? = null
        while (pos + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).int
            if (len < 0 || pos + 12 + len > bytes.size) break
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val data = bytes.copyOfRange(pos + 8, pos + 8 + len)
            if (type == "tEXt") {
                val nul = data.indexOf(0)
                if (nul > 0) {
                    val kw = String(data, 0, nul, Charsets.ISO_8859_1)
                    if (kw == "chara" || kw == "ccv3") {
                        val txtBytes = data.copyOfRange(nul + 1, data.size)
                        val decoded = try {
                            String(Base64.decode(String(txtBytes, Charsets.ISO_8859_1).trim(), Base64.DEFAULT), Charsets.UTF_8)
                        } catch (_: Exception) { String(txtBytes, Charsets.UTF_8) }
                        if (kw == "chara") return decoded else fallback = decoded
                    }
                }
            }
            if (type == "IEND") break
            pos += 12 + len
        }
        return fallback
    }

    fun embedCardIntoPng(png: ByteArray, cardJson: String): ByteArray {
        if (png.size < 33 || !png.copyOfRange(0, 8).contentEquals(PNG_SIG)) throw IllegalStateException("不是有效的 PNG 图片")
        val textB64 = Base64.encodeToString(cardJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val payload = "chara".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) + textB64.toByteArray(Charsets.ISO_8859_1)
        val typeBytes = "tEXt".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(typeBytes); update(payload) }.value.toInt()
        val chunk = ByteBuffer.allocate(12 + payload.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(payload.size).put(typeBytes).put(payload).putInt(crc).array()
        // 插到 IHDR 之后
        val ihdrLen = ByteBuffer.wrap(png, 8, 4).int
        val insertPos = 8 + 12 + ihdrLen
        return png.copyOfRange(0, insertPos) + chunk + png.copyOfRange(insertPos, png.size)
    }

    fun saveCardPngToDocuments(ctx: Context, char: CharacterProfile, db: YuwenDb): File {
        // 用一张纯色温润底图作为载体 PNG
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(android.graphics.Color.rgb(242, 242, 245))
        val outStream = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, outStream)
        val cardPng = embedCardIntoPng(outStream.toByteArray(), toV2(char, db).toString())
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
        val dir = File(base, "exports").apply { mkdirs() }
        val out = File(dir, "${char.name}_角色卡.png")
        out.writeBytes(cardPng)
        return out
    }
}
