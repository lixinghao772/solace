package com.yuwen.app.data

import org.json.JSONArray
import org.json.JSONObject

enum class ProviderKind { ZHIPU, DEEPSEEK, MOONSHOT, HUNYUAN, QWEN, VOLCENGINE, SILICONFLOW, GEMINI_OAI, CUSTOM }

data class ProviderPreset(
    val kind: ProviderKind,
    val title: String,
    val tag: String,
    val subtitle: String,
    val baseUrl: String,
    val chatModel: String,
    val liteModel: String,
    val chatModels: List<String>,
    val chatVision: Boolean = true,
    val consoleUrl: String,
    val keyPageUrl: String,
    val priceHint: String,
    val steps: List<String>
)

val PROVIDER_PRESETS = listOf(
    ProviderPreset(
        kind = ProviderKind.ZHIPU,
        title = "智谱 GLM",
        tag = "GLM-5.4",
        subtitle = "GLM-5.3-Flash 多模态",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        chatModel = "glm-5.3-flash",
        liteModel = "glm-5.3-flashx",
        chatModels = listOf("glm-5.3-flash", "glm-5.3-flashx", "glm-5.4", "glm-5.3"),
        chatVision = true,
        consoleUrl = "https://open.bigmodel.cn/",
        keyPageUrl = "https://open.bigmodel.cn/usercenter/proj-mgmt/apikeys",
        priceHint = "最新型号：GLM-5.4 旗舰（原生视觉、1M 上下文）、GLM-5.3-Flash 原生多模态、GLM-5.3-FlashX 极速版。5.x 系列官方只允许开启思考，App 已自动设 low 档并放大 max_tokens 防截断。GLM-5.3 为纯文本。",
        steps = listOf("打开智谱官网，手机号登录并实名。", "进入 API Key 页创建一个 Key。", "粘贴到下方，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.DEEPSEEK,
        title = "DeepSeek",
        tag = "V4.1",
        subtitle = "DeepSeek V4.1",
        baseUrl = "https://api.deepseek.com",
        chatModel = "deepseek-flash",
        liteModel = "deepseek-flash",
        chatModels = listOf("deepseek-flash", "deepseek-v4-pro"),
        chatVision = true,
        consoleUrl = "https://platform.deepseek.com/",
        keyPageUrl = "https://platform.deepseek.com/api_keys",
        priceHint = "deepseek-flash 即官方当前最新的 DeepSeek-V4.1-Flash-1214（官方调用名固定 deepseek-flash，支持看图，App 默认关思考加速）；deepseek-v4-pro 为当前纯文本推理旗舰。旧名 deepseek-chat 已下线。",
        steps = listOf("打开 DeepSeek 开放平台注册并充值/领额度。", "进入 API keys 页创建 sk- 密钥。", "粘贴到下方，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.MOONSHOT,
        title = "Kimi",
        tag = "K3.1",
        subtitle = "Kimi K3.1 Pro",
        baseUrl = "https://api.moonshot.cn/v1",
        chatModel = "kimi-k3.2-flash",
        liteModel = "kimi-k3.2-flash",
        chatModels = listOf("kimi-k3.2-flash", "kimi-k3.1-pro", "kimi-k3.1-pro-highspeed", "kimi-k3"),
        chatVision = true,
        consoleUrl = "https://platform.moonshot.cn/",
        keyPageUrl = "https://platform.moonshot.cn/console/api-keys",
        priceHint = "最新：kimi-k3.2-flash 低延迟多模态 / kimi-k3.1-pro 3 万亿级最强旗舰（及高速版 kimi-k3.1-pro-highspeed）。旧 K2 系列已下线不再列出。K3 温度官方锁 1.0，App 已自动省略并设 low 推理档。",
        steps = listOf("打开 Kimi 开放平台，登录并完成实名。", "在 API Keys 页新建密钥并充值。", "粘贴到下方，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.HUNYUAN,
        title = "腾讯混元",
        tag = "Hy4.1",
        subtitle = "Hunyuan 4.1 Flash",
        baseUrl = "https://tokenhub.tencentmaas.com/v1",
        chatModel = "hy4-flash",
        liteModel = "hy4-flash",
        chatModels = listOf("hy4-flash", "hy4", "hunyuan-role-latest"),
        chatVision = true,
        consoleUrl = "https://console.cloud.tencent.com/tokenhub",
        keyPageUrl = "https://console.cloud.tencent.com/tokenhub/apikey",
        priceHint = "TokenHub 当前主推 hy4-flash（Hy4.1 Flash，支持图片理解与 1M 上下文）；hy4 为旗舰深度思考；角色扮演专用 hunyuan-role-latest。",
        steps = listOf("打开你的腾讯云 TokenHub 控制台，开通要用的模型。", "在 API Key 管理页创建密钥。", "粘贴 Key，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.QWEN,
        title = "通义千问",
        tag = "Qwen4",
        subtitle = "qwen3.8-flash / qwen4-max",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        chatModel = "qwen3.8-flash",
        liteModel = "qwen3.8-flash",
        chatModels = listOf("qwen3.8-flash", "qwen4-max", "qwen3.7-plus"),
        chatVision = true,
        consoleUrl = "https://bailian.console.aliyun.com/",
        keyPageUrl = "https://bailian.console.aliyun.com/?apiKey=1#/api-key",
        priceHint = "最新旗舰 qwen4-max（原生视觉、1M 上下文），均衡款 qwen3.7-plus，高速款 qwen3.8-flash。日常聊天 App 自动关思考加速。",
        steps = listOf("登录阿里云百炼并开通服务。", "API-KEY 页选「华北2（北京）」创建 Key。", "粘贴到输入框，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.VOLCENGINE,
        title = "豆包",
        tag = "Seed 2.2",
        subtitle = "Doubao Seed 2.2",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        chatModel = "doubao-seed-2-2-turbo-261215",
        liteModel = "doubao-seed-2-2-turbo-261215",
        chatModels = listOf("doubao-seed-2-2-turbo-261215", "doubao-seed-evolving", "doubao-seed-character-260628", "doubao-seed-2-1-pro-260915"),
        chatVision = true,
        consoleUrl = "https://console.volcengine.com/ark",
        keyPageUrl = "https://console.volcengine.com/ark/region:ark+cn-beijing/apiKey",
        priceHint = "已替换旧的 1.6 Flash：当前主力 doubao-seed-2-2-turbo-261215、持续进化版 doubao-seed-evolving、角色扮演专用 doubao-seed-character-260628。需在火山方舟开通模型；也可填自己的 ep- 接入点 ID。",
        steps = listOf("火山方舟控制台开通对应模型。", "API Key 管理页创建密钥。", "粘贴 Key，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.SILICONFLOW,
        title = "硅基流动",
        tag = "聚合",
        subtitle = "SiliconFlow 聚合",
        baseUrl = "https://api.siliconflow.cn/v1",
        chatModel = "deepseek-ai/DeepSeek-V4.1-Flash",
        liteModel = "deepseek-ai/DeepSeek-V4.1-Flash",
        chatModels = listOf("deepseek-ai/DeepSeek-V4.1-Flash", "Qwen/Qwen3.8-27B", "zai-org/GLM-5.3-Flash"),
        chatVision = true,
        consoleUrl = "https://cloud.siliconflow.cn/",
        keyPageUrl = "https://cloud.siliconflow.cn/me/account/ak",
        priceHint = "已去掉旧的 Qwen2.5 型号，默认走当前 V4.1 Flash；硅基流动上架型号更新快，建议粘贴 Key 后点下方「拉取可用模型」直接选你账号可用的最新 ID。",
        steps = listOf("打开硅基流动注册实名。", "API 密钥页新建密钥。", "粘贴后拉取模型列表或点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.GEMINI_OAI,
        title = "Gemini",
        tag = "Gemini 4",
        subtitle = "Gemini 3.8 Flash / 4",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        chatModel = "gemini-3.8-flash",
        liteModel = "gemini-3.8-flash",
        chatModels = listOf("gemini-3.8-flash", "gemini-4-argon", "gemini-4-hydrogen", "gemini-flash-latest"),
        chatVision = true,
        consoleUrl = "https://aistudio.google.com/",
        keyPageUrl = "https://aistudio.google.com/app/apikey",
        priceHint = "最新：gemini-4-argon 旗舰 / gemini-3.8-flash 最新 Flash 稳定版 / gemini-flash-latest 自动跟随 Google 最新 Flash。已移除弃用的 2.5 系列。需要能访问 Google 的网络。",
        steps = listOf("海外网络打开 Google AI Studio。", "Get API key 创建 AIza 密钥。", "粘贴到下方，点「一键测通」。")
    ),
    ProviderPreset(
        kind = ProviderKind.CUSTOM,
        title = "自定义",
        tag = "OpenAI",
        subtitle = "兼容接口",
        baseUrl = "",
        chatModel = "",
        liteModel = "",
        chatModels = emptyList(),
        chatVision = true,
        consoleUrl = "",
        keyPageUrl = "",
        priceHint = "填任意 OpenAI 兼容服务的 Base URL（不带 /chat/completions）和模型名。",
        steps = listOf("下方「接口地址」填服务商给的 .../v1 地址。", "填模型名和对应 Key，点「一键测通」。")
    )
)

data class AppSettings(
    val presetKind: String = ProviderKind.ZHIPU.name,
    val baseUrl: String = PROVIDER_PRESETS[0].baseUrl,
    val chatModel: String = PROVIDER_PRESETS[0].chatModel,
    val liteModel: String = PROVIDER_PRESETS[0].liteModel,
    val priceInPerM: Double = 0.8,   // 元 / 百万 Token（默认自动按当前模型官方价填入）
    val priceOutPerM: Double = 2.8,
    val priceCustom: Boolean = false, // true = 用户手动自定义单价；false = 自动跟随模型官方价
    // 液态玻璃 & 纯色质感
    val glassStrength: Float = 0.88f,
    val glassBlur: Float = 28f,
    val glassRefraction: Float = 26f,
    val glassTintAlpha: Float = 0.80f,
    val glassChromatic: Boolean = true,
    val glassDepth: Boolean = true,
    val glassCorner: Float = 26f,
    val ambientStyle: Int = 0,          // 0 纯色 1 低饱和暖雾 2 清透浅蓝灰 3 相册壁纸
    val ambientImagePath: String = "",
    val chatBgPreset: Int = 0,          // 0 跟随全局 1 纯白 2 浅灰 3 浅蓝灰 4 纯黑 5 自定义图片
    val chatBgImagePath: String = "",
    val chatBgOverlay: Float = 0.12f,
    val themeIndex: Int = 0,          // 0 Ins浅灰白 1 纯黑深色 2 纯白极简 3 石墨灰黑
    val paperGrain: Boolean = false,
    val onboardDone: Boolean = false,
    // 省 Token
    val tokenSaver: Boolean = true,
    val maxHistoryTurns: Int = 12,
    val maxMemoriesInPrompt: Int = 6,
    val maxStyleExamples: Int = 4,
    val useLiteForChores: Boolean = true,
    // 语音
    val ttsPreferPc: Boolean = true,
    val pcBaseUrl: String = "http://192.168.1.100:8765",
    val ttsSpeed: Float = 1.0f,
    val autoVoice: Int = 1,           // 0 不自动 1 偶尔 2 经常（用户也可在聊天页临时改）
    val voiceWarningAccepted: Boolean = false,
    val voiceConsentVer: Int = 0,     // 2 = 已签署含禁止不知情克隆/商用免责的新版协议
    val ttsNumSteps: Int = 8,         // ZipVoice 推理步数（8 步比 4 步明显更少金属电音）
    val ttsPitchSemi: Float = 0.0f,   // 音调微调（半音，-4 ~ +4），用于校准克隆音调或唱歌调 key
    // 听歌
    val musicDuck: Boolean = true,
    // 拟真聊天手感与触发
    val shortBubble: Boolean = true,          // 短气泡分段连发
    val bubbleTypingDelay: Boolean = true,    // 模拟打字间隔依次弹出
    val cleanStageActions: Boolean = true,    // 洗掉 *星号动作* 星号旁白
    val innerThought: Boolean = true,         // 允许输出内心戏并折叠展示（不进 TTS）
    val memeEnabled: Boolean = true,          // 允许 TA 调用本地表情包库
    val timeReminderGapMin: Int = 60,         // 距上次说话超过多少分钟注入时间提醒（0=关）
    val summaryEnabled: Boolean = true,       // 滚动摘要记忆
    val summaryEveryMsgs: Int = 16,           // 每新增多少条聊天滚动更新一次摘要
    val worldBookEnabled: Boolean = true,
    // 手机本地克隆推理
    val localTtsProvider: String = "cpu",     // cpu | nnapi（当前 sherpa 预编译包未启用 NNAPI，自动回落 CPU）
    val localTtsThreads: Int = 6,
    val diaryHour: Int = 23,
    val diaryMinute: Int = 45,
    val followSystemTheme: Boolean = false,
    val vectorRecallEnabled: Boolean = true,   // 本地 bge 向量召回原话（模型就绪后生效）
    val vectorThreshold: Float = 0.38f,
    val vectorTopK: Int = 4,
    // 克制版主动消息（默认关，用户明确开启）
    val proactiveMinMin: Int = 60,
    val proactiveMaxMin: Int = 240,
    val proactiveQuietStart: Int = 1,
    val proactiveQuietEnd: Int = 8,
    val proactiveMaxUnanswered: Int = 4
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("presetKind", presetKind); put("baseUrl", baseUrl); put("chatModel", chatModel); put("liteModel", liteModel)
        put("priceInPerM", priceInPerM); put("priceOutPerM", priceOutPerM); put("priceCustom", priceCustom)
        put("glassStrength", glassStrength.toDouble()); put("glassBlur", glassBlur.toDouble()); put("glassRefraction", glassRefraction.toDouble())
        put("glassTintAlpha", glassTintAlpha.toDouble()); put("glassChromatic", glassChromatic); put("glassDepth", glassDepth)
        put("glassCorner", glassCorner.toDouble()); put("themeIndex", themeIndex); put("paperGrain", paperGrain); put("onboardDone", onboardDone)
        put("ambientStyle", ambientStyle); put("ambientImagePath", ambientImagePath)
        put("chatBgPreset", chatBgPreset); put("chatBgImagePath", chatBgImagePath); put("chatBgOverlay", chatBgOverlay.toDouble())
        put("tokenSaver", tokenSaver); put("maxHistoryTurns", maxHistoryTurns); put("maxMemoriesInPrompt", maxMemoriesInPrompt)
        put("maxStyleExamples", maxStyleExamples); put("useLiteForChores", useLiteForChores)
        put("ttsPreferPc", ttsPreferPc); put("pcBaseUrl", pcBaseUrl); put("ttsSpeed", ttsSpeed.toDouble()); put("autoVoice", autoVoice)
        put("voiceWarningAccepted", voiceWarningAccepted); put("voiceConsentVer", voiceConsentVer)
        put("ttsNumSteps", ttsNumSteps); put("ttsPitchSemi", ttsPitchSemi.toDouble()); put("musicDuck", musicDuck)
        put("shortBubble", shortBubble); put("bubbleTypingDelay", bubbleTypingDelay)
        put("cleanStageActions", cleanStageActions); put("innerThought", innerThought); put("memeEnabled", memeEnabled)
        put("timeReminderGapMin", timeReminderGapMin); put("summaryEnabled", summaryEnabled); put("summaryEveryMsgs", summaryEveryMsgs)
        put("worldBookEnabled", worldBookEnabled); put("localTtsProvider", localTtsProvider); put("localTtsThreads", localTtsThreads)
        put("diaryHour", diaryHour); put("diaryMinute", diaryMinute)
        put("followSystemTheme", followSystemTheme); put("vectorRecallEnabled", vectorRecallEnabled)
        put("vectorThreshold", vectorThreshold.toDouble()); put("vectorTopK", vectorTopK)
        put("proactiveMinMin", proactiveMinMin); put("proactiveMaxMin", proactiveMaxMin)
        put("proactiveQuietStart", proactiveQuietStart); put("proactiveQuietEnd", proactiveQuietEnd)
        put("proactiveMaxUnanswered", proactiveMaxUnanswered)
    }

    companion object {
        fun fromJson(o: JSONObject): AppSettings {
            val d = AppSettings()
            return AppSettings(
                presetKind = o.optString("presetKind", d.presetKind),
                baseUrl = o.optString("baseUrl", d.baseUrl),
                chatModel = o.optString("chatModel", d.chatModel),
                liteModel = o.optString("liteModel", d.liteModel),
                priceInPerM = o.optDouble("priceInPerM", d.priceInPerM),
                priceOutPerM = o.optDouble("priceOutPerM", d.priceOutPerM),
                priceCustom = o.optBoolean("priceCustom", d.priceCustom),
                glassStrength = o.optDouble("glassStrength", d.glassStrength.toDouble()).toFloat(),
                glassBlur = o.optDouble("glassBlur", d.glassBlur.toDouble()).toFloat(),
                glassRefraction = o.optDouble("glassRefraction", d.glassRefraction.toDouble()).toFloat(),
                glassTintAlpha = o.optDouble("glassTintAlpha", d.glassTintAlpha.toDouble()).toFloat(),
                glassChromatic = o.optBoolean("glassChromatic", d.glassChromatic),
                glassDepth = o.optBoolean("glassDepth", d.glassDepth),
                glassCorner = o.optDouble("glassCorner", d.glassCorner.toDouble()).toFloat(),
                ambientStyle = o.optInt("ambientStyle", d.ambientStyle),
                ambientImagePath = o.optString("ambientImagePath", d.ambientImagePath),
                chatBgPreset = o.optInt("chatBgPreset", d.chatBgPreset),
                chatBgImagePath = o.optString("chatBgImagePath", d.chatBgImagePath),
                chatBgOverlay = o.optDouble("chatBgOverlay", d.chatBgOverlay.toDouble()).toFloat(),
                themeIndex = o.optInt("themeIndex", d.themeIndex),
                paperGrain = o.optBoolean("paperGrain", d.paperGrain),
                onboardDone = o.optBoolean("onboardDone", d.onboardDone),
                tokenSaver = o.optBoolean("tokenSaver", d.tokenSaver),
                maxHistoryTurns = o.optInt("maxHistoryTurns", d.maxHistoryTurns),
                maxMemoriesInPrompt = o.optInt("maxMemoriesInPrompt", d.maxMemoriesInPrompt),
                maxStyleExamples = o.optInt("maxStyleExamples", d.maxStyleExamples),
                useLiteForChores = o.optBoolean("useLiteForChores", d.useLiteForChores),
                ttsPreferPc = o.optBoolean("ttsPreferPc", d.ttsPreferPc),
                pcBaseUrl = o.optString("pcBaseUrl", d.pcBaseUrl),
                ttsSpeed = o.optDouble("ttsSpeed", d.ttsSpeed.toDouble()).toFloat(),
                autoVoice = o.optInt("autoVoice", d.autoVoice),
                voiceWarningAccepted = o.optBoolean("voiceWarningAccepted", d.voiceWarningAccepted),
                voiceConsentVer = o.optInt("voiceConsentVer", d.voiceConsentVer),
                ttsNumSteps = o.optInt("ttsNumSteps", d.ttsNumSteps),
                ttsPitchSemi = o.optDouble("ttsPitchSemi", d.ttsPitchSemi.toDouble()).toFloat(),
                musicDuck = o.optBoolean("musicDuck", d.musicDuck),
                shortBubble = o.optBoolean("shortBubble", d.shortBubble),
                bubbleTypingDelay = o.optBoolean("bubbleTypingDelay", d.bubbleTypingDelay),
                cleanStageActions = o.optBoolean("cleanStageActions", d.cleanStageActions),
                innerThought = o.optBoolean("innerThought", d.innerThought),
                memeEnabled = o.optBoolean("memeEnabled", d.memeEnabled),
                timeReminderGapMin = o.optInt("timeReminderGapMin", d.timeReminderGapMin),
                summaryEnabled = o.optBoolean("summaryEnabled", d.summaryEnabled),
                summaryEveryMsgs = o.optInt("summaryEveryMsgs", d.summaryEveryMsgs),
                worldBookEnabled = o.optBoolean("worldBookEnabled", d.worldBookEnabled),
                localTtsProvider = o.optString("localTtsProvider", d.localTtsProvider),
                localTtsThreads = o.optInt("localTtsThreads", d.localTtsThreads),
                diaryHour = o.optInt("diaryHour", d.diaryHour),
                diaryMinute = o.optInt("diaryMinute", d.diaryMinute),
                followSystemTheme = o.optBoolean("followSystemTheme", d.followSystemTheme),
                vectorRecallEnabled = o.optBoolean("vectorRecallEnabled", d.vectorRecallEnabled),
                vectorThreshold = o.optDouble("vectorThreshold", d.vectorThreshold.toDouble()).toFloat(),
                vectorTopK = o.optInt("vectorTopK", d.vectorTopK),
                proactiveMinMin = o.optInt("proactiveMinMin", d.proactiveMinMin),
                proactiveMaxMin = o.optInt("proactiveMaxMin", d.proactiveMaxMin),
                proactiveQuietStart = o.optInt("proactiveQuietStart", d.proactiveQuietStart),
                proactiveQuietEnd = o.optInt("proactiveQuietEnd", d.proactiveQuietEnd),
                proactiveMaxUnanswered = o.optInt("proactiveMaxUnanswered", d.proactiveMaxUnanswered)
            )
        }
    }
}

data class CharacterProfile(
    val id: String,
    val name: String,
    val relation: String = "",
    val colorSeed: Int = 0,
    val speakerTa: String = "",
    val speakerMe: String = "",
    val notes: String = "",
    val personaJson: String = "",
    val summary: String = "",
    val catchphrases: List<String> = emptyList(),
    val samples: List<String> = emptyList(),
    val refAudioPath: String = "",
    val refText: String = "",
    val voiceConsentAt: Long = 0L,
    val voiceEnabled: Boolean = false,
    val usePcVoice: Boolean = true,
    val memoryMode: Int = 2,          // 0 关闭 1 只读 2 读写
    val summaryFrozen: Boolean = false,
    val diaryEnabled: Boolean = true,
    val proactiveEnabled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("relation", relation); put("colorSeed", colorSeed)
        put("speakerTa", speakerTa); put("speakerMe", speakerMe); put("notes", notes); put("personaJson", personaJson)
        put("summary", summary); put("catchphrases", JSONArray(catchphrases)); put("samples", JSONArray(samples))
        put("refAudioPath", refAudioPath); put("refText", refText); put("voiceConsentAt", voiceConsentAt)
        put("voiceEnabled", voiceEnabled); put("usePcVoice", usePcVoice); put("memoryMode", memoryMode)
        put("summaryFrozen", summaryFrozen); put("diaryEnabled", diaryEnabled)
        put("proactiveEnabled", proactiveEnabled); put("createdAt", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = CharacterProfile(
            id = o.getString("id"), name = o.getString("name"), relation = o.optString("relation", ""),
            colorSeed = o.optInt("colorSeed", 0), speakerTa = o.optString("speakerTa", ""), speakerMe = o.optString("speakerMe", ""),
            notes = o.optString("notes", ""), personaJson = o.optString("personaJson", ""), summary = o.optString("summary", ""),
            catchphrases = o.optJSONArray("catchphrases").toStrList(), samples = o.optJSONArray("samples").toStrList(),
            refAudioPath = o.optString("refAudioPath", ""), refText = o.optString("refText", ""),
            voiceConsentAt = o.optLong("voiceConsentAt", 0L), voiceEnabled = o.optBoolean("voiceEnabled", false),
            usePcVoice = o.optBoolean("usePcVoice", true), memoryMode = o.optInt("memoryMode", 2),
            summaryFrozen = o.optBoolean("summaryFrozen", false),             diaryEnabled = o.optBoolean("diaryEnabled", true),
            proactiveEnabled = o.optBoolean("proactiveEnabled", false),
            createdAt = o.optLong("createdAt")
        )
    }
}

fun JSONArray?.toStrList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).map { optString(it, "") }.filter { it.isNotBlank() }
}

data class ChatMessage(
    val id: String,
    val characterId: String,
    val role: String,        // user | assistant
    val kind: String = "text", // text | voice | image
    val text: String,
    val audioPath: String = "",
    val durationSec: Int = 0,
    val emotion: String = "",
    val imagePath: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val innerThought: String = ""
)

data class MemoryItem(
    val id: String,
    val characterId: String,
    val content: String,
    val category: String = "片段",
    val pinned: Boolean = false,
    val enabled: Boolean = true,
    val source: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

data class BatchRecord(
    val id: String,
    val characterId: String,
    val label: String,
    val added: Int,
    val skipped: Int,
    val createdAt: Long = System.currentTimeMillis()
)

data class ParsedLine(
    val sender: String,
    val timestamp: Long,
    val content: String,
    val side: String = "text" // text / left / right
)

data class StickerItem(
    val id: String,
    val tag: String,
    val path: String,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

data class WorldEntry(
    val id: String,
    val characterId: String = "",     // 空字符串表示全局世界书，所有角色可用
    val title: String = "",
    val keys: String = "",            // 触发关键词，逗号/顿号分隔
    val content: String = "",
    val constant: Boolean = false,
    val scanDepth: Int = 4,           // 只扫描最近 N 条消息
    val atDepth: Int = 0,             // 0 = 放 system 设定区；>0 = 插到倒数第 N 条附近深度注入
    val sticky: Int = 0,              // 命中后额外连续保留多少轮
    val cooldown: Int = 0,            // 结束后冷却多少轮不触发
    val probability: Int = 100,       // 触发概率 0-100
    val enabled: Boolean = true,
    val priority: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

data class SummaryVersion(
    val id: String,
    val characterId: String,
    val content: String,
    val lastMessageId: String = "",
    val lastMsgTime: Long = 0L,
    val msgCount: Int = 0,
    val active: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

data class DiaryItem(
    val id: String,
    val characterId: String,
    val date: String,                 // yyyy-MM-dd
    val title: String,
    val content: String,
    val mood: String = "",
    val msgCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)
