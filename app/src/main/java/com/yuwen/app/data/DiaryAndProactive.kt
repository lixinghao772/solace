package com.yuwen.app.data

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.yuwen.app.music.LocalMusicPlayer
import com.yuwen.app.music.MediaSyncService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object DiaryEngine {
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
    private val dowFmt = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)

    fun dateStr(ms: Long): String = dateFmt.format(Date(ms))

    fun dayBounds(date: String): Pair<Long, Long> {
        val d = dateFmt.parse(date) ?: Date()
        val c = Calendar.getInstance().apply { time = d }
        val start = c.timeInMillis
        c.add(Calendar.DAY_OF_MONTH, 1)
        return Pair(start, c.timeInMillis)
    }

    fun displayDate(date: String): String = try { dowFmt.format(dateFmt.parse(date)!!) } catch (_: Exception) { date }

    suspend fun writeDiary(db: YuwenDb, settings: AppSettings, apiKey: String, char: CharacterProfile, date: String, force: Boolean = true): Result<DiaryItem> {
        if (apiKey.isBlank()) return Result.failure(IllegalStateException("还没有填写 API Key，去「我的 → 模型接口」填免费 Key 后就能自动写"))
        val exist = db.getDiary(char.id, date)
        if (exist != null && !force) return Result.success(exist)
        val (start, end) = dayBounds(date)
        val msgs = db.getMessagesBetween(char.id, start, end).filter { it.role != "notice" && it.kind != "notice" }
        val dialog = msgs.joinToString("\n") { (if (it.role == "user") "对方" else char.name) + ": " + it.text.take(120) }.take(10000)
        val cf = CardFields.read(char)
        val prompt = buildString {
            append("请以「${char.name}」的第一人称写一篇私密的当日日记，像手机备忘录里的真人心事，不要写成给读者看的文章。\n")
            append("要求：180-320字，具体、生活化、有细节和小情绪，可以嘴硬、可以留白，不要鸡汤口号，不要提自己是 AI 或模型。必须只写今天真实发生过的互动，没聊过的事绝不编造。\n")
            if (msgs.isEmpty()) append("注意：今天对方没有和你聊天。就写你独处的一天里的小片段、隐约的惦记或一句「今天你没来找我」的淡淡心情，不要编造你们聊过天。\n")
            append("只返回一个 JSON 对象：{\"title\":\"10字内小标题\",\"mood\":\"两个字心情词\",\"content\":\"日记正文\"}\n\n")
            append("【你是谁】${char.relation.ifBlank { "" }} ${char.summary} ${char.notes} ${cf[CardFields.KEY_DESC].orEmpty()}\n")
            append("【今天日期】${displayDate(date)}\n")
            append("【今天你们的聊天记录】\n${if (dialog.isBlank()) "（今天没有聊天记录）" else dialog}")
        }
        val r = LlmClient.chat(settings, apiKey, listOf(LlmTurn("user", prompt)), useLite = settings.useLiteForChores, temperature = 0.85, maxTokens = 900, disableThinking = true)
        return r.map { lr ->
            val clean = lr.text.replace("```json", "").replace("```", "").trim()
            val s = clean.indexOf('{'); val e = clean.lastIndexOf('}')
            var title = "${displayDate(date)}"
            var mood = ""
            var content = clean
            if (s >= 0 && e > s) {
                try {
                    val o = JSONObject(clean.substring(s, e + 1))
                    title = o.optString("title").ifBlank { title }
                    mood = o.optString("mood", "")
                    content = o.optString("content").ifBlank { clean }.trim()
                } catch (_: Exception) {}
            }
            val item = DiaryItem(
                id = exist?.id ?: java.util.UUID.randomUUID().toString(), characterId = char.id,
                date = date, title = title, content = content, mood = mood, msgCount = msgs.size
            )
            db.upsertDiary(item)
            item
        }
    }

    /** App 打开时检查补漏：昨天漏写的、或今天已到定时点但还没写的 */
    suspend fun catchUpIfNeeded(ctx: Context) {
        val db = runCatching { SettingsRepo.db }.getOrNull() ?: return
        val settings = SettingsRepo.settings.value
        val apiKey = SettingsRepo.apiKey.value
        if (apiKey.isBlank()) return
        val now = Calendar.getInstance()
        val todayStr = dateStr(System.currentTimeMillis())
        val calYesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -1) }
        val yestStr = dateStr(calYesterday.timeInMillis)
        val pastCutoff = now.get(Calendar.HOUR_OF_DAY) > settings.diaryHour ||
            (now.get(Calendar.HOUR_OF_DAY) == settings.diaryHour && now.get(Calendar.MINUTE) >= settings.diaryMinute)

        val targets = linkedSetOf(yestStr) + (if (pastCutoff) listOf(todayStr) else emptyList())
        var wroteOne = false
        for (t in targets) {
            if (wroteOne) break
            for (char in db.getCharacters().filter { it.diaryEnabled }) {
                if (db.getDiary(char.id, t) != null) continue
                val (s, e) = dayBounds(t)
                val hasChat = db.getMessagesBetween(char.id, s, e).any { it.role != "notice" }
                if (!hasChat) continue // 没有对话的日子不自动硬写
                val r = writeDiary(db, settings, apiKey, char, t, force = false)
                if (r.isSuccess) {
                    wroteOne = true
                    r.getOrNull()?.let { ProactiveEngine.notify(ctx, char.name + " 写了日记", "「${it.title}」${it.content.take(32)}…", char.id, "diary") }
                }
                break
            }
        }
    }
}

