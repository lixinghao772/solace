package com.yuwen.app.data

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.yuwen.app.music.LocalMusicPlayer
import java.io.File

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
    val incomingShares = mutableStateOf<List<IncomingShare>>(emptyList())
    val toastMessage = mutableStateOf<String?>(null)
    val targetCharForImport = mutableStateOf("")
    val pendingDraft = mutableStateOf<Pair<String, String>?>(null)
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
        // 0.3.0：旧版把玻璃默认成了 0（死白卡片），升级后自动切到真实液态玻璃默认档
        if (sp.getInt("cfg_schema", 1) < 4) {
            loaded = loaded.copy(glassStrength = 0.95f, glassBlur = 6f, glassRefraction = 56f, glassTintAlpha = 0.05f, glassChromatic = true, glassDepth = true, ambientStyle = 0, chatBgPreset = 0)
            sp.edit().putInt("cfg_schema", 4).putString(KEY_JSON, loaded.toJson().toString()).apply()
        }
        settings.value = loaded
        pendingPills.value = try {
            val po = org.json.JSONObject(sp.getString("pills_json", "{}") ?: "{}")
            po.keys().asSequence().associateWith { po.optString(it, "") }.filterValues { it.isNotBlank() }
        } catch (_: Exception) { emptyMap() }
        apiKey.value = KeystoreCrypto.readApiKey(appContext)
        refreshCharacters()
        LocalMusicPlayer.init(appContext)
        com.yuwen.app.reply.ReplyBotStore.init(appContext)
    }

    fun saveSettings(s: AppSettings) {
        settings.value = s
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putString(KEY_JSON, s.toJson().toString()).apply()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = saveSettings(transform(settings.value))

    fun setApiKey(key: String) {
        KeystoreCrypto.saveApiKey(appContext, key)
        apiKey.value = key.trim()
    }

    fun refreshCharacters() {
        if (::db.isInitialized) characters.value = db.getCharacters()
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
        updateSettings { it.copy(voiceWarningAccepted = true) }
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
