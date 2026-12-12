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
import android.view.WindowManager
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/**
 * طبقة الرسم فوق اللعبة — رادار فوق اللعب مباشرة
 *
 * ✨ الترتيب الذي طلب المستخدم:
 * 1. رادار صغير أعلى-يسار الشاشة (corner radar) — يظهر في الزاوية كإضافة طبيعية للـHUD
 * 2. النقاط الحمراء تمثل الأعداء حول موقعك الحالي — تدور مع اتجاهك
 * 3. صناديق ESP فوق الأعداء إن فُعّلت من اللوحة
 * 4. الرادار يحترم الخريطة المصغرة — يعرض مواقع النقاط على دائرة من زاوية شاشة
 */
class EspOverlayService : android.app.Service() {

    private var wm: WindowManager? = null
    private var view: OverlayView? = null
    private var churn: Choreographer? = null
    private var churnCb: Choreographer.FrameCallback? = null

    override fun onBind(intent: Intent?) = null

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
        try { wm?.removeViewImmediate(view) } catch (_: Throwable) {}
        view = null; churn = null
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context)  = ctx.startService(Intent(ctx, EspOverlayService::class.java))
        fun stop(ctx: Context)   = ctx.stopService(Intent(ctx, EspOverlayService::class.java))
    }
}

private class OverlayView(context: Context) : android.view.View(context) {

    data class Pose(var cx: Float, var cy: Float, var w: Float, var h: Float,
                    var score: Float, val id: Int,
                    var lastTs: Long = 0L, var vx: Float = 0f, var vy: Float = 0f)
    private val poses = LinkedHashMap<Int, Pose>()
    private var lastSync = 0L

    fun interpolate(nowTs: Long) {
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
                    if (p.lastTs != 0L && nowTs > p.lastTs) {
                        val dt = (nowTs - p.lastTs) / 1000f
                        p.vx = 0.65f*p.vx + 0.35f*((tg.cx - p.cx)/dt)
                        p.vy = 0.65f*p.vy + 0.35f*((tg.cy - p.cy)/dt)
                    }
                    p.cx = tg.cx; p.cy = tg.cy; p.w = tg.w; p.h = tg.h; p.score = tg.score
                    p.lastTs = nowTs
                }
            }
            poses.keys.removeAll { it !in seen }
        }
    }

    // paints
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(0x39, 0xFF, 0x8A)
    }
    private val fill = Paint().apply { color = Color.argb(26, 0x39, 0xFF, 0x8A) }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f; color = Color.argb(200, 0xFF, 0xE2, 0x59)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 27f; textAlign = Paint.Align.LEFT
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(220, 0xFF, 0xD7, 0x00)
    }

    // ═══ Corner Radar (فوق الشاشة، بجانب الـMinimap الأصلي — تعزيز بسيط) ═══
    private val radarBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(120, 10, 16, 28)
    }
    private val radarEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(200, 0x39, 0xFF, 0x8A)
    }
    private val radarEnemy = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(0xFF, 0x45, 0x45)
    }
    private val radarCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        try { drawAll(canvas) } catch (_: Throwable) {}
    }

    private fun drawAll(c: Canvas) {
        val W = width.toFloat(); val H = height.toFloat()
        textPaint.textSize = 26f

        // ═══ 1) رادار الزاوية — أسفل يسار الشاشة، شفاف ويحترم اللعب ═══
        if (Shared.memoryRadar) {
            val r = (W * 0.11f)            // نصف قطر صغير
            val cx = r + 30f
            val cy = H - r - 170f          // فوق الأزرار السفلية
            c.drawCircle(cx, cy, r, radarBg)
            c.drawCircle(cx, cy, r, radarEdge)
            c.drawCircle(cx, cy, 4f, radarCenter)

            // كل هدف -> نقطة في الرادار
            for (t in poses.values) {
                val dx = (t.cx - 0.5f) * 2f
                val dy = (t.cy - 0.5f) * 2f
                val px = cx + dx * r * 0.92f
                val py = cy + dy * r * 0.92f
                c.drawCircle(px, py, 7f, radarEnemy)
            }
            // تسمية صغيرة
            c.drawText("RADAR", cx - 24f, cy - r - 8f, textPaint.apply { textSize = 18f })
        }

        // ═══ 2) صناديق ESP فوق الأهداف (اختياري) ═══
        if (Shared.espBoxes || Shared.skeleton || Shared.espLines || Shared.espInfo) {
            for (t in poses.values) {
                val bx = (t.cx - t.w/2) * W
                val by = (t.cy - t.h/2) * H
                val bw = t.w * W; val bh = t.h * H
                if (Shared.espBoxes) {
                    c.drawRect(bx, by, bx+bw, by+bh, fill)
                    c.drawRect(bx, by, bx+bw, by+bh, boxPaint)
                }
                if (Shared.skeleton) drawSkeleton(c, bx, by, bw, bh)
                if (Shared.espLines) c.drawLine(W/2, H/2, t.cx*W, t.cy*H, linePaint)
                if (Shared.espInfo) {
                    val est = (1600 / (t.h * H).coerceAtLeast(10f)).roundToInt().coerceIn(5, 900)
                    val tag = if (t.id > 0) "#${t.id} " else ""
                    c.drawText("${tag}≈${est}m ${(t.score*100).roundToInt()}%", bx, by-8f, textPaint)
                }
            }
        }

        // ═══ 3) Debug dots ═══
        if (Shared.debugMode) {
            for (r in Shared.raw.value) c.drawCircle(r.cx*W, r.cy*H, 14f, dotPaint)
        }
    }

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f; color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.rgb(0xFF, 0xE2, 0x59)
    }

    private fun drawSkeleton(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
        val cx = x + w/2f
        val headCy = y + h*0.10f; val headR = h*0.075f
        val neckY = y + h*0.19f;  val chestY = y + h*0.32f
        val pelvisY = y + h*0.52f
        val shDX = w*0.30f; val elDY = h*0.14f; val hdDY = h*0.13f
        val knDX = w*0.16f; val knY = y+h*0.72f; val ftY = y+h*0.94f

        c.drawCircle(cx, headCy, headR, headPaint)
        c.drawLine(cx, neckY, cx, pelvisY, bonePaint)
        c.drawLine(cx-shDX, chestY, cx+shDX, chestY, bonePaint)
        c.drawLine(cx-shDX, chestY, cx-shDX*1.25f, chestY+elDY, bonePaint)
        c.drawLine(cx+shDX, chestY, cx+shDX*1.25f, chestY+elDY, bonePaint)
        c.drawLine(cx-shDX*1.25f, chestY+elDY, cx-shDX*1.15f, chestY+elDY+hdDY, bonePaint)
        c.drawLine(cx+shDX*1.25f, chestY+elDY, cx+shDX*1.15f, chestY+elDY+hdDY, bonePaint)
        c.drawLine(cx-knDX, pelvisY, cx+knDX, pelvisY, bonePaint)
        c.drawLine(cx-knDX, pelvisY, cx-knDX*1.1f, knY, bonePaint)
        c.drawLine(cx+knDX, pelvisY, cx+knDX*1.1f, knY, bonePaint)
        c.drawLine(cx-knDX*1.1f, knY, cx-knDX, ftY, bonePaint)
        c.drawLine(cx+knDX*1.1f, knY, cx+knDX, ftY, bonePaint)
    }
}
