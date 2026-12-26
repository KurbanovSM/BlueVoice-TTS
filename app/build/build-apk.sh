#!/usr/bin/env bash
# Linux x86_64, Java 21 JRE; Android SDK build-tools r35, android-35 r02, ECJ and ORT 1.24.3 AAR.
set -euo pipefail
app="$(cd "$(dirname "$0")/.." && pwd)"
tools="$(cd "$app/../tools" && pwd)"
bt="$tools/sdk/android-15"
platform="$tools/sdk/android-35/android.jar"
src="$app/src/main"
out="$app/build/apk-work"
native="${NATIVE_LIB:-$app/engine/target/aarch64-linux-android/release/libblue_android.so}"
test -s "$native" || { echo "Native library missing: $native" >&2; exit 1; }
test -s "$tools/ort-1.24.3/jni/arm64-v8a/libonnxruntime.so"
readelf -h "$native" | grep 'Machine:.*AArch64' >/dev/null
for export_name in nativeLoad nativeSynth nativeReport nativeRelease; do
  readelf -Ws "$native" | grep "Java_ru_luna_bluetts_Engine_${export_name}$" >/dev/null
done
# Android 15/16 devices may require 16 KiB ELF load segments, not only ZIP alignment.
for so in "$native" "$tools/ort-1.24.3/jni/arm64-v8a/"*.so; do
  readelf -lW "$so" | awk '/^  LOAD/{n++; if($NF!="0x4000" && $NF!="0x10000" && $NF!="0x200000") bad++} END{exit(n==0||bad!=0)}' || { echo "Invalid ELF page alignment: $so" >&2; exit 1; }
done
rm -rf "$out" # A dedicated generated scratch directory; avoids stale class files in repeated builds.
mkdir -p "$out/generated" "$out/classes" "$out/dex" "$out/package/lib/arm64-v8a"
"$bt/aapt2" compile --dir "$src/res" -o "$out/resources.zip"
"$bt/aapt2" link -I "$platform" --manifest "$src/AndroidManifest.xml" --java "$out/generated" \
  -A "$src/assets" --auto-add-overlay -R "$out/resources.zip" -o "$out/base.apk"
mapfile -d '' -t files < <(find "$src/java" "$app/engine/java" "$out/generated" -name '*.java' -print0)
java -jar "$tools/ecj.jar" -source 1.8 -target 1.8 -encoding UTF-8 -proc:none \
  -bootclasspath "$platform:$bt/core-lambda-stubs.jar" -classpath "$tools/ort-1.24.3/classes.jar" \
  -d "$out/classes" "${files[@]}"
mapfile -d '' -t classes < <(find "$out/classes" -name '*.class' -print0)
"$bt/d8" --min-api 29 --lib "$platform" --output "$out/dex" "${classes[@]}" "$tools/ort-1.24.3/classes.jar"
cp "$out/dex/"*.dex "$out/package/"
cp "$native" "$out/package/lib/arm64-v8a/libblue_android.so"
cp "$tools/ort-1.24.3/jni/arm64-v8a/"*.so "$out/package/lib/arm64-v8a/"
(cd "$out/package" && zip -q -0 -r "$out/base.apk" .)
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Require the original v1 signing key for every subsequent update, never generate a replacement silently.
ks="${BLUEVOICE_KEYSTORE:-$app/build/signing/bluevoice-v1-signing.p12}"
passfile="${BLUEVOICE_PASSWORD_FILE:-$app/build/signing/bluevoice-v1-password.txt}"
[ -s "$ks" ] && [ -s "$passfile" ] || { echo "Restore the backed-up BlueVoice signing key and password" >&2; exit 1; }
if [ "${BLUEVOICE_LOCAL_BUILD:-0}" != 1 ]; then
keytool -list -v -keystore "$ks" -storepass:file "$passfile" | grep -q 'FD:C5:AB:D7:09:48:86:47:FD:6B:53:3B:54:38:40:A9:22:CF:5E:8D:7D:A0:E7:52:15:99:E5:07:71:4D:3A:2E' || { echo "Wrong signing key" >&2; exit 1; }
else
  echo "Independent local build: cannot update the official signed APK" >&2
fi
apk="$app/build/BlueVoice-TTS-0.2.1-arm64.apk"
"$bt/apksigner" sign --ks "$ks" --ks-pass "file:$passfile" \
  --ks-key-alias bluevoice --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$apk" "$out/aligned.apk"
"$bt/apksigner" verify --verbose --print-certs "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
"$bt/aapt" dump badging "$apk" > "$out/badging.txt"
"$bt/aapt" dump xmltree "$apk" AndroidManifest.xml > "$out/manifest.txt"
for label in 'ru.luna.bluetts' 'BlueService' 'android.intent.action.TTS_SERVICE' 'android.speech.tts'; do grep -F "$label" "$out/manifest.txt" >/dev/null; done
unzip -tq "$apk"
head -15 "$out/badging.txt"
sha256sum "$apk"
