package com.zoronext.noroot.perf

import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * تنفيذ أمر عبر Shizuku UserService. يعيد stdout/stderr.
 */
class CmdService : ICmd.Stub() {
    override fun run(cmd: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val out = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
        val err = BufferedReader(InputStreamReader(p.errorStream)).use { it.readText() }
        p.waitFor()
        (out.ifBlank { err }).trim()
    } catch (t: Throwable) {
        t.message ?: "fail"
    }

    companion object { const val TAG = "CmdService" }
}
