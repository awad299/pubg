package com.zoronext.noroot.perf

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * غلاف Shizuku: يعطينا صلاحيات على مستوى ADB بدون روت.
 * المستخدم يجب أن يفعّل Shizuku مرة واحدة (تشغيل لاسلكي debugging أو من PC).
 */
object ShizukuHelper {

    fun available(): Boolean {
        return try { Shizuku.pingBinder() } catch (_: Throwable) { false }
    }

    fun granted(): Boolean = try {
        available() && Shizuku.isGranted()
    } catch (_: Throwable) { false }

    fun request(onDone: (Boolean) -> Unit) {
        try {
            Shizuku.requestPermission(1201)
            onDone(granted())
        } catch (e: Throwable) { onDone(false) }
    }

    /** تنفيذ أمر shell عن طريق Shizuku (نفس صلاحيات adb) */
    suspend fun exec(ctx: Context, cmd: String): String = withContext(Dispatchers.IO) {
        try {
            val p = Shizuku.newProcess(arrayOf("sh", "-c", cmd), null, null)
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            p.waitFor()
            (out.ifBlank { err }).trim()
        } catch (t: Throwable) {
            t.message ?: "فشل التنفيذ"
        }
    }

    suspend fun applyTweaks(ctx: Context) {
        if (!granted()) { Toast.makeText(ctx, "فعّل إذن Shizuku أولاً", Toast.LENGTH_SHORT).show(); return }
        for (c in GameBooster.shizukuExtras()) exec(ctx, c)
        Toast.makeText(ctx, "تم تطبيق تحسينات الرسوم", Toast.LENGTH_SHORT).show()
    }
}
