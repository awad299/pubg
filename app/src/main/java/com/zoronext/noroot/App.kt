package com.zoronext.noroot

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * هدف على الشاشة: إحداثيات نسبية + هوية
 */
data class Target(
    val cx: Float,      // 0..1
    val cy: Float,      // 0..1
    val w: Float,
    val h: Float,
    val score: Float,
    val id: Int = 0,
)

object Shared {
    /** أهداف اللعب الحالي — من الرادار النشط */
    private val _targets = MutableStateFlow<List<Target>>(emptyList())
    val targets: StateFlow<List<Target>> = _targets
    fun publish(t: List<Target>) { _targets.value = t }

    /** نقاط خام — للـDebug فقط */
    private val _raw = MutableStateFlow<List<Target>>(emptyList())
    val raw: StateFlow<List<Target>> = _raw
    fun publishRaw(t: List<Target>) { _raw.value = t }

    /** debugMode = عرض نقاط رادار raw (yellow dots) */
    var debugMode = false

    // إعدادات ESP (فوق الأهداف)
    var espBoxes    = true
    var espLines    = true
    var espInfo     = true

    // ═══ الرادار الفوري (Minimap) — الإعداد النهائي ═══
    var memoryRadar = true    // يعمل
    var radarReady = false    // جاهز
    var minimapOnly = true    // ← وضع الرادار من Minimap فقط

    // Legacy paths (disabled by default)
    var accCaptureActive = true
    var autoMode = false
    var skeleton = false
    var skinDetect = false

    // ═══ Aim Assist (معطّل في Ghost mode) ═══
    var ghostMode = true
    var aimEnabled = false
    var aimStrength = 0.55f

    // Detector FPS
    var detectorFps = 15
    var analysisRes = 480

    // HSV المعايرة (بروفايل سريع)
    var hueLow = 330f
    var hueHigh = 25f
    var satMin = 0.22f
    var valMin = 0.30f
    var sensHigh = false
    var maxYTargets = 8      // اقصى عدد أهداف تُرسم

    // إنذار اهتزاز
    var vibAlert = true
    var lastVibMs = 0L

    // إحداثيات اللعبة الرادارية
    var worldPtr: Long = 0L
    var gNamesBase: Long = 0L
    var libUE4Base: Long = 0L

    var gameVisible = false
    var lastGameSeenMs = 0L

    /** حفظ/استرجاع */
    fun saveProfile(ctx: android.content.Context) {
        ctx.getSharedPreferences("zoro", 0).edit()
            .putFloat("hueLow", hueLow).putFloat("hueHigh", hueHigh)
            .putFloat("satMin", satMin).putFloat("valMin", valMin)
            .putBoolean("skin", skinDetect)
            .putBoolean("auto", autoMode)
            .putBoolean("skeleton", skeleton)
            .putBoolean("cap", accCaptureActive)
            .putBoolean("memoryRadar", memoryRadar)
            .putBoolean("minimapOnly", minimapOnly)
            .putBoolean("vibAlert", vibAlert)
            .apply()
    }
    fun loadProfile(ctx: android.content.Context) {
        val p = ctx.getSharedPreferences("zoro", 0)
        hueLow = p.getFloat("hueLow", hueLow); hueHigh = p.getFloat("hueHigh", hueHigh)
        satMin = p.getFloat("satMin", satMin); valMin = p.getFloat("valMin", valMin)
        skinDetect = p.getBoolean("skin", true)
        autoMode = p.getBoolean("auto", false)
        skeleton = p.getBoolean("skeleton", false)
        accCaptureActive = p.getBoolean("cap", true)
        memoryRadar = p.getBoolean("memoryRadar", true)
        minimapOnly = p.getBoolean("minimapOnly", true)
        vibAlert = p.getBoolean("vibAlert", true)
    }

    val _dirty = MutableStateFlow(System.currentTimeMillis())
    val frameClock: StateFlow<Long> = _dirty
    fun markFrame() { _dirty.value = System.currentTimeMillis() }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Shared.loadProfile(this)
        setupCrashGuard()
    }

    private fun setupCrashGuard() {
        val def = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                java.io.File(filesDir, "crash.txt").writeText(
                    "ts:${System.currentTimeMillis()}\n${android.util.Log.getStackTraceString(e)}"
                )
            } catch (_: Throwable) {}
            def?.uncaughtException(t, e)
        }
    }

    fun lastCrash(): String? = try {
        val f = java.io.File(filesDir, "crash.txt")
        if (f.exists() && f.length() > 0) f.readText().take(1800) else null
    } catch (_: Throwable) { null }

    fun clearCrash() { try { java.io.File(filesDir, "crash.txt").delete() } catch (_: Throwable) {} }

    companion object { lateinit var instance: App }
}
