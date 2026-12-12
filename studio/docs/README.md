# 🏭 Ludus Studio — مصنع اللودرز التجاري

## الفكرة التجارية
بدل بيع لودر واحد، أداة تصنع **نسخة معدلة من أي إصدار للعبة**:
مكتبة ESP مدمجة في العميل نفسه + بوابة مفاتيح → تبيع رخصًا (أسبوعية/شهرية/دائمة).

## المكونات
```
studio/
├── patch_pipeline.sh      # خط الإنتاج: فك → حقن → بناء → توقيع ✅ جاهز
├── bin/apktool.jar        # أداة الفك/البناء ✅ جاهز
├── injected_lib/          # مكتبتنا native (libESPOverlay.so) — قيد التطوير
├── patches/*.yaml         # offsets لكل إصدار — قلب التحديثات
├── workspace/             # مساحات العمل المؤقتة
└── docs/BUSINESS.md       # نموذج البيع والتوزيع
```

## التشغيل
```bash
./patch_pipeline.sh /path/to/PUBG.apk my-tag
# الناتج: studio/output-my-tag.apk (معدّل + موقّع + باسم حزمة .studio)
```

## ما المتبقي لبناء منتج كامل؟
1. **libESPOverlay.so** — مكتبة ImGui تحقن في `PostRender` وتستدعي `K2_DrawLine/Text`
   (هذا قلب العمل — يحتاج تطوير NDK + اختبار على الجهاز)
2. **محدّث offsets** — سكربت يستخرج offsets من libUE4.so للإصدار الجديد تلقائيًا (Pattern Scan)
3. **بوابة المفاتيح** — Firebase RT مثل ShieldX (كود جاهز مألوف)
4. ** bypass توقيع ACE** — الأصعب (Spell/Hide] techniques تتطور كل شهر)
