package com.yuwen.app.data

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.yuwen.app.music.LocalMusicPlayer
import java.io.File
import kotlinx.coroutines.launch

data class IncomingShare(val label: String, val lines: List<ParsedLine>, val rawUriName: String)

object SettingsRepo {
    private const val PREF_NAME = "yuwen_app_settings_v1"
    private const val KEY_JSON = "settings_json"
    private lateinit var appContext: Context
    val app: Context get() = appContext

    val settings = mutableStateOf(AppSettings())
    val apiKey = mutableStateOf("")
    val characters = mutableStateOf<List<CharacterProfile>>(emptyList())
    val dataVersion = mutableIntStateOf(0)
    val usageVersion = mutableIntStateOf(0)
    val incomingShares = mutableStateOf<List<IncomingShare>>(emptyList())
    val toastMessage = mutableStateOf<String?>(null)
    val targetCharForImport = mutableStateOf("")
    val pendingDraft = mutableStateOf<Pair<String, String>?>(null)
    val pendingShareText = mutableStateOf<String?>(null)
    val pendingPills = mutableStateOf<Map<String, String>>(emptyMap())

    fun consumeDraft(charId: String): String {
        val p = pendingDraft.value
        return if (p != null && p.first == charId) { pendingDraft.value = null; p.second } else ""
    }

