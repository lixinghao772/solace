package com.yuwen.app.voice

import android.content.Context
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
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(extractor.let { format }, null, null, 0)
            codec.start()
            val pcmChunks = mutableListOf<ByteArray>()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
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
                            if (n < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                    if (outIdx >= 0) {
                        worked = true
                        if (info.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            outBuf?.let {
                                it.position(info.offset); it.limit(info.offset + info.size)
                                val arr = ByteArray(info.size); it.get(arr); pcmChunks.add(arr)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                    idleLoops = if (worked) 0 else idleLoops + 1
                }
            } finally {
                try { codec.stop(); codec.release() } catch (_: Exception) {}
            }
            val total = pcmChunks.sumOf { it.size }
            require(total > 0) { "音频解码结果为空（可能是受版权保护的加密音频）" }
            val all = ByteArray(total); var off = 0
            for (c in pcmChunks) { System.arraycopy(c, 0, all, off, c.size); off += c.size }
            val sb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
            val frames = all.size / 2 / channels
            val out = FloatArray(frames)
            for (f in 0 until frames) {
                var s = 0
                for (c in 0 until channels) s += sb.getShort((f * channels + c) * 2).toInt()
                out[f] = (s / channels) / 32768f
            }
            return Pair(out, sampleRate)
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }
}
