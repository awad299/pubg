package com.zoronext.noroot.esp

import android.graphics.Bitmap
import com.zoronext.noroot.Shared
import com.zoronext.noroot.Target
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * محرك الرادار الذاتي v2 (بدون أي ضغطة):
 *
 * 1) نموذج خلفية متكيف: يتعلم ألوان المشهد (أرض/سماء/مبانٍ) باستمرار
 *    كل بكسل "غريب عن الخلفية" = مقدَّمة (Foreground)
 * 2) كاشف بشرة دائم (Kovac) مدمج مع المقدمة → أي شخصية بشرية بلا سكن محدد
 * 3) تجميع Blobs + فحص التباين (الجسم له حدود واضحة مع الخلفية)
 * 4) فلترة شكلية تناسب البعيد والقريب
 * 5) تتبّع EMA
 *
 * Bitmask: 1=معايرة, 2=بشرة, 4=مقدَمة عن الخلفية
 */
/** هدف مُتتبَّع بحالة كاملة (IoU + Coast) */
data class TrackedTarget(
    val id: Int,
    var cx: Float, var cy: Float, var w: Float, var h: Float,
    var score: Float,
    var misses: Int = 0,          // إطارات بلا مطابقة
    var age: Int = 1,             // كم إطار عاش
    var vx: Float = 0f, var vy: Float = 0f, // سرعة تقديرية (للتنبؤ)
)

/**
 * متتبّع IoU باقتراحح (Prediction):
 * - يطابق الكشوفات الجديدة بالكائنات القديمة عبر تقاطع-على-الاتحاد
 * - إن غاب الهدف إطارًا: يتنبأ موقعه بالسرعة ويستمر بالرسم (Coast) حتى 8 إطارات
 * - الأهداف الجديدة تحتاج عمرًا قبل النشر (منع الوميض)
 */
object IoUTracker {
    private var nextId = 1
    val tracks = mutableListOf<TrackedTarget>()

    private fun iou(a: TrackedTarget, bx: Float, by: Float, bw: Float, bh: Float): Float {
        val ax0=a.cx-a.w/2; val ay0=a.cy-a.h/2; val ax1=a.cx+a.w/2; val ay1=a.cy+a.h/2
        val bx0=bx-bw/2;   val by0=by-bh/2;   val bx1=bx+bw/2;   val by1=by+bh/2
        val ix0=max(ax0,bx0); val iy0=max(ay0,by0)
        val ix1=min(ax1,bx1); val iy1=min(ay1,by1)
        val iw=(ix1-ix0).coerceAtLeast(0f); val ih=(iy1-iy0).coerceAtLeast(0f)
        val inter=iw*ih
        val uni=a.w*a.h + bw*bh - inter
        return if (uni<=0f) 0f else inter/uni
    }