    lateinit var db: YuwenDb
        private set

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        db = YuwenDb(appContext)
        val sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = sp.getString(KEY_JSON, null)
        var loaded = try { if (json != null) AppSettings.fromJson(org.json.JSONObject(json)) else AppSettings() } catch (_: Exception) { AppSettings() }
        // 0.5.0：迁移全局液态玻璃参数、纯白底，并把旧版过期模型强制切到当前最新型号
        if (sp.getInt("cfg_schema", 1) < 5) {
            loaded = loaded.copy(
                chatModel = migrateLegacyModel(loaded.chatModel),
                liteModel = migrateLegacyModel(loaded.liteModel),
                glassStrength = 1f, glassBlur = 4f, glassRefraction = 36f,
                glassTintAlpha = 0.05f, glassChromatic = true, glassDepth = true
            )
            sp.edit().putInt("cfg_schema", 5).putString(KEY_JSON, loaded.toJson().toString()).commit()
        }
        if (sp.getInt("cfg_schema", 1) < 6) {
            loaded = loaded.copy(
                glassStrength = 0.88f, glassBlur = 24f, glassRefraction = 26f,
                glassTintAlpha = 0.68f, glassChromatic = true, glassDepth = true
            )
            sp.edit().putInt("cfg_schema", 6).putString(KEY_JSON, loaded.toJson().toString()).commit()
        }
        if (sp.getInt("cfg_schema", 1) < 7) {
            loaded = loaded.copy(
                glassStrength = 0.88f, glassBlur = 28f, glassRefraction = 26f,
                glassTintAlpha = 0.80f, glassChromatic = true, glassDepth = true
            )
            sp.edit().putInt("cfg_schema", 7).putString(KEY_JSON, loaded.toJson().toString()).commit()
        }
        if (sp.getInt("cfg_schema", 1) < 8) {
            val q = PricingCatalog.quote(loaded.chatModel, loaded.baseUrl)
            loaded = loaded.copy(
                priceInPerM = q?.inPerM ?: loaded.priceInPerM.takeIf { loaded.priceCustom && it >= 0 } ?: 0.8,
                priceOutPerM = q?.outPerM ?: loaded.priceOutPerM.takeIf { loaded.priceCustom && it >= 0 } ?: 2.8,
                priceCustom = false,
                ttsNumSteps = 8
            )
            sp.edit().putInt("cfg_schema", 8).putString(KEY_JSON, loaded.toJson().toString()).commit()
        }
        settings.value = loaded
        runCatching { db.backfillTokenLedgerOnce() }
        pendingPills.value = try {
            val po = org.json.JSONObject(sp.getString("pills_json", "{}") ?: "{}")
            po.keys().asSequence().associateWith { po.optString(it, "") }.filterValues { it.isNotBlank() }
        } catch (_: Exception) { emptyMap() }
        apiKey.value = KeystoreCrypto.readApiKey(appContext)
        refreshCharacters()
        LocalMusicPlayer.init(appContext)
        com.yuwen.app.reply.ReplyBotStore.init(appContext)
    }

    private val saveScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    @Volatile private var saveJob: kotlinx.coroutines.Job? = null

    private fun migrateLegacyModel(m: String): String = when (m.trim()) {
        "glm-4.6v-flash", "glm-4.7-flash", "glm-4.7-flashx", "glm-4.5-flash", "glm-4-flash" -> "glm-5.3-flash"
        "kimi-k2.6", "kimi-k2.5", "kimi-latest", "moonshot-v1-8k" -> "kimi-k3.2-flash"
        "qwen-flash" -> "qwen3.8-flash"
        "doubao-seed-1-6-flash-250828", "doubao-seed-1-6-250615" -> "doubao-seed-2-2-turbo-261215"
        "gemini-2.5-flash", "gemini-2.5-flash-lite" -> "gemini-3.8-flash"
        "gemini-2.5-pro" -> "gemini-4-argon"
        "Qwen/Qwen2.5-7B-Instruct", "Qwen/Qwen3-VL-8B-Instruct" -> "deepseek-ai/DeepSeek-V4.1-Flash"
        "hy3", "hy-role" -> "hy4-flash"
        else -> m
    }

    fun saveSettings(s: AppSettings) {
        settings.value = s
        val snapshot = s.toJson().toString()
        // 滑块连续拖动时只更新内存态，落盘防抖到停止操作后 150ms，杜绝主线程 IO 卡顿
        saveJob?.cancel()
        val spRef = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        saveJob = saveScope.launch {
            kotlinx.coroutines.delay(150)
            spRef.edit().putString(KEY_JSON, snapshot).apply()
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = saveSettings(transform(settings.value))

    fun setApiKey(key: String) {
        KeystoreCrypto.saveApiKey(appContext, key)
        apiKey.value = key.trim()
    }

    fun refreshCharacters() {
        if (::db.isInitialized) characters.value = db.getCharacters()
    }

    fun saveCharacterSampleOnly(c: CharacterProfile?, wavPath: String, refText: String) {
        if (c == null) return
        val fresh = db.getCharacter(c.id) ?: c
        saveCharacter(fresh.copy(refAudioPath = wavPath, refText = refText.ifBlank { fresh.refText }))
        bumpData()
    }

    fun bumpData() { dataVersion.intValue++ }

    fun saveCharacter(c: CharacterProfile) {
        db.upsertCharacter(c)
        refreshCharacters()
        bumpData()
    }

    fun importParsedBatch(charId: String, label: String, lines: List<ParsedLine>): BatchRecord {
        val r = db.insertRawBatch(charId, label, lines)
        refreshCharacters()
        bumpData()
        return r
    }

    fun importImageToPrivate(context: Context, uri: android.net.Uri): String? {
        return try {
            val dir = File(context.filesDir, "chat_images").apply { mkdirs() }
            val out = File(dir, "img_${System.currentTimeMillis()}_${(1000..9999).random()}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                val raw = android.graphics.BitmapFactory.decodeStream(input) ?: return null
                val maxSide = 1024f
                val scale = minOf(1f, maxSide / maxOf(raw.width, raw.height))
                val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
                out.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
            } ?: return null
            out.absolutePath
        } catch (_: Exception) { null }
    }

    /** 把相册选中的壁纸复制到应用私有目录，避免相册权限过期后图片丢失。 */
    fun importBackgroundImageToPrivate(context: Context, uri: android.net.Uri, sub: String): String? {
        return try {
            val dir = File(context.filesDir, "wallpapers").apply { mkdirs() }
            val out = File(dir, "${sub}_${System.currentTimeMillis()}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                val raw = android.graphics.BitmapFactory.decodeStream(input) ?: return null
                val maxSide = 1800f
                val scale = minOf(1f, maxSide / maxOf(raw.width, raw.height))
                val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
                out.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
                if (scaled !== raw) scaled.recycle()
                raw.recycle()
            } ?: return null
            out.absolutePath
        } catch (_: Exception) { null }
    }

    fun imageToBase64Jpeg(path: String): String? = try {
        val raw = android.graphics.BitmapFactory.decodeFile(path) ?: return null
        val scale = minOf(1f, 900f / maxOf(raw.width, raw.height))
        val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
        val baos = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos)
        android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
    } catch (_: Exception) { null }

    fun recordVoiceConsent() {
        updateSettings { it.copy(voiceWarningAccepted = true, voiceConsentVer = 2) }
    }

    fun nowMillis(): Long = System.currentTimeMillis()

    fun setPill(charId: String, text: String) {
        pendingPills.value = if (text.isBlank()) pendingPills.value - charId else pendingPills.value + (charId to text.trim())
        persistPills()
    }

    fun clearPill(charId: String) { setPill(charId, "") }

    private fun persistPills() {
        val o = org.json.JSONObject()
        pendingPills.value.forEach { (k, v) -> o.put(k, v) }
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putString("pills_json", o.toString()).apply()
    }
}
