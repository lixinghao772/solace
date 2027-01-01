package com.yuwen.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API Key 用 Android 系统硬件/密钥库加密的本地 AES-GCM 存储，明文不落 SharedPreferences。 */
object KeystoreCrypto {
    private const val ALIAS = "yuwen_master_key_v1"
    private const val PREFS = "yuwen_secure_prefs"
    private const val KEY_API = "api_key_enc"
    private const val KEY_IV = "api_key_iv"

    private fun getKey(context: android.content.Context): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun saveApiKey(context: android.content.Context, plain: String) {
        val prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        if (plain.isBlank()) {
            prefs.edit().remove(KEY_API).remove(KEY_IV).apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getKey(context))
        val enc = cipher.doFinal(plain.trim().toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_API, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun readApiKey(context: android.content.Context): String {
        val prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val encS = prefs.getString(KEY_API, null) ?: return ""
        val ivS = prefs.getString(KEY_IV, null) ?: return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getKey(context), GCMParameterSpec(128, Base64.decode(ivS, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encS, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }
}
