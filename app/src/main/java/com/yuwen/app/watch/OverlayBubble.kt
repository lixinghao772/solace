package com.yuwen.app.watch

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/** 透明悬浮气泡：不遮挡操作、可拖动、点一下让它看当前画面、长按结束。 */
@SuppressLint("ClickableViewAccessibility")
class OverlayBubble(
    private val context: Context,
    private val alphaValue: Float,
    private val lightText: Boolean,
    private val onTapPeek: () -> Unit,
    private val onLongPressStop: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val maxWidthPx = (minOf(context.resources.displayMetrics.widthPixels * 0.80f, 340f * density)).toInt()

    private var fullText = "正在陪你看，换一条好笑的我会开口"
    private var expanded = false
    private var view: BubbleView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var longPressed = false
    private var moved = false
    private var downRawX = 0f; private var downRawY = 0f; private var initX = 0; private var initY = 0

    private inner class BubbleView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 10.5f * density
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textSize = 14.5f * density
        }

        fun computeHeight(): Int {
            val padH = (14 * density).toInt()
            val padV = (11 * density).toInt()
            val bodyText = if (expanded) fullText else fullText.take(48)
            textPaint.color = if (lightText) Color.WHITE else Color.rgb(30, 30, 28)
            val sl = StaticLayout.Builder.obtain(bodyText, 0, bodyText.length, textPaint, maxWidthPx - padH * 2)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(if (expanded) 14 else 2)
                .setEllipsize(if (expanded) null else android.text.TextUtils.TruncateAt.END)
                .setLineSpacing(density * 1.5f, 1f)
                .build()
            val hintExtra = if (expanded) (18 * density).toInt() else 0
            return padV + (16 * density).toInt() + (5 * density).toInt() + sl.height + hintExtra + padV
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat()
            val alpha = (alphaValue.coerceIn(0.12f, 0.95f) * 255).roundToInt()
            bgPaint.color = if (lightText) Color.argb(alpha, 22, 23, 26) else Color.argb(alpha, 246, 244, 239)
            bgPaint.setShadowLayer(8 * density, 0f, 2 * density, Color.argb((alpha * 0.35f).toInt(), 0, 0, 0))
            val r = RectF(0f, 0f, w, h)
            canvas.drawRoundRect(r, 20 * density, 20 * density, bgPaint)
            bgPaint.clearShadowLayer()

            borderPaint.color = if (lightText) Color.argb((alpha * 0.9f).toInt().coerceAtMost(200), 255, 255, 255) else Color.argb(110, 60, 58, 52)
            borderPaint.strokeWidth = 1f * density
            canvas.drawRoundRect(RectF(density * 0.5f, density * 0.5f, w - density * 0.5f, h - density * 0.5f), 20 * density, 20 * density, borderPaint)

            val padH = 14 * density; var y = 11 * density
            labelPaint.color = if (lightText) Color.argb(210, 235, 155, 125) else Color.argb(230, 158, 59, 44)
            canvas.drawText("solace · AI 陪看（点我刷新）", padH, y + 11 * density, labelPaint)
            y += (21 * density)

            val bodyText = if (expanded) fullText else fullText.take(48)
            textPaint.color = if (lightText) Color.WHITE else Color.rgb(30, 30, 28)
            val sl = StaticLayout.Builder.obtain(bodyText, 0, bodyText.length, textPaint, (w - padH * 2).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(if (expanded) 14 else 2)
                .setEllipsize(if (expanded) null else android.text.TextUtils.TruncateAt.END)
                .setLineSpacing(density * 1.5f, 1f)
                .build()
            canvas.save(); canvas.translate(padH, y)
            sl.draw(canvas)
            canvas.restore()
            y += sl.height
            if (expanded) {
                labelPaint.color = if (lightText) Color.argb(140, 255, 255, 255) else Color.argb(140, 60, 60, 60)
                canvas.drawText("再点一下刷新 · 长按结束陪看", padH, y + 12 * density, labelPaint)
            }
        }
    }

    fun show() {
        handler.post {
            if (view != null) return@post
            val v = BubbleView(context)
            val params = WindowManager.LayoutParams(
                maxWidthPx, v.computeHeight(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (12 * density).toInt()
                y = (120 * density).toInt()
            }
            attachTouch(v, params)
            try {
                wm.addView(v, params)
                view = v; lp = params
            } catch (_: Exception) { }
        }
    }

    fun updateText(t: String) {
        handler.post {
            fullText = t.trim().ifBlank { "……" }
            view?.let { v ->
                lp?.height = v.computeHeight()
                try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
                v.invalidate()
            }
        }
    }

    private fun attachTouch(v: View, params: WindowManager.LayoutParams) {
        var downTime = 0L
        val longTask = Runnable {
            if (!moved) { longPressed = true; onLongPressStop() }
        }
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY; initX = params.x; initY = params.y
                    moved = false; longPressed = false; downTime = System.currentTimeMillis()
                    handler.postDelayed(longTask, 650)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX; val dy = ev.rawY - downRawY
                    if (abs(dx) > 9 * density || abs(dy) > 9 * density) {
                        moved = true; handler.removeCallbacks(longTask)
                    }
                    if (moved) {
                        params.x = (initX + dx).roundToInt(); params.y = (initY + dy).roundToInt()
                        try { wm.updateViewLayout(v, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longTask)
                    if (ev.actionMasked == MotionEvent.ACTION_UP && !moved && !longPressed && System.currentTimeMillis() - downTime < 550) {
                        onTapPeek()
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun hide() {
        handler.post {
            try { view?.let { wm.removeViewIfPresent(it) } } catch (_: Exception) {}
            view = null; lp = null
        }
    }

    private fun WindowManager.removeViewIfPresent(v: View) {
        try { removeView(v) } catch (_: Exception) {}
    }
}