    /** update بكشوفات الإطار الحالي — يعيد الأهداف للرسم */
    fun update(dets: List<FloatArray>, maxMisses: Int = 4, minAge: Int = 2): List<Target> {
        // 1) تنبؤ بالمواقع من السرعة (Coast First)
        for (t in tracks) {
            t.cx += t.vx; t.cy += t.vy
        }
        // 2) مطابقة جشعة بأفضل IoU
        val usedDet = BooleanArray(dets.size)
        val pairs = mutableListOf<Triple<Int, Int, Float>>() // trackIdx, detIdx, iou
        for ((ti,t) in tracks.withIndex())
            for ((di,d) in dets.withIndex())
                pairs.add(Triple(ti, di, iou(t, d[0], d[1], d[2], d[3])))
        pairs.sortByDescending { it.third }

        val matchedTrack = BooleanArray(tracks.size)
        for ((ti,di,v) in pairs) {
            if (v < 0.12f) break
            if (matchedTrack[ti] || usedDet[di]) continue
            matchedTrack[ti]=true; usedDet[di]=true
            val t=tracks[ti]; val d=dets[di]
            // سرعة ناعمة
            t.vx = 0.6f*t.vx + 0.4f*(d[0]-t.cx)
            t.vy = 0.6f*t.vy + 0.4f*(d[1]-t.cy)
            t.cx=d[0]; t.cy=d[1]
            t.w = t.w*0.7f + d[2]*0.3f
            t.h = t.h*0.7f + d[3]*0.3f
            t.score = maxOf(t.score*0.85f, d[4])
            t.misses = 0; t.age++
        }
        // 3) إنشاء مسارات للكشوفات غير المطابقة
        for ((di,d) in dets.withIndex()) {
            if (!usedDet[di])
                tracks.add(TrackedTarget(nextId++, d[0], d[1], d[2], d[3], d[4]))
        }
        // 4) تقادم وموت — أقصر: الأشباح لا تعيش طويلًا (إصلاح #96 على الأيقونة)
        val alive = mutableListOf<TrackedTarget>()
        for ((ti,t) in tracks.withIndex()) {
            if (!matchedTrack[ti]) { t.misses++; t.age++ }
            // موت فوري لو خرج من منطقة اللعب المتوقعة أو ثقته انهارت
            val gone = t.misses > maxMisses ||
                t.cx < -0.05f || t.cx > 1.05f || t.cy < -0.05f || t.cy > 1.05f ||
                (t.age > 6 && t.score < 0.18f)
            if (!gone) alive.add(t)
        }
        tracks.clear(); tracks.addAll(alive)

        // 5) نشر المستقر فقط
        return tracks.filter { it.age >= minAge }.map {
            Target(it.cx, it.cy, it.w, it.h, it.score, it.id)
        }
    }

    fun reset() { tracks.clear() }
}

object EspEngine {

    private var smallW = 0; private var smallH = 0
    private var prevTargets: MutableList<Target> = mutableListOf()

    /** نموذج الخلفية: شبكة خشنة 16x16 مناطق × RGB */
    private const val BG_GRID = 16
    private val bgR = FloatArray(BG_GRID * BG_GRID)
    private val bgG = FloatArray(BG_GRID * BG_GRID)
    private val bgB = FloatArray(BG_GRID * BG_GRID)
    private val bgInit = BooleanArray(BG_GRID * BG_GRID)
    private const val BG_ALPHA = 0.04f   // سرعة تعلم الخلفية

    private var prevMask: ByteArray? = null

