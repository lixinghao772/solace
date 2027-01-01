package com.yuwen.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.reply.*
import kotlinx.coroutines.launch

private data class TargetApp(val pkg: String, val name: String, val hint: String)

private val TARGET_APPS = listOf(
    TargetApp("com.ss.android.ugc.aweme", "抖音", "通知开了就能监听私信"),
    TargetApp("com.ss.android.ugc.aweme.lite", "抖音极速版", "与抖音同理"),
    TargetApp("com.tencent.mm", "微信", "自带「直接回复」时锁屏也能后台回"),
    TargetApp("com.tencent.mobileqq", "QQ", "优先走通知直接回复"),
    TargetApp("com.xingin.xhs", "小红书", "无直回输入框时走无障碍填发")
)

@Composable
fun AutoReplyScreen(onBack: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val cfg by ReplyBotStore.state.collectAsState()
    val logs by ReplyBotStore.logs.collectAsState()
    val selfTestResult by ReplyBotStore.selfTestResult.collectAsState()
    val observedCaps by ReplyBotStore.observedCapabilities.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) permTick++ }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val nlsEnabled = remember(permTick) { isNotificationListenerEnabled(ctx) }
    val a11yEnabled = remember(permTick) { ReplyAccessibilityService.isAuthorized(ctx) }
    val a11yRunning = ReplyAccessibilityService.isRunning()
    val ignoringBattery = remember(permTick) {
        runCatching { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(false)
    }

    val pm = ctx.packageManager
    fun isInstalled(pkg: String): Boolean = try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    fun openSafe(intent: Intent) {
        try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) {
            try { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
    }

    val characters = SettingsRepo.characters.value
    var aiTestBusy by remember { mutableStateOf(false) }
    var aiTestOut by remember { mutableStateOf("") }
    var showTrouble by remember { mutableStateOf(false) }

    fun switchPackage(pkg: String, on: Boolean) {
        ReplyBotStore.update { st ->
            val next = if (on) st.packages + pkg else st.packages - pkg
            st.copy(packages = next)
        }
        ReplyAccessibilityService.instance?.let { ReplyAccessibilityService.applyPackageFilter(it) }
    }

    ScreenScaffold(title = "小号自动回复", onBack = onBack) {
        // 总览与模式选择
        GlassSurface {
            Column {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(if (cfg.running) "自动回复已开启" else "自动回复未开启", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = p.ink)
                        Spacer(Modifier.height(2.dp))
                        Text("已自动发出 ${cfg.sentCount} 条 · 待确认草稿 ${cfg.draftCount} 次", fontSize = 12.sp, color = p.sub)
                    }
                    androidx.compose.material3.Switch(
                        colors = ywSwitchColors(),
                        checked = cfg.running,
                        onCheckedChange = { on ->
                            if (on && cfg.packages.isEmpty()) {
                                val autoPkgs = TARGET_APPS.filter { isInstalled(it.pkg) }.map { it.pkg }.toSet()
                                ReplyBotStore.update { it.copy(running = true, packages = if (autoPkgs.isNotEmpty()) autoPkgs else it.packages) }
                            } else {
                                ReplyBotStore.update { it.copy(running = on) }
                            }
                        }
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("回复模式", fontSize = 12.5.sp, color = p.sub, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                YuwenSegmented(listOf("点一下确认（推荐）", "全自动直接发"), if (cfg.autoSend) 1 else 0, onSelect = { idx ->
                    ReplyBotStore.update { it.copy(autoSend = idx == 1) }
                })
                Spacer(Modifier.height(8.dp))
                Text(
                    if (!cfg.autoSend) "收到私信后 AI 写好回复，推一张通知卡片给你，点「发送」秒发。通知支持后台直回的 App 无需解锁就能发出去。"
                    else "AI 写好直接替你发出去，不用你动手。建议先用左边「点一下确认」跑一两天确认口吻没问题再切过来。",
                    fontSize = 12.sp, color = p.sub, lineHeight = 18.sp
                )
            }
        }

        // 懒人一键准备：3 步权限向导 + 自动勾选
        GlassSurface {
            Column {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("懒人一键设置", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            !nlsEnabled -> "权限 0/3"
                            !a11yEnabled -> "权限 1/3"
                            !ignoringBattery -> "权限 2/3"
                            else -> "权限已齐 3/3"
                        },
                        fontSize = 12.sp, color = if (nlsEnabled && a11yEnabled && ignoringBattery) p.ink else p.sub
                    )
                }
                Spacer(Modifier.height(10.dp))
                SolidButton("一键勾选已装的社交 App", onClick = {
                    val pkgs = TARGET_APPS.filter { isInstalled(it.pkg) }.map { it.pkg }.toSet()
                    ReplyBotStore.update { it.copy(packages = it.packages + pkgs) }
                    ReplyAccessibilityService.instance?.let { ReplyAccessibilityService.applyPackageFilter(it) }
                    SettingsRepo.toastMessage.value = if (pkgs.isEmpty()) "还没装抖音/微信/QQ，装好后自动勾选" else "已勾选 ${pkgs.size} 个应用"
                }, accent = false, small = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                val (wizLabel, wizAction) = when {
                    !nlsEnabled -> "第 1/3 步：去开「通知读取权限」" to { openSafe(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    !a11yEnabled -> "第 2/3 步：去开「无障碍兜底权限」" to { openSafe(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    !ignoringBattery -> "第 3/3 步：去设「电池不限制」" to {
                        openSafe(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                    }
                    else -> "权限全部就绪 · 点这里一键开启自动回复" to {
                        ReplyBotStore.update { it.copy(running = true) }
                        SettingsRepo.toastMessage.value = "自动回复已开启"
                    }
                }
                SolidButton(wizLabel, onClick = wizAction, small = false, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text("每步跳到系统设置页打开开关，按返回键回到 solace，按钮会自动跳到下一项。", fontSize = 11.5.sp, color = p.sub, lineHeight = 16.sp)
            }
        }

        // 分步图文教程：步骤 1
        SectionHeader("", "通知读取")
        GlassSurface {
            Column {
                StatusStepRow(step = 1, title = "第 1 步 · 允许 solace读取私信通知", ok = nlsEnabled, okText = "已开启", onClick = {
                    openSafe(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                })
                Text("在跳出的系统页面里找到「solace」，打开开关并确认授权，再返回这里（右上角状态会自动变成已开启）。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                if (!nlsEnabled) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner("没开这一步，App 收不到任何小号消息，后面都白搭。", warning = true)
                }
            }
        }

        // 步骤 2：勾选 App + 抖音内部通知开关说明
        SectionHeader("", "监听哪些 App")
        GlassSurface {
            Column {
                StatusStepRow(step = 2, title = "第 2 步 · 勾选小号所在 App", ok = cfg.packages.isNotEmpty(), okText = if (cfg.packages.isNotEmpty()) "已选 ${cfg.packages.size} 个" else "未勾选", actionText = "NONE") {}
                Spacer(Modifier.height(6.dp))
                TARGET_APPS.forEachIndexed { i, app ->
                    val installed = remember(permTick, app.pkg) { isInstalled(app.pkg) }
                    val checked = cfg.packages.contains(app.pkg)
                    val capText = observedCaps[app.pkg]?.let { if (it) " · 实测支持后台直回" else " · 通知无直回框，走无障碍/草稿" } ?: ""
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(app.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (installed) p.ink else p.faint)
                                Spacer(Modifier.width(8.dp))
                                Text(if (installed) "已安装" else "未安装", fontSize = 10.5.sp, color = if (installed) p.sub else p.faint)
                            }
                            Text(app.hint + capText, fontSize = 11.sp, color = p.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        androidx.compose.material3.Switch(
                            colors = ywSwitchColors(),
                            checked = checked && installed,
                            enabled = installed,
                            onCheckedChange = { switchPackage(app.pkg, it) }
                        )
                    }
                    if (i != TARGET_APPS.lastIndex) HorizontalDivider(color = p.hairline.copy(alpha = 0.55f))
                }
                Spacer(Modifier.height(10.dp))
                InfoBanner("抖音最容易漏的一步：去抖音 App 内「我 → 右上角三横 → 设置 → 通知设置 → 私信和通话」，把「私信通知」设为「接收并推送通知」，并在系统设置里允许抖音弹通知。很多人自动回不了，其实是抖音自己只显示红点不弹通知。", warning = false)
            }
        }

        // 步骤 3：人设与白名单
        SectionHeader("", "人设与白名单")
        GlassSurface {
            Column {
                StatusStepRow(step = 3, title = "第 3 步 · 用谁的人设、回给谁", ok = !cfg.onlyWhitelist || cfg.whitelist.isNotBlank(), okText = if (!cfg.onlyWhitelist) "回所有人" else if (cfg.whitelist.isNotBlank()) "白名单已填" else "待填昵称", actionText = "NONE") {}
                Spacer(Modifier.height(8.dp))
                Text("回复人设（选角色卡）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.ink)
                Spacer(Modifier.height(6.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    items(characters.size) { idx ->
                        val c = characters[idx]
                        val active = cfg.charId == c.id || (cfg.charId.isBlank() && idx == 0)
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (active) p.ink else p.accentSoft).padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(c.name, fontSize = 12.sp, color = if (active) (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White) else p.ink, modifier = Modifier.clickableNoRipple { ReplyBotStore.update { it.copy(charId = c.id) } })
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                YuwenTextField(cfg.personaHint, { v -> ReplyBotStore.update { it.copy(personaHint = v) } }, label = "口吻补充（可留空）", placeholder = "例如：说话懒洋洋的，像微信聊天别太长", singleLine = true)

                Spacer(Modifier.height(10.dp))
                ToggleRow("只回白名单好友", "防止陌生人私信乱回，强烈建议开着", cfg.onlyWhitelist) { v -> ReplyBotStore.update { it.copy(onlyWhitelist = v) } }
                if (cfg.onlyWhitelist) {
                    YuwenTextField(cfg.whitelist, { v -> ReplyBotStore.update { it.copy(whitelist = v) } }, label = "白名单昵称（填你自己的大号昵称，多个用逗号分隔）", placeholder = "例如：阿哲，小陈", singleLine = true)
                    if (cfg.whitelist.isBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text("还没填白名单昵称，现在来了消息会跳过不回复。", fontSize = 11.5.sp, color = p.warningInk)
                    }
                }
                YuwenTextField(cfg.blacklist, { v -> ReplyBotStore.update { it.copy(blacklist = v) } }, label = "黑名单昵称（永不回复，可留空）", singleLine = true)
            }
        }

        // 步骤 4：无障碍兜底
        SectionHeader("", "自动兜底填发")
        GlassSurface {
            Column {
                StatusStepRow(step = 4, title = "第 4 步 · 无障碍自动填发权限", ok = a11yEnabled && a11yRunning, okText = if (a11yEnabled && a11yRunning) "运行中" else if (a11yEnabled) "已授权" else "去开启") {
                    openSafe(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                Text("抖音通知不带「直接回复」时，自动拉起对方聊天页、填字并点发送。锁屏时不自动点屏，改推草稿通知。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
            }
        }

        // 步骤 5：后台保活
        SectionHeader("", "后台保活")
        GlassSurface {
            Column {
                StatusStepRow(step = 5, title = "第 5 步 · 电池优化设为不限制", ok = ignoringBattery, okText = if (ignoringBattery) "已不限制" else "去设置") {
                    openSafe(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                }
                Text("一加/OPPO 再去「设置 → 电池 → 应用耗电管理 → solace」勾「完全允许后台行为」，多任务卡片下拉锁定，防止灭屏被清后台。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
            }
        }

        // 防刷与时段
        SectionHeader("", "防刷与作息（防封必看）")
        GlassSurface {
            Column {
                ToggleRow("免打扰时段不回", "${cfg.quietStart}:00 到次日 ${cfg.quietEnd}:00 之间不自动回", cfg.quietEnabled) { v -> ReplyBotStore.update { it.copy(quietEnabled = v) } }
                if (cfg.quietEnabled) {
                    GlassSlider("免打扰开始", cfg.quietStart.toFloat(), 0f..23f, { v -> ReplyBotStore.update { it.copy(quietStart = v.toInt()) } }, "${cfg.quietStart}:00")
                    GlassSlider("免打扰结束", cfg.quietEnd.toFloat(), 0f..23f, { v -> ReplyBotStore.update { it.copy(quietEnd = v.toInt()) } }, "${cfg.quietEnd}:00")
                }
                GlassSlider("同一人冷却间隔", cfg.cooldownSec.toFloat(), 5f..180f, { v -> ReplyBotStore.update { it.copy(cooldownSec = v.toInt()) } }, "${cfg.cooldownSec} 秒")
                GlassSlider("单人每小时上限", cfg.maxPerHour.toFloat(), 5f..120f, { v -> ReplyBotStore.update { it.copy(maxPerHour = v.toInt()) } }, "${cfg.maxPerHour} 条")
                ToggleRow("只回私信提醒", "自动忽略点赞、关注、评论、开播提醒", cfg.onlyPrivateMsg) { v -> ReplyBotStore.update { it.copy(onlyPrivateMsg = v) } }
                ToggleRow("也回复群聊消息", "默认关闭，避免在群里说错话", cfg.replyGroups) { v -> ReplyBotStore.update { it.copy(replyGroups = v) } }
            }
        }

        // 自测面板
        SectionHeader("", "真机自测（不用真给抖音发消息）")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("按顺序点这三个，绿色通过就说明手机端整条链路都通了。", fontSize = 12.sp, color = p.sub)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SolidButton(if (aiTestBusy) "测试中…" else "① AI 人设自测", onClick = {
                        if (aiTestBusy) return@SolidButton
                        aiTestBusy = true; aiTestOut = "正在调用当前模型按人设生成回复…"
                        scope.launch {
                            val r = ReplyBotEngine.processIncoming(
                                ctx = ctx, pkg = "com.self.test", appLabel = "自测", sender = "测试大号",
                                text = "在干嘛呢，晚上要不要一起吃饭？", isGroup = false, conversationKey = "selftest",
                                remoteAction = null, contentIntent = null, testMode = true
                            )
                            aiTestOut = r
                            aiTestBusy = false
                        }
                    }, accent = false, small = true, modifier = Modifier.weight(1f), enabled = !aiTestBusy)
                    SolidButton("② 通知直回自测", onClick = { ReplyBotEngine.runRemoteInputSelfTest(ctx) }, accent = false, small = true, modifier = Modifier.weight(1f))
                }
                SolidButton("③ 草稿卡片自测（去通知栏点「发送」）", onClick = {
                    val token = java.util.UUID.randomUUID().toString()
                    ReplyBotEngine.pendingReplies[token] = ReplyBotEngine.PendingReply(
                        token, ctx.packageName, "自测", "测试大号", "今晚七点吧，我过去找你！", null, null, isSelfTest = true
                    )
                    // 复用引擎内草稿通知方法：通过反射或直接轻量调用内部通知（公开包装）
                    ReplySelfTestNotifier.postDraft(ctx, token, "测试大号", "今晚七点吧，我过去找你！")
                    ReplyBotStore.selfTestResult.value = "③ 已推送草稿卡片到通知栏，请下拉找到「[自测] 测试大号 来信」点「发送」；点成功后会自动变成绿色通过提示。"
                }, accent = false, small = true, modifier = Modifier.fillMaxWidth())

                if (aiTestOut.isNotBlank()) InfoBanner("① $aiTestOut", warning = aiTestOut.contains("失败") || aiTestOut.contains("未填"))
                if (selfTestResult.isNotBlank()) InfoBanner(selfTestResult, warning = selfTestResult.contains("失败") || selfTestResult.contains("超时") || selfTestResult.contains("不一致"))
            }
        }

        // 实时日志
        SectionHeader("", "实时运行记录") {
            TextButtonSmall("清空") { ReplyBotStore.clearLogs() }
        }
        if (logs.isEmpty()) {
            GlassSurface { Text("还没有记录。开启自动回复后，每次收到消息的处理结果都会列在这里。", fontSize = 12.5.sp, color = p.sub) }
        } else {
            logs.take(20).forEach { lg ->
                GlassSurface(contentPadding = PaddingValues(12.dp)) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(lg.appLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                            Spacer(Modifier.width(6.dp))
                            Text("· ${lg.sender}", fontSize = 12.sp, color = p.sub, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (lg.ok) "已处理" else "已跳过", fontSize = 10.5.sp, color = if (lg.ok) p.ink else p.faint)
                        }
                        if (lg.incoming.isNotBlank()) Text("对方：${lg.incoming}", fontSize = 12.sp, color = p.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (lg.reply.isNotBlank()) Text("回复：${lg.reply}", fontSize = 12.5.sp, color = p.ink, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(3.dp))
                        Text(lg.status, fontSize = 11.sp, color = if (lg.ok) p.sub else p.warningInk, lineHeight = 16.sp)
                    }
                }
            }
        }

        // 常见坑折叠说明
        GlassSurface(onClick = { showTrouble = !showTrouble }, contentPadding = PaddingValues(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("遇到问题自查（抖音不弹窗 / 回了旧消息 / 收不到）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = p.ink, modifier = Modifier.weight(1f))
                Text(if (showTrouble) "收起" else "展开", fontSize = 12.sp, color = p.sub)
            }
            if (showTrouble) {
                Spacer(Modifier.height(8.dp))
                val faqs = listOf(
                    "Q：抖音收到私信但没反应？\nA：依次查：抖音内部私信通知是否打开推送、solace通知读取权限是否开启、「小号自动回复」总开关是否开启、发消息的人昵称是否在白名单里。按顺序看「实时运行记录」，里面明确写了每条消息被跳过的原因。",
                    "Q：为什么它突然打开抖音界面才发出去？\nA：说明这条抖音通知没有提供「后台直接回复输入框」（RemoteInput），App 走了无障碍自动填发兜底。锁屏状态下不会自动点屏，会推草稿给你点一下发。",
                    "Q：会不会把群聊和点赞提醒也回了？\nA：默认不回群消息、不回点赞/关注/开播提醒；同一人 20 秒内最多回一次，单人每小时最多 30 条，凌晨 1 点到早 8 点免打扰。不要用它批量发广告骚扰，小号更容易触发平台风控。"
                )
                faqs.forEach { Text(it, fontSize = 12.sp, color = p.sub, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 8.dp)) }
            }
        }
    }
}

@Composable
private fun TextButtonSmall(label: String, onClick: () -> Unit) {
    Text(label, fontSize = 12.sp, color = p_colorSub(), modifier = Modifier.clickableNoRipple(onClick).padding(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
private fun p_colorSub() = LocalPalette.current.sub

@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    return this.clickable(interactionSource = interaction, indication = null, onClick = onClick)
}

@Composable
private fun StatusStepRow(step: Int, title: String, ok: Boolean, okText: String = if (ok) "已开启" else "去开启", actionText: String? = null, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(24.dp).clip(CircleShape).background(if (ok) p.ink else p.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(if (ok) "✓" else step.toString(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (ok) (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White) else p.ink)
        }
        Spacer(Modifier.width(10.dp))
        Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        val btnLabel = if (actionText == "NONE") null else okText
        if (btnLabel != null) {
            Box(
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (ok) p.accentSoft else p.ink)
                    .then(if (actionText != null || !ok) Modifier.clickableNoRipple(onClick) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(btnLabel, fontSize = 11.5.sp, color = if (ok) p.ink else (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White))
            }
        }
    }
}

object ReplySelfTestNotifier {
    fun postDraft(ctx: Context, token: String, sender: String, reply: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.createNotificationChannel(android.app.NotificationChannel(ReplyBotEngine.DRAFT_CHANNEL, "自动回复草稿确认", android.app.NotificationManager.IMPORTANCE_HIGH))
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val sendPi = android.app.PendingIntent.getBroadcast(ctx, ("s$token").hashCode(), Intent(ctx, ReplyActionReceiver::class.java).setAction(ReplyActionReceiver.ACTION_SEND).putExtra("token", token), flags)
        val n = android.app.Notification.Builder(ctx, ReplyBotEngine.DRAFT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("[自测] $sender 来信 · 点「发送」即回")
            .setContentText(reply)
            .setAutoCancel(true)
            .addAction(android.app.Notification.Action.Builder(null, "发送", sendPi).build())
            .build()
        nm.notify(token.hashCode(), n)
    }
}
