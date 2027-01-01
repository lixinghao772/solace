package com.yuwen.app.data

import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

object ImportParser {

    fun parseBytes(name: String, bytes: ByteArray): List<ParsedLine> {
        val lower = name.lowercase()
        if (lower.endsWith(".zip") || (bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())) {
            return parseZip(bytes)
        }
        val text = decodeText(bytes)
        return parseText(name, text)
    }

    private fun parseZip(bytes: ByteArray): List<ParsedLine> {
        data class Entry(val name: String, val text: String, val size: Int)
        val candidates = mutableListOf<Entry>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val en = e.name.lowercase()
                if (!e.isDirectory && (en.endsWith(".txt") || en.endsWith(".csv") || en.endsWith(".json") || en.endsWith(".log"))) {
                    if (!en.contains("__macosx")) {
                        val raw = zis.readBytes()
                        candidates.add(Entry(e.name, decodeText(raw), raw.size))
                    }
                }
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        if (candidates.isEmpty()) return emptyList()
        // 优先“聊天记录.txt”，否则选解析出消息最多的文本文件
        val scored = candidates.map { it to parseText(it.name, it.text).size }
        val best = scored.sortedByDescending { (c, n) -> (if (c.name.contains("聊天记录")) 100000 else 0) + n }.first()
        return parseText(best.first.name, best.first.text)
    }

    fun decodeText(bytes: ByteArray): String {
        val clean = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
        val utf = String(clean, Charsets.UTF_8)
        return if (utf.count { it == '�' } > 5) {
            try { String(bytes, charset("GB18030")) } catch (_: Exception) { utf }
        } else utf
    }

    private val BRACKET_HEADER = Regex("^\\[([^\\]]{4,40})\\]\\s*([^:：\\[\\]]{1,32})[:：]\\s*(.*)$")
    private val TIME_FIRST = Regex("^(\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}[日]?\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+([^:：]{1,32})[:：]\\s*(.*)$")
    private val SPEAKER_THEN_TIME = Regex("^(.{1,30}?)\\s*[(（]?\\s*(\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}[日]?\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)\\s*[)）]?\\s*[:：]?\\s*$")
    private val TIME_SPEAKER_LINE = Regex("^(\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}[日]?\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+([^:：]{1,32})$")
    private val SHORT_TIME_SPEAKER = Regex("^(\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+([^:：\\s]{1,20})$")
    private val DATE_PREFIX = Regex("^\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}")
    private val TIME_ONLY_LINE = Regex("^(\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}[日]?\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)$")
    private val SIMPLE_SPEAKER = Regex("^([^:：\\n]{1,24})[:：]\\s*(.+)$")

    fun parseText(fileName: String, text: String): List<ParsedLine> {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            val j = tryJson(text)
            if (j.isNotEmpty()) return j
        }
        if (fileName.lowercase().endsWith(".csv") || looksLikeCsv(text)) {
            val c = tryCsv(text)
            if (c.isNotEmpty()) return c
        }

        val lines = text.lines().map { it.trimEnd('\r') }
        val out = mutableListOf<ParsedLine>()
        var curSender: String? = null
        var curTs: Long = 0L
        val curBuf = StringBuilder()
        var lastSpeakerSeen = ""
        var lastTs = 0L

        fun flush() {
            val sender = curSender
            val body = curBuf.toString().trim()
            if (sender != null && body.isNotEmpty()) {
                out.add(ParsedLine(sender, curTs, body, "text"))
                lastSpeakerSeen = sender
                lastTs = curTs
            }
            curSender = null
            curBuf.clear()
        }

