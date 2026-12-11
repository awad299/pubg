# ⚡ Zoro NoRoot — تطبيق ببجي موبايل بدون روت

مشروع مبني بعد دراسة معمارية **ZoroPro v1.1** (انظر قسم الدراسة بالأسفل)، بصيغة تعمل **تمامًا بدون روت**
عبر ثلاث تقنيات قياسية:

| الميزة | كيف تشتغل بدون روت |
|---|---|
| 🟩 ESP (صناديق + خطوط + معلومات) | `MediaProjection` يلتقط الشاشة ← محرك ألوان HSV ← تراكب رسم `TYPE_APPLICATION_OVERLAY` |
| 🎯 Aim Assist | `AccessibilityService.dispatchGesture` يصحح اللمسة نحو أقرب هدف برفق |
| 🚀 تسريع الجهاز | قتل خلفيات عبر `KILL_BACKGROUND_PROCESSES` + تحسينات رسوم اختيارية عبر **Shizuku** (ADB تفويض لمرة واحدة) |

> ⚠️ **توازيق:** أي أداة مساعدة قد تخالف شروط الخدمة للعبة. المشروع تعليمي/تقني، واستخدامه مسؤوليتك الشخصية.

---

## 🗂️ معمارية المشروع

```
app/src/main/java/com/zoronext/noroot/
├── App.kt                     # حالة مشتركة + إعدادات (Shared)
├── MainActivity.kt            # إعداد التصاريح + تشغيل/إيقاف + توازيق
├── capture/
│   └── ScreenCaptureService.kt  # MediaProjection → نبضات (خدمة أمامية mediaProjection)
├── esp/
│   └── EspEngine.kt           # تصنيف HSV + Blobs + فلترة شكلية + تتبّع EMA
├── overlay/
│   ├── EspOverlayService.kt   # طبقة رسم ESP (لا تلمس الشاشة)
│   └── FloatingMenuService.kt # زر الجوهرة + لوحة تشغيل عائمة
├── assist/
│   └── AimAssistService.kt    # محرك اللمس الذكي (Accessibility gestures)
└── perf/
    ├── GameBooster.kt         # تجميد الخلفيات
    └── ShizukuHelper.kt       # أوامر shell بمستوى ADB بدون روت
```

### تدفق البيانات
```
[MediaProjection] --frames--> [EspEngine: HSV + Blob + Track] --> [Shared.targets]
                                                                      │
                                              ┌───────────────────────┼───────────────────┐
                                              ▼                       ▼                   ▼
                                     [EspOverlayService]    [AimAssistService]    [Log/Future features]
```

---

## 🔧 خطوات البناء

1. افتح Android Studio (Koala+) → Open → هذا المجلد
2. انتظر مزامنة Gradle
3. Build → Generate Signed APK (أو `./gradlew assembleRelease`)
4. يتطلب جهاز **أندرويد 8.0+**

## 🕹️ خطوات الاستخدام على الجهاز
1. اسمح **بالعرض فوق التطبيقات**
2. اضغط "تشغيل محرك الرؤية" ← وافق على تسجيل الشاشة
3. أظهر **اللوحة العائمة** (زر Z)
4. للـ Aim: فعّل **خدمة الوصول** من الإعدادات ثم شغّل المفتاح من اللوحة

## 🎨 معايرة كاشف الألوان (الأهم!)
كاشف الرؤية يبحث عن لون "الأيامي/الزي" الظاهر لأعدائك حسب وضع الرسوم عندك:
- عدّل `hueLow/hueHigh/satMin/valMin` من `App.kt` (أو أضف صفحة معايرة)
- **نصيحة:** اجعل لعبتك على أسلوب رسوم ثابت الألوان، وشغّل "بروتوكول اللون" واحداً فقط

| الإعداد | القيمة المقترحة |
|---|---|
| FPS المحرك | 15 (متوازن) / 25-30 (هاتف قوي) |
| أهداف كحد أقصى | 6 |
| قوة Aim | 55% للبداية |

---

## 📚 ماذا وجدنا في ZoroPro الأصلي؟ (نتيجة الدراسة)
- حزمة `com.zoro.kernel` – نافذة عائمة (SYSTEM_ALERT_WINDOW) مثل لوحات المود مينو
- `assets/bash_executor.bin`: ثُنائي ARM64 **ينفَّذ عبر `su -c`** (أي أنه يحتاج روت!)
- `su -c '/data/adb/modules/KPatch-Next/bin/kpatch ...'`: **موديول كيرنل KPatch‑Next** يقرأ ذاكرة اللعبة مباشرة (`proc/pid/maps`)
- `libnative-lib.so`: دوال JNI باسمها الصريح:
  - `Java_com_zoro_kernel_services_ESPView_DrawOn/SetupDrawing/ScreenSize`
  - `MainFragment_LoadKPatchNextModule`
  - `isPlayerHealth/isPlayerDistance/isPlayerName/...` → **يقرأ اللاعبين من الذاكرة**
- `service_views.views.ViewESP / ViewAimBotUmer / ViewBulletTrack`
- الحزم المدعومة: `com.tencent.ig`, `com.pubg.krmobile`, `com.pubg.imobile`, `com.tencent.igfit`
- الكلاسات مشوّهة بأسماء `OooO00o/o00OO0o` لأجل معاكة الهندسة العكسية

**الاستنتاج:** ميزاته كلها تتوقف على روت + موديول كيرنل لهذا أسلوبنا هنا مختلف جذريًا ويحقق "بدون روت" بأمان أكبر وأداء أفضل ثباتًا.

---

## 🛣️ خطة التطوير القادمة
- [ ] صفحة معايرة HSV باللمس (لمس الزي ← ضبط تلقائي)
- [ ] Bullet Track Guide (خط توجيه رصاص)
- [ ] مراقب Ping/تلميعات WiFi حديثة
- [ ] اهتزاز عند دخول عدو في المجال
- [ ] حفظ الإعدادات + حسابات/لقطات معايرة لأجهزة شائعة
