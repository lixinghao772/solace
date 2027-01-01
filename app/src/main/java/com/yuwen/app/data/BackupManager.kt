package com.yuwen.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object BackupManager {
    private val TABLES = listOf("characters", "raw_msgs", "batches", "messages", "memories", "stickers", "world_entries", "summaries", "memory_blacklist", "diaries")
    private val ASSET_DIRS = listOf("chat_images", "stickers", "ref_audio")

    private fun remapPath(ctx: Context, p: String): String {
        if (p.isBlank()) return p
        val marker = "/files/"
        val idx = p.indexOf(marker)
        return if (idx >= 0 && (p.contains("/data/user/") || p.contains("/data/data/"))) {
            File(ctx.filesDir, p.substring(idx + marker.length)).absolutePath
        } else p
    }

    private fun cursorToJsonArray(c: Cursor): JSONArray {
        val arr = JSONArray()
        c.use { cr ->
            while (cr.moveToNext()) {
                val o = JSONObject()
                for (i in 0 until cr.columnCount) {
                    val name = cr.getColumnName(i)
                    when (cr.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> o.put(name, JSONObject.NULL)
                        Cursor.FIELD_TYPE_INTEGER -> o.put(name, cr.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> o.put(name, cr.getDouble(i))
                        Cursor.FIELD_TYPE_BLOB -> o.put(name, JSONObject().put("_b64", Base64.encodeToString(cr.getBlob(i), Base64.NO_WRAP)))
                        else -> o.put(name, cr.getString(i) ?: "")
                    }
                }
                arr.put(o)
            }
        }
        return arr
    }

    suspend fun exportZip(ctx: Context): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val db = SettingsRepo.db
            val root = JSONObject()
            root.put("app", "YuwenFullBackup"); root.put("version", 2)
            root.put("exportedAt", System.currentTimeMillis())
            root.put("settings", SettingsRepo.settings.value.toJson())
            val tables = JSONObject()
            for (t in TABLES) tables.put(t, cursorToJsonArray(db.readableDatabase.rawQuery("SELECT * FROM $t", null)))
            root.put("tables", tables)

            val outDir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir, "exports").apply { mkdirs() }
            val name = "solace全量备份_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())}.zip"
            val out = File(outDir, name)
            ZipOutputStream(FileOutputStream(out).buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("backup.json"))
                zos.write(root.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                for (sub in ASSET_DIRS) {
                    val d = File(ctx.filesDir, sub)
                    if (!d.exists()) continue
                    d.listFiles()?.filter { it.isFile }?.forEach { f ->
                        zos.putNextEntry(ZipEntry("files/$sub/${f.name}"))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            out
        }
    }

    suspend fun restoreZip(ctx: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            var backupJson: String? = null
            val assetBytes = HashMap<String, ByteArray>()
            ctx.contentResolver.openInputStream(uri)?.use { rawIn ->
                ZipInputStream(rawIn.buffered()).use { zis ->
                    var e = zis.nextEntry
                    var totalUncompressed = 0L
                    while (e != null) {
                        if (!e.isDirectory) {
                            val name = e.name.replace('\\', '/')
                            val baos = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(32 * 1024)
                            var n = zis.read(buf)
                            while (n > 0) {
                                baos.write(buf, 0, n); totalUncompressed += n
                                if (totalUncompressed > 800L * 1024 * 1024) throw IllegalStateException("备份包解压后超过 800MB 安全上限")
                                n = zis.read(buf)
                            }
                            when {
                                name == "backup.json" -> backupJson = baos.toString("UTF-8")
                                name.startsWith("files/") && !name.substring(6).contains("..") -> assetBytes[name.removePrefix("files/")] = baos.toByteArray()
                            }
                        }
                        zis.closeEntry()
                        e = zis.nextEntry
                    }
                }
            } ?: throw IllegalStateException("无法读取所选文件")

            val jsonStr = backupJson ?: throw IllegalStateException("压缩包里找不到 backup.json，不是solace全量备份文件")
            val root = JSONObject(jsonStr)
            if (root.optString("app") != "YuwenFullBackup") throw IllegalStateException("不是solace全量备份格式")

            // 1. 还原附件到私有目录
            for ((rel, bytes) in assetBytes) {
                val target = File(ctx.filesDir, rel)
                if (!target.canonicalPath.startsWith(ctx.filesDir.canonicalPath)) continue
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }

            // 2. 事务写回各表（ID 冲突替换）
            val tables = root.optJSONObject("tables") ?: throw IllegalStateException("备份缺少数据表内容")
            val db = SettingsRepo.db.writableDatabase
            var charCount = 0; var msgCount = 0
            db.beginTransaction()
            try {
                for (t in TABLES) {
                    val arr = tables.optJSONArray(t) ?: continue
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val cv = ContentValues()
                        val keys = o.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = o.get(k)
                            when (v) {
                                JSONObject.NULL -> cv.putNull(k)
                                is Int, is Long -> cv.put(k, (v as Number).toLong())
                                is Float, is Double -> cv.put(k, (v as Number).toDouble())
                                is Boolean -> cv.put(k, if (v) 1 else 0)
                                is String -> {
                                    val s = if (k == "path" || k == "imagePath" || k == "audioPath" || k == "refAudioPath") remapPath(ctx, v) else v
                                    cv.put(k, s)
                                }
                                is JSONObject -> if (v.has("_b64")) cv.put(k, Base64.decode(v.getString("_b64"), Base64.NO_WRAP))
                            }
                        }
                        db.insertWithOnConflict(t, null, cv, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
                    }
                    if (t == "characters") charCount = arr.length()
                    if (t == "messages") msgCount = arr.length()
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }

            root.optJSONObject("settings")?.let { so ->
                SettingsRepo.saveSettings(AppSettings.fromJson(so))
            }
            SettingsRepo.refreshCharacters()
            SettingsRepo.bumpData()
            "恢复完成：$charCount 个角色、$msgCount 条聊天消息，以及记忆/世界书/日记/表情包/导入原文。向量索引会在后台自动重建。"
        }
    }
}
