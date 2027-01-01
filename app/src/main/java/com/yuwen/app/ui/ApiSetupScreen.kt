package com.yuwen.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.LlmClient
import com.yuwen.app.data.ModelInfo
import com.yuwen.app.data.PricingCatalog
import com.yuwen.app.data.PROVIDER_PRESETS
import com.yuwen.app.data.ProviderKind
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.launch

@Composable
fun ApiSetupScreen(onBack: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = SettingsRepo.settings.value
    val key = SettingsRepo.apiKey.value
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<ModelInfo>?>(null) }
    var modelDialogMode by remember { mutableStateOf("chat") }
    var onlyVision by remember { mutableStateOf(true) }
    var showAdvanced by remember { mutableStateOf(false) }

    fun openUrl(u: String) {
        if (u.isBlank()) return
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) {}
    }

    ScreenScaffold(
        title = "模型接口",
        onBack = onBack,
        trailing = {
            if (!s.onboardDone) {
                SolidButton("稍后再填", onClick = { SettingsRepo.updateSettings { it.copy(onboardDone = true) }; onBack?.invoke() }, small = true, accent = false)
            }
        }
    ) {
        SectionHeader("", "选平台")
        GlassSurface {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PROVIDER_PRESETS.chunked(3).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        rowItems.forEach { preset ->
                            val selected = s.presetKind == preset.kind.name
                            GlassSurface(
                                modifier = Modifier.weight(1f).height(66.dp),
                                shape = RoundedCornerShape(16.dp),
                                tint = if (selected) p.ink else null,
                                tintAlphaOverride = if (selected) (if (p.isDark) 0.85f else 0.88f) else null,
                                onClick = {
                                    SettingsRepo.updateSettings { st ->
                                        st.copy(
                                            presetKind = preset.kind.name,
                                            baseUrl = if (preset.baseUrl.isNotBlank()) preset.baseUrl else st.baseUrl,
                                            chatModel = preset.chatModel.ifBlank { st.chatModel },
                                            liteModel = preset.liteModel.ifBlank { st.liteModel },
                                            priceInPerM = PricingCatalog.quote(preset.chatModel, preset.baseUrl.ifBlank { st.baseUrl })?.inPerM ?: st.priceInPerM,
                                            priceOutPerM = PricingCatalog.quote(preset.chatModel, preset.baseUrl.ifBlank { st.baseUrl })?.outPerM ?: st.priceOutPerM,
                                            priceCustom = false
                                        )
                                    }
                                    testResult = null
                                },
                                contentAlignment = Alignment.Center,
                                contentPadding = PaddingValues(horizontal = 2.dp)
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                    Text(
                                        preset.title, fontSize = 12.5.sp, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White) else p.ink
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        preset.tag, fontSize = 10.sp, maxLines = 1, textAlign = TextAlign.Center,
                                        color = if (selected) (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF333333) else androidx.compose.ui.graphics.Color(0xFFDDDDDD)) else p.sub
                                    )
                                }
                            }
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        val currentPreset = PROVIDER_PRESETS.firstOrNull { it.kind.name == s.presetKind }
        if (currentPreset != null) {
            GlassSurface {
                Column {
                    if (currentPreset.priceHint.isNotBlank()) {
                        Text(currentPreset.priceHint, fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                        Spacer(Modifier.height(10.dp))
                    }
                    if (currentPreset.keyPageUrl.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SolidButton("1. 去官网注册", { openUrl(currentPreset.consoleUrl) }, accent = false, small = true, modifier = Modifier.weight(1f))
                            SolidButton("2. 领 API Key", { openUrl(currentPreset.keyPageUrl) }, small = true, modifier = Modifier.weight(1f))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    currentPreset.steps.forEachIndexed { i, step ->
                        Row(modifier = Modifier.padding(vertical = 2.dp)) {
                            Text("${i + 1}.", color = p.sub, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(20.dp))
                            Text(step, color = p.ink, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                    }
                    if (currentPreset.chatModels.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text("常用型号（点选即填）", fontSize = 11.5.sp, color = p.sub)
                        Spacer(Modifier.height(6.dp))
                        FlowRowSpaced() {
                            currentPreset.chatModels.forEach { m ->
                                val active = s.chatModel == m
                                val textOnly = m in listOf("deepseek-v4-pro", "glm-5.3", "glm-5.2")
                                Box(
                                    modifier = Modifier
                                        .then(if (active) Modifier.clip(RoundedCornerShape(12.dp)).background(p.ink) else Modifier.yuwenGlass(LocalBackdrop.current, RoundedCornerShape(12.dp), tintAlphaOverride = 0.12f, shadowRadius = 2.dp))
                                        .clickable {
                                            SettingsRepo.updateSettings { st ->
                                                val q = if (!st.priceCustom) PricingCatalog.quote(m, st.baseUrl) else null
                                                st.copy(
                                                    chatModel = m,
                                                    liteModel = if (st.liteModel == st.chatModel || st.liteModel.isBlank()) m else st.liteModel,
                                                    priceInPerM = q?.inPerM ?: st.priceInPerM,
                                                    priceOutPerM = q?.outPerM ?: st.priceOutPerM
                                                )
                                            }
                                            testResult = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(m + if (textOnly) " · 纯文本" else "", fontSize = 11.5.sp, color = if (active) (if (p.isDark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White) else p.ink)
                                }
                            }
                        }
                    }
                }
            }
        }

        SectionHeader("", "API Key")
        GlassSurface {
            Column {
                YuwenTextField(
                    value = key, onValueChange = { SettingsRepo.setApiKey(it); testResult = null },
                    label = "", placeholder = "粘贴你的 API Key（sk-... 或 xxx.xxx）",
                    isPassword = !showKey, singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示核对", fontSize = 12.sp, color = p.sub) }
                    Spacer(Modifier.weight(1f))
                    SolidButton(
                        text = if (testing) "测通中…" else "一键测通",
                        onClick = {
                            scope.launch {
                                testing = true; testResult = null
                                val r = LlmClient.testConnection(s, SettingsRepo.apiKey.value)
                                r.onSuccess {
                                    testResult = it; testOk = true
                                    SettingsRepo.updateSettings { st -> st.copy(onboardDone = true) }
                                }.onFailure { testResult = it.message ?: "连接失败"; testOk = false }
                                testing = false
                            }
                        },
                        enabled = !testing && key.isNotBlank(),
                        small = true
                    )
                }
                if (testResult != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(testResult!!, warning = !testOk)
                }
            }
        }

        GlassSurface(onClick = { showAdvanced = !showAdvanced }, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("接口地址与模型微调", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = p.ink, modifier = Modifier.weight(1f))
                Text(if (showAdvanced) "收起" else "展开", fontSize = 12.sp, color = p.sub)
            }
        }

        if (showAdvanced) {
            GlassSurface {
                Column {
                    YuwenTextField(s.baseUrl, { v -> SettingsRepo.updateSettings { it.copy(baseUrl = v.trim()) } }, label = "Base URL（不带 /chat/completions）", singleLine = true)
                    Spacer(Modifier.height(10.dp))
                    YuwenTextField(s.chatModel, { v ->
                        SettingsRepo.updateSettings { st ->
                            val q = if (!st.priceCustom) PricingCatalog.quote(v.trim(), st.baseUrl) else null
                            st.copy(chatModel = v.trim(), priceInPerM = q?.inPerM ?: st.priceInPerM, priceOutPerM = q?.outPerM ?: st.priceOutPerM)
                        }
                    }, label = "主模型（建议支持看图）", singleLine = true)
                    Spacer(Modifier.height(10.dp))
                    YuwenTextField(s.liteModel, { v -> SettingsRepo.updateSettings { it.copy(liteModel = v.trim()) } }, label = "后台杂活模型（留空跟随主模型）", singleLine = true)
                    Spacer(Modifier.height(10.dp))
                    SolidButton(
                        text = if (loadingModels) "拉取中…" else "拉取可用模型列表",
                        onClick = {
                            scope.launch {
                                loadingModels = true
                                LlmClient.listModels(s.baseUrl, SettingsRepo.apiKey.value)
                                    .onSuccess { modelList = it; modelDialogMode = "chat" }
                                    .onFailure { testResult = "拉取失败：${it.message}"; testOk = false }
                                loadingModels = false
                            }
                        }, accent = false, small = true, enabled = !loadingModels && key.isNotBlank()
                    )
                }
            }
        }

        SectionHeader("", "计费单价（自动按当前模型填入）")
        GlassSurface {
            Column {
                val q = PricingCatalog.quote(s.chatModel, s.baseUrl)
                if (!s.priceCustom && q != null) {
                    Text("输入 ¥${fmtPrice(q.inPerM)} · 输出 ¥${fmtPrice(q.outPerM)} / 百万 Token", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("${q.label} · 已自动填入，换模型自动更新${if (q.note.isNotBlank()) "。${q.note}" else ""}", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                } else if (!s.priceCustom) {
                    Text("当前型号暂未收录固定官方单价（自定义接口或 ep- 接入点）", fontSize = 13.sp, color = p.sub, lineHeight = 18.sp)
                }
                ToggleRow("手动自定义单价", "一般不用开；默认由 App 按官方价自动计算 Token 花费", s.priceCustom) { on ->
                    SettingsRepo.updateSettings { st ->
                        val qq = PricingCatalog.quote(st.chatModel, st.baseUrl)
                        st.copy(
                            priceCustom = on,
                            priceInPerM = if (!on && qq != null) qq.inPerM else st.priceInPerM,
                            priceOutPerM = if (!on && qq != null) qq.outPerM else st.priceOutPerM
                        )
                    }
                }
                if (s.priceCustom) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        YuwenTextField(s.priceInPerM.toString(), { v -> v.toDoubleOrNull()?.let { n -> SettingsRepo.updateSettings { it.copy(priceInPerM = n.coerceAtLeast(0.0)) } } }, label = "输入单价", modifier = Modifier.weight(1f), singleLine = true)
                        YuwenTextField(s.priceOutPerM.toString(), { v -> v.toDoubleOrNull()?.let { n -> SettingsRepo.updateSettings { it.copy(priceOutPerM = n.coerceAtLeast(0.0)) } } }, label = "输出单价", modifier = Modifier.weight(1f), singleLine = true)
                    }
                }
            }
        }

        if (modelList != null) {
            AlertDialog(
                onDismissRequest = { modelList = null },
                title = { Text("选择模型（${modelList!!.size} 个）") },
                text = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = onlyVision, onCheckedChange = { onlyVision = it })
                            Text("优先显示多模态 / Flash 型号", fontSize = 12.sp)
                        }
                        val filtered = modelList!!.filter { !onlyVision || it.visionHint }.take(80)
                        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                            items(filtered.size) { i ->
                                val m = filtered[i]
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(m.id + if (m.visionHint) "  ★" else "", modifier = Modifier.weight(1f), fontSize = 12.sp, maxLines = 2)
                                    TextButton(onClick = {
                                        SettingsRepo.updateSettings { st ->
                                            val q = if (!st.priceCustom) PricingCatalog.quote(m.id, st.baseUrl) else null
                                            st.copy(chatModel = m.id, priceInPerM = q?.inPerM ?: st.priceInPerM, priceOutPerM = q?.outPerM ?: st.priceOutPerM)
                                        }
                                        modelList = null
                                    }) { Text("主模型", fontSize = 11.sp, color = p.accent) }
                                    TextButton(onClick = {
                                        SettingsRepo.updateSettings { it.copy(liteModel = m.id) }
                                        modelList = null
                                    }) { Text("杂活", fontSize = 11.sp, color = p.sub) }
                                }
                                HorizontalDivider(color = p.hairline.copy(alpha = 0.5f))
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { modelList = null }) { Text("关闭") } }
            )
        }
    }
}

private fun fmtPrice(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.')

@Composable
private fun FlowRowSpaced(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = { content() }
    )
}