object ProactiveEngine {
    private const val PREF = "yuwen_proactive_rt"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun unansweredCount(ctx: Context, charId: String): Int =
        try { JSONObject(prefs(ctx).getString(charId, "{}") ?: "{}").optInt("u", 0) } catch (_: Exception) { 0 }

    private fun setUnanswered(ctx: Context, charId: String, n: Int) {
        prefs(ctx).edit().putString(charId, JSONObject().put("u", n).toString()).apply()
    }

    fun isQuietNow(settings: AppSettings, nowMs: Long = System.currentTimeMillis()): Boolean {
        val h = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        val qs = settings.proactiveQuietStart.coerceIn(0, 23)
        val qe = settings.proactiveQuietEnd.coerceIn(0, 23)
        if (qs == qe) return false
        return if (qs < qe) h in qs until qe else (h >= qs || h < qe)
    }

    private fun computeNextDelayMs(settings: AppSettings): Long {
        val minM = settings.proactiveMinMin.coerceIn(10, 720).toLong()
        val maxM = settings.proactiveMaxMin.coerceIn(minM.toInt(), 1440).toLong()
        var trigger = System.currentTimeMillis() + (minM + (0..(maxM - minM).toInt().coerceAtLeast(0)).random()) * 60000L
        while (isQuietNow(settings, trigger)) trigger += 10 * 60000L
        return trigger
    }

