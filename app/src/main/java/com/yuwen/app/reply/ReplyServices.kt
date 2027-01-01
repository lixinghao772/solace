package com.yuwen.app.reply

import android.accessibilityservice.AccessibilityService
import android.service.notification.NotificationListenerService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

class ReplyNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        ReplyBotStore.init(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        android.util.Log.i("ReplyBot", "NLS onNotificationPosted pkg=" + sbn.packageName + " ongoing=" + sbn.isOngoing + " text=" + sbn.notification.extras.getCharSequence("android.text"))
        runCatching {
            ReplyBotStore.observeCapability(sbn.packageName, ReplyBotStore.findRemoteReplyAction(sbn.notification) != null)
            ReplyBotEngine.onNotificationPosted(applicationContext, sbn)
        }.onFailure { android.util.Log.e("ReplyBot", "NLS handle failed: " + it.message, it) }
    }
}

class ReplyActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ReplyBotStore.init(context)
        when (intent.action) {
            ACTION_SEND -> {
                val token = intent.getStringExtra("token") ?: return
                val msg = ReplyBotEngine.executePending(context, token)
                toast(context, msg)
            }
            ACTION_COPY -> {
                val token = intent.getStringExtra("token") ?: return
                val p = ReplyBotEngine.pendingReplies.remove(token)
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(token.hashCode())
                if (p != null) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("yuwen_reply", p.reply))
                    try { p.contentIntent?.send() } catch (_: Exception) {}
                    toast(context, "已复制回复并打开会话，长按输入框粘贴发送即可")
                } else toast(context, "草稿已过期")
            }
            ACTION_SELF_TEST_ACK -> {
                val got = android.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence("selftest_key")?.toString()
                ReplyBotStore.selfTestResult.value = if (got != null) "ACK:$got" else "ACK_NONE:广播已到达但 RemoteInput 结果为 null"
            }
        }
    }

    private fun toast(ctx: Context, msg: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(ctx, msg.take(120), Toast.LENGTH_LONG).show() }
        }
    }

    companion object {
        const val ACTION_SEND = "com.yuwen.app.reply.ACTION_SEND"
        const val ACTION_COPY = "com.yuwen.app.reply.ACTION_COPY"
        const val ACTION_SELF_TEST_ACK = "com.yuwen.app.reply.ACTION_SELF_TEST_ACK"
    }
}

class ReplyAccessibilityService : AccessibilityService() {
    private data class Task(
        val pkg: String, val appLabel: String, val sender: String,
        val reply: String, val contentIntent: android.app.PendingIntent?,
        val createdAt: Long = System.currentTimeMillis(),
        var setTextDone: Boolean = false, var attempts: Int = 0
    )

