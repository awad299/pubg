package com.zoronext.noroot.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** طبقة الرسم فوق اللعبة — عرض/خطوط/معلومات، ولا تلمس اللمس أصلاً */
class EspOverlayService : android.app.Service() {

    private var wm: WindowManager? = null
    private var view: OverlayView? = null
    private var scope: CoroutineScope? = null

    override fun onBind(intent: Intent?) = null

    @SuppressLint("InflateParams")
    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        view = OverlayView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        try { wm!!.addView(view!!, lp) } catch (_: Throwable) { stopSelf(); return }
        scope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { sc ->
            sc.launch {
                Shared.frameClock.collect { view!!.invalidate() }
            }
        }
    }

    override fun onDestroy() {
        scope?.cancel(); scope = null
        try { wm?.removeViewImmediate(view) } catch (_: Throwable) {}
        view = null
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context)  = ctx.startService(Intent(ctx, EspOverlayService::class.java))
        fun stop(ctx: Context)   = ctx.stopService(Intent(ctx, EspOverlayService::class.java))
    }
}

private class OverlayView(context: Context) : View(context) {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(0x39, 0xFF, 0x8A)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f; color = Color.argb(200, 0xFF, 0xE2, 0x59)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 34f; textAlign = Paint.Align.LEFT
    }
    private val fill = Paint().apply { color = Color.argb(26, 0x39, 0xFF, 0x8A) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val W = width.toFloat(); val H = height.toFloat()
        val targets = Shared.targets.value
        for (t in targets) {
            val bx = (t.cx - t.w / 2) * W
            val by = (t.cy - t.h / 2) * H
            val bw = t.w * W; val bh = t.h * H
            if (Shared.espBoxes) {
                canvas.drawRect(bx, by, bx + bw, by + bh, fill)
                canvas.drawRect(bx, by, bx + bw, by + bh, boxPaint)
            }
            if (Shared.espLines) {
                canvas.drawLine(W / 2, H / 2, t.cx * W, t.cy * H, linePaint)
            }
            if (Shared.espInfo) {
                val est = (1600 / (t.h * H).coerceAtLeast(10f)).roundToInt()
                    .coerceIn(5, 900) // تقدير مسافة عبر ارتفاع الصندوق
                canvas.drawText("≈${est}m  ${(t.score * 100).roundToInt()}%", bx, by - 8f, textPaint)
            }
        }
    }
}