    fun scheduleNextProactive(ctx: Context, reset: Boolean = false) {
        val settings = SettingsRepo.settings.value
        val sp = prefs(ctx)
        val anyEnabled = SettingsRepo.db.getCharacters().any { it.proactiveEnabled }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ctx, CompanionAlarmReceiver::class.java).setAction(ACTION_PROACTIVE)
        val pi = PendingIntent.getBroadcast(ctx, 2001, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (!anyEnabled) { am.cancel(pi); return }
        val cur = sp.getLong("next_at", 0L)
        val target = if (!reset && cur > System.currentTimeMillis() + 5 * 60000L) cur else computeNextDelayMs(settings)
        sp.edit().putLong("next_at", target).apply()
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target, pi)
    }

    fun scheduleDailyDiary(ctx: Context) {
        val s = SettingsRepo.settings.value
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, s.diaryHour.coerceIn(0, 23))
            set(Calendar.MINUTE, s.diaryMinute.coerceIn(0, 59))
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 60000L) add(Calendar.DAY_OF_MONTH, 1)
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ctx, CompanionAlarmReceiver::class.java).setAction(ACTION_DIARY)
        val pi = PendingIntent.getBroadcast(ctx, 2002, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
    }

    fun onUserActive(ctx: Context) {
        SettingsRepo.db.getCharacters().forEach { setUnanswered(ctx, it.id, 0) }
        scheduleNextProactive(ctx, reset = true)
    }

    fun musicContextNote(): String {
        val ms = MediaSyncService.current.value
        if (ms != null && ms.isPlaying && ms.title.isNotBlank()) return "你那边音乐软件正在播放《${ms.title}》${if (ms.artist.isNotBlank()) " - ${ms.artist}" else ""}"
        val ls = LocalMusicPlayer.state.value
        if (ls.isPlaying && ls.index in ls.tracks.indices) {
            val t = ls.tracks[ls.index]
            return "你那边正在用内置播放器播放《${t.title}》"
        }
        return ""
    }

    suspend fun runProactiveOnce(ctx: Context, testCharId: String? = null): String = withContext(Dispatchers.IO) {
        val db = SettingsRepo.db
        val settings = SettingsRepo.settings.value
        val apiKey = SettingsRepo.apiKey.value
        scheduleNextProactive(ctx)
        if (apiKey.isBlank()) return@withContext "未填 API Key，跳过"
        if (testCharId == null && isQuietNow(settings)) return@withContext "当前处于免打扰时段，跳过"

        val candidates = db.getCharacters().filter { c ->
            if (testCharId != null) c.id == testCharId else c.proactiveEnabled
        }
        val pool = candidates.filter { c ->
            val msgs = db.getRecentMessages(c.id, 40).filter { it.role != "notice" && it.kind != "notice" }
            val lastUser = msgs.lastOrNull { it.role == "user" }?.createdAt ?: (c.createdAt - 3600000L)
            val lastAssistantAfterUser = msgs.lastOrNull { it.role == "assistant" && it.createdAt > lastUser }?.createdAt ?: 0L
            val u = unansweredCount(ctx, c.id)
            val now = System.currentTimeMillis()
            (u < settings.proactiveMaxUnanswered || testCharId != null) &&
                (testCharId != null || (now - lastUser >= 15 * 60000L &&
                    (lastAssistantAfterUser == 0L || now - lastAssistantAfterUser >= 45 * 60000L)))
        }
        val char = pool.randomOrNull() ?: return@withContext "没有满足间隔/未回复上限条件的角色"
        val unanswered = unansweredCount(ctx, char.id)
        val now = Date()
        val timeDesc = SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(now)
        val lastUser = db.getRecentMessages(char.id, 40).lastOrNull { it.role == "user" }?.createdAt ?: 0L
        val hoursSince = if (lastUser > 0) "%.1f".format((System.currentTimeMillis() - lastUser) / 3600000.0) else "很久"

        val historyTurns = db.getRecentMessages(char.id, 10).filter { it.role != "notice" && it.kind != "notice" && it.text.isNotBlank() }
            .map { LlmTurn(if (it.role == "user") "user" else "assistant", it.text) }

        val sys = buildString {
            append("你是「${char.name}」${if (char.relation.isNotBlank()) "（与用户关系：${char.relation}）" else ""}。你现在要决定是否主动给 TA 发一条微信消息。\n")
            append("语气设定：${char.summary} ${char.notes} ${cfDesc(char)}\n")
            if (char.catchphrases.isNotEmpty()) append("口头禅参考：${char.catchphrases.take(5).joinToString("、")}\n")
            append("现在是 $timeDesc，距离对方上次找你说话约 $hoursSince 小时。${if (unanswered > 0) "你已主动发过话但对方有 $unanswered 次没回，这次要明显收敛、别质问为什么不理你。" else ""}\n")
            val music = musicContextNote()
            if (music.isNotBlank()) append("生活背景参考（自然融入，严禁说「根据数据/监听显示」）：$music\n")
            append("规则：可以分享一件日常小事、想起对方的某个细节、轻轻问候或跟进之前没聊完的话头。像真人微信一样短，1～2 句口语短句，不要小作文、不要客服味、不要解释你在主动发消息。\n")
            append("如果现在没话找话或很突兀，就只回复 [PASS] 选择不开口。否则直接输出你要发的话（不要用 JSON、不要加引号）。")
        }
        val turns = listOf(LlmTurn("system", sys)) + historyTurns + listOf(LlmTurn("user", "（系统旁注：现在到了考虑主动开口的时刻，请决定回复内容或 [PASS]。不要把它当成用户说的话。）"))
        // 把 system 旁注以 system 角色放末尾更明确，避免伪装 user
        val cleanTurns = listOf(LlmTurn("system", sys)) + historyTurns + listOf(LlmTurn("system", "系统旁注：现在是你考虑主动发消息的时刻。按 system 里的规则直接输出短消息文本，或只输出 [PASS]。"))

        val r = LlmClient.chat(settings, apiKey, cleanTurns, useLite = settings.useLiteForChores, temperature = 0.9, maxTokens = 300, disableThinking = true)
        r.fold({ lr ->
            val text = TextSanitizer.cleanDisplay(lr.text, true).trim().removeSurrounding("\"").removeSurrounding("「", "」")
            if (text.uppercase().contains("[PASS]") || text.uppercase() == "PASS" || text.isBlank()) {
                "TA 选择 [PASS] 暂不打扰"
            } else {
                val bubbles = BubbleSplitter.split(text, true, 34).take(2)
                var ts = System.currentTimeMillis()
                bubbles.forEach { b ->
                    db.insertMessage(ChatMessage(java.util.UUID.randomUUID().toString(), char.id, "assistant", "text", b, createdAt = ts++))
                }
                setUnanswered(ctx, char.id, unanswered + 1)
                notify(ctx, char.name, bubbles.first().take(42), char.id, "chat")
                "已主动发出 ${bubbles.size} 条消息"
            }
        }, { e -> "生成失败：${e.message}" })
    }

    private fun cfDesc(char: CharacterProfile): String = CardFields.read(char)[CardFields.KEY_DESC].orEmpty().take(300)

    internal fun notify(ctx: Context, title: String, text: String, charId: String, route: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel("companion_life", "TA 的消息与日记", NotificationManager.IMPORTANCE_DEFAULT)
            nm.createNotificationChannel(channel)
            val intent = Intent(ctx, Class.forName("com.yuwen.app.MainActivity")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("char_id", charId)
                putExtra("open_route", route)
            }
            val pi = PendingIntent.getActivity(ctx, (charId.hashCode() and 0xffff), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notif = NotificationCompat.Builder(ctx, "companion_life")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true).setContentIntent(pi).build()
            NotificationManagerCompat.from(ctx).notify((System.currentTimeMillis() % 100000).toInt(), notif)
        } catch (_: Exception) {}
    }

    const val ACTION_PROACTIVE = "com.yuwen.app.action.PROACTIVE_ALARM"
    const val ACTION_DIARY = "com.yuwen.app.action.DIARY_ALARM"
}

class CompanionAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        SettingsRepo.init(ctx)
        val action = intent.action ?: return
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    when (action) {
                        ProactiveEngine.ACTION_PROACTIVE -> ProactiveEngine.runProactiveOnce(ctx)
                        ProactiveEngine.ACTION_DIARY -> {
                            DiaryEngine.catchUpIfNeeded(ctx)
                            ProactiveEngine.scheduleDailyDiary(ctx)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }.start()
    }
}