    private val queue = java.util.concurrent.ConcurrentLinkedQueue<Task>()
    private val handler = Handler(Looper.getMainLooper())
    private var pumping = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        applyPackageFilter(this)
        ReplyBotStore.init(this)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!ReplyBotStore.state.value.running) {
            if (ReplyBotStore.state.value.autoSend) return
        }
        if (queue.isNotEmpty()) pumpQueue()
    }

    private fun pumpQueue() {
        if (pumping) return
        val t = queue.peek() ?: return
        pumping = true
        handler.postDelayed({
            runCatching { stepTask(t) }.onFailure {
                queue.poll(); finishTask(t, "无障碍异常：${it.message}", false)
            }
            pumping = false
            if (queue.isNotEmpty()) pumpQueue()
        }, if (t.setTextDone) 350L else 950L)
    }

    private fun stepTask(t: Task) {
        if (System.currentTimeMillis() - t.createdAt > 15_000L) {
            queue.poll(); finishTask(t, "拉起会话超时，未能自动发送（未丢草稿，见日志）", false)
            return
        }
        val root = rootInActiveWindow
        val rootPkg = root?.packageName?.toString().orEmpty()
        if (root == null || rootPkg != t.pkg) {
            t.attempts++
            if (t.attempts <= 8) pumpQueueRetry(t) else { queue.poll(); finishTask(t, "未能切到目标会话窗口，已停止自动点屏", false) }
            return
        }

        if (!t.setTextDone) {
            val edits = mutableListOf<AccessibilityNodeInfo>()
            collectEditTexts(root, edits)
            val input = edits.filter { it.isVisibleToUser }.maxByOrNull { nodeRect(it).bottom }
            if (input == null) {
                t.attempts++
                if (t.attempts <= 8) pumpQueueRetry(t) else { queue.poll(); finishTask(t, "在会话页未找到输入框，已停止自动填发", false) }
                return
            }
            val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t.reply) }
            val ok = input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
            t.setTextDone = true
            if (!ok) {
                queue.poll(); finishTask(t, "输入框拒绝写入文本（可能自定义输入控件不支持无障碍写值）", false)
                return
            }
            // 再触发一次投递以便点击发送
            pumpQueueRetry(t)
            return
        }

        // 找「发送」按钮
        val sendNode = findSendButton(root)
        if (sendNode != null) {
            val clicked = sendNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            queue.poll()
            if (clicked) {
                finishTask(t, "已自动回复 · 拉起会话自动填发", true)
            } else {
                finishTask(t, "已把回复填进输入框，但点发送未生效，请手动点发送", false)
            }
        } else {
            t.attempts++
            if (t.attempts <= 8) pumpQueueRetry(t)
            else {
                queue.poll()
                finishTask(t, "回复已填入输入框，但未找到「发送」按钮，请手动点发送", false)
            }
        }
    }

    private fun pumpQueueRetry(t: Task) {
        handler.postDelayed({ if (queue.peek() === t) stepTask(t) }, 700L)
    }

    private fun finishTask(t: Task, status: String, sent: Boolean) {
        ReplyBotStore.init(this)
        if (sent) ReplyBotStore.incSent()
        ReplyBotStore.addLog(ReplyLog(System.currentTimeMillis(), System.currentTimeMillis(), t.appLabel, t.sender, "", t.reply, status, ok = sent))
    }

    private fun nodeRect(n: AccessibilityNodeInfo): android.graphics.Rect {
        val r = android.graphics.Rect(); n.getBoundsInScreen(r); return r
    }

    private fun collectEditTexts(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.className?.toString() == "android.widget.EditText") out.add(node)
        for (i in 0 until node.childCount) {
            runCatching { collectEditTexts(node.getChild(i), out) }
        }
    }

    private fun findSendButton(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (txt == "发送" || txt == "Send" || desc == "发送" || desc == "Send") {
            var cur: AccessibilityNodeInfo? = node
            repeat(3) {
                if (cur != null && cur.isClickable) return cur
                cur = cur?.parent
            }
        }
        for (i in 0 until node.childCount) {
            val found = runCatching { findSendButton(node.getChild(i)) }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    companion object {
        @Volatile var instance: ReplyAccessibilityService? = null

        fun isRunning(): Boolean = instance != null

        fun isAuthorized(ctx: Context): Boolean {
            return try {
                val enabled = android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_accessibility_services") ?: return false
                val target = ctx.packageName + "/" + ReplyAccessibilityService::class.java.name
                val shortTarget = ctx.packageName + "/." + ReplyAccessibilityService::class.java.name
                enabled.split(':').any { it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true) }
            } catch (_: Exception) { false }
        }

        fun applyPackageFilter(service: AccessibilityService) {
            runCatching {
                val info = service.serviceInfo ?: return@runCatching
                val pkgs = ReplyBotStore.state.value.packages.toTypedArray()
                if (pkgs.isNotEmpty()) info.packageNames = pkgs
                service.setServiceInfo(info)
            }
        }

        fun enqueue(ctx: Context, pkg: String, appLabel: String, sender: String, incoming: String, reply: String, action: android.app.Notification.Action?, contentIntent: android.app.PendingIntent?): String {
            val svc = instance ?: return "失败：无障碍服务未运行"
            if (contentIntent == null) return "失败：通知缺少会话跳转 Intent"
            svc.queue.add(Task(pkg, appLabel, sender, reply, contentIntent))
            return try {
                contentIntent.send()
                "已拉起会话并自动填发：$reply"
            } catch (e: Exception) {
                svc.queue.poll()
                "失败：无法打开会话（${e.message}）"
            }
        }
    }
}

fun isNotificationListenerEnabled(ctx: Context): Boolean {
    return NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
}

fun openNotificationListenerSettings(ctx: Context) {
    ctx.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
