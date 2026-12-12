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
        // القدرة canTakeScreenshot معرفة في XML وترتبط تلقائيًا عند الاتصال
        Thread(AssistLoop()).apply { name = "aim"; priority = Thread.NORM_PRIORITY + 2; start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    private inner class AssistLoop : Runnable {
        override fun run() {
            running = true
            while (running) {
                try {
                    if (Shared.accCaptureActive) shoot()      // رادار بلا تسجيل شاشة
                    if (Shared.aimEnabled) step()
                    SystemClock.sleep(14L)
                } catch (_: Throwable) { }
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
