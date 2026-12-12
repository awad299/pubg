package com.zoronext.noroot.perf

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shizuku = صلاحيات بمستوى ADB بدون روت.
 * v5.2: مسار واحد موثوق — UserService (CmdService) بمهلة 4 ثواني.
 */
object ShizukuHelper {

    private const val REQ_CODE = 1201

    fun available(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) { false }

    fun granted(): Boolean = try {
        available() && Shizuku.checkSelfPermission() == 0
    } catch (_: Throwable) { false }

    fun request(onDone: (Boolean) -> Unit) {
        if (!available()) { onDone(false); return }
        val latch = CountDownLatch(1)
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
        Thread { latch.await(60, TimeUnit.SECONDS); onDone(ok) }.start()
    }

    /**
     * ⚡ v5.4: مهلة تكيفية — أول استدعاء 15 ثانية (إنشاء عملية الخدمة)، البقية 3 ثواني.
     */
    @Volatile private var warmedUp = false
    fun execShell(cmd: String): String {
        if (!granted()) return "shizuku-not-granted"
        val timeoutSec = if (warmedUp) 3L else 15L
        val latch = CountDownLatch(1)
        var out = ""
        val args = Shizuku.UserServiceArgs(
            ComponentName(BuildConfigHolder.PKG, CmdService::class.java.name)
        ).daemon(true).tag("zoro-cmd").version(2)
         .processNameSuffix("cmd")

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                try {
                    val p = ICmd.Stub.asInterface(binder)
                    out = p?.run(cmd) ?: "null-proxy"
                } catch (t: Throwable) { out = "err:${t.message?.take(80)}" }
                warmedUp = true
                latch.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        try {
            Shizuku.bindUserService(args, conn)
        } catch (t: Throwable) {
            return "bind-err:${t.message?.take(80)}"
        }
        latch.await(timeoutSec, TimeUnit.SECONDS)
        return out.ifBlank { "timeout(${timeoutSec}s)" }
    }

    /** تسخين: يبدأ ربط الخدمة مبكرًا — يجعل أول أمر حقيقي سريعًا */
    fun isWarmed(): Boolean = warmedUp

    fun warmUp() {
        try {
            if (!granted()) return
            if (warmedUp) return
            val args = Shizuku.UserServiceArgs(
                ComponentName(BuildConfigHolder.PKG, CmdService::class.java.name)
            ).daemon(true).tag("zoro-cmd").version(2).processNameSuffix("cmd")
            Shizuku.bindUserService(args, object : ServiceConnection {
                override fun onServiceConnected(n: ComponentName?, b: IBinder?) { warmedUp = true }
                override fun onServiceDisconnected(n: ComponentName?) { warmedUp = false }
            })
        } catch (_: Throwable) {}
    }

    suspend fun exec(ctx: Context, cmd: String): String = withContext(Dispatchers.IO) {
        execShell(cmd)
    }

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

/** يحمل package name وقت التشغيل */
object BuildConfigHolder {
    val PKG: String = try {
        val f = Class.forName("com.zoronext.noroot.BuildConfig")
        f.getField("APPLICATION_ID").get(null) as String
    } catch (_: Throwable) { "com.zoronext.noroot" }
}
