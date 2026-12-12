package com.zoronext.noroot.perf

import android.content.Context
import android.os.ParcelFileDescriptor
import android.widget.Toast
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/**
 * ShizukuHelper v6.3 — المسار المباشر المُثبت (من v6.0) + قراءة ذاكرة عبر shell.
 *
 * 🧠 المفتاح: العملية التي يطلقها newProcess تعمل بـshell-UID (2000)
 *    ولديها صلاحية SELinux لقراءة /proc/pid/mem لأي تطبيق!
 *    نقرأ الذاكرة عبر `dd` ثم نرمّزها base64 — كل شيء داخل استدعاء واحد فوري.
 */
object ShizukuHelper {

    private const val REQ_CODE = 1201

    fun available(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun granted(): Boolean = try {
        available() && Shizuku.checkSelfPermission() == 0
    } catch (_: Throwable) { false }

    fun request(onDone: (Boolean) -> Unit) {
        if (!available()) { onDone(false); return }
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val l = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode == REQ_CODE) {
                    ok = grantResult == 0
                    Shizuku.removeRequestPermissionResultListener(this)
                    latch.countDown()
                }
            }
        }
        Shizuku.addRequestPermissionResultListener(l)
        try { Shizuku.requestPermission(REQ_CODE) } catch (t: Throwable) {
            Shizuku.removeRequestPermissionResultListener(l); onDone(false); return
        }
        Thread { latch.await(60, java.util.concurrent.TimeUnit.SECONDS); onDone(ok) }.start()
    }

    /** ⚡ الخدمة عبر Binder wrapper — فوري */
    private fun service(): IShizukuService? {
        return try {
            val binder = Shizuku.getBinder() ?: return null
            val wrapped = ShizukuBinderWrapper(binder)
            IShizukuService.Stub.asInterface(wrapped)
        } catch (_: Throwable) { null }
    }

    /** تنفيذ أمر shell فوري (50-300ms) — يعمل بـshell-UID */
    fun execShell(cmd: String): String {
        if (!granted()) return "shizuku-not-granted"
        val svc = service() ?: return "no-service-binder"
        return try {
            val proc = svc.newProcess(arrayOf("sh", "-c", cmd), null, "/")
            val out = ParcelFileDescriptor.AutoCloseInputStream(proc.inputStream)
                .bufferedReader().readText()
            val err = ParcelFileDescriptor.AutoCloseInputStream(proc.errorStream)
                .bufferedReader().readText()
            proc.waitFor()
            (out.ifBlank { err }).trim()
        } catch (t: Throwable) {
            "err:${t.message?.take(80)}"
        }
    }

    /** حدود libUE4 من maps — عبر shell (فوري) */
    fun readLibUE4Ranges(pid: Int): String =
        execShell("grep libUE4.so /proc/$pid/maps | head -30")

    /**
     * ⚡⚡ قراءة ذاكرة عملية عبر shell: dd + base64
     * تعمل بتصريح SELinux=shell — المسموح الوحيد بدون روت!
     */
    fun readMemBase64(pid: Int, addr: Long, len: Int): String {
        val cmd = "dd if=/proc/$pid/mem bs=1 skip=$addr count=$len 2>/dev/null | base64 -w0"
        return execShell(cmd)
    }

    fun decodeB64(b64: String): ByteArray? = try {
        android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
    } catch (_: Throwable) { null }

    suspend fun exec(ctx: Context, cmd: String): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { execShell(cmd) }

    suspend fun applyTweaks(ctx: Context) {
        if (!available()) { toast(ctx, "ثبّت وفعّل تطبيق Shizuku أولاً"); return }
        if (!granted()) { toast(ctx, "امنح إذن Shizuku أولاً"); return }
        for (c in GameBooster.shizukuExtras()) execShell(c)
        toast(ctx, "تم تطبيق تحسينات الرسوم ✅")
    }

    private fun toast(ctx: Context, m: String) =
        android.os.Handler(ctx.mainLooper).post {
            Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
        }
}

object BuildConfigHolder {
    val PKG: String = try {
        val f = Class.forName("com.zoronext.noroot.BuildConfig")
        f.getField("APPLICATION_ID").get(null) as String
    } catch (_: Throwable) { "com.zoronext.noroot" }
}
