package com.yuwen.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Segment(val type: String, val text: String, val emotion: String = "")
data class TokenReceipt(
    val systemTokens: Int, val memoryTokens: Int, val sampleTokens: Int,
    val historyTokens: Int, val userTokens: Int, val totalPrompt: Int, val completion: Int, val costCny: Double
)

object PersonaEngine {

    private val STOP_WORDS = setOf('的', '了', '是', '我', '你', '他', '她', '在', '就', '都', '也', '还', '不', '没', '有', '和', '跟', '吗', '吧', '啊', '呢', '哦', '嗯', '哈', '那', '这', '什', '么', '为')

    fun localStats(lines: List<ParsedLine>): JSONObject {
        if (lines.isEmpty()) return JSONObject()
        val contents = lines.map { it.content.trim() }.filter { it.isNotBlank() }
        val avgLen = contents.map { it.length }.average()
        val ngrams = mutableMapOf<String, Int>()
        for (c in contents.take(8000)) {
            val clean = c.replace(Regex("[^\\u4e00-\\u9fa5a-zA-Z0-9]"), "")
            for (len in listOf(2, 3, 4)) {
                for (i in 0..maxOf(0, clean.length - len)) {
                    if (clean.length - len < i) break
                    val g = clean.substring(i, minOf(clean.length, i + len))
                    if (g.length != len) continue
                    if (g.all { it in STOP_WORDS }) continue
                    if (len == 2 && (g.first() in STOP_WORDS || g.last() in STOP_WORDS)) continue
                    ngrams[g] = (ngrams[g] ?: 0) + 1
                }
            }
        }
        val candidates = ngrams.filter { it.value >= 4 }.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value * minOf(it.key.length, 4) }.thenByDescending { it.key.length })
        val topWords = mutableListOf<String>()
        for (e in candidates) {
            val w = e.key
            if (w.all { it in STOP_WORDS }) continue
            if (topWords.any { chosen -> chosen.contains(w) || w.contains(chosen) }) continue
            topWords.add(w)
            if (topWords.size >= 12) break
        }

        val punct = mapOf("。" to 0, "~" to 0, "！" to 0, "！" to 0, "?" to 0, "？" to 0, "…" to 0, "..." to 0, "哈哈哈" to 0).toMutableMap()
        val emojis = mutableMapOf<String, Int>()
        for (c in contents.take(8000)) {
            if (c.contains("~")) punct["~"] = punct["~"]!! + 1
            if (c.contains("。")) punct["。"] = punct["。"]!! + 1
            if (c.contains("！")) punct["！"] = punct["！"]!! + 1
            if (c.contains("?")) punct["?"] = punct["?"]!! + 1
            if (c.contains("？") || c.contains("?")) punct["？"] = (punct["？"] ?: 0) + 1
            if (c.contains("哈哈哈")) punct["哈哈哈"] = punct["哈哈哈"]!! + 1
            for (ch in c) {
                if (ch.code >= 0x1F300 || (ch.code in 0x2600..0x27BF)) {
                    val s = ch.toString(); emojis[s] = (emojis[s] ?: 0) + 1
                }
            }
        }
        // 连发频率：同一人连续两条且间隔短视为连发
        val shortMsgs = contents.count { it.length <= 12 } * 100 / maxOf(1, contents.size)
        val arrWords = JSONArray(); topWords.forEach { arrWords.put(it) }
        return JSONObject().apply {
            put("avgLength", (avgLen * 10).toInt() / 10.0)
            put("shortMsgPercent", shortMsgs)
            put("topPhrases", arrWords)
            put("punct", JSONObject(punct.mapValues { it.value }))
            put("emojiTop", JSONObject(emojis.entries.sortedByDescending { it.value }.take(6).associate { it.key to it.value }))
            put("taMessageCount", contents.size)
        }
    }

    private fun pickStyleSamples(lines: List<ParsedLine>, max: Int = 80): List<String> {
        val pool = lines.map { it.content.trim() }.filter { it.length in 2..70 && !it.startsWith("[图片") }
        if (pool.size <= max) return pool
        // 均匀抽样兼顾长度分布，保留有代表性的句子
        val step = pool.size.toFloat() / max
        return (0 until max).map { pool[(it * step).toInt().coerceIn(0, pool.size - 1)] }.distinct()
    }

    private fun extractJsonObject(raw: String): JSONObject? {
        val clean = raw.replace("```json", "").replace("```", "").trim()
        val s = clean.indexOf('{'); val e = clean.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try { JSONObject(clean.substring(s, e + 1)) } catch (_: Exception) { null }
    }

    private fun extractJsonArray(raw: String): JSONArray? {
        val clean = raw.replace("```json", "").replace("```", "").trim()
        val s = clean.indexOf('['); val e = clean.lastIndexOf(']')
        if (s < 0 || e <= s) return null
        return try { JSONArray(clean.substring(s, e + 1)) } catch (_: Exception) { null }
    }

    suspend fun learn(
        db: YuwenDb,
        settings: AppSettings,
        apiKey: String,
        char: CharacterProfile,
        onProgress: suspend (stage: String, progress: Float, detail: String) -> Unit
    ): CharacterProfile {
        onProgress("读取原始聊天碎片", 0.06f, "正在从本地数据库载入对话…")
        val all = db.getAllRaw(char.id, 40000)
        val speakers = db.getTopSpeakers(char.id, 8)
        val ta = char.speakerTa.ifBlank { speakers.firstOrNull { it.first != char.speakerMe }?.first ?: speakers.firstOrNull()?.first.orEmpty() }
        val me = char.speakerMe.ifBlank { speakers.firstOrNull { it.first != ta }?.first.orEmpty() }
        val taLines = if (ta.isNotBlank()) all.filter { it.sender == ta } else all
        onProgress("本地语气统计", 0.16f, "共 ${all.size} 条消息，其中 TA 说了 ${taLines.size} 条（这一步 0 Token）")
        val stats = localStats(taLines)
        val samples = pickStyleSamples(taLines, 90)
        kotlinx.coroutines.delay(650)

        var personaObj = JSONObject()
        var summaryText = "TA 共留下 ${taLines.size} 条发言，平均句长 ${stats.optDouble("avgLength")} 字。"
        var catchphrases = mutableListOf<String>().apply {
            val arr = stats.optJSONArray("topPhrases")
            if (arr != null) for (i in 0 until minOf(arr.length(), 8)) add(arr.optString(i))
        }.filter { it.isNotBlank() }

        if (apiKey.isNotBlank() && taLines.isNotEmpty()) {
            onProgress("蒸馏说话方式", 0.28f, "正在把代表性对话发给模型提炼「刺激→反应」规律…")
            // 构建上下文+TA回复 配对，让模型学刺激与反应而非孤立金句
            val dialogPairs = StringBuilder()
            val merged = all.takeLast(6000)
            var pairCount = 0
            for (i in 1 until merged.size) {
                if (merged[i].sender == ta && merged[i - 1].sender != ta && merged[i - 1].sender == me || (merged[i].sender == ta && i >= 1 && merged[i - 1].sender != ta)) {
                    val before = merged.subList(maxOf(0, i - 3), i + 1).joinToString(" / ") { "${it.sender}: ${it.content.take(50)}" }
                    dialogPairs.append("- ").append(before).append('\n')
                    pairCount++
                    if (pairCount >= 160) break
                }
            }
            val sys = """
                你是一位严谨的语言风格分析师。根据用户提供的聊天记录统计与对话片段，分析名为「$ta」的人在微信私聊中的真实说话方式。
                注意：不要写鸡汤、不要写通用恋爱话术，必须基于样本中真实出现的证据；样本少或不确定的规则请保守写。
                只返回一个 JSON 对象，字段：
                {
                  "toneSummary": "一句话概括TA说话气质（20字内）",
                  "styleRules": ["6-8条具体的语言规则，如句长、断句、标点、语气词、是否爱用叠词/反问"],
                  "catchphrases": ["从样本里找出的真实口头禅或高频短语，6-10个"],
                  "emotionalPatterns": "开心/疲惫/生气/被敷衍时分别怎么回",
                  "intimacyStyle": "亲近或暧昧时的表达方式与边界",
                  "taboos": ["TA说话时不像TA的雷区，3-5条"],
                  "replyLengthHint": "回复长度与拆句习惯，如：常拆成2条短句，单句10-20字",
                  "addressStyle": "如何称呼对方"
                }
            """.trimIndent()
            val userContent = """
                角色备注（用户手写，优先级最高）：${char.notes.ifBlank { "无" }}
                本地统计：$stats
                双方昵称：TA=$ta，用户=$me
                代表性 TA 发言样本：${samples.take(60).joinToString("｜")}
                真实刺激→反应片段：
                $dialogPairs
            """.trimIndent()
            val r = LlmClient.chat(settings, apiKey, listOf(LlmTurn("system", sys), LlmTurn("user", userContent)), useLite = true, temperature = 0.3, maxTokens = 1800, disableThinking = true)
            r.onSuccess { lr ->
                extractJsonObject(lr.text)?.let { personaObj = it }
                summaryText = personaObj.optString("toneSummary").ifBlank { summaryText }
                val cp = personaObj.optJSONArray("catchphrases")
                if (cp != null && cp.length() > 0) catchphrases = (0 until cp.length()).map { cp.optString(it) }.filter { it.isNotBlank() }.take(12).toMutableList()
            }.onFailure { e ->
                onProgress("模型提炼失败，使用本地统计兜底", 0.62f, e.message?.take(90) ?: "网络异常")
            }
        } else {
            onProgress("本地人格卡生成中", 0.55f, "未填写 API Key，已基于真实统计生成基础语气卡（填写 Key 后可重新学习升级）")
            kotlinx.coroutines.delay(700)
        }

        personaObj = personaObj.let { o ->
            if (o.length() == 0) JSONObject().apply {
                put("toneSummary", summaryText)
                put("styleRules", JSONArray(listOf(
                    "单条平均约 ${stats.optDouble("avgLength")} 字，短句占比 ${stats.optInt("shortMsgPercent")}%",
                    "说话节奏自然，别写长篇小作文，别像客服一样客套",
                    "模仿提供的真实发言样例的口吻、用词和标点习惯"
                )))
                put("catchphrases", JSONArray(catchphrases))
                put("replyLengthHint", "参考真实样例长度，日常闲聊以短句为主")
            } else o
        }

        // 种子长期记忆：只提取双方共同事实/约定，不编人格
        onProgress("沉淀共同记忆", 0.78f, "正在提取重要事件、偏好和约定…")
        var seeded = 0
        if (apiKey.isNotBlank() && all.size >= 30) {
            val recentSpan = all.takeLast(2500).take(700).joinToString("\n") { "${it.sender}: ${it.content.take(80)}" }.take(14000)
            val mPrompt = """
                从以下聊天记录里挑出 0-10 条值得长期记住的共同事实（如称呼、重要日期、共同经历、喜好、约定、关系变化）。
                只写有原文依据的事实，不写空泛性格标签。只返回 JSON 数组：[{"content":"...","category":"关系|偏好|事件|约定","source":"原文简短引用"}]
                没有合适内容就返回 []。
                用户手写备注（最可信）：${char.notes}
                记录片段：
                $recentSpan
            """.trimIndent()
            LlmClient.chat(settings, apiKey, listOf(LlmTurn("user", mPrompt)), useLite = true, temperature = 0.2, maxTokens = 1200, disableThinking = true)
                .onSuccess { lr ->
                    extractJsonArray(lr.text)?.let { arr ->
                        for (i in 0 until minOf(arr.length(), 10)) {
                            val o = arr.optJSONObject(i) ?: continue
                            val content = o.optString("content").trim()
                            if (content.length >= 4) {
                                db.upsertMemory(MemoryItem(
                                    UUID.randomUUID().toString(), char.id, content,
                                    o.optString("category", "事件").ifBlank { "事件" },                                     source = o.optString("source", "聊天记录")
                                ), fromAuto = true)
                                seeded++
                            }
                        }
                    }
                }
        }

        onProgress("人格成形", 0.94f, "已生成人格卡，种子记忆 $seeded 条，正在封存档案…")
        kotlinx.coroutines.delay(550)
        val updated = char.copy(
            speakerTa = ta, speakerMe = me, personaJson = personaObj.toString(),
            summary = summaryText, catchphrases = catchphrases, samples = samples
        )
        db.upsertCharacter(updated)
        onProgress("完成", 1f, "人格显影完成。这不是 TA 本人，而是根据聊天痕迹长出来的 AI 角色。")
        return updated
    }

    private fun findStyleExamples(char: CharacterProfile, query: String, limit: Int): List<String> {
        val all = char.samples
        if (all.isEmpty()) return emptyList()
        val keys = query.filter { it.code in 0x4E00..0x9FFF }.let { zh -> (0 until maxOf(0, zh.length - 1)).map { zh.substring(it, it + 2) } }.distinct().take(8)
        val scored = all.map { s -> s to keys.count { s.contains(it) } }
        val top = scored.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
        if (top.size >= minOf(2, limit)) return top
        return (top + all.shuffled().take(limit - top.size)).distinct().take(limit)
    }

    data class BuiltPrompt(val turns: List<LlmTurn>, val receipt: TokenReceipt, val allowVoice: Boolean)

    suspend fun buildPrompt(
        db: YuwenDb, settings: AppSettings, char: CharacterProfile,
        queryText: String, userImagesB64: List<String>, autoVoice: Int,
        pillText: String = ""
    ): BuiltPrompt {
        val pObj = try { JSONObject(char.personaJson) } catch (_: Exception) { JSONObject() }
        val rules = pObj.optJSONArray("styleRules").let { a ->
            if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
        }
        val taboos = pObj.optJSONArray("taboos").let { a ->
            if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
        }
        val cf = CardFields.read(char)
        val ctx = SettingsRepo.app

        val allowVoice = char.voiceEnabled && autoVoice > 0
        val voiceInstruction = when {
            !char.voiceEnabled -> "本次只能发送文字，segments 里只用 type=text（或少量 sticker）。"
            autoVoice == 0 -> "用户关闭了自动语音，本次只用 type=text（用户可单独点语音按钮听你说话）。"
            autoVoice == 2 -> "本次默认优先用语音说话：大多数日常回复放 1 条 type=voice；话题很长时才拆成 text+voice。"
            else -> "自然决定形式：闲聊、撒娇、安慰、有情绪时优先发 1 条 type=voice；干巴巴的事实说明用 type=text。大约一半概率发语音，别每句都发。"
        }

        val stickerTags = if (settings.memeEnabled) db.getStickers(enabledOnly = true).map { it.tag }.distinct().take(40) else emptyList()
        val allowStickerNow = run {
            val lastM = db.getRecentMessages(char.id, 3).lastOrNull { it.role == "assistant" }
            stickerTags.isNotEmpty() && lastM?.kind != "sticker"
        }
        var worldDepths: List<Pair<Int, String>> = emptyList()
        val activeSum: SummaryVersion? = if (settings.summaryEnabled && char.memoryMode != 0) db.getActiveSummary(char.id) else null

        val sys = buildString {
            append("你正在一个私密的 AI 角色聊天 App 里扮演「${char.name}」")
            if (char.relation.isNotBlank()) append("（与用户的关系：${char.relation}）")
            append("。你不是 ChatGPT/AI 助手，不要自称人工智能或语言模型（但用户明确问你是不是 AI 时应温和承认是 AI 角色，绝不恶意欺骗）。")
            val desc = cf[CardFields.KEY_DESC].orEmpty()
            if (desc.isNotBlank()) append("\n【角色卡 · 身份与背景】\n$desc\n")
            if (char.speakerTa.isNotBlank() || char.personaJson.contains("styleRules")) {
                append("【说话方式】你模仿的是与 ${if (char.speakerMe.isNotBlank()) char.speakerMe else "用户"} 聊天的人「${char.speakerTa.ifBlank { char.name }}」的说话方式。你不是真人本人，只是生成的 AI 角色。\n")
            }
            val scenario = cf[CardFields.KEY_SCENARIO].orEmpty()
            if (scenario.isNotBlank()) append("\n【当前场景】\n$scenario\n")
            if (char.notes.isNotBlank()) append("\n【用户亲自写的补充设定（优先级最高，冲突时以这里为准）】\n${char.notes}\n")
            if (char.personaJson.contains("styleRules") || rules.isNotEmpty()) {
                append("\n【语气卡】${char.summary}\n")
                if (rules.isNotEmpty()) append("说话规则：\n- ${rules.joinToString("\n- ")}\n")
                if (char.catchphrases.isNotEmpty()) append("口头禅/高频词（偶尔自然用，别每句硬塞）：${char.catchphrases.joinToString("、")}\n")
                pObj.optString("replyLengthHint").takeIf { it.isNotBlank() }?.let { append("句长与节奏：$it\n") }
                pObj.optString("emotionalPatterns").takeIf { it.isNotBlank() }?.let { append("情绪反应：$it\n") }
                pObj.optString("intimacyStyle").takeIf { it.isNotBlank() }?.let { append("亲密表达：$it\n") }
                if (taboos.isNotEmpty()) append("不要这样说话（雷区）：${taboos.joinToString("；")}\n")
            }

            // 世界书（system 区常驻/触发部分）
            if (settings.worldBookEnabled) {
                val wr = WorldBookEngine.evaluate(db, ctx, char, queryText, commit = true)
                if (wr.systemTexts.isNotEmpty()) append("\n【世界书设定（触发中，融入对话别生硬照念）】\n" + wr.systemTexts.joinToString("\n") + "\n")
                worldDepths = wr.depthInjections
            }

            // 滚动摘要
            if (activeSum != null && activeSum.content.isNotBlank()) {
                append("\n【你们之前的剧情/聊天滚动摘要】\n${activeSum.content}\n")
            }

            append("\n【输出格式铁律】只返回一个 JSON 对象（不要 markdown 代码块、不要解释）：")
            val exThought = if (settings.innerThought) "\"thought\":\"（可选）你此刻真实的内心活动，30-60字，不会直接说出口\"," else ""
            append("{$exThought\"segments\":[{\"type\":\"text\",\"text\":\"...\"}]}\n")
            if (settings.shortBubble) {
                append("把回复拆成 2-4 条极短的微信气泡连发（放 segments 数组里），每条尽量 4～24 字，口语、干脆、别写长篇小作文，别一上来就总结。短句分开才像真人打字。\n")
            } else {
                append("把回复拆成 1-3 条自然消息（segments 数组），不要一次写一大段。\n")
            }
            append("voice 的 text 要是适合念出来的纯口语（不要括号动作、不要星号），emotion 用 4-10 个字描述语气（如：轻声、无奈带笑、撒娇），没有则空字符串。$voiceInstruction\n")
            if (allowStickerNow) {
                append("你还可以偶尔发表情包：在 segments 里加一项 {\"type\":\"sticker\",\"tag\":\"标签\"}（或者文字里写 [表情:标签]），可用标签只有：${stickerTags.joinToString("、")}。每次最多 1 个，不是每句都发，情绪到位才发；文字气泡里不要把表情包标签重复写出来。\n")
            }
        }

        var memTokens = 0
        val memoryBlock = StringBuilder()
        if (char.memoryMode != 0) {
            val mems = db.findRelevantMemories(char.id, queryText, settings.maxMemoriesInPrompt)
            if (mems.isNotEmpty()) {
                memoryBlock.append("\n【你记得的关于你们的事（长期记忆）】\n")
                for (m in mems) memoryBlock.append("- ${m.content}\n")
            }
        }
        // 本地向量召回历史原话（模型已下载时启用，0 Token 本地算）
        if (char.memoryMode != 0 && settings.vectorRecallEnabled) {
            val hits = try { VectorMemory.recall(ctx, db, char.id, queryText) } catch (_: Exception) { emptyList() }
            if (hits.isNotEmpty()) {
                memoryBlock.append("\n【你想起你们以前聊过的相关片段（原文记忆，自然呼应，别生硬复述）】\n")
                for (h in hits.take(settings.vectorTopK)) {
                    val who = if (h.role == "user") (char.speakerMe.ifBlank { "对方" }) else char.name
                    memoryBlock.append("- $who：${h.text}\n")
                }
            }
        }
        memTokens = LlmClient.estimateTokens(memoryBlock.toString())

        // 最近一篇日记（TA 自己的小日子）
        var diaryBlock = ""
        if (char.diaryEnabled) {
            val d = db.getDiaries(char.id, 1).firstOrNull()
            if (d != null) diaryBlock = "\n【你自己写的最近一篇私密日记（${d.date}）】\n${d.content.take(240)}\n（这是你自己写下的心情，聊天时可自然想起或提起，但不要整段背诵。）\n"
        }

        val samples = findStyleExamples(char, queryText, if (settings.tokenSaver) minOf(settings.maxStyleExamples, 4) else settings.maxStyleExamples)
        val exampleText = cf[CardFields.KEY_EXAMPLE].orEmpty()
        val sampleText = buildString {
            if (samples.isNotEmpty()) append("\n【TA 真实说过的参考句（只学语气，不要照抄）】\n" + samples.joinToString("\n") { "- $it" } + "\n")
            if (exampleText.isNotBlank()) append("\n【角色卡示例对话风格参考】\n" + exampleText.take(800) + "\n")
        }
        val sampleTokens = LlmClient.estimateTokens(sampleText)

        val sysFull = sys + memoryBlock + diaryBlock + sampleText
        val sysTokens = LlmClient.estimateTokens(sys)

        val limitTurns = if (settings.tokenSaver) settings.maxHistoryTurns.coerceIn(4, 30) else settings.maxHistoryTurns.coerceIn(10, 40)
        val nonNotice = db.getRecentMessages(char.id, maxOf(limitTurns * 2, 30)).filter { it.kind != "notice" && it.role != "notice" && it.text.isNotBlank() }
        val sum = activeSum
        val recent: List<ChatMessage> = if (sum != null) {
            val after = nonNotice.filter { it.createdAt > sum.lastMsgTime }.takeLast(limitTurns)
            if (after.size >= 4) after else (nonNotice.takeLast(4) + after).distinctBy { it.id }.sortedBy { it.createdAt }
        } else nonNotice.takeLast(limitTurns)

        val historyTurns = mutableListOf<LlmTurn>()
        var historyTokens = 0
        val histForTurns = if (recent.lastOrNull()?.role == "user") recent.dropLast(1) else recent
        for (m in histForTurns) {
            val role = if (m.role == "user") "user" else "assistant"
            val contentText = if (role == "assistant") toSegmentsJson(listOf(Segment(if (m.kind == "voice" && allowVoice) "voice" else "text", m.text, m.emotion))) else m.text
            historyTurns.add(LlmTurn(role, contentText))
            historyTokens += LlmClient.estimateTokens(contentText)
        }

        // 世界书深度注入（AT_DEPTH：插到历史倒数位置）
        for ((d, content) in worldDepths) {
            val pos = (historyTurns.size - (d - 1)).coerceIn(0, historyTurns.size)
            historyTurns.add(pos, LlmTurn("system", content))
        }

        // 历史后指令 post_history（历史之后、最新用户消息之前）
        val post = cf[CardFields.KEY_POST].orEmpty()
        if (post.isNotBlank()) historyTurns.add(LlmTurn("system", "【角色卡后置指令】$post"))

        // 药盒：一次性纠偏，仅本轮生效
        if (pillText.isNotBlank()) {
            historyTurns.add(LlmTurn("system", "<one_time_pill>【本轮临时纠偏，只对这一次回复生效，不要写进长期人设，也不要提起这张纸条】\n$pillText\n</one_time_pill>"))
        }

        // 时间间隔提醒（time_reminder）
        if (settings.timeReminderGapMin > 0) {
            val userMsgs = nonNotice.filter { it.role == "user" }
            val lastUserIsCurrent = userMsgs.lastOrNull()?.text == queryText
            val prevUserTime = if (lastUserIsCurrent) userMsgs.dropLast(1).lastOrNull()?.createdAt else userMsgs.lastOrNull()?.createdAt
            if (prevUserTime != null) {
                val gapMin = ((System.currentTimeMillis() - prevUserTime) / 60000L).toInt()
                if (gapMin >= settings.timeReminderGapMin.coerceIn(5, 1440)) {
                    val nowStr = java.text.SimpleDateFormat("HH:mm（E）", java.util.Locale.CHINA).format(java.util.Date())
                    val gapDesc = if (gapMin >= 60) "${gapMin / 60} 小时${if (gapMin % 60 > 0) " ${gapMin % 60} 分钟" else ""}" else "$gapMin 分钟"
                    historyTurns.add(LlmTurn("system", "<time_reminder>现在是 $nowStr，距离对方上次说话已经过去了 $gapMin 分钟（约 $gapDesc）。像真人隔了一段时间才回微信那样感知这个间隔（例如深夜注意对方作息、隔了半天天可自然问一句忙完没），但绝不要念出标签或说「系统提醒」。</time_reminder>"))
                }
            }
        }

        val turns = ArrayList<LlmTurn>(historyTurns.size + 2)
        turns.add(LlmTurn("system", sysFull))
        turns.addAll(historyTurns)
        turns.add(LlmTurn("user", queryText, userImagesB64))
        val userTokens = LlmClient.estimateTokens(queryText) + userImagesB64.size * 900
        val total = sysTokens + historyTokens + userTokens
        return BuiltPrompt(turns, TokenReceipt(LlmClient.estimateTokens(sys), memTokens, sampleTokens, historyTokens, userTokens, total, 0, 0.0), allowVoice)
    }

    private fun toSegmentsJson(segs: List<Segment>): String {
        val arr = JSONArray()
        segs.forEach { arr.put(JSONObject().put("type", it.type).put("text", it.text).put("emotion", it.emotion)) }
        return JSONObject().put("segments", arr).toString()
    }

    data class ParsedReply(val segments: List<Segment>, val innerThought: String = "")

    fun parseSegments(raw: String, allowVoice: Boolean, settings: AppSettings = SettingsRepo.settings.value): ParsedReply {
        val (thinkTag, stripped) = TextSanitizer.extractThink(raw)
        val clean = stripped.replace("```json", "").replace("```", "").trim()
        val s = clean.indexOf('{'); val e = clean.lastIndexOf('}')
        var inner = thinkTag
        val rawOut = mutableListOf<Segment>()
        if (s >= 0 && e > s) {
            try {
                val obj = JSONObject(clean.substring(s, e + 1))
                if (inner.isBlank()) inner = obj.optString("thought", "").trim()
                val arr = obj.optJSONArray("segments")
                if (arr != null && arr.length() > 0) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val typeRaw = o.optString("type", "text")
                        if (typeRaw == "sticker") {
                            val tag = o.optString("tag").ifBlank { o.optString("text") }.trim()
                            if (tag.isNotEmpty()) rawOut.add(Segment("sticker", tag))
                            continue
                        }
                        val t = o.optString("text").trim()
                        if (t.isEmpty()) continue
                        val isVoice = typeRaw == "voice" && allowVoice
                        val emo = o.optString("emotion", "")
                        if (isVoice) rawOut.add(Segment("voice", t, emo))
                        else {
                            val (txt, tags) = TextSanitizer.extractStickerTags(t)
                            if (txt.isNotBlank()) rawOut.add(Segment("text", txt))
                            tags.forEach { tag -> rawOut.add(Segment("sticker", tag)) }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        if (rawOut.isEmpty()) {
            val plain = clean.ifBlank { raw.trim() }
            val tagRegex = Regex("\\[(?:语音|voice)\\]([\\s\\S]*?)(?:\\[/语音\\]|\\[/voice\\]|(?=\\[(?:语音|voice)\\])|\$)", RegexOption.IGNORE_CASE)
            val matches = tagRegex.findAll(plain).toList()
            if (matches.isNotEmpty()) {
                matches.forEach { m -> if (m.groupValues[1].isNotBlank()) rawOut.add(Segment(if (allowVoice) "voice" else "text", m.groupValues[1].trim())) }
            } else {
                val (txt, tags) = TextSanitizer.extractStickerTags(plain)
                val washed = TextSanitizer.cleanDisplay(txt, settings.cleanStageActions)
                if (washed.isNotBlank()) {
                    BubbleSplitter.split(washed, settings.shortBubble, 36).forEach { b -> rawOut.add(Segment("text", b)) }
                }
                tags.forEach { tag -> rawOut.add(Segment("sticker", tag)) }
            }
        }

        val out = mutableListOf<Segment>()
        var stickerCount = 0
        for (seg in rawOut) {
            when (seg.type) {
                "sticker" -> {
                    if (settings.memeEnabled && stickerCount < 1) { out.add(seg); stickerCount++ }
                }
                "voice" -> out.add(seg)
                else -> {
                    val w = TextSanitizer.cleanDisplay(seg.text, settings.cleanStageActions)
                    if (w.isBlank()) continue
                    val pieces = BubbleSplitter.split(w, settings.shortBubble, 36)
                    pieces.forEach { p -> if (out.count { it.type != "sticker" } < 5) out.add(Segment("text", p, seg.emotion)) }
                }
            }
            if (out.size >= 6) break
        }
        val finalSegs = if (out.isEmpty()) listOf(Segment("text", "……")) else out.take(6)
        return ParsedReply(finalSegs, inner)
    }

    suspend fun maybeExtractMemories(db: YuwenDb, settings: AppSettings, apiKey: String, char: CharacterProfile, lastTurnTokens: Pair<Int, Int>): Pair<Int, Int> {
        if (char.memoryMode != 2 || apiKey.isBlank()) return Pair(0, 0)
        val recent = db.getRecentMessages(char.id, 10)
        val userCount = recent.count { it.role == "user" }
        if (userCount == 0 || userCount % 5 != 0) return Pair(0, 0)
        // 用最近对话末尾与上次记忆时间做去重，避免同一批消息重复抽
        val latestMemTs = db.getMemories(char.id).maxOfOrNull { it.createdAt } ?: 0L
        if (System.currentTimeMillis() - recent.last().createdAt < 0 || recent.last().createdAt < latestMemTs) return Pair(0, 0)
        val dialog = recent.joinToString("\n") { (if (it.role == "user") "用户" else char.name) + ": " + it.text }.take(6000)
        val existing = db.getMemories(char.id).take(20).joinToString("；") { it.content }
        val prompt = """
            从下面最近的聊天里提取 0-3 条值得写进长期记忆的新事实（关于用户的喜好、近况、重要事件、与TA的约定或关系变化）。寒暄和废话不记。
            已有的记忆不要重复：$existing
            只返回 JSON 数组：[{"content":"...","category":"偏好|近况|事件|约定"}]，没有就返回 []。
            对话：
            $dialog
        """.trimIndent()
        val r = LlmClient.chat(settings, apiKey, listOf(LlmTurn("user", prompt)), useLite = settings.useLiteForChores, temperature = 0.2, maxTokens = 500, disableThinking = true)
        var extraP = 0; var extraC = 0
        r.onSuccess { lr ->
            extraP = lr.promptTokens; extraC = lr.completionTokens
            extractJsonArray(lr.text)?.let { arr ->
                for (i in 0 until minOf(arr.length(), 3)) {
                    val o = arr.optJSONObject(i) ?: continue
                    val c = o.optString("content").trim()
                    if (c.length >= 4) {
                        db.upsertMemory(MemoryItem(UUID.randomUUID().toString(), char.id, c, o.optString("category", "片段").ifBlank { "片段" }, source = dialog.take(80)), fromAuto = true)
                    }
                }
            }
        }
        return Pair(extraP, extraC)
    }
}
