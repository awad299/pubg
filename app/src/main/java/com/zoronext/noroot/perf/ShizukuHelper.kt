package com.zoronext.noroot.perf

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ShizukuHelper v6.2 — الخدمة تعمل بـshell-UID ولديها صلاحية SELinux
 * قراءة /proc/pid/mem! (المسار المحجوب من app-UID أصبح متاحًا من shell)
 */
object ShizukuHelper {

    private const val REQ_CODE = 1201
    @Volatile private var cmdProxy: ICmd? = null
    private val proxyLock = Any()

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
        Thread { latch.await(60, TimeUnit.SECONDS); onDone(ok) }.start()
    }

    /** تأمين بروكسي الخدمة (أول مرة 15 ثانية، بعدها فوري) */
    fun ensureProxy(): ICmd? = synchronized(proxyLock) {
        cmdProxy?.let { return it }
        val latch = CountDownLatch(1)
        var captured: ICmd? = null
        val args = Shizuku.UserServiceArgs(
            ComponentName(BuildConfigHolder.PKG, CmdService::class.java.name)
        ).daemon(true).tag("zoro-cmd").version(3).processNameSuffix("cmd")

        val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
                captured = ICmd.Stub.asInterface(b)
                cmdProxy = captured
                latch.countDown()
            }
            override fun onServiceDisconnected(n: ComponentName?) { cmdProxy = null }
        }
        try { Shizuku.bindUserService(args, conn) } catch (_: Throwable) { return null }
        latch.await(15, TimeUnit.SECONDS)
        return captured
    }

    fun execShell(cmd: String): String {
        val p = ensureProxy() ?: return "proxy-null"
        return try { p.run(cmd) } catch (t: Throwable) { "err:${t.message?.take(60)}" }
    }

    /** ⚡ قراءة ذاكرة عملية — عبر shell-UID! */
    fun readMem(pid: Int, addr: Long, len: Int): ByteArray? {
        val p = ensureProxy() ?: return null
        return try { p.readMemRegion(pid, addr, len) } catch (_: Throwable) { null }
    }

    /** حدود libUE4 من maps مباشرة (عبر shell) */
    fun readLibUE4Ranges(pid: Int): String {
        val p = ensureProxy() ?: return "proxy-null"
        return try { p.readMapsRanges(pid) } catch (t: Throwable) { "err:${t.message}" }
    }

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
