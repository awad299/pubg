package com.zoronext.noroot

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.zoronext.noroot.assist.AimAssistService
import com.zoronext.noroot.capture.ScreenCaptureService
import com.zoronext.noroot.overlay.EspOverlayService
import com.zoronext.noroot.overlay.FloatingMenuService
import com.zoronext.noroot.perf.GameBooster
import com.zoronext.noroot.perf.ShizukuHelper
import com.zoronext.noroot.radar.NativeScanner
import com.zoronext.noroot.radar.RadarManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.resultCode == Activity.RESULT_OK && r.data != null) {
                ScreenCaptureService.start(this, r.resultCode, r.data!!)
                toast("بدأ محرك الرؤية ✅")
            } else {
                toast("انرفض التسجيل — استخدم وضع خدمة الوصول (الأفضل لسامسونج)")
            }
            refreshStatus()
        }

    private val notificationsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)

        // عرض آخر انهيار مسجل (إن وجد) — يكشف السبب الحقيقي
        (instance_lastCrash())?.let { trace ->
            AlertDialog.Builder(this)
                .setTitle("🐞 تم تسجيل عطل سابق — السبب الحقيقي")
                .setMessage(trace)
                .setPositiveButton("نسخ") { _, _ ->
                    val cb = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("crash", trace))
                    toast("تم النسخ")
                }
                .setNeutralButton("حذف السجل") { _, _ -> com.zoronext.noroot.App.instance.clearCrash() }
                .show()
        }

        findViewById<Button>(R.id.btn_overlay_perm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.btn_capture).setOnClickListener {
            ensureNotificationPerm()
            AlertDialog.Builder(this)
                .setTitle("اختر طريقة التقاط الشاشة")
                .setMessage(
                    "لجوالك السامسونج (One UI 8):\n\n" +
                    "⚡ وضع خدمة الوصول — بدون نافذة تسجيل، يتجاوز منع سامسونج (موصى به)\n\n" +
                    "🎬 وضع تسجيل الشاشة — التقليدي، قد يمنعه الحاجب تلقائي"
                )
                .setPositiveButton("⚡ خدمة الوصول") { d, _ ->
                    Shared.accCaptureActive = true
                    Toast.makeText(this, "شغّل خدمة الوصول ثم عد للزر — الرادار يشتغل مباشرة", Toast.LENGTH_LONG).show()
                    if (!isAccOn()) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    d.dismiss()
                }
                .setNegativeButton("🎬 تسجيل الشاشة") { d, _ ->
                    val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    captureLauncher.launch(pm.createScreenCaptureIntent())
                    d.dismiss()
                }
                .show()
        }
        findViewById<Button>(R.id.btn_float).setOnClickListener {
            FloatingMenuService.start(this)
            EspOverlayService.start(this)
            toast("ظهر زر الجوهرة Z 🟢")
        }
        findViewById<Button>(R.id.btn_accessibility).setOnClickListener {
            showAccessWizard()
        }
        findViewById<Button>(R.id.btn_boost).setOnClickListener {
            val n = GameBooster.boost(this)
            toast("تم تجميد $n تطبيق خلفي 🚀")
            scope.launch { ShizukuHelper.applyTweaks(this@MainActivity) }
        }
        findViewById<Button>(R.id.btn_shizuku).setOnClickListener {
            if (!ShizukuHelper.available()) {
                toast("ثبّت تطبيق Shizuku وفعّله أولًا")
                try {
                    startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("market://details?id=moe.shizuku.privileged.api")))
                } catch (_: Throwable) {}
            } else ShizukuHelper.request { ok ->
                runOnUiThread { toast(if (ok) "تم منح Shizuku ✅" else "لم يتم المنح") }
            }
        }
        findViewById<Button>(R.id.btn_stop_all).setOnClickListener {
            ScreenCaptureService.stop(this)
            EspOverlayService.stop(this)
            FloatingMenuService.stop(this)
            toast("تم الإيقاف")
        }

        // ═══ زر اختبار المحرك Native ═══
        findViewById<Button>(R.id.btn_native_radar).setOnClickListener {
            scope.launch(Dispatchers.IO) {
                val acc = isAccOn()
                val shiz = ShizukuHelper.available()
                val shizGrants = ShizukuHelper.granted()

                val sb = StringBuilder()
                sb.append("📋 فحص المتطلبات:\n")
                sb.append("  • خدمة الوصول: ${if (acc) "مفعّلة ✅" else "مغلقة ❌ ← شغّل مفتاح الخدمة من زر رقم 4"}\n")
                sb.append("  • Shizuku: ${if (!shiz) "غير مثبت (اختياري حالياً)" else if (shizGrants) "ممنوح ✅" else "مثبت لكن بدون إذن"}\n\n")

                val attached = RadarManager.attachPubg()
                val pid = RadarManager.attachedPid
                sb.append("🎮 عملية اللعبة: ")
                sb.append(if (attached) "PID=$pid ✅" else "غير مشغلة/غير مكتشفة ❌")
                sb.append("\n\n")

                if (attached) {
                    val result = RadarManager.bootstrapScan(null)
                    sb.append("📚 نتائج قراءة الذاكرة:\n")
                    if (result.isEmpty()) {
                        sb.append("  — محجوب/فشل (\n")
                        sb.append("  🔍 التشخيص الداخلي: ${RadarManager.lastDiag}\n")
                        sb.append("  ← أرسل لي هذه النافذة بالضبط")
                    } else {
                        for ((k, v) in result.entries.take(6)) {
                            sb.append("  ").append(k).append(" → 0x")
                               .append(java.lang.Long.toHexString(v)).append("\n")
                        }
                        sb.append("\n✅ قراءة حية من ذاكرة ببجي — نجح كامل!")
                        Shared.radarReady = true
                        Shared.memoryRadar = true
                        sb.append("\n\n⚡ الرادار الفوري (ذاكرة) أصبح مفعلًا")
                        sb.append("\n   🎯 ادخل أي مباراة تدريب وستبدأ صناديق فورية")
                    }
                } else if (!shizGrants) {
                    sb.append("💡 الحل المضمون: تفعيل Shizuku (3 دقائق مرة واحدة)\n")
                    sb.append("  1) اضغط زر Shizuku ← ثبّت التطبيق\n")
                    sb.append("  2) افتحه ← إقران لاسلكي (اتبع معالج الإعداد)\n")
                    sb.append("  3) اضغط تشغيل ← ارجع هنا ← أعطِ الإذن ← أعد الزر")
                } else {
                    sb.append("❌ لم تُكتشف عملية اللعبة عبر Shizuku either.")
                    sb.append("\n  🔍 التشخيص الداخلي: ${RadarManager.lastDiag}")
                    sb.append("\n\n💡 الحل: انسخ رسالة التشخيص وأرسلها لي.")
                }
                withContextMain(sb.toString())
            }
        }

        showDisclaimerOnce()
        refreshStatus()
    }

    private fun withContextMain(text: String) {
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("🔬 محرك الرادار الأصلي")
                .setMessage(text)
                .setPositiveButton("موافق", null)
                .show()
        }
    }

    private fun instance_lastCrash(): String? = com.zoronext.noroot.App.instance.lastCrash()

    private fun ensureNotificationPerm() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun showDisclaimerOnce() {
        val sp = getPreferences(Context.MODE_PRIVATE)
        if (sp.getBoolean("disc", false)) return
        AlertDialog.Builder(this)
            .setTitle("تنبيه مهم")
            .setMessage(
                "استخدام أي أداة مساعدة قد يخالف شروط الخدمة ولعبتك ومن الممكن أن يؤدي لتقييد الحساب.\n\n" +
                "استخدم التطبيق بمسؤوليتك الشخصية، ونحن لسنا مسؤولين عن أي إجراء."
            )
            .setPositiveButton("موافق") { d, _ ->
                sp.edit().putBoolean("disc", true).apply(); d.dismiss()
            }
            .setCancelable(false).show()
    }

    private fun refreshStatus() {
        val sb = StringBuilder("الحالة:\n")
        sb.append(if (Settings.canDrawOverlays(this)) "  ✔ العرض فوق التطبيقات\n" else "  ✖ العرض فوق التطبيقات\n")
        sb.append(if (isAccOn()) "  ✔ خدمة الوصول (Aim Assist + رادار)\n" else "  ✖ خدمة الوصول (مطلوبة للرادار الجديد)\n")
        sb.append(if (ShizukuHelper.available()) "  ✔ Shizuku متوفر\n" else "  ✖ Shizuku غير مثبت (اختياري)\n")
        status.text = sb.toString()
    }

    private fun isAccOn(): Boolean =
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains(packageName) == true

    /** معالج سامسونج: الحاجب التلقائي يمنع تفعيل الخدمة للتطبيقات المثبتة خارج المتاجر */
    private fun showAccessWizard() {
        val samsung = android.os.Build.MANUFACTURER.contains("samsung", ignoreCase = true)
        if (isAccOn()) {
            toast("✅ خدمة الوصول مفعّلة — الرادار جاهز")
            return
        }
        val msg = if (samsung) {
            "لأن التطبيق مثبت خارج متجر جوجل، الحاجب التلقائي يمنع تفعيل الخدمة.\n\n" +
            "الخطوات (30 ثانية):\n" +
            "1️⃣ اضغط «افتح إعدادات الأمان» بالأسفل\n" +
            "2️⃣ أطفئ «الحاجب التلقائي» (Auto Blocker)\n" +
            "3️⃣ ارجع هنا واضغط «تفعيل الخدمة الآن»\n" +
            "4️⃣ شغّل مفتاح خدمة زورو نو روت ← سماح\n\n" +
            "💡 بعدها يمكنك إعادة تشغيل الحاجب — التصريح يبقى محفوظًا"
        } else {
            "شغّل مفتاح خدمة «Zoro NoRoot» من قائمة الخدمات ثم اضغط سماح"
        }
        AlertDialog.Builder(this)
            .setTitle("🔐 تفعيل خدمة الوصول")
            .setMessage(msg)
            .setPositiveButton("🚪 فتح إعدادات الأمان") { _, _ ->
                wantAutoResume = true   // عند العرض تلقائيًا افتح قائمة الخدمة
                openSecuritySettings()
            }
            .setNegativeButton("تفعيل الخدمة الآن") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .show()
    }

    private fun openSecuritySettings() {
        // مسار سامسونج المباشر لصفحة الأمان ثم fallback عام
        try {
            val i = Intent()
            i.component = android.content.ComponentName(
                "com.samsung.android.sm.ui", "com.samsung.android.sm.ui.security.SecurityMainHubActivity"
            )
            startActivity(i)
        } catch (_: Throwable) {
            try {
                startActivity(Intent("com.samsung.android.sm.ui.SECURITY"))
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // 🔥 تسخين Shizuku — فقط عند الحاجة الأولى (لا يكرر عند كل فتح)
        if (!com.zoronext.noroot.perf.ShizukuHelper.isWarmed()
            && com.zoronext.noroot.perf.ShizukuHelper.available()
            && com.zoronext.noroot.perf.ShizukuHelper.granted()) {
            Thread { com.zoronext.noroot.perf.ShizukuHelper.warmUp() }.start()
        }
        // تشغيل ذاتي: إذا التصاريح ممنوحة من جلسة سابقة، شغّل كل شيء بلا ضغطة
        if (Settings.canDrawOverlays(this) && isAccOn()) {
            FloatingMenuService.start(this)
            EspOverlayService.start(this)
            Shared.accCaptureActive = true
        }
        // سلوك ذكي: إذا كان الإذن فوق التطبيقات جاهزًا والخدمة مفعلة الآن → ارفع اللوحة فورًا
        if (wantAutoResume) {
            wantAutoResume = false
            if (isAccOn()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
    }

    /** علم داخلي: يفتح قائمة الخدمات تلقائيًا بعد عودة المستخدم من إطفاء الحاجب */
    private var wantAutoResume = false
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
