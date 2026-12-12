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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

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
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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

        showDisclaimerOnce()
        refreshStatus()
    }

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

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // تشغيل ذاتي: إذا التصاريح ممنوحة من جلسة سابقة، شغّل كل شيء بلا ضغطة
        if (Settings.canDrawOverlays(this) && isAccOn()) {
            FloatingMenuService.start(this)
            EspOverlayService.start(this)
            Shared.accCaptureActive = true
        }
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