    fun analyze(frame: Bitmap, rotate: Boolean = false): List<Target> {
        val analysisW = Shared.analysisRes.coerceIn(240, 800)
        val scale = analysisW.toFloat() / frame.width.coerceAtLeast(1)
        smallW = analysisW
        smallH = (frame.height * scale).toInt().coerceIn(8, 1024)

        val small = Bitmap.createScaledBitmap(frame, smallW, smallH, true)
        val px = IntArray(smallW * smallH)
        small.getPixels(px, 0, smallW, 0, 0, smallW, smallH)
        small.recycle()

        val mask = ByteArray(smallW * smallH)
        // تعلم الخلفية أولًا باستثناء المناطق المكتشفة سابقًا (البوتات الواقفة لا تُمتص!)
        if (Shared.autoMode) updateBackground(px, prevMask)
        classify(px, mask)
        prevMask = mask

        val visited = ByteArray(smallW * smallH)
        val raw = ArrayList<FloatArray>()
        val queue = ArrayDeque<Int>(512)
        var idx = 0
        while (idx < mask.size) {
            if (mask[idx].toInt() != 0 && visited[idx].toInt() == 0) {
                queue.clear(); queue.add(idx); visited[idx] = 1
                var minX = smallW; var maxX = 0; var minY = smallH; var maxY = 0; var cnt = 0
                var strong = 0
                var skin = 0
                while (!queue.isEmpty()) {
                    val p = queue.pollFirst()
                    val x = p % smallW; val y = p / smallW
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                    cnt++
                    val fl = mask[p].toInt()
                    if (fl and 3 != 0) strong++   // بشرة أو لون معاير
                    if (fl and 2 != 0) skin++     // بشرة تحديدًا
                    if (x > 0) tryVisit(p - 1, mask, visited, queue)
                    if (x < smallW - 1) tryVisit(p + 1, mask, visited, queue)
                    if (y > 0) tryVisit(p - smallW, mask, visited, queue)
                    if (y < smallH - 1) tryVisit(p + smallW, mask, visited, queue)
                }
                val w = (maxX - minX + 1).toFloat() / smallW
                val h = (maxY - minY + 1).toFloat() / smallH
                val cx = (minX + maxX) / 2f / smallW
                val cy = (minY + maxY) / 2f / smallH
                if (contrastOk(px, minX, minY, maxX, maxY)) {
                    val sc = min(1f, (strong / (w * smallW * h * smallH)).coerceIn(0f, 1f))
                    raw.add(floatArrayOf(cx, cy, w, h, sc, strong.toFloat(), skin.toFloat(), cnt.toFloat()))
                }
            }
            idx++
        }

        // 1) الكتل الخام (كل الكتل بعد فحص التباين)
        val rawAll = raw

        // 2) الفلترة الشكلية النهائية (بالبيانات الحقيقية لكل كتلة)
        val filtered = rawAll
            .filter { shapeOk(it[7].toInt(), it[5].toInt(), it[6].toInt(), it[2], it[3], it[0], it[1]) }
            .sortedByDescending { it[4] * centerWeight(it[0], it[1]) }
            .take(Shared.maxYTargets)

        // وضع Debug: انشر كل المرشحين الخام للرسم كنقاط صفراء
        if (Shared.debugMode) {
            Shared.publishRaw(rawAll.take(24).map {
                Target(it[0], it[1], it[2], it[3], it[4])
            })
        } else Shared.publishRaw(emptyList())

        // ═══ التتبّع الحقيقي: IoU + تنبؤ + Coast (لا وميض ولا انقطاع) ═══
        return IoUTracker.update(filtered)
    }

    /** وزن الموقع: المركز أهم، والأطراف (HUD) أقل أهمية */
    private fun centerWeight(cx: Float, cy: Float): Float {
        val dx = (cx - 0.5f) * 2f   // 0 بالمركز..1 بالأطراف
        val dy = (cy - 0.5f) * 2f
        val radial = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtMost(1.4f)
        // مركز قوي=1.0، أطراف=0.35
        return (1.15f - radial * 0.55f).coerceIn(0.30f, 1.0f)
    }

    private fun tryVisit(p: Int, mask: ByteArray, vis: ByteArray, q: ArrayDeque<Int>) {
        if (vis[p].toInt() == 0 && mask[p].toInt() != 0) { vis[p] = 1; q.addLast(p) }
    }

    /** تعلم الخلفية — يتخطى المناطق التي فيها أجسام مكتشفة سابقًا (حماية من امتصاص البوتات الواقفة) */
    private fun updateBackground(px: IntArray, skipMask: ByteArray?) {
        val gw = smallW / BG_GRID; val gh = smallH / BG_GRID
        if (gw < 2 || gh < 2) return
        for (gy in 0 until BG_GRID) {
            for (gx in 0 until BG_GRID) {
                val cell = gy * BG_GRID + gx
                // ⛔ لا تتعلم خلية فيها أجسام حاليًا
                if (skipMask != null) {
                    val x0 = gx * gw; val y0 = gy * gh
                    var hasFg = false
                    var i = y0 * smallW + x0
                    outer@ for (y in y0 until min(y0 + gh, smallH)) {
                        var p = i
                        for (x in x0 until min(x0 + gw, smallW)) {
                            if (skipMask[p].toInt() != 0) { hasFg = true; break@outer }
                            p++
                        }
                        i += smallW
                    }
                    if (hasFg) continue
                }
                var sr = 0f; var sg = 0f; var sb = 0f; var n = 0
                val x0 = gx * gw; val y0 = gy * gh
                var i = y0 * smallW + x0
                for (y in y0 until min(y0 + gh, smallH)) {
                    var p = i
                    for (x in x0 until min(x0 + gw, smallW)) {
                        val c = px[p]; p++
                        sr += ((c shr 16) and 0xFF); sg += ((c shr 8) and 0xFF); sb += (c and 0xFF); n++
                    }
                    i += smallW
                }
                if (n == 0) continue
                sr /= n; sg /= n; sb /= n
                if (!bgInit[cell]) {
                    bgR[cell] = sr; bgG[cell] = sg; bgB[cell] = sb; bgInit[cell] = true
                } else {
                    bgR[cell] += (sr - bgR[cell]) * BG_ALPHA
                    bgG[cell] += (sg - bgG[cell]) * BG_ALPHA
                    bgB[cell] += (sb - bgB[cell]) * BG_ALPHA
                }
            }
        }
    }

