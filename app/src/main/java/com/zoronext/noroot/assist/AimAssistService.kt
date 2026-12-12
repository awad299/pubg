package com.zoronext.noroot.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.zoronext.noroot.Shared
import com.zoronext.noroot.Target
import kotlin.math.abs

/**
 * Aim Assist بدون روت:
 * يستخدم dispatchGesture لسحب بطيء لطيف نحو أقرب هدف لكاشف الرؤية.
 * يشتغل فقط عندما يفعّله المستخدم من القائمة العائمة.
 */
class AimAssistService : AccessibilityService() {

    companion object {
        /** آخر لقطة نظيفة للمعايرة */
        @Volatile var lastFrame: android.graphics.Bitmap? = null
        val lock = Any()
    }

    private var running = false
    private var lastFire = 0L
    private var lastShot = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        Thread(AssistLoop()).apply { name = "aim"; priority = Thread.NORM_PRIORITY + 2; start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // تتبّع اللعبة الأمامية: نهجم باللمس داخل ببجي فقط (لا نضغط تطبيقات أبدًا!)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            val isGame = pkg.contains("pubg", true) ||
                    pkg.contains("tencent", true) ||
                    pkg.contains("proxima", true)   // محرك ببجي
            Shared.gameVisible = isGame
            if (isGame) Shared.lastGameSeenMs = System.currentTimeMillis()
            else {
                // خارج اللعبة: صفّر الأهداف حتى لا يرسم على سطح المكتب
                Shared.publish(emptyList())
            }
        }
    }

    override fun onInterrupt() {}

    private inner class AssistLoop : Runnable {
        override fun run() {
            running = true
            while (running) {
                try {
                    // ═══ الرادار: الفوري أولوية، البصري fallback ═══
                    if (Shared.gameVisible && Shared.memoryRadar && Shared.radarReady) {
                        memoryRadarTick()
                    } else if (Shared.gameVisible && Shared.accCaptureActive) {
                        shoot()
                    }
                    if (Shared.ghostMode.not() && Shared.aimEnabled && Shared.gameVisible) step()
                    if (Shared.vibAlert && Shared.gameVisible) proximityAlert()
                    // 🛌 نوم ديناميكي: بدون ذاكرة واللعبة موجودة = 100ms فقط
                    SystemClock.sleep(
                        when {
                            Shared.memoryRadar && Shared.radarReady -> 10L
                            Shared.gameVisible -> 50L
                            else -> 100L
                        }
                    )
                } catch (_: Throwable) { }
            }
        }

        /** ═══ الحلقة الفورية: قراءة الذاكرة 10x/ثانية — بلا صور إطلاقًا ═══ */
        private var mrLast = 0L
        private fun memoryRadarTick() {
            val now = System.currentTimeMillis()
            if (now - mrLast < 100) return   // 10 Hz
            mrLast = now
            val ents = com.zoronext.noroot.radar.MemoryRadar.readEntities() ?: return
            if (ents.isEmpty()) return
            Shared.publish(ents)
            Shared.markFrame()
        }

        /** إنذار اهتزاز لطيف عند دخول هدف في دائرة الخطر (بديل اللمس الآمن 100%) */
        private fun proximityAlert() {
            val now = System.currentTimeMillis()
            if (now - Shared.lastVibMs < 2500) return   // بلا إزعاج متكرر
            val near = Shared.targets.value.minByOrNull {
                val dx = it.cx - 0.5f; val dy = it.cy - 0.5f
                dx*dx + dy*dy
            } ?: return
            val d = kotlin.math.sqrt(
                (near.cx - 0.5f)*(near.cx - 0.5f) + (near.cy - 0.5f)*(near.cy - 0.5f)
            )
            if (d < 0.18f && near.h > 0.03f) {   // هدف حقيقي قريب من الكروس هير
                Shared.lastVibMs = now
                try {
                    val v = getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
                    if (android.os.Build.VERSION.SDK_INT >= 26)
                        v.vibrate(android.os.VibrationEffect.createOneShot(120,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                    else @Suppress("DEPRECATION") v.vibrate(120)
                } catch (_: Throwable) {}
            }
        }

        /** التقاط عبر خدمة الوصول: يتجاوز حظر سامسونج للتسجيل تمامًا */
        private fun shoot() {
            val now = System.currentTimeMillis()
            val interval = 1000L / Shared.detectorFps.coerceIn(5, 20)
            if (now - lastShot < interval) return
            lastShot = now
            try {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    androidx.core.content.ContextCompat.getMainExecutor(this@AimAssistService),
                    object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                            try {
                                val hw = android.graphics.Bitmap.wrapHardwareBuffer(
                                    result.hardwareBuffer,
                                    android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
                                )
                                val soft = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                result.hardwareBuffer.close()
                                hw?.recycle()
                                if (soft != null) {
                                    // نسخة متزامنة آمنة لشاشة المعايرة (منع bitmap recycled crash)
                                    try {
                                        val keep = soft.copy(Bitmap.Config.ARGB_8888, false)
                                        synchronized(Companion.lock) {
                                            lastFrame?.recycle()
                                            lastFrame = keep
                                        }
                                    } catch (_: Throwable) {}
                                    val t = com.zoronext.noroot.esp.EspEngine.analyze(soft)
                                    Shared.publish(t)
                                    Shared.markFrame()
                                    soft.recycle()
                                }
                            } catch (_: Throwable) {}
                        }
                        override fun onFailure(errorCode: Int) {}
                    }
                )
            } catch (_: Throwable) {}
        }

        private fun step() {
            // أمان مزدوج: لا لمسات إلا إذا كنا داخل ببجي فعلًا (خلال 4 ثوانٍ من آخر ظهور)
            val seen = System.currentTimeMillis() - Shared.lastGameSeenMs
            if (!Shared.gameVisible || seen > 4000) return

            val targets = Shared.targets.value
            if (targets.isEmpty()) return

            // أقرب هدف لمركز الشاشة (كروس هير تقريبًا)
            val root = targets.minByOrNull { hypotFast(it.cx - 0.5f, it.cy - 0.5f) } ?: return
            val now = System.currentTimeMillis()
            if (now - lastFire < 20) return
            lastFire = now

            val metrics = resources.displayMetrics
            val W = metrics.widthPixels.toFloat(); val H = metrics.heightPixels.toFloat()

            // نقطة البدء: ثابتة في المنتصف (نعتبر أن اللاعب يمسك اللمس هناك)
            val sx = W / 2f; val sy = H * 0.62f
            val tx = root.cx * W;  val ty = root.cy * H
            var dx = tx - sx; var dy = ty - sy

            // قوة التصحيح (smooth aim)
            val gain = Shared.aimStrength.coerceIn(0.05f, 0.9f)
            val maxPx = 42f * gain + 6f
            val dist = hypotFast(dx, dy).coerceAtLeast(1f)
            val scale = minOf(maxPx, dist * gain) / dist
            dx *= scale; dy *= scale

            // تجاهل الحركة الضعيفة جدًا (تجنّب رعشة مستمرة)
            if (abs(dx) < 3 && abs(dy) < 3) return

            val path = Path().apply {
                moveTo(sx, sy)
                lineTo(sx + dx, sy + dy)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, 12)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    private fun hypotFast(x: Float, y: Float) = kotlin.math.sqrt(x * x + y * y)
}
