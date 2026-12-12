package com.zoronext.noroot.radar

import android.content.Context
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import com.zoronext.noroot.perf.ShizukuHelper
import kotlinx.coroutines.*

/**
 * مدير الرادار — v5.6
 *
 * 🎯 حلقة الـpidof المهلكة انتهت: استخدمنا `Shizuku.transactRemote` مباشرة
 * مع IShizukuService.newProcess — نفس المسار الذي تستخدمه أدوات Shizuku الرسمية.
 * لا UserService binding متقلب، لا عمليات وسطى — استدعاء Binder واحد فوري.
 */
object RadarManager {
    @Volatile var attachedPid: Int = 0
    @Volatile var lastScanOk: Boolean = false
    @Volatile var gNamesHint: Long = 0
    @Volatile var lastUpdateMs: Long = 0
    @Volatile var lastDiag: String = ""

    private val PKGS = listOf(
        "com.tencent.ig", "com.pubg.krmobile",
        "com.pubg.imobile", "com.vng.pubgmobile"
    )

    fun findPidsMatching(ctx: Context, fragment: String): List<Int> {
        val out = mutableListOf<Int>()
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            for (p in (am.runningAppProcesses ?: emptyList()))
                if (p.processName.contains(fragment, true) && !out.contains(p.pid)) out.add(p.pid)
        } catch (_: Throwable) {}
        return out
    }

    /**
     * ⚡ v5.6: نيوفُورد — بندر مباشر لـ newProcess ("sh", "-c", "pidof pkg")
     * يعمل خلال <200ms بلا userService binding يعقد الأمور.
     */
    fun attachPubg(): Boolean {
        // المسار 1: direct transact (الأسرع والأوثق)
        if (ShizukuHelper.granted()) {
            try {
                // الخدمة Shizuku server تدعم newProcess عبر transaction
                val shizukuSvc = com.zoronext.noroot.perf.ShizukuService()
                for (pkg in PKGS) {
                    val out = shizukuSvc.quickCommand("pidof $pkg", timeoutMs = 2500)
                    lastDiag = "direct(pidof $pkg)='$out'"
                    val pid = out.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                    if (pid != null && pid > 0) { attachedPid = pid; return true }
                    if (out.startsWith("err:")) break
                }
            } catch (t: Throwable) {
                lastDiag = "directErr:${t.message?.take(60)}"
            }
        } else {
            lastDiag = "Shizuku غير ممنوح"
            return false
        }

        // المسار 2: legacy ActivityManager
        val pids = findPidsMatching(App.instance, "com.tencent.ig")
            .ifEmpty { findPidsMatching(App.instance, "com.pubg") }
        if (pids.isNotEmpty()) { attachedPid = pids.first(); return true }

        return false
    }

    fun bootstrapScan(pattern: String? = null): Map<String, Long> {
        if (attachedPid == 0) attachPubg()
        if (attachedPid == 0) return emptyMap()

        val result = mutableMapOf<String, Long>()
        try {
            val libStart = NativeScanner.getLibUE4Region(attachedPid, true)
            val libEnd   = NativeScanner.getLibUE4Region(attachedPid, false)
            if (libStart != 0) {
                result["libUE4_start_lo32"] = libStart.toLong() and 0xFFFFFFFFL
                result["libUE4_end_lo32"]   = libEnd.toLong()   and 0xFFFFFFFFL
            }
            NativeScanner.scan(attachedPid, null)?.let { result.putAll(it) }
        } catch (t: Throwable) {
            lastDiag = "scan err: ${t.message}"
        }
        return result.also {
            lastUpdateMs = System.currentTimeMillis()
            lastScanOk = it.isNotEmpty()
            gNamesHint = it["FName_none_hint"] ?: 0L
            if (it.isNotEmpty()) Shared.radarReady = true
        }
    }

    fun readChunk(addr: Long, len: Int): ByteArray? =
        try { NativeScanner.readMemory(attachedPid, addr, len) }
        catch (_: Throwable) { null }
}
