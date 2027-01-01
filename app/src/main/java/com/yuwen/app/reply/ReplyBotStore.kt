package com.yuwen.app.reply

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class ReplyBotConfig(
    val running: Boolean = false,
    val autoSend: Boolean = false,        // false = 先推草稿，点一下就发（默认安全模式）；true = 全自动直接发
    val packages: Set<String> = emptySet(),
    val charId: String = "",              // 用哪个角色的人设回；空 = 第一个角色
    val personaHint: String = "",
    val onlyWhitelist: Boolean = true,    // 默认只回白名单昵称，防止乱回陌生人
    val whitelist: String = "",
    val blacklist: String = "",
    val replyGroups: Boolean = false,     // 默认只回私聊，不回群聊
    val onlyPrivateMsg: Boolean = true,   // 过滤“赞了你/关注了你/开播了”等非私信提醒
    val cooldownSec: Int = 20,            // 同一人最短回复间隔
    val maxPerHour: Int = 30,
    val quietEnabled: Boolean = true,
    val quietStart: Int = 1,
    val quietEnd: Int = 8,
    val sentCount: Int = 0,
    val draftCount: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("running", running); put("autoSend", autoSend)
        put("packages", JSONArray(packages.toList()))
        put("charId", charId); put("personaHint", personaHint)
        put("onlyWhitelist", onlyWhitelist); put("whitelist", whitelist); put("blacklist", blacklist)
        put("replyGroups", replyGroups); put("onlyPrivateMsg", onlyPrivateMsg)
        put("cooldownSec", cooldownSec); put("maxPerHour", maxPerHour)
        put("quietEnabled", quietEnabled); put("quietStart", quietStart); put("quietEnd", quietEnd)
        put("sentCount", sentCount); put("draftCount", draftCount)
    }

    companion object {
        fun fromJson(o: JSONObject): ReplyBotConfig {
            val d = ReplyBotConfig()
            val arr = o.optJSONArray("packages")
            val pkgs = mutableSetOf<String>()
            if (arr != null) for (i in 0 until arr.length()) pkgs.add(arr.optString(i))
            return ReplyBotConfig(
                running = o.optBoolean("running", d.running),
                autoSend = o.optBoolean("autoSend", d.autoSend),
                packages = pkgs,
                charId = o.optString("charId", d.charId),
                personaHint = o.optString("personaHint", d.personaHint),
                onlyWhitelist = o.optBoolean("onlyWhitelist", d.onlyWhitelist),
                whitelist = o.optString("whitelist", d.whitelist),
                blacklist = o.optString("blacklist", d.blacklist),
                replyGroups = o.optBoolean("replyGroups", d.replyGroups),
                onlyPrivateMsg = o.optBoolean("onlyPrivateMsg", d.onlyPrivateMsg),
                cooldownSec = o.optInt("cooldownSec", d.cooldownSec),
                maxPerHour = o.optInt("maxPerHour", d.maxPerHour),
                quietEnabled = o.optBoolean("quietEnabled", d.quietEnabled),
                quietStart = o.optInt("quietStart", d.quietStart),
                quietEnd = o.optInt("quietEnd", d.quietEnd),
                sentCount = o.optInt("sentCount", d.sentCount),
                draftCount = o.optInt("draftCount", d.draftCount)
            )
        }
    }
}

data class ReplyLog(
    val id: Long,
    val time: Long,
    val appLabel: String,
    val sender: String,
    val incoming: String,
    val reply: String,
    val status: String,
    val ok: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("time", time); put("appLabel", appLabel); put("sender", sender)
        put("incoming", incoming); put("reply", reply); put("status", status); put("ok", ok)
    }
    companion object {
        fun fromJson(o: JSONObject) = ReplyLog(
            o.optLong("id"), o.optLong("time"), o.optString("appLabel"), o.optString("sender"),
            o.optString("incoming"), o.optString("reply"), o.optString("status"), o.optBoolean("ok")
        )
    }
}

object ReplyBotStore {
    private const val PREF = "yuwen_reply_bot_v1"
    private lateinit var ctx: Context
    private val sp get() = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    val state = MutableStateFlow(ReplyBotConfig())
    val logs = MutableStateFlow<List<ReplyLog>>(emptyList())
    val selfTestResult = MutableStateFlow("")
    val observedCapabilities = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    fun observeCapability(pkg: String, hasRemoteReply: Boolean) {
        val cur = observedCapabilities.value
        if (cur[pkg] != hasRemoteReply) observedCapabilities.value = cur + (pkg to hasRemoteReply)
    }
    var expectedSelfTestText: String = ""
        @Synchronized get
        @Synchronized set

    fun init(context: Context) {
        if (::ctx.isInitialized) return
        ctx = context.applicationContext
        runCatching {
            val raw = sp.getString("cfg", null)
            if (raw != null) state.value = ReplyBotConfig.fromJson(JSONObject(raw))
            val arr = JSONArray(sp.getString("logs", "[]") ?: "[]")
            val list = mutableListOf<ReplyLog>()
            for (i in 0 until arr.length()) runCatching { list.add(ReplyLog.fromJson(arr.getJSONObject(i))) }
            logs.value = list
        }
    }

    fun update(transform: (ReplyBotConfig) -> ReplyBotConfig) {
        init(ctx)
        val next = transform(state.value)
        state.value = next
        sp.edit().putString("cfg", next.toJson().toString()).apply()
    }

    fun addLog(entry: ReplyLog) {
        if (!::ctx.isInitialized) return
        val next = (listOf(entry) + logs.value).take(60)
        logs.value = next
        runCatching {
            val arr = JSONArray()
            next.forEach { arr.put(it.toJson()) }
            sp.edit().putString("logs", arr.toString()).apply()
        }
    }

    fun clearLogs() {
        if (!::ctx.isInitialized) return
        logs.value = emptyList()
        sp.edit().putString("logs", "[]").apply()
    }

    fun incSent() = update { it.copy(sentCount = it.sentCount + 1) }
    fun incDraft() = update { it.copy(draftCount = it.draftCount + 1) }

    /** 找出当前对话中可直接后台回复的通知动作。 */
    fun findRemoteReplyAction(n: android.app.Notification): android.app.Notification.Action? {
        val acts = n.actions?.filter { !it.remoteInputs.isNullOrEmpty() } ?: emptyList()
        if (acts.isEmpty()) return null
        return acts.firstOrNull { a ->
            val t = a.title?.toString().orEmpty()
            t.contains("回复") || t.contains("回消息") || t.equals("Reply", ignoreCase = true)
        } ?: acts.first()
    }
}