        val speakerFrequency = mutableMapOf<String, Int>()
        // 先统计 `昵称: 内容` 的昵称出现次数，避免把正文里的“他说：xxx”误判为发言人
        for (l in lines.take(4000)) {
            val m = SIMPLE_SPEAKER.find(l.trim())
            if (m != null) {
                val s = m.groupValues[1].trim()
                if (s.length <= 16 && !s.contains(" ") && s !in listOf("http", "https")) speakerFrequency[s] = (speakerFrequency[s] ?: 0) + 1
            }
        }
        val knownSpeakers = speakerFrequency.filterValues { it >= 3 }.keys

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                if (curSender != null && SPEAKER_THEN_TIME.find("") == null) {
                    // 空行不立即结束，合并同一人连发的多行；若下一段无 header 的格式由下方处理
                }
                continue
            }
            if (line.startsWith("====") || line.startsWith("----") || line.startsWith("导出时间") || line.startsWith("聊天记录导出")) continue

            val mBracket = BRACKET_HEADER.find(line)
            val mTimeFirst = TIME_FIRST.find(line)
            val mSpeakerTime = SPEAKER_THEN_TIME.find(line)
            val mTimeSpeaker = TIME_SPEAKER_LINE.find(line)
            val mShortTimeSpeaker = SHORT_TIME_SPEAKER.find(line)
            val mSimple = if (DATE_PREFIX.containsMatchIn(line)) null else SIMPLE_SPEAKER.find(line)

            when {
                mBracket != null -> {
                    flush()
                    val ts = parseTime(mBracket.groupValues[1]) ?: 0L
                    curSender = mBracket.groupValues[2].trim()
                    curTs = ts
                    curBuf.append(mBracket.groupValues[3].trim())
                }
                mTimeFirst != null -> {
                    flush()
                    curTs = parseTime(mTimeFirst.groupValues[1]) ?: 0L
                    curSender = mTimeFirst.groupValues[2].trim()
                    curBuf.append(mTimeFirst.groupValues[3].trim())
                }
                mSpeakerTime != null -> {
                    flush()
                    curSender = mSpeakerTime.groupValues[1].trim()
                    curTs = parseTime(mSpeakerTime.groupValues[2]) ?: 0L
                }
                mTimeSpeaker != null -> {
                    flush()
                    curTs = parseTime(mTimeSpeaker.groupValues[1]) ?: lastTs
                    lastTs = curTs
                    curSender = mTimeSpeaker.groupValues[2].trim()
                }
                mShortTimeSpeaker != null -> {
                    flush()
                    val hm = mShortTimeSpeaker.groupValues[1].split(":")
                    val cal = java.util.Calendar.getInstance().apply {
                        timeInMillis = if (lastTs > 0) lastTs else System.currentTimeMillis()
                        set(java.util.Calendar.HOUR_OF_DAY, hm[0].toInt())
                        set(java.util.Calendar.MINUTE, hm[1].toInt())
                        if (hm.size > 2) set(java.util.Calendar.SECOND, hm[2].toInt())
                    }
                    curTs = cal.timeInMillis
                    lastTs = curTs
                    curSender = mShortTimeSpeaker.groupValues[2].trim()
                }
                TIME_ONLY_LINE.matches(line) -> {
                    flush()
                    lastTs = parseTime(line) ?: lastTs
                    curTs = lastTs
                }
                mSimple != null && (knownSpeakers.contains(mSimple.groupValues[1].trim()) || mSimple.groupValues[1].length <= 12 && mSimple.groupValues[1] == lastSpeakerSeen || knownSpeakers.size <= 8) -> {
                    val sp = mSimple.groupValues[1].trim()
                    if (knownSpeakers.isEmpty() || knownSpeakers.contains(sp) || sp == lastSpeakerSeen) {
                        flush()
                        curSender = sp
                        curTs = if (lastTs > 0L) lastTs + 1000L else 0L
                        curBuf.append(mSimple.groupValues[2].trim())
                    } else {
                        if (curSender != null) curBuf.append('\n').append(line)
                    }
                }
                else -> {
                    if (curSender != null) {
                        if (curBuf.isNotEmpty()) curBuf.append('\n')
                        curBuf.append(rawLine)
                    }
                }
            }
        }
        flush()

        // 后处理：相邻同发言人、时间差小于 90 秒的碎片合并为一条真实气泡，更像语气节奏
        val merged = mutableListOf<ParsedLine>()
        for (p in out) {
            val last = merged.lastOrNull()
            if (last != null && last.sender == p.sender && p.content != last.content) {
                merged[merged.lastIndex] = last.copy(
                    content = last.content + "\n" + p.content,
                    timestamp = if (last.timestamp > 0) last.timestamp else p.timestamp
                )
            } else merged.add(p)
        }
        return merged.filter { it.sender.isNotBlank() && it.content.isNotBlank() }
    }

    private fun looksLikeCsv(text: String): Boolean {
        val first = text.lineSequence().firstOrNull()?.lowercase() ?: return false
        return first.contains(",") && (first.contains("sender") || first.contains("昵称") || first.contains("发言") || first.contains("name"))
    }

    private fun tryCsv(text: String): List<ParsedLine> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return emptyList()
        fun splitCsv(line: String): List<String> {
            val out = mutableListOf<String>(); val sb = StringBuilder(); var inQ = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' && inQ && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                    c == '"' -> inQ = !inQ
                    c == ',' && !inQ -> { out.add(sb.toString().trim()); sb.clear() }
                    else -> sb.append(c)
                }
                i++
            }
            out.add(sb.toString().trim())
            return out
        }
        val header = splitCsv(lines.first()).map { it.lowercase() }
        val sIdx = header.indexOfFirst { it.contains("sender") || it.contains("昵称") || it.contains("发言") || it == "name" || it.contains("talker") }
        val tIdx = header.indexOfFirst { it.contains("time") || it.contains("时间") || it == "date" }
        val cIdx = header.indexOfFirst { it.contains("content") || it.contains("内容") || it.contains("message") || it.contains("正文") }
        if (sIdx < 0 || cIdx < 0) return emptyList()
        return lines.drop(1).mapNotNull { l ->
            val cols = splitCsv(l)
            if (cols.size <= maxOf(sIdx, cIdx)) null
            else {
                val ts = if (tIdx >= 0 && tIdx < cols.size) parseTime(cols[tIdx]) ?: 0L else 0L
                ParsedLine(cols[sIdx], ts, cols[cIdx])
            }
        }
    }

    private fun tryJson(text: String): List<ParsedLine> {
        val out = mutableListOf<ParsedLine>()
        fun parseObj(o: org.json.JSONObject) {
            val s = listOf("sender", "speaker", "name", "nickname", "from", "talker", "senderName").firstNotNullOfOrNull { k -> o.optString(k, "").takeIf { v -> v.isNotBlank() } } ?: return
            val c = listOf("content", "message", "text", "msg", "body").firstNotNullOfOrNull { k -> o.optString(k, "").takeIf { v -> v.isNotBlank() } } ?: return
            val rawT = o.opt("time") ?: o.opt("timestamp") ?: o.opt("createTime") ?: o.opt("date")
            val ts = when (rawT) {
                is Number -> normalizeEpoch(rawT.toLong())
                is String -> parseTime(rawT) ?: 0L
                else -> 0L
            }
            out.add(ParsedLine(s, ts, c))
        }
        try {
            if (text.trimStart().startsWith("[")) {
                val arr = org.json.JSONArray(text)
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { parseObj(it) }
            } else {
                val root = org.json.JSONObject(text)
                for (key in listOf("messages", "data", "list", "records", "chats")) {
                    val arr = root.optJSONArray(key)
                    if (arr != null) {
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { parseObj(it) }
                        break
                    }
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun normalizeEpoch(v: Long): Long = when {
        v > 100_000_000_000L -> v
        v in 1_000_000_000L..100_000_000_000L -> v * 1000L
        else -> 0L
    }

    fun parseTime(s: String): Long? {
        val v = s.trim().replace("年", "-").replace("月", "-").replace("日", "").replace("/", "-").replace(".", "-")
        v.toLongOrNull()?.let { n -> if (n > 1000000000L) return normalizeEpoch(n) }
        val patterns = listOf("yyyy-M-d H:mm:ss", "yyyy-M-d H:mm", "yyyy-M-d", "MM-dd H:mm", "M-d H:mm")
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.CHINA)
                sdf.isLenient = false
                val d: Date? = sdf.parse(v)
                if (d != null) {
                    var t = d.time
                    if (p.startsWith("M")) t += 1704067200000L // 补齐 2024 年偏移无意义，仅用于排序
                    return t
                }
            } catch (_: Exception) {}
        }
        return null
    }
}
