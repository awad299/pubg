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
    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f; color = Color.rgb(0xFF, 0xFF, 0xFF); style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.rgb(0xFF, 0xE2, 0x59)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(220, 0xFF, 0xD7, 0x00)
    }

    /** هيكل عظمي تناسبي داخل صندوق الهدف (نموذج بشري قياسي) */
    private fun drawSkeleton(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
        val cx = x + w / 2f
        // نقاط مفاصل بنسب تشريحية
        val headCy = y + h * 0.10f
        val headR  = h * 0.075f
        val neckY  = y + h * 0.19f
        val chestY = y + h * 0.32f
        val pelvisY= y + h * 0.52f
        val shoulderDX = w * 0.30f
        val elbowDY = h * 0.14f
        val handDY  = h * 0.13f
        val kneeDX  = w * 0.16f
        val kneeY   = y + h * 0.72f
        val footY   = y + h * 0.94f

        // الرأس
        c.drawCircle(cx, headCy, headR, headPaint)
        // العمود الفقري
        c.drawLine(cx, neckY, cx, pelvisY, bonePaint)
        // الأكتاف
        c.drawLine(cx - shoulderDX, chestY, cx + shoulderDX, chestY, bonePaint)
        // الذراعان
        c.drawLine(cx - shoulderDX, chestY, cx - shoulderDX * 1.25f, chestY + elbowDY, bonePaint)
        c.drawLine(cx + shoulderDX, chestY, cx + shoulderDX * 1.25f, chestY + elbowDY, bonePaint)
        c.drawLine(cx - shoulderDX * 1.25f, chestY + elbowDY, cx - shoulderDX * 1.15f, chestY + elbowDY + handDY, bonePaint)
        c.drawLine(cx + shoulderDX * 1.25f, chestY + elbowDY, cx + shoulderDX * 1.15f, chestY + elbowDY + handDY, bonePaint)
        // الحوض
        c.drawLine(cx - kneeDX, pelvisY, cx + kneeDX, pelvisY, bonePaint)
        // الساقان
        c.drawLine(cx - kneeDX, pelvisY, cx - kneeDX * 1.1f, kneeY, bonePaint)
        c.drawLine(cx + kneeDX, pelvisY, cx + kneeDX * 1.1f, kneeY, bonePaint)
        c.drawLine(cx - kneeDX * 1.1f, kneeY, cx - kneeDX, footY, bonePaint)
        c.drawLine(cx + kneeDX * 1.1f, kneeY, cx + kneeDX, footY, bonePaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        try {
            drawAll(canvas)
            // نقاط Debug: كل ما يراه المحرك خامًا (دوائر صفراء صغيرة)
            if (Shared.debugMode) {
                val W = width.toFloat(); val H = height.toFloat()
                for (r in Shared.raw.value) {
                    canvas.drawCircle(r.cx * W, r.cy * H, 14f, dotPaint)
                }
            }
        } catch (_: Throwable) { }
    }

    private fun drawAll(canvas: Canvas) {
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
            if (Shared.skeleton) drawSkeleton(canvas, bx, by, bw, bh)
            if (Shared.espLines) {
                canvas.drawLine(W / 2, H / 2, t.cx * W, t.cy * H, linePaint)
            }
            if (Shared.espInfo) {
                val est = (1600 / (t.h * H).coerceAtLeast(10f)).roundToInt()
                    .coerceIn(5, 900) // تقدير مسافة عبر ارتفاع الصندوق
                val idTag = if (t.id > 0) "#${t.id} " else ""
                canvas.drawText("${idTag}≈${est}m  ${(t.score * 100).roundToInt()}%", bx, by - 8f, textPaint)
            }
        }
    }
}