    /** كم البكسل غريب عن نموذج خلفيته (0..1) */
    private fun bgDiff(x: Int, y: Int, r: Int, g: Int, b: Int): Float {
        val gx = (x * BG_GRID / smallW).coerceIn(0, BG_GRID - 1)
        val gy = (y * BG_GRID / smallH).coerceIn(0, BG_GRID - 1)
        val cell = gy * BG_GRID + gx
        if (!bgInit[cell]) return 0f
        val dr = r - bgR[cell]; val dg = g - bgG[cell]; val db = b - bgB[cell]
        val dist = kotlin.math.sqrt(dr * dr + dg * dg + db * db)
        return (dist / 120f).coerceIn(0f, 1f)
    }

    private fun classify(px: IntArray, out: ByteArray) {
        // ═══ إصلاح جوهري: النطاق الملتف (مثل 330→25) يُقاس دائريًا كما هو ═══
        // (الكود القديم قلب النطاق فصار "كل الألوان" ← بلوب عملاق ← صفر أهداف!)
        val lo = Shared.hueLow
        val hi = Shared.hueHigh
        val wrap = lo > hi                    // مثال: 330→25 = أحمر يلف عبر الصفر
        val skin = Shared.skinDetect
        val auto = Shared.autoMode
        for (i in px.indices) {
            val c = px[i]
            if ((c ushr 24) and 0xFF < 200) continue
            val r8 = (c shr 16) and 0xFF
            val g8 = (c shr 8) and 0xFF
            val b8 = c and 0xFF
            val r = r8 / 255f; val g = g8 / 255f; val b = b8 / 255f
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val d = mx - mn
            val s = if (mx == 0f) 0f else d / mx
            val v = mx
            val x = i % smallW; val y = i / smallW
            var flag = 0

            // نطاق المعايرة (دائري صحيح: 330→25 يلتقط 330-360 و0-25)
            if (s >= Shared.satMin && v >= Shared.valMin && d > 0f) {
                var h = when {
                    mx == r -> 60f * (((g - b) / d) % 6f)
                    mx == g -> 60f * (((b - r) / d) + 2f)
                    else -> 60f * (((r - g) / d) + 4f)
                }
                if (h < 0) h += 360f
                val ok = if (wrap) (h >= lo || h <= hi) else (h in lo..hi)
                if (ok) flag = 1
            }

            // بشرة Kovac
            if (skin && flag == 0 &&
                r8 > 95 && g8 > 40 && b8 > 20 &&
                r8 > g8 && r8 > b8 &&
                (r8 - g8) >= 12 && (mx - mn) >= 12
            ) flag = 2

            // تلقائي: الفراغ عن الخلفية هو الأساس (البوتات الرمادية/المعدنية بلا تشبع!)
            // - فرق قوي: يُقبل بلا شروط إضافية
            // - فرق متوسط: يُقبل فقط إذا معه تشبع/سطوع واضح (تقليل الضوضاء)
            if (auto && flag == 0) {
                val bgd = bgDiff(x, y, r8, g8, b8)
                if (bgd > 0.30f || (bgd > 0.20f && s > 0.10f && v > 0.15f)) flag = 4
            }

            out[i] = flag.toByte()
        }
    }

