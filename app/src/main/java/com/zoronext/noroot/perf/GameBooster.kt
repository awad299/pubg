package com.zoronext.noroot.perf

import android.app.ActivityManager
import android.content.Context

/**
 * معزّز أداء بدون روت:
 * - يقفل التطبيقات الثقيلة من الذاكرة عبر killBackgroundProcesses (تصريح نظامي عادي)
 * - مع Shizuku: تحسينات إضافية عبر أوامر settings (المستخدم يمنح ADB مرة واحدة)
 */
object GameBooster {

    /** الحزم التي نجمد خلفيتها أثناء اللعب (قابلة للتوسعة من الإعدادات لاحقًا) */
    private val heavyPackages = listOf(
        "com.instagram.android", "com.facebook.katana", "com.snapchat.android",
        "com.spotify.music", "com.whatsapp", "org.telegram.messenger",
        "com.google.android.youtube", "com.netflix.mediaclient", "com.ss.android.ugc.trill"
    )

    fun boost(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        var killed = 0
        for (pkg in heavyPackages) {
            try { am.killBackgroundProcesses(pkg); killed++ } catch (_: Throwable) {}
        }
        return killed
    }

    /** أوامر Shizuku الإضافية (اختيارية، تحتاج تفويض المستخدم) */
    fun shizukuExtras(): List<String> = listOf(
        "settings put global window_animation_scale 0.5",
        "settings put global transition_animation_scale 0.5",
        "settings put global animator_duration_scale 0.5"
    )
}
