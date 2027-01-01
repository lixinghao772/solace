package com.yuwen.app.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.yuwen.app.data.LlmClient
import com.yuwen.app.data.LlmTurn
import com.yuwen.app.data.YuwenDb
import com.yuwen.app.data.SettingsRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class ScreenWatchService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.Default + Job())
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlay: OverlayBubble? = null
    private var watchJob: Job? = null
    private val inFlight = AtomicBoolean(false)
    @Volatile private var lastFrameThumb: IntArray? = null
    @Volatile private var lastCommentAt: Long = 0L
    @Volatile private var latestComment: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_PEEK) { triggerPeek(manual = true); return START_STICKY }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode == 0 || resultData == null) { stopSelf(); return START_NOT_STICKY }
        if (isRunning.value) return START_STICKY

        try {
            startForegroundWithNotice()
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(resultCode, resultData) ?: throw IllegalStateException("录屏授权无效")
            projection = mp
            val callbackThread = HandlerThread("yuwen-mp-cb").apply { start() }
            bgThread = callbackThread
            bgHandler = Handler(callbackThread.looper)
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, bgHandler)

            val dm = resources.displayMetrics
            val w = (minOf(dm.widthPixels, 720)).coerceAtLeast(360)
            val h = (w.toFloat() * dm.heightPixels / dm.widthPixels).toInt()
            val reader = ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 2)
            imageReader = reader
            virtualDisplay = mp.createVirtualDisplay("YuwenWatch", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, bgHandler)

            val app = SettingsRepo.app
            val bubbleAlpha = intent?.getFloatExtra(EXTRA_ALPHA, 0.55f) ?: 0.55f
            val lightText = intent?.getBooleanExtra(EXTRA_LIGHT_TEXT, true) ?: true
            val charId = intent?.getStringExtra(EXTRA_CHAR_ID).orEmpty()
            currentCharId = charId
            val intervalSec = (intent?.getIntExtra(EXTRA_INTERVAL_SEC, 22) ?: 22).coerceIn(8, 90)
            val autoScene = intent?.getBooleanExtra(EXTRA_AUTO_SCENE, true) ?: true

            overlay = OverlayBubble(applicationContext, bubbleAlpha, lightText, onTapPeek = { triggerPeek(true) }, onLongPressStop = { stopSelf() }).also { it.show() }
            isRunning.value = true
            statusText.value = "陪看进行中"
            comments.value = emptyList()

            watchJob = serviceScope.launch {
                var tick = 0
                while (isActive) {
                    delay(1500)
                    tick++
                    if (!inFlight.get() && System.currentTimeMillis() - lastCommentAt > 4000) {
                        val now = System.currentTimeMillis()
                        val timed = now - lastCommentAt >= intervalSec * 1000L
                        if (autoScene && changedEnough()) {
                            triggerPeek(false)
                        } else if (timed) {
                            triggerPeek(false)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            statusText.value = "启动失败：${e.message}"
            try { stopSelf() } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun changedEnough(): Boolean {
        val thumb = captureThumb() ?: return false
        val prev = lastFrameThumb
        lastFrameThumb = thumb
        if (prev == null || prev.size != thumb.size) return false
        var diff = 0L
        for (i in thumb.indices) diff += abs(thumb[i] - prev[i])
        val avg = diff.toDouble() / thumb.size
        return avg > 15.0
    }

    private fun captureThumb(): IntArray? {
        val bmp = captureFrameBitmap(48) ?: return null
        val out = IntArray(bmp.width * bmp.height)
        var i = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val p = bmp.getPixel(x, y)
            out[i++] = ((p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)) / 3
        }
        bmp.recycle()
        return out
    }

    private fun captureFrameBitmap(maxSide: Int = 720): Bitmap? {
        val reader = imageReader ?: return null
        val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return null
        try {
            val plane = img.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * img.width
            val w = img.width; val h = img.height
            val fullBmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
            fullBmp.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(fullBmp, 0, 0, w, h)
            fullBmp.recycle()
            val scale = if (maxOf(cropped.width, cropped.height) > maxSide) maxSide.toFloat() / maxOf(cropped.width, cropped.height) else 1f
            if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(cropped, (cropped.width * scale).toInt(), (cropped.height * scale).toInt(), true)
                cropped.recycle()
                return scaled
            }
            return cropped
        } catch (_: Exception) { return null } finally {
            try { img.close() } catch (_: Exception) {}
        }
    }

    private fun triggerPeek(manual: Boolean) {
        if (!isRunning.value || inFlight.getAndSet(true)) return
        serviceScope.launch {
            try {
                val bmp = captureFrameBitmap(720)
                if (bmp == null) {
                    overlay?.updateText("屏幕画面还没准备好，稍等我再看一眼")
                    return@launch
                }
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 74, out)
                bmp.recycle()
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

                val settings = SettingsRepo.settings.value
                val apiKey = SettingsRepo.apiKey.value
                if (apiKey.isBlank()) {
                    overlay?.updateText("先去填 API Key（在 solace App「我的 → 模型接口」里粘贴）")
                    return@launch
                }
                val db = YuwenDb(applicationContext)
                val chars = db.getCharacters()
                val char = chars.firstOrNull { it.id == currentCharId } ?: chars.firstOrNull()
                val personaHint = char?.let {
                    "${it.name}（${it.relation}）。气质：${it.summary}。口头禅参考：${it.catchphrases.take(5).joinToString("、")}"
                } ?: "温柔、爱开玩笑、像熟悉的朋友"
                val prompt = """
                    用户正在刷抖音，你以「${char?.name ?: "朋友"}」的身份在旁边一起看。你的说话气质参考：$personaHint。
                    看这张抖音屏幕截图，用这个人平时的口吻随口说一句话（10-32字，口语、有梗或有共鸣、可带点毒舌或温柔）。
                    不要像解说员一样复述画面（禁止“这个视频展示了”“画面中可以看到”），不要emoji堆砌，只输出这句话本身。
                """.trimIndent()
                val r = LlmClient.chat(settings, apiKey, listOf(LlmTurn("user", prompt, listOf(b64))), useLite = false, temperature = 0.9, maxTokens = 120)
                val text = r.fold(onSuccess = { it.text.trim().trim('"', '“', '”').take(90) }, onFailure = { "（连不上模型：${it.message?.take(40)}）" })
                lastCommentAt = System.currentTimeMillis()
                latestComment = text
                overlay?.updateText(text)
                comments.value = (listOf(Pair(lastCommentAt, text)) + comments.value).take(30)
            } catch (e: Exception) {
                overlay?.updateText("看图出了点小问题：${e.message?.take(30)}")
            } finally {
                inFlight.set(false)
            }
        }
    }

    @Volatile private var currentCharId: String = ""

    private fun startForegroundWithNotice() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "一起刷抖音陪看", NotificationManager.IMPORTANCE_LOW))
        }
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("solace正在陪你刷视频")
            .setContentText("透明气泡悬浮中 · 长按气泡结束")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIF_ID, n)
    }

    override fun onDestroy() {
        isRunning.value = false
        watchJob?.cancel()
        overlay?.hide()
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { bgThread?.quitSafely() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.yuwen.app.watch.STOP"
        const val ACTION_PEEK = "com.yuwen.app.watch.PEEK"
        const val EXTRA_RESULT_CODE = "rc"
        const val EXTRA_RESULT_DATA = "rd"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_LIGHT_TEXT = "light_text"
        const val EXTRA_CHAR_ID = "char_id"
        const val EXTRA_INTERVAL_SEC = "interval_sec"
        const val EXTRA_AUTO_SCENE = "auto_scene"
        private const val CHANNEL_ID = "yuwen_watch"
        private const val NOTIF_ID = 1001

        val isRunning = MutableStateFlow(false)
        val statusText = MutableStateFlow("未开始")
        val comments = MutableStateFlow<List<Pair<Long, String>>>(emptyList())

        fun start(context: Context, resultCode: Int, data: Intent, charId: String, alpha: Float, lightText: Boolean, intervalSec: Int, autoScene: Boolean) {
            val i = Intent(context, ScreenWatchService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_CHAR_ID, charId)
                putExtra(EXTRA_ALPHA, alpha)
                putExtra(EXTRA_LIGHT_TEXT, lightText)
                putExtra(EXTRA_INTERVAL_SEC, intervalSec)
                putExtra(EXTRA_AUTO_SCENE, autoScene)
            }
            context.startForegroundService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ScreenWatchService::class.java).setAction(ACTION_STOP))
        }

        fun peekNow(context: Context) {
            context.startService(Intent(context, ScreenWatchService::class.java).setAction(ACTION_PEEK))
        }
    }
}
