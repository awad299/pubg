package com.zoronext.noroot.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.zoronext.noroot.App
import com.zoronext.noroot.Shared
import com.zoronext.noroot.capture.ScreenCaptureService

/**
 * زر الجوهرة العائم + لوحة مفاتيح تشغيل مثل لوحات المود مينو — برمجي بالكامل بدون layouts.
 */
class FloatingMenuService : android.app.Service() {

    private var wm: WindowManager? = null
    private var bubble: LinearLayout? = null
    private var panel: ViewGroup? = null
    private var uiHandler: android.os.Handler? = null

    override fun onBind(intent: Intent?) = null

    @SuppressLint("ClickableViewAccessibility", "UseSwitchCompatOrMaterialCode")
    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val scrH = resources.displayMetrics.heightPixels

        val dp = { v: Int ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
        }

        /* ===== الزر ===== */
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundRound(Color.parseColor("#CC101828"))
        }
        val lbl = TextView(this).apply {
            text = "Z"; setTextColor(Color.WHITE); textSize = 20f
            gravity = Gravity.CENTER
        }
        b.addView(lbl, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        val blp = WindowManager.LayoutParams(dp(52), dp(52),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24); y = dp(140)
        }
        wm!!.addView(b, blp)

        var downX = 0f; var downRawX = 0f; var downY = 0f; var downRawY = 0f
        var moved = false
        b.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = blp.x.toFloat(); downY = blp.y.toFloat()
                    downRawX = ev.rawX; downRawY = ev.rawY; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val nx = (downX + (ev.rawX - downRawX)).toInt()
                    val ny = (downY + (ev.rawY - downRawY)).toInt()
                    if (Math.abs(ev.rawX - downRawX) > 8 || Math.abs(ev.rawY - downRawY) > 8) moved = true
                    try {
                        blp.x = nx; blp.y = ny
                        wm!!.updateViewLayout(b, blp)   // ← الإصلاح: تطبيق الموضع فورًا
                    } catch (_: Throwable) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel(dp)
                    true
                }
                else -> false
            }
        }
        bubble = b

        /* ===== اللوحة ===== */
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            setBackgroundRound(Color.parseColor("#EE0B111E"))
        }
        fun title(t: String) = p.addView(TextView(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 15f
            setPadding(0, dp(6), 0, dp(4))
        })
        fun sw(label: String, init: () -> Boolean, onChange: (Boolean) -> Unit): CompoundButton {
            val s = Switch(this)
            s.text = label; s.setTextSize(15f)
            // ألوان واضحة: أخضر عند التشغيل، رمادي عند الإيقاف
            val sl = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#39FF8A"), Color.parseColor("#556072"))
            )
            s.trackTintList = sl
            s.thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            s.setTextColor(Color.WHITE)
            s.isChecked = init()
            // الصف كله يبدّل المفتاح (مساحة لمس كبيرة)
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(7), 0, dp(7))
                setOnClickListener { s.toggle() }
            }
            s.setOnCheckedChangeListener { _, checked -> onChange(checked) }
            wrap.addView(s)
            p.addView(wrap)
            return s
        }
        fun btn(text: String, onClick: (Context) -> Unit) {
            p.addView(Button(this).apply {
                this.text = text
                setBackgroundColor(Color.parseColor("#17263C")); setTextColor(Color.WHITE)
                setOnClickListener { onClick(this@FloatingMenuService) }
            })
        }

        title("⚙️ ZORO NOROOT")

        // عدّاد مباشر: كم هدف يشوفه الرادار الآن
        val counter = TextView(this).apply {
            text = "🎯 الأهداف المكتشفة: 0"
            setTextColor(Color.parseColor("#39FF8A")); textSize = 13f
        }
        p.addView(counter)
        val h = android.os.Handler(android.os.Looper.getMainLooper()); uiHandler = h
        val tick = object : Runnable {
            override fun run() {
                try {
                    val n = Shared.targets.value.size
                    counter.text = if (n > 0) "🎯 أهداف: $n" else "🎯 لا أهداف… جرّب معايرة"
                } catch (_: Throwable) {}
                h.postDelayed(this, 300)
            }
        }
        h.post(tick)

        // بوت: خلايا Debug ثابتة قرب الأعلى تشوش؟ نجعل العداد يعرض حجم التتبّع الحي مباشرة
        // (المصدر نفسه الذي يرسم به ESP) — لا تفرق بين الرسم والعدّاد

        title("👻 وضع الشبح (أقصى أمان)")
        sw("وضع الشبح: بلا لمس اصطناعي", { Shared.ghostMode }, { Shared.ghostMode = it; Shared.saveProfile(this) })
        sw("📳 إنذار اهتزاز للهدف القريب", { Shared.vibAlert }, { Shared.vibAlert = it; Shared.saveProfile(this) })

        title("⚡ النظام التلقائي v2")
        sw("رادار ذاتي (بلا معايرة)", { Shared.autoMode }, { Shared.autoMode = it; Shared.saveProfile(this) })
        sw("الهيكل العظمي 🦴", { Shared.skeleton }, { Shared.skeleton = it; Shared.saveProfile(this) })
        sw("📷 الالتقاط التلقائي", { Shared.accCaptureActive }, { Shared.accCaptureActive = it; Shared.saveProfile(this) })
        sw("🟡 Debug: عيون المحرك الخام", { Shared.debugMode }, { Shared.debugMode = it })

        title("🔍 مدى الكشف")
        btn("دقة العدو: ${Shared.analysisRes}px (اضغط للتبديل)", {
            Shared.analysisRes = when (Shared.analysisRes) {
                320 -> 480
                480 -> 640
                else -> 320
            }
            android.widget.Toast.makeText(this,
                if (Shared.analysisRes == 640) "دقة بعيد ✅ تكشف حتى ٤٠٠م (مصاصة أكبر)" 
                else if (Shared.analysisRes == 480) "دقة متوازنة"
                else "دقة سريعة (قريب فقط)",
                android.widget.Toast.LENGTH_SHORT).show()
        })

        title("🎨 بروفايلات الكشف الجاهزة")
        btn("🖐️ معايرة باللمس (الأدق!)", {
            val it2 = android.content.Intent(this, com.zoronext.noroot.esp.CalibrationActivity::class.java)
            it2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!Shared.accCaptureActive) Shared.accCaptureActive = true
            startActivity(it2)
        })
        sw("كاشف البشرة (للبوتات)", { Shared.skinDetect }, {
            Shared.skinDetect = it; Shared.saveProfile(this)
        })
        btn("🔴 علامة العدو (الحمراء)", {
            Shared.hueLow = 330f; Shared.hueHigh = 25f
            Shared.satMin = 0.22f; Shared.valMin = 0.30f
            toastCalc()
        })
        btn("🟠 البرتقالي/الأصفر", {
            Shared.hueLow = 20f; Shared.hueHigh = 60f
            Shared.satMin = 0.30f; Shared.valMin = 0.35f
            toastCalc()
        })
        btn("🔵 الأزرق/السماوي", {
            Shared.hueLow = 180f; Shared.hueHigh = 250f
            Shared.satMin = 0.30f; Shared.valMin = 0.35f
            toastCalc()
        })
        sw("حساسية عالية (أهداف أبعد)", { Shared.sensHigh }, { Shared.sensHigh = it })

        sw("ESP صناديق", { Shared.espBoxes }, { Shared.espBoxes = it; refreshEsp() })
        sw("خطوط تصويب", { Shared.espLines }, { Shared.espLines = it; refreshEsp() })
        sw("معلومات الهدف", { Shared.espInfo }, { Shared.espInfo = it; refreshEsp() })
        sw("Aim Assist", { Shared.aimEnabled }, { Shared.aimEnabled = it })

        title("قوة التصحيح: ${(Shared.aimStrength * 100).toInt()}%")
        btn("قوة + ", { Shared.aimStrength = (Shared.aimStrength + 0.1f).coerceAtMost(0.9f) })
        btn("قوة − ", { Shared.aimStrength = (Shared.aimStrength - 0.1f).coerceAtLeast(0.1f) })

        title("محرك الرؤية")
        sw("📷 رادار بلا تسجيل شاشة (خدمة الوصول)", { Shared.accCaptureActive }, { Shared.accCaptureActive = it })
        btn("FPS + (${Shared.detectorFps})", {
            Shared.detectorFps = if (Shared.detectorFps >= 30) 10 else Shared.detectorFps + 5
        })
        btn("إيقاف سنابات الشاشة", { ScreenCaptureService.stop(this) })

        title("🧰 تشخيص")
        btn("📡 حالة المحرك (Ping)", {
            val f = com.zoronext.noroot.assist.AimAssistService.lastFrame
            val acc = try {
                android.provider.Settings.Secure.getString(
                    contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )?.contains("com.zoronext.noroot") == true
            } catch (_: Throwable) { false }
            val msg =
                "خدمة الوصول: ${if (acc) "مفعّلة ✅" else "مغلقة ❌"}\n" +
                "لقطة أخيرة: ${if (f != null) "${f.width}×${f.height} ✅" else "لا توجد ❌"}\n" +
                "أهداف حالية: ${Shared.targets.value.size}\n" +
                "داخل اللعبة: ${if (Shared.gameVisible) "نعم ✅" else "لا"}\n" +
                "الالتقاط: ${if (Shared.accCaptureActive) "مفعل" else "مغلق"}"
            showSafeDialog("📡 الحالة المباشرة", msg)
        })

        p.visibility = LinearLayout.GONE

        /* الشريط العلوي: حالة الخدمة بزر تشغيل مباشر */
        val statusLine = TextView(this).apply {
            text = ""
            textSize = 13f
            setPadding(0, dp(2), 0, dp(6))
        }
        p.addView(statusLine, 0)
        val stTick = object : Runnable {
            override fun run() {
                try {
                    val acc = Settings.Secure.getString(
                        contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                    )?.contains("com.zoronext.noroot") == true
                    val svc = com.zoronext.noroot.assist.AimAssistService.lastFrame != null
                    val n = Shared.targets.value.size
                    if (!acc) {
                        statusLine.text = "❌ خدمة الوصول مغلقة — اضغط هنا لتفعيلها"
                        statusLine.setTextColor(Color.parseColor("#FF6B6B"))
                        statusLine.setOnClickListener {
                            startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    } else if (!svc) {
                        statusLine.text = "⏳ الخدمة تشتغل… ينتظر أول لقطة"
                        statusLine.setTextColor(Color.parseColor("#FFD75E"))
                        statusLine.setOnClickListener(null)
                    } else {
                        statusLine.text = "✅ الرادار يعمل — لقطات حية واصلة"
                        statusLine.setTextColor(Color.parseColor("#39FF8A"))
                        statusLine.setOnClickListener(null)
                    }
                } catch (_: Throwable) {}
                uiHandler?.postDelayed(this, 700)
            }
        }
        stTick.run()

        /* لف اللوحة داخل Scroll — عرض 40% من الشاشة فقط حتى لا تغطي اللعبة */
        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            addView(p, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        p.visibility = LinearLayout.VISIBLE

        val screenW = resources.displayMetrics.widthPixels
        val plp = WindowManager.LayoutParams(
            (screenW * 0.40f).toInt(),
            (scrH * 0.58f).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.TOP
            x = dp(10); y = dp(60)
        }
        wm!!.addView(sv, plp)
        panel = sv
    }

    /** نافذة رسائل عائمة آمنة من داخل الخدمة (بديل AlertDialog الذي ينهار) */
    private fun showSafeDialog(title: String, message: String) {
        try {
            val dp = { v: Int ->
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#F0101826"))
                setPadding(dp(14), dp(10), dp(14), dp(12))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F0101826")); cornerRadius = 22f
                    setStroke(dp(1), Color.parseColor("#39FF8A"))
                }
            }
            box.addView(TextView(this).apply {
                text = title; setTextColor(Color.parseColor("#39FF8A")); textSize = 15f
                setPadding(0, 0, 0, dp(6))
            })
            box.addView(TextView(this).apply {
                text = message; setTextColor(Color.WHITE); textSize = 13f
            })
            box.addView(Button(this).apply {
                text = "إغلاق"
                setBackgroundColor(Color.parseColor("#17263C")); setTextColor(Color.WHITE)
                setOnClickListener { try { wm?.removeView(box) } catch (_: Throwable) {} }
            })
            val lp = WindowManager.LayoutParams(
                dp(270), ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            wm?.addView(box, lp)
        } catch (_: Throwable) {}
    }

    private fun toastCalc() {
        android.widget.Toast.makeText(this, "تم تغيير بروفايل الكشف ✅", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun refreshEsp() {
        val ctx = App.instance
        if (Shared.espBoxes || Shared.espLines || Shared.espInfo) EspOverlayService.start(ctx)
        else EspOverlayService.stop(ctx)
    }

    private fun togglePanel(@Suppress("UNUSED_PARAMETER") dp: (Int) -> Int) {
        panel?.visibility =
            if (panel?.visibility == LinearLayout.VISIBLE) LinearLayout.GONE
            else LinearLayout.VISIBLE
    }

    private fun LinearLayout.setBackgroundRound(colorInt: Int) {
        background = GradientDrawable().apply {
            setColor(colorInt)
            cornerRadius = 26f
        }
    }

    override fun onDestroy() {
        uiHandler?.removeCallbacksAndMessages(null); uiHandler = null
        try { wm?.removeViewImmediate(bubble) } catch (_: Throwable) {}
        try { wm?.removeViewImmediate(panel) } catch (_: Throwable) {}
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context) = ctx.startService(Intent(ctx, FloatingMenuService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, FloatingMenuService::class.java))
    }
}
