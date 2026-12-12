package com.zoronext.noroot.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** طبقة الرسم فوق اللعبة — 60fps متصلة بمجهود شبه صفري (Interpolated) */
class EspOverlayService : android.app.Service() {

    private var wm: WindowManager? = null
    private var view: OverlayView? = null
    private var scope: CoroutineScope? = null
    private var churn: Choreographer? = null
    private var churnCb: Choreographer.FrameCallback? = null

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

        // ⚡ محرك الرسم: إطار كل ~16ms مستقل عن التحليل — يرسم موقعًا متنبَّأً به
        churn = Choreographer.getInstance()
        churnCb = Choreographer.FrameCallback { ts ->
            view?.interpolate(ts)
            view?.invalidate()
            churn?.postFrameCallback(churnCb!!)
        }
        churn?.postFrameCallback(churnCb!!)
    }

    override fun onDestroy() {
        try { churn?.removeFrameCallback(churnCb!!) } catch (_: Throwable) {}
        churn = null; churnCb = null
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
    /** نسخة عرض مترمّرة: موضّع مرسوم فعليًا (Interpolated) */
    data class Pose(var cx: Float, var cy: Float, var w: Float, var h: Float,
                    var score: Float, val id: Int,
                    var lastTs: Long = 0L, var vx: Float = 0f, var vy: Float = 0f)
    private val poses = LinkedHashMap<Int, Pose>()   // id -> pose
    private var lastSync = 0L

    /** تُستدعى كل إطار رسم (60fps) — تبثّ الحركة بسلاسة بين تحديثات التحليل البطيئة */
    fun interpolate(nowTs: Long) {
        // مزامنة الأهداف من المتتبّع عند نشرها فقط
        val t = Shared.targets.value
        if (t.isNotEmpty() || nowTs - lastSync > 400) {
            lastSync = nowTs
            val seen = HashSet<Int>()
            for (tg in t) {
                seen.add(tg.id)
                val p = poses[tg.id]
                if (p == null) {
                    poses[tg.id] = Pose(tg.cx, tg.cy, tg.w, tg.h, tg.score, tg.id, nowTs)
                } else {
                    // سرعة الإطار الحقيقي (من tracker عبر فرق المواضع)
                    if (p.lastTs != 0L && nowTs > p.lastTs) {
                        val dt = (nowTs - p.lastTs) / 1000f
                        val nvx = (tg.cx - p.cx) / dt
                        val nvy = (tg.cy - p.cy) / dt
                        p.vx = 0.65f*p.vx + 0.35f*nvx
                        p.vy = 0.65f*p.vy + 0.35f*nvy
                    }
                    p.cx = tg.cx; p.cy = tg.cy; p.w = tg.w; p.h = tg.h; p.score = tg.score
                    p.lastTs = nowTs
                }
            }
            // نظف المفقودين
            poses.keys.removeAll { it !in seen }
        }
        // اطرح الحركة عبر الزمن المتبقي (Interpolation نحو الأمام)
        val dt = 0.016f
        for (p in poses.values) {
            val elapsed = ((nowTs - p.lastTs) / 1000f).coerceAtMost(0.4f)
            if (elapsed > 0.05f && (p.vx != 0f || p.vy != 0f)) {
                // حركة مقيدة: لا نبتعد كثيرًا عن آخر موقع مقاس (منع الانجراف)
                val step = (elapsed - 0f) * 0.55f
                p.cx += (p.vx * step).coerceIn(-0.02f, 0.02f)
                p.cy += (p.vy * step).coerceIn(-0.02f, 0.02f)
                p.lastTs = nowTs - (0 - 0)
            }
        }
    }

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(0x39, 0xFF, 0x8A)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f; color = Color.argb(200, 0xFF, 0xE2, 0x59)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 30f; textAlign = Paint.Align.LEFT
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
        try {
            drawAll(canvas)
            if (Shared.debugMode) {
                val W = width.toFloat(); val H = height.toFloat()
                for (r in Shared.raw.value) {
                    canvas.drawCircle(r.cx * W, r.cy * H, 14f, dotPaint)
                }
            }
        } catch (_: Throwable) { }
    }

    /** رادار دائري كبير يعرض مواقع الـMinimap مكبّرة */
    private var radarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(140, 8, 14, 24)
    }
    private var radarRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(180, 0x39, 0xFF, 0x8A)
    }
    private var enemyDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(0xFF, 0x45, 0x45)
    }
    private var allyDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(0x4F, 0xFF, 0x6A)
    }
    private var vehicleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(0xFF, 0xE2, 0x59)
    }
    private var centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.WHITE
    }

    private fun drawAll(canvas: Canvas) {
        super.onDraw(canvas)
        val W = width.toFloat(); val H = height.toFloat()
        textPaint.textSize = 27f

        // ═══ الرادار الكبير أسفل المنتصف ═══
        if (Shared.memoryRadar && Shared.radarReady) {
            val radarR = (W * 0.18f)                      // نصف قطر
            val cx = W / 2f
            val cy = H - radarR - 40f                     // فوق الشريط السفلي
            canvas.drawCircle(cx, cy, radarR, radarBgPaint)
            canvas.drawCircle(cx, cy, radarR, radarRingPaint)
            // خطوط crosshair
            canvas.drawLine(cx - radarR, cy, cx + radarR, cy, radarRingPaint)
            canvas.drawLine(cx, cy - radarR, cx, cy + radarR, radarRingPaint)
            // مركز (أنت)
            canvas.drawCircle(cx, cy, 6f, centerPaint)

            // النقاط من الـMinimap
            for (t in Shared.targets.value) {
                val dx = (t.cx - 0.5f) * 2f  // -1..1
                val dy = (t.cy - 0.5f) * 2f
                val px = cx + dx * radarR * 0.95f
                val py = cy + dy * radarR * 0.95f
                val paint = when {
                    t.cx > 0 && t.score > 0.9f -> enemyDotPaint   // اصطناعي — minimap dots لها score 1
                    else -> enemyDotPaint
                }
                canvas.drawCircle(px, py, 9f, paint)
            }
        }

        // صناديق ESP الكلاسيكية (خلفية للـradar إذا عُطل)
        for (t in poses.values) {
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
                    .coerceIn(5, 900)
                val idTag = if (t.id > 0) "#${t.id} " else ""
                canvas.drawText("${idTag}≈${est}m  ${(t.score * 100).roundToInt()}%", bx, by - 8f, textPaint)
            }
        }
    }
}
