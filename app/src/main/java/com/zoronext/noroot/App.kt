package com.zoronext.noroot

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * حاوية مشتركة بين الخدمات (بدون روت):
 *  - نتائج Vision ESP من ScreenCaptureService إلى EspOverlay/AimAssist
 *  - إعدادات التبديل من النافذة العائمة
 */
data class Target(
    val cx: Float,      // مركز افقي 0..1
    val cy: Float,      // مركز عمودي 0..1
    val w: Float,       // عرض الصندوق 0..1
    val h: Float,       // ارتفاع الصندوق 0..1
    val score: Float,   // ثقة 0..1
    val id: Int = 0,    // معرّف التتبّع (ثابت لكل شخصية)
)

object Shared {
    /** أهداف شاشة حالية (مصفوفة وحدة نسبية) */
    private val _targets = MutableStateFlow<List<Target>>(emptyList())
    val targets: StateFlow<List<Target>> = _targets

    fun publish(t: List<Target>) { _targets.value = t }

    /** نقاط خام قبل الفلترة — لوضع Debug البصري */
    private val _raw = MutableStateFlow<List<Target>>(emptyList())
    val raw: StateFlow<List<Target>> = _raw
    fun publishRaw(t: List<Target>) { _raw.value = t }

    /** وضع الشبح: أقصى أمان — بلا لمس اصطناعي إطلاقًا (ESP بصري فقط + إنذار) */
    var ghostMode = true

    /** إنذار اهتزاز عند اقتراب هدف من مركز الشاشة (بصمة صفر على الشبكة) */
    var vibAlert = true
    var lastVibMs = 0L

    /** وضع التشخيص البصري: يعرض كل ما "يراه" المحرك قبل الفلاتر */
    var debugMode = false

    /* ═══ الرادار الفوري (ذاكرة) — الأولوية إن كان جاهزًا ═══ */
    var memoryRadar = true     // مفعّل افتراضيًا
    var radarReady = false     // يصير true بعد أول BootstrapScan ناجح عبر Shizuku
    var worldPtr: Long = 0L
    var gNamesBase: Long = 0L
    var libUE4Base: Long = 0L

    /* ---------- الإعدادات ---------- */
    var espBoxes    = true   // صناديق على الأعداء
    var espLines    = true   // خط من مركز الشاشة للهدف
    var espInfo     = true   // بيانات تقديرية (حجم الهدف/الثقة)
    var aimEnabled  = false  // Aim Assist (دفع اللمسة)
    var aimStrength = 0.55f  // 0..1 : سرعة التصحيح
    var detectorFps = 15     // معدل تحليل الشاشة
    var maxYTargets = 6      // اقصى عدد اهداف
    var sensHigh    = false  // حساسية عالية: التقاط أهداف أصغر/أبعد

    /* حالة اللعبة الأمامية (يراقبها AimAssistService) */
    var gameVisible = false
    var lastGameSeenMs = 0L

    /* وضع الالتقاط عبر خدمة الوصول — تلقائي افتراضيًا (بلا تسجيل شاشة) */
    var accCaptureActive = true

    /** الرادار الذاتي: يتعلم الخلفية ويكشف أي شخصية بلا معايرة */
    var autoMode = true

    /** رسم الهيكل العظمي داخل الصندوق */
    var skeleton = true

    /** كاشف البشرة المدمج (يلتقط أي شخصية مهما كان سكنها) */
    var skinDetect = true

    /** حفظ/استرجاع البروفايل + مفاتيح الوضع التلقائي */
    fun saveProfile(ctx: android.content.Context) {
        ctx.getSharedPreferences("zoro", 0).edit()
            .putFloat("hueLow", hueLow).putFloat("hueHigh", hueHigh)
            .putFloat("satMin", satMin).putFloat("valMin", valMin)
            .putBoolean("skin", skinDetect)
            .putBoolean("auto", autoMode)
            .putBoolean("skeleton", skeleton)
            .putBoolean("cap", accCaptureActive)
            .apply()
    }
    fun loadProfile(ctx: android.content.Context) {
        val p = ctx.getSharedPreferences("zoro", 0)
        hueLow = p.getFloat("hueLow", hueLow); hueHigh = p.getFloat("hueHigh", hueHigh)
        satMin = p.getFloat("satMin", satMin); valMin = p.getFloat("valMin", valMin)
        skinDetect = p.getBoolean("skin", true)
        autoMode = p.getBoolean("auto", true)
        skeleton = p.getBoolean("skeleton", true)
        accCaptureActive = p.getBoolean("cap", true)
    }

    /** نطاقات HSV الخاصة بلون زي/شعار الخصم على جهازك (تُعاير من الإعدادات) */
    var hueLow  = 340f
    var hueHigh = 20f
    var satMin  = 0.35f
    var valMin  = 0.45f

    /** دقة تحليل الشاشة (عمود) — 320 سريع / 480 متوازن / 640 لبعيد */
    var analysisRes = 480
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

    /** مسجّل الأعطال: يلتقط سبب أي انهيار ويحفظه لعرضه في التطبيق */
    private fun setupCrashGuard() {
        val def = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                java.io.File(filesDir, "crash.txt").writeText(
                    "時間:${System.currentTimeMillis()}\n${android.util.Log.getStackTraceString(e)}"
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
