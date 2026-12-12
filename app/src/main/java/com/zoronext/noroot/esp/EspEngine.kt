package com.zoronext.noroot.esp

import android.graphics.Bitmap
import com.zoronext.noroot.Shared
import com.zoronext.noroot.Target
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * محرك الرؤية "Vision ESP":
 * 1) تصغير الإطار
 * 2) تصنيف بكسلات: نطاق HSV مُعاير + كاشف بشرة مدمج (Kovac Rule)
 * 3) تجميع Blobs
 * 4) فلترة حسب الشكل والحجم
 * 5) تتبّع بالتنعيم EMA
 *
 *Bitmask: 1=لون معاير, 2=بشرة, 3=كلاهما
 */
object EspEngine {

    private const val ANALYSIS_W = 320
    private var smallW = 0; private var smallH = 0
    private var prevTargets: MutableList<Target> = mutableListOf()

    /** نتيجة الصف الأخير فقط (حالة أعمى لأول لحظتين) */
    fun analyze(frame: Bitmap, rotate: Boolean = false): List<Target> {
        val scale = ANALYSIS_W.toFloat() / frame.width.coerceAtLeast(1)
        smallW = ANALYSIS_W
        smallH = (frame.height * scale).toInt().coerceIn(8, 1024)

        // Bitmap مصغّر قابل لإعادة الاستخدام
        val small = Bitmap.createScaledBitmap(frame, smallW, smallH, true)
        val px = IntArray(smallW * smallH)
        small.getPixels(px, 0, smallW, 0, 0, smallW, smallH)
        small.recycle()

        // 1) قناع اللون
        val mask = ByteArray(smallW * smallH)
        classify(px, mask)

        // 2) Components (بسيط BFS)
        val visited = ByteArray(smallW * smallH)
        val raw = ArrayList<FloatArray>()
        val queue = ArrayDeque<Int>(512)
        var idx = 0
        while (idx < mask.size) {
            if (mask[idx].toInt() == 1 && visited[idx].toInt() == 0) {
                queue.clear(); queue.add(idx); visited[idx] = 1
                var minX = smallW; var maxX = 0; var minY = smallH; var maxY = 0; var cnt = 0
                while (!queue.isEmpty()) {
                    val p = queue.pollFirst()
                    val x = p % smallW; val y = p / smallW
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                    cnt++
                    // جيران 4
                    if (x > 0)             tryVisit(p - 1,    mask, visited, queue)
                    if (x < smallW - 1)    tryVisit(p + 1,    mask, visited, queue)
                    if (y > 0)             tryVisit(p - smallW, mask, visited, queue)
                    if (y < smallH - 1)    tryVisit(p + smallW, mask, visited, queue)
                }
                val w = (maxX - minX + 1).toFloat() / smallW
                val h = (maxY - minY + 1).toFloat() / smallH
                if (isValid(cnt, w, h)) {
                    val cx = (minX + maxX) / 2f / smallW
                    val cy = (minY + maxY) / 2f / smallH
                    val sc = min(1f, (cnt / (w * smallW * h * smallH)).coerceIn(0f, 1f))
                    raw.add(floatArrayOf(cx, cy, w, h, sc))
                }
            }
            idx++
        }

        // 3) حد أقصى + تتبّع
        val picked = raw.sortedByDescending { it[4] }.take(Shared.maxYTargets).toMutableList()
        val smoothed = track(picked)
        return smoothed
    }

    private fun tryVisit(p: Int, mask: ByteArray, vis: ByteArray, q: ArrayDeque<Int>) {
        if (vis[p].toInt() == 0 && mask[p].toInt() != 0) { vis[p] = 1; q.addLast(p) }
    }

    private fun classify(px: IntArray, out: ByteArray) {
        val lo = min(Shared.hueLow, Shared.hueHigh); val hi = max(Shared.hueLow, Shared.hueHigh)
        val wrap = Shared.hueLow > Shared.hueHigh // مثل 350→20
        val useSkin = Shared.skinDetect
        for (i in px.indices) {
            val c = px[i]
            val a = (c ushr 24) and 0xFF
            if (a < 200) continue
            val r8 = (c shr 16) and 0xFF
            val g8 = (c shr 8) and 0xFF
            val b8 = c and 0xFF
            val r = r8 / 255f; val g = g8 / 255f; val b = b8 / 255f
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val d = mx - mn
            val s = if (mx == 0f) 0f else d / mx
            val v = mx
            var flag = 0

            // 1) نطاق HSV المُعاير
            if (s >= Shared.satMin && v >= Shared.valMin && d > 0f) {
                var h = when {
                    mx == r -> 60f * (((g - b) / d) % 6f)
                    mx == g -> 60f * (((b - r) / d) + 2f)
                    else    -> 60f * (((r - g) / d) + 4f)
                }
                if (h < 0) h += 360f
                val ok = if (wrap) h >= lo || h <= hi else h in lo..hi
                if (ok) flag = 1
            }

            // 2) كاشف البشرة (رأس/أطراف أي شخصية) — Kovac Rule بالقيم المطلقة
            if (useSkin && flag == 0 &&
                r8 > 95 && g8 > 40 && b8 > 20 &&
                r8 > g8 && r8 > b8 &&
                (r8 - g8) >= 12 && (mx - mn) >= 12
            ) flag = 2

            out[i] = flag.toByte()
        }
    }

    private fun isValid(countPx: Int, w: Float, h: Float): Boolean {
        val minPx = if (Shared.sensHigh) 8 else 14
        val minW  = if (Shared.sensHigh) 0.006f else 0.012f
        if (countPx < minPx) return false                 // نقاط ضوضاء
        if (w < minW || h < 0.018f) return false          // صغيرة
        if (w > 0.45f || h > 0.9f) return false           // كبيرة = خلفية ملونة
        val ar = w / max(h, 0.001f)
        val loAr = if (Shared.sensHigh) 0.15f else 0.25f
        return ar in loAr..4.0f                           // جسم قائم تقريبًا
    }

    /** تنعيم + مطابقة أقرب هدف من الإطار السابق */
    private fun track(newOnes: List<FloatArray>): List<Target> {
        val alpha = 0.35f
        val used = BooleanArray(prevTargets.size)
        val out = ArrayList<Target>(newOnes.size)
        for (n in newOnes) {
            var bi = -1; var bd = 1e9f
            for (i in prevTargets.indices) {
                if (used[i]) continue
                val p = prevTargets[i]
                val dd = abs(p.cx - n[0]) + abs(p.cy - n[1])
                if (dd < bd) { bd = dd; bi = i }
            }
            val t: Target
            if (bi >= 0 && bd < 0.08f) {
                used[bi] = true
                val p = prevTargets[bi]
                t = Target(
                    cx = p.cx + (n[0] - p.cx) * alpha,
                    cy = p.cy + (n[1] - p.cy) * alpha,
                    w = p.w + (n[2] - p.w) * alpha,
                    h = p.h + (n[3] - p.h) * alpha,
                    score = p.score * 0.7f + n[4] * 0.3f,
                )
            } else {
                t = Target(n[0], n[1], n[2], n[3], n[4] * 0.6f)
            }
            out.add(t)
        }
        prevTargets = out.toMutableList()
        return out
    }
}
