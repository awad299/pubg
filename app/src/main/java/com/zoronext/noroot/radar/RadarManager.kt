package com.zoronext.noroot.radar

import com.zoronext.noroot.App
import android.content.Context
import com.zoronext.noroot.perf.ShizukuHelper

/**
 * مدير اتصال الرادار النشط — يربط native scanner بالرسم المباشر.
 *
 * الحالة الفعلية بعد بحثي:
 *  - قراءة procfs عبر shell-UID ممكنة فقط إذا اللعبة مملوكة لنفس الـUID (متطلب المنصة)
 *  - الحل العملي الحقيقي على غير المروت: أداة سطر أوامر بمستوى shell (Shizuku)
 *    تنفذ process_vm_readv — وكل هذا موجود أصلًا في app عملية واحدة.
 *
 * الهدف القادم: تخزين خريطة actors من native ثم تحويلها إلى ESP فوري.
 */
object RadarManager {
    @Volatile var attachedPid: Int = 0
    @Volatile var lastScanOk: Boolean = false
    @Volatile var gNamesHint: Long = 0
    @Volatile var lastUpdateMs: Long = 0

    fun findPidsMatching(ctx: Context, fragment: String): List<Int> {
        val out = mutableListOf<Int>()

        // ═══ المسار 1: ActivityManager (يعمل بلا تصاريح على كل الأندرويد) ═══
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val processes = am.runningAppProcesses ?: emptyList()
            for (p in processes) {
                if (p.processName.contains(fragment, true)) {
                    if (!out.contains(p.pid)) out.add(p.pid)
                }
            }
        } catch (_: Throwable) {}

        // ═══ المسار 2: procfs (yfiton售后 second chance) ═══
        try {
            val dir = java.io.File("/proc")
            for (d in dir.listFiles()?.filter { it.name.all(Char::isDigit) } ?: emptyList()) {
                try {
                    val cmdline = java.io.File(d, "cmdline").readBytes()
                        .toString(Charsets.UTF_8).trim('\u0000')
                    if (cmdline.contains(fragment, true)) {
                        val pid = d.name.toInt()
                        if (!out.contains(pid)) out.add(pid)
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        return out
    }

    fun attachPubg(): Boolean {
        // ═══ المسار 1: Shizuku pidof (الأدق والأوثق — shell UID يرى الكل) ═══
        try {
            if (ShizukuHelper.granted()) {
                val pkgs = listOf("com.tencent.ig", "com.pubg.krmobile",
                                  "com.pubg.imobile", "com.vng.pubgmobile")
                for (pkg in pkgs) {
                    val out = kotlinx.coroutines.runBlocking {
                        ShizukuHelper.exec(App.instance, "pidof $pkg")
                    }
                    val pid = out.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                    if (pid != null && pid > 0) { attachedPid = pid; return true }
                }
            }
        } catch (_: Throwable) {}

        // ═══ المسار 2: ActivityManager (yshatghal Android ≤10) ═══
        val pids = findPidsMatching(App.instance, "com.tencent.ig")
            .ifEmpty { findPidsMatching(App.instance, "com.pubg") }
        if (pids.isNotEmpty()) { attachedPid = pids.first(); return true }

        return false
    }

    /** التنفيذ الأول: يقرأ العناوين الأساسية عند إمكانية الوصول */
    fun bootstrapScan(pattern: String? = null): Map<String, Long> {
        if (attachedPid == 0) attachPubg()
        if (attachedPid == 0) return emptyMap()

        // مسح أساسي: تحقق من الوصول لمنطقة libUE4
        val result = mutableMapOf<String, Long>()
        try {
            val libStart = NativeScanner.getLibUE4Region(attachedPid, true)
            val libEnd   = NativeScanner.getLibUE4Region(attachedPid, false)
            if (libStart != 0) {
                result["libUE4_start_lo32"] = libStart.toLong() and 0xFFFFFFFFL
                result["libUE4_end_lo32"]   = libEnd.toLong() and 0xFFFFFFFFL
            }
            // FName "None" hint
            val hint = NativeScanner.scan(attachedPid, null)
            hint?.forEach { (k,v) -> result[k] = v }
        } catch (_: Throwable) {}

        return result.also {
            lastUpdateMs = System.currentTimeMillis()
            lastScanOk = it.isNotEmpty()
            gNamesHint = it["FName_none_hint"] ?: 0L
        }
    }

    /** قراءة خام — للاستخدام في حلقات الرادار الفورية (المرحلة القادمة) */
    fun readChunk(addr: Long, len: Int): ByteArray? =
        try { NativeScanner.readMemory(attachedPid, addr, len) }
        catch (_: Throwable) { null }
}
