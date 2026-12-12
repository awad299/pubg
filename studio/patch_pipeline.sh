#!/usr/bin/env bash
# ============================================================
#  Ludus Studio — Patch Pipeline v0.1
#  مصنع لودرز: فك APK -> حقن مكتبة ESP/Menu -> إعادة توقيع
#  الاستخدام: ./patch_pipeline.sh <source.apk> <output_tag>
# ============================================================
set -e

APK="$1"
TAG="${2:-mod-$(date +%m%d-%H%M)}"
ROOT="$(cd "$(dirname "$0")" && pwd)"
BIN="$ROOT/bin"
WS="$ROOT/workspace/$TAG"
LIB_SRC="$ROOT/injected_lib"          # مكتباتنا native + config
KEYSTORE="$ROOT/keys/studio.keystore"

[ -f "$APK" ] || { echo "❌ APK غير موجود: $APK"; exit 1; }
mkdir -p "$WS" "$ROOT/keys"

echo "── [1/5] فك APK ──"
java -jar "$BIN/apktool.jar" d -f -o "$WS/decoded" "$APK" >/dev/null

echo "── [2/5] قراءة معلومات الحزمة ──"
PKG=$(grep -m1 'package=' "$WS/decoded/AndroidManifest.xml" | sed -E 's/.*package="([^"]+)".*/\1/')
VN=$(grep -m1 'android:versionName' "$WS/decoded/AndroidManifest.xml" | sed -E 's/.*versionName="([^"]+)".*/\1/')
echo "   package: $PKG | version: $VN"

echo "── [3/5] حقن المكتبة + تعديل المانيفست ──"
ABI_DIR="$WS/decoded/lib/arm64-v8a"
mkdir -p "$ABI_DIR"
[ -f "$LIB_SRC/libESPOverlay.so" ] && cp "$LIB_SRC/libESPOverlay.so" "$ABI_DIR/"
# تغيير اسم الحزمة حتى يمكن التثبيت بجانب الأصلية (اختياري: اجعله .studio)
sed -i "s/package=\"$PKG\"/package=\"$PKG.studio\"/" "$WS/decoded/AndroidManifest.xml"
echo "   ✅ المكتبة محقونة + الحزمة: $PKG.studio"

echo "── [4/5] بناء APK غير موقّع ──"
java -jar "$BIN/apktool.jar" b "$WS/decoded" -o "$WS/unsigned.apk" >/dev/null

# zipalign عبر build-tools
BT=$(ls -d /opt/android-sdk/build-tools/* 2>/dev/null | sort -V | tail -1)
"$BT/zipalign" -f -p 4 "$WS/unsigned.apk" "$WS/aligned.apk"

echo "── [5/5] التوقيع ──"
KS="$KEYSTORE"; KP="studio12345"; ALIAS="studio"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias $ALIAS -keyalg RSA -keysize 2048 \
    -validity 10950 -storepass $KP -keypass $KP \
    -dname "CN=Ludus Studio,O=Ludus,C=SA" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:$KP --ks-key-alias $ALIAS \
  --out "$ROOT/output-$TAG.apk" "$WS/aligned.apk"

echo ""
echo "🎉 تم: $(realpath $ROOT/output-$TAG.apk)"
echo "   ملاحظة: مكتبة ESP تحتاج offsets هذا الإصدار في: patches/$PKG-$VN.yaml"
