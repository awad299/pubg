package com.zoronext.noroot.perf

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Shizuku = صلاحيات بمستوى ADB بدون روت.
 * نبض الاتصال → الإذن → تشغيل أوامر عن طريق User Service (ICmd).
 */
object ShizukuHelper {

    private const val REQ_CODE = 1201
    @Volatile private var cmdProxy: ICmd? = null

    fun available(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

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
        Thread {
            latch.await(60, TimeUnit.SECONDS)
            onDone(ok)
        }.start()
    }

    /** يحصل على بروكسي ICmd عبر bindUserService (مرة واحدة) */
    private suspend fun proxy(): ICmd? = withContext(Dispatchers.IO) {
        cmdProxy?.let { return@withContext it }
        return@withContext suspendCancellableCoroutine<ICmd?> { cont ->
            val args = Shizuku.UserServiceArgs(
                ComponentName(BuildConfigHolder.PKG, CmdService::class.java.name)
            ).daemon(false).tag("zoro-cmd").version(1)

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val p = ICmd.Stub.asInterface(binder)
                    cmdProxy = p
                    if (cont.isActive) cont.resume(p)
                }
                override fun onServiceDisconnected(name: ComponentName?) { cmdProxy = null }
            }
            try {
                Shizuku.bindUserService(args, conn)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
            // مهلة أمان
            Thread {
                Thread.sleep(8000)
                if (cont.isActive) cont.resume(cmdProxy)
            }.start()
        }
    }

    suspend fun exec(ctx: Context, cmd: String): String = withContext(Dispatchers.IO) {
        val p = proxy() ?: return@withContext "Shizuku غير متصل"
        try { p.run(cmd) } catch (t: Throwable) { t.message ?: "fail" }
    }

    suspend fun applyTweaks(ctx: Context) {
        if (!available()) { toast(ctx, "ثبّت وفعّل تطبيق Shizuku أولاً"); return }
        if (!granted()) { toast(ctx, "امنح إذن Shizuku أولاً"); return }
        for (c in GameBooster.shizukuExtras()) exec(ctx, c)
        toast(ctx, "تم تطبيق تحسينات الرسوم ✅")
    }

    private fun toast(ctx: Context, m: String) =
        android.os.Handler(ctx.mainLooper).post {
            Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
        }
}

/** يحمل package name (لا يمكن الوصول له من كائن object وقت الكتابة) */
object BuildConfigHolder {
    val PKG: String = try {
        val f = Class.forName("com.zoronext.noroot.BuildConfig")
        f.getField("APPLICATION_ID").get(null) as String
    } catch (_: Throwable) { "com.zoronext.noroot" }
}
