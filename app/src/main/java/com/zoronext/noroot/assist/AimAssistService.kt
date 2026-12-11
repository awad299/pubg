package com.zoronext.noroot.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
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

    private var running = false
    private var lastFire = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        Thread(AssistLoop()).apply { name = "aim"; priority = Thread.NORM_PRIORITY + 2; start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    private inner class AssistLoop : Runnable {
        override fun run() {
            running = true
            while (running) {
                try {
                    if (Shared.aimEnabled) step()
                    SystemClock.sleep(18L)
                } catch (_: Throwable) { }
            }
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
