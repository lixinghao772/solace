package com.yuwen.app.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class LlmTurn(val role: String, val text: String, val imagesB64: List<String> = emptyList())
data class LlmResult(val text: String, val promptTokens: Int, val completionTokens: Int)
data class ModelInfo(val id: String, val visionHint: Boolean)

object LlmClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(150, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun normalizeBase(url: String): String {
        var u = url.trim().trimEnd('/')
        if (u.endsWith("/chat/completions")) u = u.removeSuffix("/chat/completions")
        return u.trimEnd('/')
    }

    private fun friendlyError(code: Int, body: String): String {
        val msg = try {
            val o = JSONObject(body)
            val e = o.optJSONObject("error")
            e?.optString("message")?.takeIf { it.isNotBlank() } ?: o.optString("msg").ifBlank { o.optString("message") }
        } catch (_: Exception) { "" }
        return when (code) {
            401 -> "401 Key 无效或未填对。请检查是否复制完整、没有多余空格（$msg）"
            403 -> "403 权限不足或未实名/未开通该模型。国内平台请确认已实名并开通模型。（$msg）"
            404 -> "404 接口地址或模型名不对。地址应为 .../v4 或 .../v1（不带 /chat/completions），或点「拉取可用模型」。（$msg）"
            429 -> "429 触发免费模型限流（免费 Flash 常限并发 1）。稍等几秒即可，App 已自动重试过。（$msg）"
            in 500..599 -> "$code 平台服务繁忙，请稍后重试。（$msg）"
            else -> "HTTP $code：${if (msg.isBlank()) body.take(300) else msg}"
        }
    }

    suspend fun listModels(baseUrl: String, apiKey: String): Result<List<ModelInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "请先填入 API Key" }
            val url = normalizeBase(baseUrl) + "/models"
            val req = Request.Builder().url(url).header("Authorization", "Bearer ${apiKey.trim()}").get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException(friendlyError(resp.code, body))
                val arr = JSONObject(body).optJSONArray("data") ?: JSONArray()
                val list = mutableListOf<ModelInfo>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val low = id.lowercase()
                    val vision = listOf("vl", "vision", "-v-", "4.6v", "4v", "4.5v", "omni", "seed", "gemini", "flash").any { low.contains(it) } && !low.contains("image") && !low.contains("embedding") && !low.contains("tts") && !low.contains("whisper")
                    if (!low.contains("embed") && !low.contains("tts") && !low.contains("image") && !low.contains("video") && !low.contains("cogview") && !low.contains("cogvideo")) {
                        list.add(ModelInfo(id, vision))
                    }
                }
                list.distinctBy { it.id }.sortedByDescending { it.visionHint }
            }
        }
    }

    suspend fun chat(
        settings: AppSettings,
        apiKey: String,
        turns: List<LlmTurn>,
        useLite: Boolean = false,
        temperature: Double = 0.8,
        maxTokens: Int = 2048,
        disableThinking: Boolean = false
    ): Result<LlmResult> = withContext(Dispatchers.IO) {
        var lastErr: Exception? = null
        val attempts = 3
        for (attempt in 0 until attempts) {
            try {
                val res = doChatOnce(settings, apiKey, turns, useLite, temperature, maxTokens, disableThinking)
                recordLedger(settings, useLite, res)
                return@withContext Result.success(res)
            } catch (e: Exception) {
                lastErr = e
                val m = e.message.orEmpty()
                val retryable = m.contains("429") || m.contains("HTTP 5") || m.contains("服务繁忙") || e is java.io.IOException
                if (retryable && attempt < attempts - 1) {
                    delay((3500L * (attempt + 1)))
                } else break
            }
        }
        return@withContext Result.failure(lastErr ?: IllegalStateException("未知网络错误"))
    }

    /** 按厂商官方约束拼装请求体（Kimi K3 锁 temperature=1.0、DeepSeek/混元默认开思考需关闭等）。 */
    private fun buildRequestBody(
        settings: AppSettings, turns: List<LlmTurn>, model: String,
        temperature: Double, maxTokens: Int, disableThinking: Boolean, stream: Boolean, includeStreamUsage: Boolean = true
    ): okhttp3.RequestBody {
        val arr = JSONArray()
        for (t in turns) {
            val o = JSONObject().put("role", t.role)
            if (t.imagesB64.isEmpty()) {
                o.put("content", t.text)
            } else {
                val c = JSONArray().put(JSONObject().put("type", "text").put("text", t.text))
                for (b64 in t.imagesB64) {
                    c.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                }
                o.put("content", c)
            }
            arr.put(o)
        }
        val base = normalizeBase(settings.baseUrl).lowercase()
        val mLow = model.lowercase()
        val body = JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("max_tokens", if (model.startsWith("glm-5")) maxOf(maxTokens, 3072) else maxTokens)
            .put("stream", stream)
        if (stream && includeStreamUsage) body.put("stream_options", JSONObject().put("include_usage", true))

        when {
            base.contains("aliyuncs.com") -> {
                body.put("temperature", temperature)
                if (disableThinking || !mLow.contains("max")) body.put("enable_thinking", false)
            }
            base.contains("bigmodel.cn") || base.contains("z.ai") -> {
                body.put("temperature", temperature)
                if (mLow.startsWith("glm-5")) {
                    // GLM-5.x 官方仅允许 thinking.type=enabled，reasoning_effort 支持 low/high/max
                    body.put("thinking", JSONObject().put("type", "enabled").put("clear_thinking", true))
                    body.put("reasoning_effort", "low")
                } else if (disableThinking) {
                    body.put("thinking", JSONObject().put("type", "disabled"))
                }
            }
            base.contains("moonshot") || mLow.startsWith("kimi-") -> {
                if (mLow.startsWith("kimi-k3")) body.put("reasoning_effort", "low") else body.put("temperature", temperature)
            }
            base.contains("deepseek.com") || mLow in listOf("deepseek-flash", "deepseek-v4-pro", "deepseek-chat") -> {
                body.put("temperature", temperature)
                if (disableThinking || mLow == "deepseek-flash") body.put("thinking", JSONObject().put("type", "disabled"))
            }
            base.contains("tencentmaas") -> {
                body.put("temperature", temperature)
                if (!mLow.contains("role") && (disableThinking || mLow == "hy4-flash" || mLow == "hy4")) {
                    body.put("thinking", JSONObject().put("type", "disabled"))
                }
            }
            base.contains("volces.com") || mLow.startsWith("doubao-") -> {
                body.put("temperature", temperature)
                if (!mLow.contains("character")) body.put("thinking", JSONObject().put("type", "disabled"))
            }
            base.contains("generativelanguage") -> {
                body.put("temperature", temperature)
                if (disableThinking) body.put("reasoning_effort", "low")
            }
            base.contains("siliconflow") -> {
                body.put("temperature", temperature)
                if (mLow.contains("deepseek-v4")) body.put("thinking", JSONObject().put("type", "disabled"))
            }
            else -> body.put("temperature", temperature)
        }
        return body.toString().toRequestBody(JSON_MEDIA)
    }

    private fun doChatOnce(
        settings: AppSettings, apiKey: String, turns: List<LlmTurn>,
        useLite: Boolean, temperature: Double, maxTokens: Int, disableThinking: Boolean
    ): LlmResult {
        require(apiKey.isNotBlank()) { "还没有填写 API Key。请到「我的 → 模型接口」粘贴 Key 并测通。" }
        require(settings.baseUrl.isNotBlank()) { "接口地址为空" }
        val model = (if (useLite && settings.liteModel.isNotBlank()) settings.liteModel else settings.chatModel).trim()
        require(model.isNotBlank()) { "模型名称为空" }

        val bodyJson = buildRequestBody(settings, turns, model, temperature, maxTokens, disableThinking, stream = false)

        val req = Request.Builder()
            .url(normalizeBase(settings.baseUrl) + "/chat/completions")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(bodyJson)
            .build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(friendlyError(resp.code, raw))
            val root = JSONObject(raw)
            val choice = root.optJSONArray("choices")?.optJSONObject(0)
                ?: throw IllegalStateException("接口返回缺少 choices：${raw.take(240)}")
            val msg = choice.optJSONObject("message") ?: JSONObject()
            var content = msg.optString("content", "")
            if (content.isBlank() && msg.opt("content") is JSONArray) {
                val ca = msg.optJSONArray("content")!!
                val sb = StringBuilder()
                for (i in 0 until ca.length()) sb.append(ca.optJSONObject(i)?.optString("text").orEmpty())
                content = sb.toString()
            }
            if (content.isBlank()) throw IllegalStateException("模型返回了空内容，可能是思考模式占满 max_tokens 或被内容安全拦截。请重试或更换模型。")

            val usage = root.optJSONObject("usage")
            val pt = usage?.optInt("prompt_tokens", 0) ?: 0
            val ct = usage?.optInt("completion_tokens", 0) ?: 0
            val estP = if (pt > 0) pt else estimateTokens(turns.joinToString("\n") { it.text })
            val estC = if (ct > 0) ct else estimateTokens(content)
            return LlmResult(content.trim(), estP, estC)
        }
    }

    /** 流式输出（SSE）。onPartial 收到累计文本，返回最终结果。 */
    suspend fun chatStream(
        settings: AppSettings,
        apiKey: String,
        turns: List<LlmTurn>,
        useLite: Boolean = false,
        temperature: Double = 0.8,
        maxTokens: Int = 2048,
        disableThinking: Boolean = false,
        onPartial: suspend (String) -> Unit
    ): Result<LlmResult> = withContext(Dispatchers.IO) {
        var lastErr: Exception? = null
        for (attempt in 0 until 3) {
            try {
                val res = try {
                    doChatStreamOnce(settings, apiKey, turns, useLite, temperature, maxTokens, disableThinking, true, onPartial)
                } catch (e400: Exception) {
                    if (e400.message.orEmpty().contains("400")) {
                        // 个别平台不支持 stream_options，自动降级重试（不丢对话）
                        doChatStreamOnce(settings, apiKey, turns, useLite, temperature, maxTokens, disableThinking, false, onPartial)
                    } else throw e400
                }
                recordLedger(settings, useLite, res)
                return@withContext Result.success(res)
            } catch (e: Exception) {
                lastErr = e
                val m = e.message.orEmpty()
                val retryable = (m.contains("429") || m.contains("HTTP 5") || e is java.io.IOException)
                if (retryable && attempt < 2) delay(3000L * (attempt + 1)) else break
            }
        }
        return@withContext Result.failure(lastErr ?: IllegalStateException("流式请求失败"))
    }

    private suspend fun doChatStreamOnce(
        settings: AppSettings, apiKey: String, turns: List<LlmTurn>,
        useLite: Boolean, temperature: Double, maxTokens: Int, disableThinking: Boolean,
        includeUsageOpt: Boolean = true,
        onPartial: suspend (String) -> Unit
    ): LlmResult {
        require(apiKey.isNotBlank()) { "还没有填写 API Key。请到「我的 → 模型接口」粘贴 Key 并测通。" }
        val model = (if (useLite && settings.liteModel.isNotBlank()) settings.liteModel else settings.chatModel).trim()
        val bodyJson = buildRequestBody(settings, turns, model, temperature, maxTokens, disableThinking, stream = true, includeStreamUsage = includeUsageOpt)
        val req = Request.Builder().url(normalizeBase(settings.baseUrl) + "/chat/completions")
            .header("Authorization", "Bearer ${apiKey.trim()}").header("Content-Type", "application/json").post(bodyJson).build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body ?: throw IllegalStateException("空响应流")
            if (!resp.isSuccessful) throw IllegalStateException(friendlyError(resp.code, body.string()))
            val sb = StringBuilder()
            var lastEmit = 0L
            var spt = 0
            var sct = 0
            val source = body.source()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                if (payload.isEmpty()) continue
                try {
                    val json = JSONObject(payload)
                    // OpenAI 规范里最后一个 usage 块 choices 为空数组，必须先解析 usage 再跳过空 choices
                    val u = json.optJSONObject("usage")
                    if (u != null) {
                        val p = u.optInt("prompt_tokens", 0)
                        val c = u.optInt("completion_tokens", 0)
                        if (p > 0) spt = p
                        if (c > 0) sct = c
                    }
                    val delta = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                    val piece = delta.optString("content", "")
                    if (piece.isNotEmpty()) {
                        sb.append(piece)
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 90) { lastEmit = now; onPartial(sb.toString()) }
                    }
                } catch (_: Exception) {}
            }
            val full = sb.toString().trim()
            if (full.isBlank()) throw IllegalStateException("流式返回为空")
            onPartial(full)
            val ep = if (spt > 0) spt else estimateTokens(turns.joinToString("\n") { it.text })
            val ec = if (sct > 0) sct else estimateTokens(full)
            return LlmResult(full, ep, ec)
        }
    }

    private fun recordLedger(settings: AppSettings, useLite: Boolean, r: LlmResult) {
        runCatching {
            val model = (if (useLite && settings.liteModel.isNotBlank()) settings.liteModel else settings.chatModel).trim()
            SettingsRepo.db.insertTokenUsage(
                model, if (useLite) "后台杂活" else "对话主模型",
                r.promptTokens.toLong().coerceAtLeast(0), r.completionTokens.toLong().coerceAtLeast(0)
            )
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                SettingsRepo.usageVersion.intValue++
            }
        }
    }

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0; var other = 0
        for (ch in text) {
            if (ch.code in 0x2E80..0x9FFF || ch.code in 0xFF00..0xFFEF) cjk++ else other++
        }
        return cjk + (other / 3.5).toInt() + 4
    }

    fun makeTestImageB64(): String {
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(220, 38, 38))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 204, 21) }
        canvas.drawCircle(100f, 100f, 45f, paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** 已知纯文本型号（这些跳过看图测试，文字通过即算可用）。 */
    private fun isLikelyTextOnly(model: String): Boolean {
        val m = model.lowercase()
        return m in listOf("deepseek-v4-pro", "glm-5.3", "glm-5.2") ||
            m.endsWith("/glm-5.3") || m.contains("deepseek-r1")
    }

    suspend fun testConnection(settings: AppSettings, apiKey: String): Result<String> {
        val t1 = chat(settings, apiKey, listOf(LlmTurn("user", "只回复两个字：在的")), useLite = false, temperature = 0.6, maxTokens = 1024, disableThinking = true)
        if (t1.isFailure) return Result.failure(t1.exceptionOrNull()!!)
        if (isLikelyTextOnly(settings.chatModel)) {
            return Result.success("✓ 文字对话正常：${t1.getOrThrow().text.take(30)}\n当前型号为纯文本模型：日常聊天和自动回复没问题，发图/陪看需换带视觉的型号。")
        }
        val img = makeTestImageB64()
        val t2 = chat(settings, apiKey, listOf(LlmTurn("user", "这张图的大背景色和中间圆点颜色分别是什么？用一句话回答。", listOf(img))), useLite = false, temperature = 0.3, maxTokens = 1024, disableThinking = true)
        return t2.fold(
            onSuccess = { r -> Result.success("✓ 文字对话正常：${t1.getOrThrow().text.take(30)}\n✓ 图片识别正常：${r.text.take(80)}") },
            onFailure = { e -> Result.success("✓ 文字对话正常：${t1.getOrThrow().text.take(30)}\n! 看图测试未通过（该模型可能不支持图片输入）：文字聊天与自动回复可直接用，发图/陪看前请换视觉型号。\n${e.message?.take(120)}") }
        )
    }
}
