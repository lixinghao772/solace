package com.yuwen.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object OcrImporter {
    data class OcrProgress(val current: Int, val total: Int, val messageCount: Int)

    private suspend fun recognizeSuspend(text: com.google.mlkit.vision.text.TextRecognizer, bmp: Bitmap): Text =
        suspendCancellableCoroutine { cont ->
            text.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
                .addOnCanceledListener { cont.cancel() }
        }

    private fun decodeScaled(context: Context, uri: Uri, maxSide: Int = 1600): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val w = info.size.width; val h = info.size.height
                    val scale = if (maxOf(w, h) > maxSide) maxSide.toFloat() / maxOf(w, h) else 1f
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (_: Exception) { null }
    }

    private fun isNoiseLine(t: String): Boolean {
        val s = t.trim()
        if (s.isEmpty()) return true
        if (s.matches(Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$"))) return true
        if (s.matches(Regex("^(昨天|今天|星期[一二三四五六日天]|周[一二三四五六日天]|上午|下午|晚上|中午|\\d{4}年|\\d{1,2}月\\d{1,2}日|\\d{4}/\\d{1,2}/\\d{1,2}).{0,12}$"))) return true
        if (s in listOf("微信", "聊天", "返回", "更多", "对方正在输入...")) return true
        return false
    }

    /** 批量截图本地中文 OCR：按气泡左右位置区分 TA 与用户，不花任何 API Token。 */
    suspend fun recognizeBatch(
        context: Context,
        uris: List<Uri>,
        onProgress: suspend (OcrProgress) -> Unit,
        shouldCancel: () -> Boolean = { false }
    ): List<ParsedLine> = withContext(Dispatchers.Default) {
        val client = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        val all = mutableListOf<ParsedLine>()
        val outErrors = mutableListOf<String>()
        try {
            uris.forEachIndexed { idx, uri ->
                if (shouldCancel()) return@withContext all
                val bmp = decodeScaled(context, uri)
                if (bmp == null) {
                    outErrors.add("第 ${idx + 1} 张图片读取失败")
                    onProgress(OcrProgress(idx + 1, uris.size, all.size))
                    return@forEachIndexed
                }
                try {
                    val result = recognizeSuspend(client, bmp)
                    val w = bmp.width.toFloat(); val h = bmp.height.toFloat()
                    data class L(val side: String, val left: Float, val right: Float, val top: Float, val bottom: Float, val text: String)
                    val rawLines = result.textBlocks.flatMap { b -> b.lines }.mapNotNull { ln ->
                        val box = ln.boundingBox ?: return@mapNotNull null
                        val t = ln.text.trim()
                        if (isNoiseLine(t)) return@mapNotNull null
                        if (box.top < h * 0.06f || box.bottom > h * 0.94f) return@mapNotNull null
                        val cx = box.centerX()
                        val side = when {
                            cx < w * 0.46f -> "left"
                            cx > w * 0.54f -> "right"
                            else -> "center"
                        }
                        if (side == "center") return@mapNotNull null // 居中系统提示不入库
                        L(side, box.left.toFloat(), box.right.toFloat(), box.top.toFloat(), box.bottom.toFloat(), t)
                    }.sortedWith(compareBy({ it.top }, { it.left }))

                    val bubbles = mutableListOf<L>()
                    for (ln in rawLines) {
                        val prev = bubbles.lastOrNull()
                        val vGap = if (prev != null) ln.top - prev.bottom else 9999f
                        val alignClose = prev != null && (kotlin.math.abs(ln.left - prev.left) < w * 0.10f || kotlin.math.abs(ln.right - prev.right) < w * 0.10f)
                        if (prev != null && prev.side == ln.side && vGap in -12f..(h * 0.028f) && alignClose) {
                            bubbles[bubbles.lastIndex] = prev.copy(
                                left = minOf(prev.left, ln.left), right = maxOf(prev.right, ln.right),
                                bottom = maxOf(prev.bottom, ln.bottom), text = prev.text + ln.text
                            )
                        } else bubbles.add(ln)
                    }
                    val pageLines = bubbles.map { b ->
                        ParsedLine(if (b.side == "left") "左侧气泡" else "右侧气泡", 0L, b.text, b.side)
                    }.filter { it.content.length >= 1 }

                    // 相邻截图重叠部分去重：用上一张末尾与这一张开头做最大公共前后缀对齐
                    var overlap = 0
                    val prevTail = all.takeLast(20)
                    val maxCheck = minOf(prevTail.size, pageLines.size)
                    for (k in maxCheck downTo 1) {
                        var ok = true
                        for (j in 0 until k) {
                            val a = prevTail[prevTail.size - k + j]
                            val b = pageLines[j]
                            if (a.side != b.side || a.content.replace(Regex("\\s"), "") != b.content.replace(Regex("\\s"), "")) { ok = false; break }
                        }
                        if (ok) { overlap = k; break }
                    }
                    all.addAll(pageLines.drop(overlap))
                } catch (e: Exception) {
                    outErrors.add("第 ${idx + 1} 张识别异常：${e.message}")
                } finally {
                    bmp.recycle()
                }
                onProgress(OcrProgress(idx + 1, uris.size, all.size))
            }
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
        if (all.isEmpty() && outErrors.isNotEmpty()) throw IllegalStateException(outErrors.first())
        all
    }
}
