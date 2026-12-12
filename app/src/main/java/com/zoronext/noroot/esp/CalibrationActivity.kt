package com.zoronext.noroot.esp

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.MotionEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.zoronext.noroot.Shared
import com.zoronext.noroot.assist.AimAssistService
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * معايرة باللمس (الحل الجذري):
 * يعرض آخر لقطة من الرادار ← تلمس عدوًا ← يُحسب نطاق اللون إحصائيًا حول نقطة اللمس
 * (متوسط دائري للمات + انحراف معياري) ويُحفظ دائمًا.
 */
class CalibrationActivity : Activity() {

    private var frame: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val hint = TextView(this).apply {
            text = "👆 المس عدوًا على الصورة (رأسه أو جسمه)\nبعدها تُحسب الألوان وتُحفظ تلقائيًا"
            setTextColor(Color.WHITE); textSize = 15f
            setPadding(24, 40, 24, 24)
        }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        root.addView(hint); root.addView(iv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        // انتظر أول لقطة من الرادار (خدمة الوصول)
        Thread {
            var tries = 0
            while (frame == null && tries < 40) {
                synchronized(com.zoronext.noroot.assist.AimAssistService.lock) {
                    frame = com.zoronext.noroot.assist.AimAssistService.lastFrame
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                }
                if (frame == null) Thread.sleep(150)
                tries++
            }
            runOnUiThread {
                val f = frame
                if (f == null) {
                    Toast.makeText(this, "لا توجد لقطة — فعّل «رادار بلا تسجيل شاشة» من اللوحة أولاً", Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    iv.setImageBitmap(f)
                }
            }
        }.start()

        iv.setOnTouchListener { v, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && frame != null) {
                calibrate(ev.x, ev.y, v.width.toFloat(), v.height.toFloat())
                true
            } else false
        }
    }

    private fun calibrate(tx: Float, ty: Float, vw: Float, vh: Float) {
        val f = frame ?: return
        // حوّل إحداثيات الشاشة إلى إحداثيات البتماپ (FIT_CENTER)
        val sf = minOf(vw / f.width, vh / f.height)
        val dw = f.width * sf; val dh = f.height * sf
        val ox = (vw - dw) / 2f; val oy = (vh - dh) / 2f
        val px = ((tx - ox) / sf).toInt().coerceIn(0, f.width - 1)
        val py = ((ty - oy) / sf).toInt().coerceIn(0, f.height - 1)

        // عيّنة دائرية نصف قطرها 5% من أقصر الضلع
        val rad = (minOf(f.width, f.height) * 0.05f).toInt().coerceIn(8, 40)
        val pix = IntArray(rad * rad * 4)
        f.getPixels(pix, 0, rad * 2, (px - rad).coerceAtLeast(0), (py - rad).coerceAtLeast(0),
            (rad * 2).coerceAtMost(f.width - (px - rad).coerceAtLeast(0)),
            (rad * 2).coerceAtMost(f.height - (py - rad).coerceAtLeast(0)))

        var sx = 0f; var sy = 0f; var ms = 0f; var mv = 0f; var n = 0
        var sSum = 0f; var vSum = 0f
        for (c in pix) {
            val a = (c ushr 24) and 0xFF; if (a < 200) continue
            val r = ((c shr 16) and 0xFF) / 255f
            val g = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
            if (d <= 0f) continue
            val s = d / mx; val vv = mx
            var h = when {
                mx == r -> 60f * (((g - b) / d) % 6f)
                mx == g -> 60f * (((b - r) / d) + 2f)
                else -> 60f * (((r - g) / d) + 4f)
            }
            if (h < 0) h += 360f
            val rad_h = Math.toRadians(h.toDouble())
            sx += cos(rad_h).toFloat(); sy += sin(rad_h).toFloat()
            sSum += s; vSum += vv; n++
        }
        if (n < 20) {
            Toast.makeText(this, "المنطقة فارغة — المس جسم العدو مباشرة", Toast.LENGTH_SHORT).show(); return
        }
        var mh = Math.toDegrees(atan2(sy / n, sx / n).toDouble()).toFloat()
        if (mh < 0) mh += 360f
        val msAvg = sSum / n; val mvAvg = vSum / n

        // انحراف معياري مبسط
        var hDev = 0f; var sDev = 0f; var vDev = 0f
        for (c in pix) {
            val a = (c ushr 24) and 0xFF; if (a < 200) continue
            val r = ((c shr 16) and 0xFF) / 255f
            val g = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
            if (d <= 0f) continue
            val s = d / mx; val vv = mx
            var h = when {
                mx == r -> 60f * (((g - b) / d) % 6f)
                mx == g -> 60f * (((b - r) / d) + 2f)
                else -> 60f * (((r - g) / d) + 4f)
            }
            if (h < 0) h += 360f
            var dh = kotlin.math.abs(h - mh); if (dh > 180) dh = 360 - dh
            hDev += dh * dh; sDev += (s - msAvg) * (s - msAvg); vDev += (vv - mvAvg) * (vv - mvAvg)
        }
        hDev = sqrt(hDev / n); sDev = sqrt(sDev / n); vDev = sqrt(vDev / n)

        // نطاق واسع بما يكفي لالتقاط الجسم كله
        val spreadH = (hDev * 2.2f).coerceIn(14f, 60f)
        Shared.hueLow = mh - spreadH
        Shared.hueHigh = mh + spreadH
        Shared.satMin = (msAvg - sDev * 1.6f).coerceIn(0.08f, 0.95f)
        Shared.valMin = (mvAvg - vDev * 1.6f).coerceIn(0.08f, 0.95f)
        Shared.saveProfile(this)

        Toast.makeText(this,
            "✅ تمت المعايرة: Hue ${Shared.hueLow.toInt()}→${Shared.hueHigh.toInt()} (عدّل ازا احتجت)",
            Toast.LENGTH_LONG).show()
        finish()
    }
}
