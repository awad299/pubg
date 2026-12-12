package com.zoronext.noroot.radar

/**
 * Native Scanner — محرك AOB في ذاكرة اللعبة الحية عبر procfs
 * يعمل بدون روت عبر شل-UID من Shizuku (process_vm_readv)
 */
object NativeScanner {
    init {
        try { System.loadLibrary("zoro_radar") } catch (_: Throwable) {}
    }

    /**
     * يفحص ذاكرة عملية اللعبة (pid) ويعيد Map:
     * - "FName_none_hint" → عنوان FNameEntry "None"
     * - "hit_N" → AOB hits إن عُطي pattern
     */
    external fun scan(pid: Int, pattern: String?): HashMap<String, Long>?

    /** قراءة مصفوفة بايتات من ذاكرة اللعبة (للمراحل المتقدمة) */
    external fun readMemory(pid: Int, addr: Long, len: Int): ByteArray?

    /** عنوان بداية/نهاية libUE4 داخل عملية اللعبة (64-bit كامل) */
    external fun getLibUE4Region(pid: Int, wantStart: Boolean): Long

    /** فحص إمكانية قراءة ذاكرة عملية أخرى من هذه العملية */
    external fun canAttach(pid: Int): Boolean
}
