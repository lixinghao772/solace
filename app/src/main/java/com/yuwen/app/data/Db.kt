package com.yuwen.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class YuwenDb(private val appCtx: Context) : SQLiteOpenHelper(appCtx, "yuwen.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        createCoreTables(db)
        createV2Tables(db)
        ensureColumns(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        createCoreTables(db)
        createV2Tables(db)
        ensureColumns(db)
    }

    private fun createCoreTables(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS characters (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, relation TEXT, colorSeed INTEGER,
                speakerTa TEXT, speakerMe TEXT, notes TEXT, personaJson TEXT, summary TEXT,
                catchphrases TEXT, samples TEXT, refAudioPath TEXT, refText TEXT,
                voiceConsentAt INTEGER, voiceEnabled INTEGER, usePcVoice INTEGER,
                memoryMode INTEGER, createdAt INTEGER, summaryFrozen INTEGER, diaryEnabled INTEGER
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS raw_msgs (
                hash TEXT PRIMARY KEY, charId TEXT, sender TEXT, ts INTEGER, content TEXT, side TEXT
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_raw_char ON raw_msgs(charId, sender)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS batches (
                id TEXT PRIMARY KEY, characterId TEXT, label TEXT, added INTEGER, skipped INTEGER, createdAt INTEGER
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY, characterId TEXT, role TEXT, kind TEXT, text TEXT,
                audioPath TEXT, durationSec INTEGER, emotion TEXT, imagePath TEXT,
                createdAt INTEGER, promptTokens INTEGER, completionTokens INTEGER, innerThought TEXT
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_char ON messages(characterId, createdAt)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS memories (
                id TEXT PRIMARY KEY, characterId TEXT, content TEXT, category TEXT,
                pinned INTEGER, enabled INTEGER, source TEXT, createdAt INTEGER
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_char ON memories(characterId, pinned, createdAt)")
    }

    private fun ensureColumns(db: SQLiteDatabase) {
        val alters = listOf(
            "ALTER TABLE characters ADD COLUMN summaryFrozen INTEGER DEFAULT 0",
            "ALTER TABLE characters ADD COLUMN diaryEnabled INTEGER DEFAULT 1",
            "ALTER TABLE messages ADD COLUMN innerThought TEXT DEFAULT ''",
            "ALTER TABLE characters ADD COLUMN proactiveEnabled INTEGER DEFAULT 0"
        )
        for (sql in alters) try { db.execSQL(sql) } catch (_: Exception) {}
    }

    private fun createV2Tables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS stickers (
            id TEXT PRIMARY KEY, tag TEXT, path TEXT, enabled INTEGER, createdAt INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sticker_tag ON stickers(enabled, tag)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS world_entries (
            id TEXT PRIMARY KEY, characterId TEXT, title TEXT, keys TEXT, content TEXT,
            constant INTEGER, scanDepth INTEGER, atDepth INTEGER, sticky INTEGER, cooldown INTEGER,
            probability INTEGER, enabled INTEGER, priority INTEGER, createdAt INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_world_char ON world_entries(characterId, enabled)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS summaries (
            id TEXT PRIMARY KEY, characterId TEXT, content TEXT, lastMessageId TEXT,
            lastMsgTime INTEGER, msgCount INTEGER, active INTEGER, createdAt INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sum_char ON summaries(characterId, active, lastMsgTime)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS memory_blacklist (
            id TEXT PRIMARY KEY, characterId TEXT, norm TEXT, content TEXT, createdAt INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_black_char ON memory_blacklist(characterId, norm)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS diaries (
            id TEXT PRIMARY KEY, characterId TEXT, date TEXT, title TEXT, content TEXT,
            mood TEXT, msgCount INTEGER, createdAt INTEGER)""")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_diary_unique ON diaries(characterId, date)")
        db.execSQL("CREATE TABLE IF NOT EXISTS vec_cache (hash TEXT PRIMARY KEY, charId TEXT, text TEXT, vec BLOB, createdAt INTEGER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vec_char ON vec_cache(charId)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS token_ledger (
            id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, day TEXT, model TEXT, kind TEXT,
            promptTokens INTEGER, completionTokens INTEGER, priceIn REAL, priceOut REAL, cost REAL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ledger_day ON token_ledger(day)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ledger_model ON token_ledger(model)")
    }

    data class TokenSum(val pt: Long, val ct: Long, val cost: Double)
    data class ModelTokenRow(val model: String, val pt: Long, val ct: Long, val cost: Double)

    private fun dayStr(ts: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ts))

    fun insertTokenUsage(model: String, kind: String, pt: Long, ct: Long, ts: Long = System.currentTimeMillis()): Double {
        val s = SettingsRepo.settings.value
        val (pin, pout) = if (s.priceCustom) Pair(s.priceInPerM, s.priceOutPerM)
            else PricingCatalog.effectivePrices(model, s.baseUrl, ts, s.priceInPerM, s.priceOutPerM)
        val cost = pt / 1_000_000.0 * pin + ct / 1_000_000.0 * pout
        val cv = ContentValues().apply {
            put("ts", ts); put("day", dayStr(ts)); put("model", model); put("kind", kind)
            put("promptTokens", pt); put("completionTokens", ct)
            put("priceIn", pin); put("priceOut", pout); put("cost", cost)
        }
        writableDatabase.insert("token_ledger", null, cv)
        return cost
    }

    fun backfillTokenLedgerOnce() {
        val sp = appCtx.getSharedPreferences("yuwen_app_settings_v1", Context.MODE_PRIVATE)
        if (sp.getBoolean("token_ledger_backfilled_v1", false)) return
        runCatching {
            val cvList = ArrayList<ContentValues>()
            val cur = readableDatabase.rawQuery("SELECT createdAt, promptTokens, completionTokens FROM messages WHERE promptTokens > 0 OR completionTokens > 0", null)
            cur.use {
                while (it.moveToNext()) {
                    val ts = it.getLong(0); val pt = it.getLong(1); val ct = it.getLong(2)
                    val (pin, pout) = PricingCatalog.effectivePrices(SettingsRepo.settings.value.chatModel, SettingsRepo.settings.value.baseUrl, ts, 0.8, 2.8)
                    cvList.add(ContentValues().apply {
                        put("ts", ts); put("day", dayStr(ts)); put("model", SettingsRepo.settings.value.chatModel + "(历史)")
                        put("kind", "历史聊天回填"); put("promptTokens", pt); put("completionTokens", ct)
                        put("priceIn", pin); put("priceOut", pout); put("cost", pt / 1e6 * pin + ct / 1e6 * pout)
                    })
                }
            }
            val wdb = writableDatabase
            wdb.beginTransaction()
            try {
                cvList.forEach { wdb.insert("token_ledger", null, it) }
                wdb.setTransactionSuccessful()
            } finally { wdb.endTransaction() }
            sp.edit().putBoolean("token_ledger_backfilled_v1", true).apply()
        }
    }

    fun tokenLedgerSum(day: String? = null): TokenSum {
        val sql = if (day != null) "SELECT COALESCE(SUM(promptTokens),0), COALESCE(SUM(completionTokens),0), COALESCE(SUM(cost),0) FROM token_ledger WHERE day=?"
                  else "SELECT COALESCE(SUM(promptTokens),0), COALESCE(SUM(completionTokens),0), COALESCE(SUM(cost),0) FROM token_ledger"
        val args = if (day != null) arrayOf(day) else null
        readableDatabase.rawQuery(sql, args).use { cr ->
            return if (cr.moveToFirst()) TokenSum(cr.getLong(0), cr.getLong(1), cr.getDouble(2)) else TokenSum(0, 0, 0.0)
        }
    }

    fun tokenLedgerByModel(day: String?, limit: Int = 6): List<ModelTokenRow> {
        val sql = "SELECT model, SUM(promptTokens), SUM(completionTokens), SUM(cost) FROM token_ledger" +
            (if (day != null) " WHERE day=?" else "") + " GROUP BY model ORDER BY SUM(promptTokens)+SUM(completionTokens) DESC LIMIT $limit"
        val args = if (day != null) arrayOf(day) else null
        val out = ArrayList<ModelTokenRow>()
        readableDatabase.rawQuery(sql, args).use { cr ->
            while (cr.moveToNext()) out.add(ModelTokenRow(cr.getString(0), cr.getLong(1), cr.getLong(2), cr.getDouble(3)))
        }
        return out
    }

    private fun valuesFor(c: CharacterProfile) = ContentValues().apply {
        put("id", c.id); put("name", c.name); put("relation", c.relation); put("colorSeed", c.colorSeed)
        put("speakerTa", c.speakerTa); put("speakerMe", c.speakerMe); put("notes", c.notes)
        put("personaJson", c.personaJson); put("summary", c.summary)
        put("catchphrases", org.json.JSONArray(c.catchphrases).toString())
        put("samples", org.json.JSONArray(c.samples).toString())
        put("refAudioPath", c.refAudioPath); put("refText", c.refText); put("voiceConsentAt", c.voiceConsentAt)
        put("voiceEnabled", if (c.voiceEnabled) 1 else 0); put("usePcVoice", if (c.usePcVoice) 1 else 0)
        put("memoryMode", c.memoryMode); put("createdAt", c.createdAt)
        put("summaryFrozen", if (c.summaryFrozen) 1 else 0); put("diaryEnabled", if (c.diaryEnabled) 1 else 0)
        put("proactiveEnabled", if (c.proactiveEnabled) 1 else 0)
    }

    private fun rowToCharacter(cr: android.database.Cursor): CharacterProfile {
        fun s(k: String) = cr.getString(cr.getColumnIndexOrThrow(k)) ?: ""
        fun l(k: String) = cr.getLong(cr.getColumnIndexOrThrow(k))
        fun i(k: String) = cr.getInt(cr.getColumnIndexOrThrow(k))
        fun parseList(raw: String): List<String> = runCatching {
            val a = org.json.JSONArray(raw.ifBlank { "[]" })
            (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
        }.getOrElse { raw.split("、", ",", "\n").map { it.trim() }.filter { it.isNotEmpty() } }
        val cpArr = parseList(s("catchphrases"))
        val sArr = parseList(s("samples"))
        return CharacterProfile(
            id = s("id"), name = s("name"), relation = s("relation"), colorSeed = i("colorSeed"),
            speakerTa = s("speakerTa"), speakerMe = s("speakerMe"), notes = s("notes"),
            personaJson = s("personaJson"), summary = s("summary"), catchphrases = cpArr, samples = sArr,
            refAudioPath = s("refAudioPath"), refText = s("refText"), voiceConsentAt = l("voiceConsentAt"),
            voiceEnabled = i("voiceEnabled") == 1, usePcVoice = i("usePcVoice") == 1,
            memoryMode = i("memoryMode"),
            summaryFrozen = if (cr.getColumnIndex("summaryFrozen") >= 0) i("summaryFrozen") == 1 else false,
            diaryEnabled = if (cr.getColumnIndex("diaryEnabled") >= 0) i("diaryEnabled") == 1 else true,
            proactiveEnabled = if (cr.getColumnIndex("proactiveEnabled") >= 0) i("proactiveEnabled") == 1 else false,
            createdAt = l("createdAt")
        )
    }

    fun upsertCharacter(c: CharacterProfile) {
        writableDatabase.insertWithOnConflict("characters", null, valuesFor(c), SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getCharacters(): List<CharacterProfile> {
        val list = mutableListOf<CharacterProfile>()
        readableDatabase.query("characters", null, null, null, null, null, "createdAt DESC").use { cr ->
            while (cr.moveToNext()) runCatching { list.add(rowToCharacter(cr)) }.onFailure { android.util.Log.w("YuwenDb", "skip broken character row: ${it.message}") }
        }
        return list
    }

    fun getCharacter(id: String): CharacterProfile? {
        readableDatabase.query("characters", null, "id=?", arrayOf(id), null, null, null).use { cr ->
            return if (cr.moveToFirst()) rowToCharacter(cr) else null
        }
    }

    fun deleteCharacter(id: String) {
        writableDatabase.apply {
            beginTransaction()
            try {
                delete("characters", "id=?", arrayOf(id))
                delete("messages", "characterId=?", arrayOf(id))
                delete("memories", "characterId=?", arrayOf(id))
                delete("raw_msgs", "charId=?", arrayOf(id))
                delete("batches", "characterId=?", arrayOf(id))
                delete("world_entries", "characterId=?", arrayOf(id))
                delete("summaries", "characterId=?", arrayOf(id))
                delete("memory_blacklist", "characterId=?", arrayOf(id))
                delete("diaries", "characterId=?", arrayOf(id))
                delete("vec_cache", "charId=?", arrayOf(id))
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
    }

    fun hashOf(charId: String, sender: String, ts: Long, content: String): String {
        val norm = content.trim().replace(Regex("\\s+"), " ")
        val raw = "$charId|$sender|${if (ts > 0) ts else 0}|$norm"
        val md = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }
    }

    fun insertRawBatch(charId: String, label: String, items: List<ParsedLine>): BatchRecord {
        var added = 0
        var skipped = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            var maxTs = readableDatabase.rawQuery("SELECT COALESCE(MAX(ts),0) FROM raw_msgs WHERE charId=?", arrayOf(charId)).use { cr ->
                if (cr.moveToFirst()) cr.getLong(0) else 0L
            }
            if (maxTs <= 0L) maxTs = System.currentTimeMillis() - items.size * 60000L
            var prevNorm = ""
            for (it in items) {
                val c = it.content.trim()
                if (c.isEmpty()) { skipped++; continue }
                val ts = if (it.timestamp > 0L) it.timestamp else { maxTs += 7000L; maxTs }
                val hashTs = if (it.timestamp > 0L) ts else 0L
                val keyContent = if (hashTs > 0L) c else ("$prevNorm$c")
                prevNorm = c
                val h = hashOf(charId, it.sender.trim(), hashTs, keyContent)
                val cv = ContentValues().apply {
                    put("hash", h); put("charId", charId); put("sender", it.sender.trim())
                    put("ts", ts); put("content", c); put("side", it.side)
                }
                val r = db.insertWithOnConflict("raw_msgs", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                if (r != -1L) added++ else skipped++
            }
            val b = BatchRecord(UUID.randomUUID().toString(), charId, label, added, skipped)
            val bcv = ContentValues().apply {
                put("id", b.id); put("characterId", charId); put("label", label)
                put("added", added); put("skipped", skipped); put("createdAt", b.createdAt)
            }
            db.insert("batches", null, bcv)
            db.setTransactionSuccessful()
            return b
        } finally { db.endTransaction() }
    }

    fun deleteBatch(id: String, charId: String) {
        // 批次仅作导入记录展示，删除记录不连带删已去重消息，避免误删其它批次重叠消息
        writableDatabase.delete("batches", "id=?", arrayOf(id))
    }

    fun getBatches(charId: String? = null): List<BatchRecord> {
        val list = mutableListOf<BatchRecord>()
        val (w, args) = if (charId != null) "characterId=?" to arrayOf(charId) else null to null
        readableDatabase.query("batches", null, w, args, null, null, "createdAt DESC").use { cr ->
            while (cr.moveToNext()) list.add(BatchRecord(
                cr.getString(0), cr.getString(1), cr.getString(2) ?: "",
                cr.getInt(3), cr.getInt(4), cr.getLong(5)
            ))
        }
        return list
    }

    fun getTopSpeakers(charId: String, limit: Int = 12): List<Pair<String, Int>> {
        val out = mutableListOf<Pair<String, Int>>()
        readableDatabase.rawQuery(
            "SELECT sender, COUNT(*) AS cnt FROM raw_msgs WHERE charId=? GROUP BY sender ORDER BY cnt DESC LIMIT ?",
            arrayOf(charId, limit.toString())
        ).use { cr ->
            while (cr.moveToNext()) out.add(cr.getString(0) to cr.getInt(1))
        }
        return out
    }

    fun getSpeakerSamples(charId: String, sender: String, limit: Int = 4): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.query("raw_msgs", arrayOf("content"), "charId=? AND sender=?", arrayOf(charId, sender), null, null, "ts ASC LIMIT ${limit.coerceIn(1, 100000)}").use { cr ->
            while (cr.moveToNext()) out.add(cr.getString(0))
        }
        return out
    }

    fun countRaw(charId: String): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM raw_msgs WHERE charId=?", arrayOf(charId)).use { cr ->
            return if (cr.moveToFirst()) cr.getInt(0) else 0
        }
    }

    fun clearRawMessages(charId: String) {
        writableDatabase.delete("raw_msgs", "charId=?", arrayOf(charId))
        writableDatabase.delete("batches", "characterId=?", arrayOf(charId))
    }

    fun getRawBySender(charId: String, sender: String, limit: Int = 5000): List<ParsedLine> {
        val list = mutableListOf<ParsedLine>()
        readableDatabase.query("raw_msgs", null, "charId=? AND sender=?", arrayOf(charId, sender), null, null, "ts ASC LIMIT ${limit.coerceIn(1, 100000)}").use { cr ->
            while (cr.moveToNext()) list.add(ParsedLine(cr.getString(2), cr.getLong(3), cr.getString(4), cr.getString(5) ?: "text"))
        }
        return list
    }

    fun getAllRaw(charId: String, limit: Int = 30000): List<ParsedLine> {
        val list = mutableListOf<ParsedLine>()
        readableDatabase.query("raw_msgs", null, "charId=?", arrayOf(charId), null, null, "ts ASC LIMIT ${limit.coerceIn(1, 100000)}").use { cr ->
            while (cr.moveToNext()) list.add(ParsedLine(cr.getString(2), cr.getLong(3), cr.getString(4), cr.getString(5) ?: "text"))
        }
        return list
    }

    fun insertMessage(m: ChatMessage) {
        writableDatabase.insertWithOnConflict("messages", null, ContentValues().apply {
            put("id", m.id); put("characterId", m.characterId); put("role", m.role); put("kind", m.kind)
            put("text", m.text); put("audioPath", m.audioPath); put("durationSec", m.durationSec)
            put("emotion", m.emotion); put("imagePath", m.imagePath); put("createdAt", m.createdAt)
            put("promptTokens", m.promptTokens); put("completionTokens", m.completionTokens)
            put("innerThought", m.innerThought)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun rowToMsg(cr: android.database.Cursor): ChatMessage = ChatMessage(
        id = cr.getString(0), characterId = cr.getString(1), role = cr.getString(2), kind = cr.getString(3) ?: "text",
        text = cr.getString(4) ?: "", audioPath = cr.getString(5) ?: "", durationSec = cr.getInt(6),
        emotion = cr.getString(7) ?: "", imagePath = cr.getString(8) ?: "", createdAt = cr.getLong(9),
        promptTokens = cr.getInt(10), completionTokens = cr.getInt(11),
        innerThought = if (cr.getColumnIndex("innerThought") >= 0) cr.getString(12) ?: "" else ""
    )

    fun getAllMessages(charId: String, limit: Int = 100000): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        readableDatabase.query("messages", null, "characterId=?", arrayOf(charId), null, null, "createdAt ASC LIMIT ${limit.coerceIn(1, 500000)}").use { cr ->
            while (cr.moveToNext()) list.add(rowToMsg(cr))
        }
        return list
    }

    fun getMessagesBetween(charId: String, startMs: Long, endMs: Long): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        readableDatabase.query("messages", null, "characterId=? AND createdAt>=? AND createdAt<?", arrayOf(charId, startMs.toString(), endMs.toString()), null, null, "createdAt ASC LIMIT 2000").use { cr ->
            while (cr.moveToNext()) list.add(rowToMsg(cr))
        }
        return list
    }

    fun updateMessage(id: String, text: String) {
        writableDatabase.update("messages", ContentValues().apply { put("text", text) }, "id=?", arrayOf(id))
    }

    /** 删除某时间点及之后的对话（不含 notice 系统旁注），返回被删的第一条时间用于摘要回退 */
    fun deleteMessagesFrom(charId: String, fromCreatedAt: Long, includeTarget: Boolean = true, excludeNotice: Boolean = true): Int {
        val op = if (includeTarget) ">=" else ">"
        val extra = if (excludeNotice) " AND role != 'notice'" else ""
        return writableDatabase.delete("messages", "characterId=? AND createdAt $op ?$extra", arrayOf(charId, fromCreatedAt.toString()))
    }

    fun deleteMessagesAfter(charId: String, afterCreatedAt: Long): Int =
        writableDatabase.delete("messages", "characterId=? AND createdAt>? AND role != 'notice'", arrayOf(charId, afterCreatedAt.toString()))

    fun getRecentMessages(charId: String, limit: Int = 50): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        readableDatabase.query("messages", null, "characterId=?", arrayOf(charId), null, null, "createdAt DESC LIMIT ${limit.coerceIn(1, 100000)}").use { cr ->
            while (cr.moveToNext()) list.add(rowToMsg(cr))
        }
        return list.asReversed()
    }

    fun deleteMessage(id: String) = writableDatabase.delete("messages", "id=?", arrayOf(id)).let { }
    fun clearMessages(charId: String) = writableDatabase.delete("messages", "characterId=?", arrayOf(charId)).let { }

    fun searchChatSamples(charId: String, query: String, limit: Int = 5): List<String> {
        val tokens = extractKeywords(query)
        val candidates = getRecentMessages(charId, 600).filter { it.role == "assistant" && it.text.isNotBlank() }
        if (tokens.isEmpty()) return candidates.takeLast(limit).map { it.text }
        return candidates.map { m ->
            val score = tokens.sumOf { t -> if (m.text.contains(t, ignoreCase = true)) t.length else 0 }
            m to score
        }.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first.text }
    }

    fun extractKeywords(text: String): List<String> {
        val clean = text.replace(Regex("[\\p{Punct}\\s，。！？、；：“”‘’（）…—~～]+"), " ")
        val words = clean.split(" ").filter { it.length >= 2 && !it.matches(Regex("\\d+")) }.flatMap {
            if (it.any { ch -> ch.code in 0x4E00..0x9FFF } && it.length > 4) listOf(it) + it.chunked(2) else listOf(it)
        }
        val bigrams = text.filter { it.code in 0x4E00..0x9FFF }.let { zh ->
            (0 until maxOf(0, zh.length - 1)).map { zh.substring(it, it + 2) }
        }.filter { it !in STOP_BIGRAMS }
        return (words + bigrams).distinct().take(20)
    }

    fun getMemories(charId: String): List<MemoryItem> {
        val list = mutableListOf<MemoryItem>()
        readableDatabase.query("memories", null, "characterId=?", arrayOf(charId), null, null, "pinned DESC, createdAt DESC").use { cr ->
            while (cr.moveToNext()) list.add(MemoryItem(
                cr.getString(0), cr.getString(1), cr.getString(2) ?: "", cr.getString(3) ?: "片段",
                cr.getInt(4) == 1, cr.getInt(5) == 1, cr.getString(6) ?: "", cr.getLong(7)
            ))
        }
        return list
    }

    /** @return false 表示被防复活黑名单拦截（仅对自动抽取生效） */
    fun upsertMemory(m: MemoryItem, fromAuto: Boolean = false): Boolean {
        if (fromAuto && isBlacklistedMemory(m.characterId, m.content)) return false
        writableDatabase.insertWithOnConflict("memories", null, ContentValues().apply {
            put("id", m.id); put("characterId", m.characterId); put("content", m.content); put("category", m.category)
            put("pinned", if (m.pinned) 1 else 0); put("enabled", if (m.enabled) 1 else 0)
            put("source", m.source); put("createdAt", m.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun normMemory(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）…—~～]+"), "")

    fun isBlacklistedMemory(charId: String, content: String): Boolean {
        val n = normMemory(content)
        if (n.isEmpty()) return false
        readableDatabase.query("memory_blacklist", arrayOf("norm"), "characterId=?", arrayOf(charId), null, null, null).use { cr ->
            while (cr.moveToNext()) {
                val bn = cr.getString(0) ?: continue
                if (bn == n) return true
                if (bn.length >= 5 && n.length >= 5 && (bn.contains(n) || n.contains(bn))) return true
            }
        }
        return false
    }

    fun getMemoryBlacklist(charId: String): List<Triple<String, String, Long>> {
        val out = mutableListOf<Triple<String, String, Long>>()
        readableDatabase.query("memory_blacklist", arrayOf("id", "content", "createdAt"), "characterId=?", arrayOf(charId), null, null, "createdAt DESC").use { cr ->
            while (cr.moveToNext()) out.add(Triple(cr.getString(0), cr.getString(1) ?: "", cr.getLong(2)))
        }
        return out
    }

    fun removeBlacklist(id: String) { writableDatabase.delete("memory_blacklist", "id=?", arrayOf(id)) }

    fun deleteMemory(id: String) {
        readableDatabase.query("memories", arrayOf("characterId", "content"), "id=?", arrayOf(id), null, null, null).use { cr ->
            if (cr.moveToFirst()) {
                val cid = cr.getString(0) ?: ""
                val content = cr.getString(1) ?: ""
                if (cid.isNotBlank() && content.isNotBlank()) {
                    writableDatabase.insertWithOnConflict("memory_blacklist", null, ContentValues().apply {
                        put("id", UUID.randomUUID().toString()); put("characterId", cid)
                        put("norm", normMemory(content)); put("content", content); put("createdAt", System.currentTimeMillis())
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
        }
        writableDatabase.delete("memories", "id=?", arrayOf(id))
    }

    fun clearMemories(charId: String) {
        getMemories(charId).forEach { m -> addBlacklist(charId, m.content) }
        writableDatabase.delete("memories", "characterId=?", arrayOf(charId))
    }

    private fun addBlacklist(charId: String, content: String) {
        writableDatabase.insertWithOnConflict("memory_blacklist", null, ContentValues().apply {
            put("id", UUID.randomUUID().toString()); put("characterId", charId)
            put("norm", normMemory(content)); put("content", content); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---------- 表情包库（全局共用） ----------
    fun getStickers(enabledOnly: Boolean = false): List<StickerItem> {
        val list = mutableListOf<StickerItem>()
        val w = if (enabledOnly) "enabled=1" else null
        readableDatabase.query("stickers", null, w, null, null, null, "tag ASC, createdAt DESC").use { cr ->
            while (cr.moveToNext()) list.add(StickerItem(cr.getString(0), cr.getString(1) ?: "", cr.getString(2) ?: "", cr.getInt(3) == 1, cr.getLong(4)))
        }
        return list.filter { File(it.path).exists() }
    }

    fun upsertSticker(s: StickerItem) {
        writableDatabase.insertWithOnConflict("stickers", null, ContentValues().apply {
            put("id", s.id); put("tag", s.tag); put("path", s.path); put("enabled", if (s.enabled) 1 else 0); put("createdAt", s.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteSticker(id: String) {
        writableDatabase.delete("stickers", "id=?", arrayOf(id))
    }

    // ---------- 世界书 ----------
    fun getWorldEntries(charId: String? = null): List<WorldEntry> {
        val list = mutableListOf<WorldEntry>()
        val (w, args) = when (charId) {
            null -> null to null
            else -> "(characterId=? OR characterId='')" to arrayOf(charId)
        }
        readableDatabase.query("world_entries", null, w, args, null, null, "priority DESC, createdAt ASC").use { cr ->
            while (cr.moveToNext()) {
                list.add(WorldEntry(
                    id = cr.getString(0), characterId = cr.getString(1) ?: "", title = cr.getString(2) ?: "",
                    keys = cr.getString(3) ?: "", content = cr.getString(4) ?: "",
                    constant = cr.getInt(5) == 1, scanDepth = cr.getInt(6), atDepth = cr.getInt(7),
                    sticky = cr.getInt(8), cooldown = cr.getInt(9), probability = cr.getInt(10),
                    enabled = cr.getInt(11) == 1, priority = cr.getInt(12), createdAt = cr.getLong(13)
                ))
            }
        }
        return list
    }

    fun upsertWorldEntry(e: WorldEntry) {
        writableDatabase.insertWithOnConflict("world_entries", null, ContentValues().apply {
            put("id", e.id); put("characterId", e.characterId); put("title", e.title); put("keys", e.keys); put("content", e.content)
            put("constant", if (e.constant) 1 else 0); put("scanDepth", e.scanDepth); put("atDepth", e.atDepth)
            put("sticky", e.sticky); put("cooldown", e.cooldown); put("probability", e.probability)
            put("enabled", if (e.enabled) 1 else 0); put("priority", e.priority); put("createdAt", e.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteWorldEntry(id: String) { writableDatabase.delete("world_entries", "id=?", arrayOf(id)) }

    // ---------- 滚动摘要版本 ----------
    private fun rowToSummary(cr: android.database.Cursor) = SummaryVersion(
        cr.getString(0), cr.getString(1), cr.getString(2) ?: "", cr.getString(3) ?: "",
        cr.getLong(4), cr.getInt(5), cr.getInt(6) == 1, cr.getLong(7)
    )

    fun getActiveSummary(charId: String): SummaryVersion? {
        readableDatabase.query("summaries", null, "characterId=? AND active=1", arrayOf(charId), null, null, "createdAt DESC LIMIT 1").use { cr ->
            return if (cr.moveToFirst()) rowToSummary(cr) else null
        }
    }

    fun insertSummaryVersion(s: SummaryVersion) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv0 = ContentValues().apply { put("active", 0) }
            db.update("summaries", cv0, "characterId=?", arrayOf(s.characterId))
            db.insertWithOnConflict("summaries", null, ContentValues().apply {
                put("id", s.id); put("characterId", s.characterId); put("content", s.content)
                put("lastMessageId", s.lastMessageId); put("lastMsgTime", s.lastMsgTime)
                put("msgCount", s.msgCount); put("active", 1); put("createdAt", s.createdAt)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun getSummaryHistory(charId: String, limit: Int = 20): List<SummaryVersion> {
        val list = mutableListOf<SummaryVersion>()
        readableDatabase.query("summaries", null, "characterId=?", arrayOf(charId), null, null, "createdAt DESC LIMIT ${limit.coerceIn(1, 200)}").use { cr ->
            while (cr.moveToNext()) list.add(rowToSummary(cr))
        }
        return list
    }

    fun setActiveSummary(charId: String, id: String) {
        val db = writableDatabase
        val cv0 = ContentValues().apply { put("active", 0) }
        db.update("summaries", cv0, "characterId=?", arrayOf(charId))
        db.update("summaries", ContentValues().apply { put("active", 1) }, "id=?", arrayOf(id))
    }

    /** 删改消息后回退摘要：摘要覆盖的最后一条消息若晚于 cutoff，则退到更早版本 */
    fun rollbackSummaryForCutoff(charId: String, cutoffTime: Long): Boolean {
        val cur = getActiveSummary(charId) ?: return false
        if (cur.lastMsgTime < cutoffTime) return false
        readableDatabase.query("summaries", arrayOf("id"), "characterId=? AND lastMsgTime<?", arrayOf(charId, cutoffTime.toString()), null, null, "lastMsgTime DESC LIMIT 1").use { cr ->
            val cv0 = ContentValues().apply { put("active", 0) }
            writableDatabase.update("summaries", cv0, "characterId=?", arrayOf(charId))
            if (cr.moveToFirst()) {
                writableDatabase.update("summaries", ContentValues().apply { put("active", 1) }, "id=?", arrayOf(cr.getString(0)))
            }
        }
        return true
    }

    // ---------- 日记 ----------
    private fun rowToDiary(cr: android.database.Cursor) = DiaryItem(
        cr.getString(0), cr.getString(1), cr.getString(2) ?: "", cr.getString(3) ?: "",
        cr.getString(4) ?: "", cr.getString(5) ?: "", cr.getInt(6), cr.getLong(7)
    )

    fun upsertDiary(d: DiaryItem) {
        val existingId = getDiary(d.characterId, d.date)?.id ?: d.id
        writableDatabase.insertWithOnConflict("diaries", null, ContentValues().apply {
            put("id", existingId); put("characterId", d.characterId); put("date", d.date)
            put("title", d.title); put("content", d.content); put("mood", d.mood)
            put("msgCount", d.msgCount); put("createdAt", d.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getDiary(charId: String, date: String): DiaryItem? {
        readableDatabase.query("diaries", null, "characterId=? AND date=?", arrayOf(charId, date), null, null, null).use { cr ->
            return if (cr.moveToFirst()) rowToDiary(cr) else null
        }
    }

    fun getDiaries(charId: String, limit: Int = 120): List<DiaryItem> {
        val list = mutableListOf<DiaryItem>()
        readableDatabase.query("diaries", null, "characterId=?", arrayOf(charId), null, null, "date DESC LIMIT ${limit.coerceIn(1, 1000)}").use { cr ->
            while (cr.moveToNext()) list.add(rowToDiary(cr))
        }
        return list
    }

    fun deleteDiary(id: String) { writableDatabase.delete("diaries", "id=?", arrayOf(id)) }

    // ---------- 本地向量缓存 ----------
    fun putVector(hash: String, charId: String, text: String, vec: FloatArray) {
        val b = ByteArray(vec.size * 4)
        val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        vec.forEach { bb.putFloat(it) }
        writableDatabase.insertWithOnConflict("vec_cache", null, ContentValues().apply {
            put("hash", hash); put("charId", charId); put("text", text); put("vec", b); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** 返回 Pair(hash to (text, vec)) 映射 */
    fun getVectorMap(charId: String): HashMap<String, Pair<String, FloatArray>> {
        val map = HashMap<String, Pair<String, FloatArray>>()
        readableDatabase.query("vec_cache", arrayOf("hash", "text", "vec"), "charId=?", arrayOf(charId), null, null, null).use { cr ->
            while (cr.moveToNext()) {
                val h = cr.getString(0) ?: continue
                val t = cr.getString(1) ?: ""
                val bytes = cr.getBlob(2) ?: continue
                if (bytes.size % 4 != 0) continue
                val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val arr = FloatArray(bytes.size / 4) { bb.getFloat() }
                map[h] = Pair(t, arr)
            }
        }
        return map
    }

    fun findRelevantMemories(charId: String, query: String, limit: Int = 6): List<MemoryItem> {
        val all = getMemories(charId).filter { it.enabled }
        val pinned = all.filter { it.pinned }.take(3)
        val restPool = all.filter { !it.pinned }
        val keys = extractKeywords(query)
        val scored = restPool.map { m ->
            m to (if (keys.isEmpty()) 0 else keys.sumOf { if (m.content.contains(it)) 2 else 0 } + if (System.currentTimeMillis() - m.createdAt < 3 * 86400000L) 1 else 0)
        }.sortedByDescending { it.second }.filter { keys.isEmpty() || it.second > 0 }.map { it.first }
        val merged = (pinned + scored).distinctBy { it.id }
        return merged.take(limit)
    }

    fun tokenTotals(charId: String? = null): Pair<Long, Long> {
        val sql = if (charId != null) "SELECT SUM(promptTokens), SUM(completionTokens) FROM messages WHERE characterId=?"
                  else "SELECT SUM(promptTokens), SUM(completionTokens) FROM messages"
        val args = if (charId != null) arrayOf(charId) else null
        readableDatabase.rawQuery(sql, args).use { cr ->
            return if (cr.moveToFirst()) Pair(cr.getLong(0), cr.getLong(1)) else Pair(0L, 0L)
        }
    }

    companion object {
        private val STOP_BIGRAMS = setOf("我们", "你们", "他们", "这个", "那个", "就是", "什么", "怎么", "因为", "所以", "但是", "如果", "觉得", "知道", "可以", "没有", "不是", "现在", "还是", "自己", "真的", "一个")
    }
}
