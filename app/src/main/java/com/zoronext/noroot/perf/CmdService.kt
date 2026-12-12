package com.zoronext.noroot.perf

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.RandomAccessFile

/**
 * v6.2 — خدمة المستخدم التي تعمل بـshell-UID داخل Shizuku.
 * تقرأ ذاكرة أي عملية عبر /proc/pid/mem بتصريح SELinux=shell المسموح!
 * (هذا المسار المحجوب من app-UID أصبح متاحًا من shell)
 */
class CmdService : ICmd.Stub() {

    override fun run(cmd: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val out = BufferedReader(InputStreamReader(p.inputStream)).readText()
        val err = BufferedReader(InputStreamReader(p.errorStream)).readText()
        p.waitFor()
        (out.ifBlank { err }).trim()
    } catch (t: Throwable) { t.message ?: "fail" }

    /** قراءة ذاكرة عملية عبر shell — الأسرع والأوثق */
    override fun readMemRegion(pid: Int, addr: Long, len: Int): ByteArray {
        RandomAccessFile("/proc/$pid/mem", "r").use { ras ->
            ras.seek(addr)
            val buf = ByteArray(len)
            ras.readFully(buf)
            return buf
        }
    }

    /** استخراج حدود libUE4 من maps (سطر الأرشفة) */
    override fun readMapsRanges(pid: Int): String {
        val f = java.io.File("/proc/$pid/maps")
        if (!f.exists()) return ""
        return f.readLines().filter { it.contains("libUE4.so") }.joinToString("\n")
    }

    companion object { const val TAG = "CmdService" }
}
