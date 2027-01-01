package com.yuwen.app.voice

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

object WavUtil {

    fun writeWav16(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        val dataSize = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16); header.putShort(1.toShort()); header.putShort(1.toShort())
        header.putInt(sampleRate); header.putInt(sampleRate * 2)
        header.putShort(2.toShort()); header.putShort(16.toShort())
        header.put("data".toByteArray()); header.putInt(dataSize)
        file.writeBytes(header.array())
        val out = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            out.putShort(v)
        }
        file.appendBytes(out.array())
    }

    fun readWavFile(file: File): Pair<FloatArray, Int> = readWavBytes(file.readBytes())

    fun readWavBytes(bytes: ByteArray): Pair<FloatArray, Int> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "不是标准 WAV 文件" }
        var pos = 12
        var fmt = 1; var channels = 1; var sampleRate = 16000; var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = buf.getInt(pos + 4)
            pos += 8
            if (pos + size > bytes.size) break
            if (id == "fmt ") {
                fmt = buf.getShort(pos).toInt() and 0xFFFF
                channels = buf.getShort(pos + 2).toInt() and 0xFFFF
                sampleRate = buf.getInt(pos + 4)
                bits = buf.getShort(pos + 14).toInt() and 0xFFFF
            } else if (id == "data") {
                val pcm = bytes.copyOfRange(pos, pos + size)
                val ch = channels.coerceAtLeast(1)
                return when {
                    fmt == 3 && bits == 32 -> {
                        val fb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
                        val totalFrames = pcm.size / 4 / ch
                        val out = FloatArray(totalFrames)
                        for (f in 0 until totalFrames) {
                            var sum = 0f
                            for (c in 0 until ch) sum += fb.getFloat((f * ch + c) * 4)
                            out[f] = sum / ch
                        }
                        Pair(out, sampleRate)
                    }
                    else -> {
                        val sb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
                        val totalFrames = pcm.size / 2 / ch
                        val out = FloatArray(totalFrames)
                        for (f in 0 until totalFrames) {
                            var sum = 0
                            for (c in 0 until ch) sum += sb.getShort((f * ch + c) * 2).toInt()
                            out[f] = (sum / ch) / 32768f
                        }
                        Pair(out, sampleRate)
                    }
                }
            }
            pos += size + (size and 1)
        }
        throw IllegalStateException("WAV 内未找到音频数据")
    }

    /** 从本地文件路径解码任意音频为单声道 PCM Float 数组 */
    fun decodeAnyAudioFile(file: File): Pair<FloatArray, Int> {
        try { return readWavBytes(file.readBytes()) } catch (_: Exception) {}
        val ex = MediaExtractor()
        ex.setDataSource(file.absolutePath)
        return decodeWithExtractor(ex)
    }

    /** 用系统解码器把 mp3/m4a/ogg/aac 或任意 WAV Uri 解码为单声道 PCM Float 数组 */
    fun decodeAnyAudio(context: Context, uri: Uri): Pair<FloatArray, Int> {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("无法读取该音频文件")
        pfd.use { fd ->
            val extractor = MediaExtractor()
            extractor.setDataSource(fd.fileDescriptor)
            return decodeWithExtractor(extractor)
        }
    }

    private fun decodeWithExtractor(extractor: MediaExtractor): Pair<FloatArray, Int> {
        try {
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) { trackIndex = i; format = f; break }
            }
            require(trackIndex >= 0 && format != null) { "文件中找不到可解码的音轨" }
            extractor.selectTrack(trackIndex)
            val mime = format!!.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            val maxFrames = sampleRate * 90L // 录屏最长解前 90 秒，防超长视频撑爆内存
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val pcmChunks = mutableListOf<ByteArray>()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalDecoded = 0L
            try {
                var idleLoops = 0
                while (!outputDone && idleLoops < 3000) {
                    var worked = false
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(5_000)
                        if (inIdx >= 0) {
                            worked = true
                            val inBuf: ByteBuffer? = codec.getInputBuffer(inIdx)
                            val n = inBuf?.let { extractor.readSampleData(it, 0) } ?: -1
                            if (n < 0 || totalDecoded >= maxFrames * channels) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            worked = true
                            val of = codec.outputFormat
                            sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            pcmEncoding = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) of.getInteger(MediaFormat.KEY_PCM_ENCODING) else pcmEncoding
                        }
                        outIdx >= 0 -> {
                            worked = true
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                outBuf?.let {
                                    it.position(info.offset); it.limit(info.offset + info.size)
                                    val arr = ByteArray(info.size); it.get(arr); pcmChunks.add(arr)
                                    totalDecoded += info.size
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                        }
                    }
                    idleLoops = if (worked) 0 else idleLoops + 1
                }
            } finally {
                try { codec.stop(); codec.release() } catch (_: Exception) {}
            }
            val total = pcmChunks.sumOf { it.size }
            require(total > 0) { "音频解码结果为空（可能是无音轨视频或受版权保护的加密音频）" }
            val all = ByteArray(total); var off = 0
            for (c in pcmChunks) { System.arraycopy(c, 0, all, off, c.size); off += c.size }
            val isFloat = pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
            val bytesPerSample = if (isFloat) 4 else 2
            val frames = (all.size / bytesPerSample / channels).coerceAtMost(maxFrames.toInt())
            val out = FloatArray(frames)
            if (isFloat) {
                val fb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
                for (f in 0 until frames) {
                    var s = 0f
                    for (c in 0 until channels) s += fb.getFloat((f * channels + c) * 4)
                    out[f] = (s / channels).coerceIn(-1f, 1f)
                }
            } else {
                val sb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
                for (f in 0 until frames) {
                    var s = 0
                    for (c in 0 until channels) s += sb.getShort((f * channels + c) * 2).toInt()
                    out[f] = (s / channels) / 32768f
                }
            }
            return Pair(out, sampleRate)
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /** 带抗混叠加窗 sinc 插值的高质量重采样（防止重采样混叠产生金属电音）。 */
    fun resampleHighQuality(pcm: FloatArray, inSr: Int, outSr: Int): FloatArray {
        if (inSr <= 0 || outSr <= 0 || pcm.isEmpty() || inSr == outSr) return pcm.copyOf()
        val ratio = inSr.toDouble() / outSr.toDouble()
        val outLen = (pcm.size / ratio).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val cutoff = minOf(0.45, 0.45 / ratio)
        val radius = 10
        val pi = Math.PI
        for (i in 0 until outLen) {
            val center = i * ratio
            val base = kotlin.math.floor(center).toInt()
            var sum = 0.0
            var wsum = 0.0
            for (k in (base - radius + 1)..(base + radius)) {
                if (k < 0 || k >= pcm.size) continue
                val dx = center - k
                val arg = dx * cutoff
                val sinc = if (kotlin.math.abs(arg) < 1e-7) 1.0 else kotlin.math.sin(pi * arg) / (pi * arg)
                val wx = dx / radius
                val win = if (kotlin.math.abs(wx) >= 1.0) 0.0 else 0.5 * (1.0 + kotlin.math.cos(pi * wx))
                val w = sinc * cutoff * win
                sum += pcm[k] * w
                wsum += w
            }
            out[i] = if (kotlin.math.abs(wsum) > 1e-6) (sum / wsum).toFloat() else pcm[center.toInt().coerceIn(0, pcm.lastIndex)]
        }
        return out
    }

    /** 参考音清洗：重采样到模型原生 24kHz、去直流、自动挑人声最饱满的片段、去首尾静音、归一化防爆音。 */
    fun prepareRefAudio(pcmIn: FloatArray, srIn: Int, targetSr: Int = 24000, maxSec: Float = 15f): Pair<FloatArray, Int> {
        require(pcmIn.isNotEmpty() && srIn > 0) { "音频内容为空" }
        var pcm = resampleHighQuality(pcmIn, srIn, targetSr)
        // 高通去直流与低频电流嗡声（约 28Hz 一阶高通）
        run {
            val rc = 1.0 / (2.0 * Math.PI * 28.0 / targetSr)
            val alpha = (rc / (rc + 1.0)).toFloat()
            var prevX = pcm[0]; var prevY = 0f
            val out = FloatArray(pcm.size)
            for (i in pcm.indices) {
                val y = alpha * (prevY + pcm[i] - prevX)
                out[i] = y; prevX = pcm[i]; prevY = y
            }
            pcm = out
        }
        // 长于上限时，用 0.5s 帧滑窗挑出能量最集中的连续片段（自动跳过片头纯音乐/空段）
        val maxLen = (maxSec * targetSr).toInt().coerceAtLeast(targetSr * 2)
        if (pcm.size > maxLen) {
            val win = (targetSr * 0.5).toInt()
            val maxStart = pcm.size - maxLen
            var bestStart = 0; var bestEnergy = -1.0
            var prefix = DoubleArray(pcm.size + 1)
            for (i in pcm.indices) prefix[i + 1] = prefix[i] + pcm[i] * pcm[i].toDouble()
            var s = 0
            val hop = win / 2
            while (s <= maxStart) {
                val e = (prefix[minOf(s + maxLen, pcm.size)] - prefix[s]).toDouble()
                if (e > bestEnergy) { bestEnergy = e; bestStart = s }
                s += hop
            }
            pcm = pcm.copyOfRange(bestStart, minOf(bestStart + maxLen, pcm.size))
        }
        // 去首尾静音（阈值按全局峰值 3% 估算，留 0.12s 余量）
        var peak = 0f
        for (v in pcm) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        require(peak > 0.005f) { "检测不到人声（音量太小或基本是静音），请换一段清晰的讲话录音" }
        val thr = peak * 0.04f
        var first = 0
        while (first < pcm.size && kotlin.math.abs(pcm[first]) < thr) first++
        var last = pcm.lastIndex
        while (last > first && kotlin.math.abs(pcm[last]) < thr) last--
        val pad = (targetSr * 0.12).toInt()
        first = (first - pad).coerceAtLeast(0)
        last = (last + pad).coerceAtMost(pcm.size - 1)
        pcm = pcm.copyOfRange(first, last + 1)
        // 峰值归一化到 0.90
        var p2 = 0f
        for (v in pcm) if (kotlin.math.abs(v) > p2) p2 = kotlin.math.abs(v)
        val gain = (0.90f / p2.coerceAtLeast(0.01f)).coerceAtMost(12f)
        val out = FloatArray(pcm.size)
        val fade = (targetSr * 0.015).toInt().coerceAtLeast(1)
        for (i in out.indices) {
            val f = minOf(1f, minOf(i.toFloat() / fade, (out.size - 1 - i).toFloat() / fade)).coerceIn(0f, 1f)
            out[i] = pcm[i] * gain * f
        }
        return Pair(out, targetSr)
    }

    /** 合成输出润色：去直流、软限幅消除数字削波电刺声、目标响度统一、首尾淡入淡出防爆音。 */
    fun polishOutput(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        val out = FloatArray(input.size)
        var prevX = input[0]; var prevY = 0f
        val alpha = (1.0 / (1.0 + 2.0 * Math.PI * 24.0 / 24000.0)).toFloat()
        var peak = 0f
        var sq = 0.0
        for (i in input.indices) {
            val y = alpha * (prevY + input[i] - prevX)
            prevX = input[i]; prevY = y
            val a = kotlin.math.abs(y)
            // 软膝限幅：超过 0.80 后平滑压缩到 0.97 以内
            val lim = if (a <= 0.80f) y else {
                val sign = if (y >= 0) 1f else -1f
                val extra = (a - 0.80f).coerceAtLeast(0f)
                sign * (0.80f + 0.17f * (1f - kotlin.math.exp(-extra * 8f)))
            }
            out[i] = lim
            val l2 = kotlin.math.abs(lim)
            if (l2 > peak) peak = l2
            sq += lim.toDouble() * lim.toDouble()
        }
        val rms = kotlin.math.sqrt(sq / out.size).toFloat()
        val gain = (0.11f / rms.coerceAtLeast(0.005f)).coerceIn(0.6f, 2.0f)
        val fade = 480 // 20ms @ 24kHz
        for (i in out.indices) {
            val f = minOf(1f, minOf(i.toFloat() / fade, (out.size - 1 - i).toFloat() / fade)).coerceIn(0f, 1f)
            out[i] = (out[i] * gain * f).coerceIn(-0.97f, 0.97f)
        }
        return out
    }
}