    /** فحص التباين: الجسم له فرق واضح عن محيطه — يقتل الظلال والبقع */
    private fun contrastOk(px: IntArray, x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        var inSum = 0f; var inSq = 0f; var inN = 0
        var boSum = 0f; var boSq = 0f; var boN = 0
        val m = 3
        val ax = max(0, x0 - m); val ay = max(0, y0 - m)
        val bx = min(smallW - 1, x1 + m); val by = min(smallH - 1, y1 + m)
        var iy = ay
        while (iy <= by) {
            var ix = ax
            while (ix <= bx) {
                val c = px[iy * smallW + ix]
                val lum = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
                if (ix in x0..x1 && iy in y0..y1) { inSum += lum; inSq += lum * lum; inN++ }
                else { boSum += lum; boSq += lum * lum; boN++ }
                ix++
            }
            iy++
        }
        if (inN < 6 || boN < 6) return true
        val mi = inSum / inN; val mb = boSum / boN
        val di = kotlin.math.sqrt(max(0f, inSq / inN - mi * mi))
        val db = kotlin.math.sqrt(max(0f, boSq / boN - mb * mb))
        // داخل مختلف عن محيط (فرق متوسط) أو داخل معقّد (تفاصيل جسم)
        return (abs(mi - mb) > 22f) || (di > 26f && db < 90f)
    }

    private fun shapeOk(countPx: Int, strong: Int, skin: Int, w: Float, h: Float, cx: Float, cy: Float): Boolean {
        val rel = 0.00018f * smallW * smallH
        val minPx = (if (Shared.sensHigh) rel * 0.4f else rel).toInt().coerceAtLeast(4)
        if (countPx < minPx) return false
        if (strong == 0) return false
        val minW = if (Shared.sensHigh) 0.0025f else 0.005f
        if (w < minW || h < 0.010f) return false
        if (w > 0.40f || h > 0.85f) return false

        val tallness = h / max(w, 0.001f)   // البشر الواقفون: أطول من عرضهم

        // ═══ 1) فلتر «هذه أنا» ═══
        if (h > 0.30f && cy > 0.58f) return false
        if (h > 0.22f && cy > 0.70f) return false

        // ═══ 2) فلتر HUD ═══
        if (cy < 0.10f) return false
        if (cy < 0.15f && (cx < 0.30f || cx > 0.70f)) return false
        if (cx > 0.85f && cy < 0.80f) return false
        if (cx < 0.13f && cy > 0.38f) return false
        if (cy > 0.80f) return false
        if (cx > 0.70f && cy < 0.22f) return false

        // ═══ 3) القرار الشكلي: قاعدة الإنسان الواقف ═══
        // حرج: البوتات الفضية تولّد من القناة التلقائية (bit4) فقط، فلا نطلب strong (لون/بشرة)
        // الكتلة والتباين فُحصا قبلك — العمودي يُقبل كإنسان واقف
        return if (tallness >= 1.12f) true else skin >= 6
    }

    /** تنعيم + مطابقة أقرب هدف سابق — إعدادات ضد الوميض */
    private fun track(newOnes: List<FloatArray>): List<Target> {
        val alpha = 0.28f                      // تنعيم أقوى (أقل اهتزاز)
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
            if (bi >= 0 && bd < 0.14f) {       // مطابقة أوسع (نفس الهدف يبقى مثبتا)
                used[bi] = true
                val p = prevTargets[bi]
                t = Target(
                    cx = p.cx + (n[0] - p.cx) * alpha,
                    cy = p.cy + (n[1] - p.cy) * alpha,
                    w = p.w + (n[2] - p.w) * alpha,
                    h = p.h + (n[3] - p.h) * alpha,
                    score = maxOf(p.score * 0.85f, n[4]) // إبقاء الثقة عالية (مقاومة وميض)
                )
            } else {
                t = Target(n[0], n[1], n[2], n[3], n[4] * 0.75f)
            }
            out.add(t)
        }
        prevTargets = out.toMutableList()
        return out
    }
}
