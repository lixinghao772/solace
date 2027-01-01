package com.yuwen.app.reply

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.app.RemoteInput
import com.yuwen.app.R
import com.yuwen.app.data.LlmClient
import com.yuwen.app.data.LlmTurn
import com.yuwen.app.data.TextSanitizer
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object ReplyBotEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastHashTime = ConcurrentHashMap<String, Long>()
    private val senderLastReply = ConcurrentHashMap<String, Long>()
    private val hourlyBuckets = ConcurrentHashMap<String, MutableList<Long>>()
    private val histories = LinkedHashMap<String, ArrayDeque<Pair<String, String>>>()

    class PendingReply(
        val token: String,
        val pkg: String,
        val appLabel: String,
        val sender: String,
        val reply: String,
        val action: Notification.Action?,
        val contentIntent: PendingIntent?,
        val isSelfTest: Boolean = false
    )

    val pendingReplies = ConcurrentHashMap<String, PendingReply>()

    private val NON_PRIVATE_KEYWORDS = listOf(
        "赞了你", "点赞了", "关注了", "关注你", "评论了", "回复了你的评论", "直播间", "正在直播", "开播",
        "热门视频", "你可能感兴趣", "新作品", "系统通知", "活动通知", "官方通知", "@了你一下"
    )

    private fun namesList(s: String): List<String> =
        s.split(Regex("[,，、;；\\n\\s]+")).map { it.trim() }.filter { it.isNotBlank() }

    fun appLabelOf(ctx: Context, pkg: String): String {
        return runCatching {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    /** 监听服务入口：解析私信、去重、交给异步管线处理。 */
    fun onNotificationPosted(ctx: Context, sbn: android.service.notification.StatusBarNotification) {
        ReplyBotStore.init(ctx)
        val cfg = ReplyBotStore.state.value
        val pkg = sbn.packageName
        if (!cfg.running || pkg == ctx.packageName || !cfg.packages.contains(pkg)) {
            android.util.Log.i("ReplyBot", "skip early running=" + cfg.running + " pkg=" + pkg + " inPkgs=" + cfg.packages.contains(pkg))
            return
        }
        val n = sbn.notification
        if (sbn.isOngoing || (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (n.category in listOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS, Notification.CATEGORY_ALARM)) return

        val extras = n.extras
        val convTitle = extras.getCharSequence("android.conversationTitle")?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val isGroup = !convTitle.isNullOrBlank()

        var sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        var msgTime = n.`when`

        runCatching {
            val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
            val selfName = style?.user?.name?.toString() ?: extras.getString("android.selfDisplayName")
            val msgs = style?.messages.orEmpty()
            if (msgs.isNotEmpty()) {
                val m = msgs.last()
                val mSender = (m.person?.name ?: m.sender)?.toString()?.trim()
                // 自己刚发出的消息回流通知：不回
                if (selfName != null && mSender == selfName) return
                if (m.text != null) {
                    text = m.text.toString().trim()
                    if (!mSender.isNullOrBlank()) sender = mSender
                }
                if (m.timestamp > 0) msgTime = m.timestamp
            }
        }

        if (text.isBlank()) return
        // 同一通知刷新（如进度更新）不重复回
        val dedupKey = "$pkg|$sender|$text"
        val now = System.currentTimeMillis()
        val prev = lastHashTime[dedupKey] ?: 0L
        if (now - prev < 60_000L) return
        lastHashTime[dedupKey] = now

        // 通知里携带的历史消息（超过 5 分钟前）不追认
        if (msgTime > 0 && now - msgTime > 5 * 60_000L) return

        val appLabel = appLabelOf(ctx, pkg)
        val convKey = "$pkg|${if (isGroup) convTitle else sender}"
        val action = ReplyBotStore.findRemoteReplyAction(n)

        scope.launch {
            processIncoming(
                ctx = ctx, pkg = pkg, appLabel = appLabel, sender = sender, text = text,
                isGroup = isGroup, conversationKey = convKey, remoteAction = action,
                contentIntent = n.contentIntent, testMode = false
            )
        }
    }

    suspend fun processIncoming(
        ctx: Context,
        pkg: String,
        appLabel: String,
        sender: String,
        text: String,
        isGroup: Boolean,
        conversationKey: String,
        remoteAction: Notification.Action?,
        contentIntent: PendingIntent?,
        testMode: Boolean
    ): String {
        ReplyBotStore.init(ctx)
        val cfg = ReplyBotStore.state.value
        val now = System.currentTimeMillis()

        fun skip(reason: String, doLog: Boolean = true): String {
            android.util.Log.i("ReplyBot", "skip reason=" + reason + " sender=" + sender + " doLog=" + doLog)
            if (doLog) ReplyBotStore.addLog(ReplyLog(now, now, appLabel, sender, text.take(60), "", reason, ok = false))
            return reason
        }

        if (!testMode) {
            if (!cfg.running) return "未运行"
            if (!cfg.packages.contains(pkg)) return "未勾选应用"
            if (isGroup && !cfg.replyGroups) return skip("已跳过群消息", doLog = false)
            if (cfg.onlyPrivateMsg && NON_PRIVATE_KEYWORDS.any { text.contains(it) }) return skip("已过滤非私信提醒", doLog = false)
            val blockNames = namesList(cfg.blacklist)
            if (blockNames.any { sender.contains(it) }) return skip("命中黑名单", doLog = false)
            if (cfg.onlyWhitelist) {
                val allow = namesList(cfg.whitelist)
                if (allow.isEmpty()) return skip("白名单为空：先填对方昵称或关掉「仅白名单」")
                if (allow.none { sender.contains(it) || it.contains(sender) }) return skip("不在白名单", doLog = false)
            }
            if (cfg.quietEnabled) {
                val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                val inQuiet = if (cfg.quietStart > cfg.quietEnd) h >= cfg.quietStart || h < cfg.quietEnd else h in cfg.quietStart until cfg.quietEnd
                if (inQuiet) return skip("免打扰时段（${cfg.quietStart}:00-${cfg.quietEnd}:00）", doLog = false)
            }
            val lastR = senderLastReply["$pkg|$sender"] ?: 0L
            if (now - lastR < cfg.cooldownSec * 1000L) return skip("冷却中（同一人 ${cfg.cooldownSec} 秒内只回一次）", doLog = false)
            val bucket = hourlyBuckets.getOrPut("$pkg|$sender") { mutableListOf() }
            synchronized(bucket) {
                bucket.removeAll { now - it > 3_600_000L }
                if (bucket.size >= cfg.maxPerHour) return skip("已达每小时上限 ${cfg.maxPerHour} 条", doLog = false)
            }
        }

        if (SettingsRepo.apiKey.value.isBlank()) {
            return skip("未填 API Key：去「模型接口」填 Key 并测通")
        }

        // 生成回复
        val persona = buildPersonaPrompt(cfg.charId, cfg.personaHint)
        val histSnap: List<Pair<String, String>> = synchronized(histories) {
            histories[conversationKey]?.toList() ?: emptyList()
        }
        val histText = histSnap.takeLast(6).joinToString("\n") { "对方：${it.first}\n你：${it.second}" }
        val userPrompt = buildString {
            if (histText.isNotBlank()) append(histText).append("\n")
            append("对方（").append(sender).append("）刚发来：").append(text).append("\n\n只输出你回给对方的一句话：")
        }
        val r = LlmClient.chat(
            SettingsRepo.settings.value, SettingsRepo.apiKey.value,
            listOf(LlmTurn("system", persona), LlmTurn("user", userPrompt)),
            useLite = false, temperature = 0.85, maxTokens = 220, disableThinking = true
        )
        val rawReply = r.getOrElse { e ->
            return skip("AI 生成失败：${e.message?.take(80)}")
        }.text
        val reply = cleanReplyText(rawReply)
        if (reply.isBlank()) return skip("模型返回为空，已跳过")

        val newHist = synchronized(histories) {
            val q = histories.getOrPut(conversationKey) { ArrayDeque() }
            q.addLast(text to reply)
            while (q.size > 8) q.removeFirst()
            q.toList()
        }
        @Suppress("UNUSED_VARIABLE") val keepAlive = newHist

        if (testMode) {
            ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), appLabel, sender, text, reply, "自测生成成功（未发往外站）", ok = true))
            return "自测成功：$reply"
        }

        senderLastReply["$pkg|$sender"] = now
        hourlyBuckets.getOrPut("$pkg|$sender") { mutableListOf() }.let { b -> synchronized(b) { b.add(System.currentTimeMillis()) } }

        // 模式 1：先推草稿，用户点一下就发
        if (!cfg.autoSend) {
            val token = UUID.randomUUID().toString()
            pendingReplies[token] = PendingReply(token, pkg, appLabel, sender, reply, remoteAction, contentIntent)
            postDraftNotification(ctx, token, appLabel, sender, text, reply, hasDirect = remoteAction != null)
            ReplyBotStore.incDraft()
            ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), appLabel, sender, text, reply, "已推送到通知栏，点「发送」即发出", ok = true))
            return "已生成草稿并推送通知"
        }

        // 模式 2A：全自动 + 通知自带 RemoteInput 后台直发（无需亮屏、无需打开 App）
        if (remoteAction != null && sendRemoteInput(ctx, remoteAction, reply)) {
            ReplyBotStore.incSent()
            ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), appLabel, sender, text, reply, "已自动回复 · 后台直发（未打开应用）", ok = true))
            return "已后台直发：$reply"
        }

        // 模式 2B：通知不支持直回 → 无障碍兜底自动拉起会话、填字、点发送
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked) {
            val token = UUID.randomUUID().toString()
            pendingReplies[token] = PendingReply(token, pkg, appLabel, sender, reply, remoteAction, contentIntent)
            postDraftNotification(ctx, token, appLabel, sender, text, reply, hasDirect = false)
            ReplyBotStore.incDraft()
            return skip("手机锁屏中：已转为通知草稿，解锁后点一下发")
        }
        if (ReplyAccessibilityService.isRunning()) {
            val msg = ReplyAccessibilityService.enqueue(ctx, pkg, appLabel, sender, text, reply, remoteAction, contentIntent)
            if (msg.startsWith("已拉起")) return msg
        }
        // 都没通：保底推草稿，绝不丢消息
        val token = UUID.randomUUID().toString()
        pendingReplies[token] = PendingReply(token, pkg, appLabel, sender, reply, remoteAction, contentIntent)
        postDraftNotification(ctx, token, appLabel, sender, text, reply, hasDirect = false)
        ReplyBotStore.incDraft()
        ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), appLabel, sender, text, reply, "该通知不支持后台直回；开启无障碍后可全自动点发（已保底推草稿）", ok = true))
        return "已保底推送草稿"
    }

    fun cleanReplyText(raw: String): String {
        var t = TextSanitizer.extractThink(raw).second.trim()
        t = t.replace(Regex("""\*[^*\n]{0,80}\*"""), " ")
        t = t.replace(Regex("[（(][^（）()\n]{1,28}[)）]"), " ")
        t = t.lines().firstOrNull { it.isNotBlank() }?.trim() ?: t.trim()
        t = t.trim('"', '\'', '“', '”', '「', '」')
        t = t.replace(Regex("^(回复|答复)\\s*[:：]\\s*"), "")
        t = t.replace(Regex("\\s{2,}"), " ").trim()
        if (t.length > 90) t = t.take(88) + "…"
        return t
    }

    private fun buildPersonaPrompt(charId: String, extra: String): String {
        val chars = SettingsRepo.characters.value
        val c = chars.firstOrNull { it.id == charId } ?: chars.firstOrNull()
        val sb = StringBuilder()
        sb.append("你正在手机后台替用户回复私信。请完全用自然口语、像真人发微信那样说话，简短（8~36字），")
        sb.append("禁止排比句、禁止书面语、禁止括号动作或旁白、禁止解释你是AI、只输出回复本身。\n")
        if (c != null) {
            sb.append("你的身份是「${c.name}」")
            if (c.relation.isNotBlank()) sb.append("（${c.relation}）")
            sb.append("。")
            if (c.notes.isNotBlank()) sb.append("性格与设定参考：${c.notes.take(260)}。")
            if (c.summary.isNotBlank()) sb.append("近况背景：${c.summary.take(160)}。")
            if (c.catchphrases.isNotEmpty()) sb.append("口头禅：${c.catchphrases.take(5).joinToString("、")}。")
        }
        if (extra.isNotBlank()) sb.append("补充要求：").append(extra.take(200)).append("。")
        return sb.toString()
    }

    fun sendRemoteInput(ctx: Context, action: Notification.Action, reply: String): Boolean {
        return try {
            val inputs = action.remoteInputs ?: return false
            val target = inputs.firstOrNull { it.allowFreeFormInput && !it.isDataOnly } ?: inputs.firstOrNull() ?: return false
            val results = Bundle().apply { putCharSequence(target.resultKey, reply) }
            val fill = Intent()
            RemoteInput.addResultsToIntent(inputs, fill, results)
            action.actionIntent.send(ctx, 0, fill)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun postDraftNotification(ctx: Context, token: String, appLabel: String, sender: String, incoming: String, reply: String, hasDirect: Boolean) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(DRAFT_CHANNEL, "自动回复草稿确认", NotificationManager.IMPORTANCE_HIGH))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val sendPi = PendingIntent.getBroadcast(ctx, ("s$token").hashCode(), Intent(ctx, ReplyActionReceiver::class.java).setAction(ReplyActionReceiver.ACTION_SEND).putExtra("token", token), flags)
        val copyPi = PendingIntent.getBroadcast(ctx, ("c$token").hashCode(), Intent(ctx, ReplyActionReceiver::class.java).setAction(ReplyActionReceiver.ACTION_COPY).putExtra("token", token), flags)
        val n = Notification.Builder(ctx, DRAFT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("[$appLabel] $sender 来信 · 点「发送」即回")
            .setContentText(reply)
            .setStyle(Notification.BigTextStyle().bigText("对方：$incoming\n\n建议回复：$reply"))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(Notification.Action.Builder(null, "发送", sendPi).build())
            .addAction(Notification.Action.Builder(null, "复制", copyPi).build())
            .build()
        nm.notify(token.hashCode(), n)
    }

    fun executePending(ctx: Context, token: String, dismissNotif: Boolean = true): String {
        val p = pendingReplies.remove(token) ?: return "这条草稿已过期（后台回收后需重新生成）"
        if (dismissNotif) {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(token.hashCode())
        }
        if (p.isSelfTest) {
            ReplyBotStore.selfTestResult.value = "③ ✓ 草稿推送与通知按钮回调链路验证通过！"
            return "自测按钮回调成功"
        }
        if (p.action != null && sendRemoteInput(ctx, p.action, p.reply)) {
            ReplyBotStore.incSent()
            ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), p.appLabel, p.sender, "", p.reply, "已手动点发 · 后台直发成功", ok = true))
            return "已通过后台直发发出：${p.reply}"
        }
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked && ReplyAccessibilityService.isRunning()) {
            return ReplyAccessibilityService.enqueue(ctx, p.pkg, p.appLabel, p.sender, "", p.reply, null, p.contentIntent)
        }
        // 最后兜底：复制到剪贴板并拉起会话
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("yuwen_reply", p.reply))
        try { p.contentIntent?.send() } catch (_: Exception) {}
        return "通知不支持直回且无障碍未开：已复制回复并打开会话，粘贴发送即可"
    }

    /** 真机自测：发一条带真实 RemoteInput 的通知，从系统通知列表取回 Action，再跨进程回写中文验证。 */
    fun runRemoteInputSelfTest(ctx: Context) {
        scope.launch {
            ReplyBotStore.selfTestResult.value = "② 正在发送测试通知并回写中文…"
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(SELFTEST_CHANNEL, "回复链路自测", NotificationManager.IMPORTANCE_LOW))
                val expected = "自测回执OK_" + System.currentTimeMillis().toString().takeLast(6)
                ReplyBotStore.expectedSelfTestText = expected
                ReplyBotStore.selfTestResult.value = ""

                val ri = android.app.RemoteInput.Builder("selftest_key").setLabel("回复").build()
                val pi = PendingIntent.getBroadcast(
                    ctx, 8801,
                    Intent(ctx, ReplyActionReceiver::class.java).setAction(ReplyActionReceiver.ACTION_SELF_TEST_ACK),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val testN = Notification.Builder(ctx, SELFTEST_CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_email)
                    .setContentTitle("solace直回通道自测")
                    .setContentText("请勿手动回复，App 正在自动回写")
                    .addAction(Notification.Action.Builder(null, "回复", pi).addRemoteInput(ri).build())
                    .build()
                nm.notify(8801, testN)
                delay(450)

                val live = nm.activeNotifications.firstOrNull { it.id == 8801 && it.packageName == ctx.packageName }
                val sysAction = live?.notification?.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
                if (sysAction == null) {
                    ReplyBotStore.selfTestResult.value = "② 自测失败：未能在系统通知中读取到 RemoteInput"
                    return@launch
                }
                // 同时验证中文清洗与发送函数
                val sampleClean = cleanReplyText("（笑着打字）\"**测试回复**：$expected\"")
                if (!sendRemoteInput(ctx, sysAction, sampleClean)) {
                    ReplyBotStore.selfTestResult.value = "② 自测失败：PendingIntent.send 执行异常"
                    nm.cancel(8801)
                    return@launch
                }
                var waited = 0
                while (waited < 3500 && ReplyBotStore.selfTestResult.value.isBlank()) {
                    delay(150); waited += 150
                }
                val got = ReplyBotStore.selfTestResult.value
                if (got == "ACK:$sampleClean") {
                    ReplyBotStore.selfTestResult.value = "② ✓ 通知后台直回通道真机验证通过！跨进程收到中文回写：$got"
                } else {
                    ReplyBotStore.selfTestResult.value = if (got.isBlank()) "② 自测超时：发送指令已发出但 3.5 秒内未收到广播回执" else "② 自测不一致：收到「$got」"
                }
                nm.cancel(8801)
            } catch (e: Exception) {
                ReplyBotStore.selfTestResult.value = "② 自测异常：${e.message}"
            }
        }
    }

    const val DRAFT_CHANNEL = "reply_bot_draft"
    const val SELFTEST_CHANNEL = "reply_bot_selftest"
}
