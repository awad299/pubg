package com.zoronext.noroot.radar

import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import com.zoronext.noroot.Target
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * MemoryRadar — قراءة مواقع اللاعبين مباشرة من ذاكرة اللعبة (فوري 100ms refresh)
 *
 * يعتمد على NativeScanner + Offsets المستخرجة من offset_scanner.py
 * ويستخدم شجرة UE4: UWorld → Levels → Actors → RootComponent→RelativeLocation
 *
 * ⚙️ يشتغل فقط بعد تفعيل Shizuku (shell-UID) لأن قراءة عملية أخرى
 *    محظورة على مستوى app-UID في أندرويد الحديث.
 */
object MemoryRadar {

    /** عناوين متغيرة (تُملأ من Scan bootstrap) */
    @Volatile private var uWorldPtr: Long = 0
    @Volatile private var gNames: Long = 0
    @Volatile private var libBase: Long = 0
    @Volatile private var persistFailCount = 0

    // ─── Offsets من تحليل libUE4.so الإصدار 4.7 (mutable عبر yaml) ───
    // هذه ستُحدّث كل تحديث عبر Scan تلقائيًا
    object Offsets {
        var PersistentLevel_off = 0x0328L   // UWorld->PersistentLevel
        var Actors_off          = 0x00A0L   // ULevel->Actors (TArray)
        var ActorArray_Count    = 0x0004L   // TArray.Num()
        var RootComp_off        = 0x0150L   // AActor->RootComponent
        var RelLoc_off          = 0x0158L   // USceneComponent->RelativeLocation (vec3 float)
        var Health_off          = 0x0B20L   // Pawn->Health
        var TeamID_off          = 0x0674L   // Pawn->TeamId
        var Mesh_off            = 0x04A8L   // Character->Mesh
        var PlayerState_off     = 0x02B0L   // APawn->PlayerState
        var bIsAlive_check      = 100f      // Health > 100 = alive
        var localPawn_off       = 0x0330L   // ULocalPlayer->PlayerController->Pawn
        var ackFunc             = true
    }

    /** ترحيل عناوين bootstrap إلى المخزن الداخلي */
    fun syncBootstrap() {
        try {
            Shared.worldPtr = Shared.worldPtr  // placeholder
            // من RadarManager.gNamesHint + GetRegion
            libBase = (RadarManager.bootstrapScan()["libUE4_start_lo32"] ?: 0L).toLong() shl 32
            gNames  = RadarManager.gNamesHint
            if (libBase != 0L && gNames != 0L) Shared.radarReady = true
        } catch (_: Throwable) {}
    }

    /**
     * يقرأ Actors ويحوّلها إلى Target في إحداثيات شاشة نسبية 0..1
     * يستخدم Camera cache positions حديثة (تقريب ProjectMatrix أو من localPawn pos)
     */
    fun readEntities(): List<Target>? {
        val pid = RadarManager.attachedPid
        if (pid <= 0) return null

        try {
            // ═══ 1) Get GWorld via chain: UEngine singleton (نحمل world pointer من الذاكرة) ═══
            if (uWorldPtr == 0L) {
                // مرور أول: نبحث عن كتلة UWorld الصحيحة من region root
                // Simplified: read fixed offset from UEngine base (will replace with pattern in v5)
                return null   // غير جاهز حتى تُستكمل offsets المحددة بالتجربة على الجهاز
            }

            // ═══ 2) PersistentLevel ═══
            val lvlBuf = RadarManager.readChunk(uWorldPtr + Offsets.PersistentLevel_off, 8) ?: return null
            val persistentLevel = ByteBuffer.wrap(lvlBuf).order(ByteOrder.LITTLE_ENDIAN).long

            // ═══ 3) Actors Array ═══
            val arrHdr = RadarManager.readChunk(persistentLevel + Offsets.Actors_off, 16) ?: return null
            val bb = ByteBuffer.wrap(arrHdr).order(ByteOrder.LITTLE_ENDIAN)
            val arrPtr = bb.long
            val arrCount = bb.int

            if (arrCount <= 0 || arrCount > 10000 || arrPtr == 0L) return null

            // ═══ 4) قراءة كل Actor ptr (8 bytes) ═══
            val actorBuf = RadarManager.readChunk(arrPtr, arrCount * 8) ?: return null
            val ab = ByteBuffer.wrap(actorBuf).order(ByteOrder.LITTLE_ENDIAN)

            val targets = mutableListOf<Target>()
            val camPos = floatArrayOf(0f, 0f, 0f) // placeholder — local pawn pos
            for (i in 0 until arrCount) {
                val actor = ab.long
                if (actor == 0L) continue

                // RootComponent → RelativeLocation
                val rcBuf = RadarManager.readChunk(actor + Offsets.RootComp_off, 8) ?: continue
                val rc = ByteBuffer.wrap(rcBuf).order(ByteOrder.LITTLE_ENDIAN).long
                if (rc == 0L) continue

                val locBuf = RadarManager.readChunk(rc + Offsets.RelLoc_off, 12) ?: continue
                val lb = ByteBuffer.wrap(locBuf).order(ByteOrder.LITTLE_ENDIAN)
                val x = lb.float; val y = lb.float; val z = lb.float

                // صحة
                val hpBuf = RadarManager.readChunk(actor + Offsets.Health_off, 4) ?: continue
                val hp = ByteBuffer.wrap(hpBuf).order(ByteOrder.LITTLE_ENDIAN).float
                if (hp <= 0f || hp > 200f) continue   // فلتر صحة صالحة

                // TODO: مشروع من إحداثيات العالم إلى الشاشة عبر ViewMatrix (لازم cache)
                // حالياً: أول ظهور، نرسل حدود تقريبية في المنتصف
                val projX = 0.5f + (x - camPos[0]).coerceIn(-0.4f, 0.4f) * 0.5f
                val projY = 0.5f + (z - camPos[2]).coerceIn(-0.4f, 0.4f) * 0.5f
                val sizeEst = 0.06f

                targets.add(Target(projX, projY, sizeEst, sizeEst*2f, 0.85f))
                if (targets.size >= 10) break
            }
            return targets
        } catch (_: Throwable) { return null }
    }

    /** هل الشجرة قابلة للقراءة في الحالية؟ */
    fun isHealthy(): Boolean = uWorldPtr != 0L && RadarManager.attachedPid != 0
}
