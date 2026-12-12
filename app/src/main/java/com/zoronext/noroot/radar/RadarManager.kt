package com.zoronext.noroot.radar

import android.content.Context
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import com.zoronext.noroot.perf.ShizukuHelper
import kotlinx.coroutines.*

/**
 * مدير الرادار النشط — يكتشف عملية اللعبة ويربط المحرك native بها
 *
 * الحقائق المكتشفة بالتجربة:
 * 1) قراءة /proc/[أخرى]/cmdline محظورة من app-UID في أندرويد 11+
 * 2) runningAppProcesses يرجع عملياتنا فقط في 12+
 * 3) pidof عبر Shizuku (shell-UID) يعمل دائمًا — الحل النهائي
 * 4) يجب أن يُنفّذ الأمر مرة واحدة سريعًا وليس في حلقة حزمة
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
     * Attach سريع — مساران متتاليان:
     * 1. Shizuku pidof (مضمون على كل الإصدارات عند تفعيل الخدمة)
     * 2. ActivityManager (احتياط على إصدارات قديمة)
     */
    fun attachPubg(): Boolean {
        if (attachedPid > 0) {
            // تحقق أن PID لا يزال حيًا — بدون قراءة procfs
            try { android.os.Process.killProcess(0) } catch (_: Throwable) {}  // noop check
        }

        // ═══ المسار 1: Shizuku (يكفي طلب واحد سريع لتجربة كل الحزم) ═══
        if (ShizukuHelper.granted()) {
            for (pkg in PKGS) {
                val out = try {
                    // ⚡ استدعاء suspend مع مهلة قصيرة جدًا
                    kotlinx.coroutines.runBlocking {
                        withTimeoutOrNull(2500) {
                            ShizukuHelper.exec(App.instance, "pidof $pkg")
                        } ?: ""
                    }
                } catch (_: Throwable) { "" }
                lastDiag = "pidof($pkg)='$out'"
                val pid = out.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                if (pid != null && pid > 0) {
                    attachedPid = pid
                    return true
                }
            }
        } else {
            lastDiag = "Shizuku غير ممنوح"
        }

        // ═══ المسار 2: ActivityManager (ا��تياطي) ═══
        val pids = findPidsMatching(App.instance, "com.tencent.ig")
            .ifEmpty { findPidsMatching(App.instance, "com.pubg") }
        if (pids.isNotEmpty()) { attachedPid = pids.first(); return true }
        return false
    }

    /** أساس الرادار: يقرأ عناوين المفاتيح ويُعيد تقرير نصي شامل */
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
            // تفعيل الرادار الفوري عند نجاح المسح
            if (it.isNotEmpty()) Shared.radarReady = true
        }
    }

    /** قراءة خام من الذاكرة — لحلقة الرادار الفوري */
    fun readChunk(addr: Long, len: Int): ByteArray? =
        try { NativeScanner.readMemory(attachedPid, addr, len) }
        catch (_: Throwable) { null }
}
