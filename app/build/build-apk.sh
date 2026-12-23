#!/usr/bin/env bash
# Linux x86_64, Java 21 JRE; Android SDK build-tools r35, android-35 r02, ECJ and ORT 1.23.2 AAR.
set -euo pipefail
app="$(cd "$(dirname "$0")/.." && pwd)"
tools="$(cd "$app/../tools" && pwd)"
bt="$tools/sdk/android-15"
platform="$tools/sdk/android-35/android.jar"
src="$app/src/main"
out="$app/build/apk-work"
native="${NATIVE_LIB:-$app/engine/target/aarch64-linux-android/release/libblue_android.so}"
test -s "$native" || { echo "Native library missing: $native" >&2; exit 1; }
test -s "$tools/ort/jni/arm64-v8a/libonnxruntime.so"
readelf -h "$native" | grep 'Machine:.*AArch64' >/dev/null
for export_name in nativeLoad nativeSynth nativeReport nativeRelease; do
  readelf -Ws "$native" | grep "Java_ru_luna_bluetts_Engine_${export_name}$" >/dev/null
done
# Android 15/16 devices may require 16 KiB ELF load segments, not only ZIP alignment.
for so in "$native" "$tools/ort/jni/arm64-v8a/"*.so; do
  readelf -lW "$so" | awk '/^  LOAD/{n++; if($NF!="0x4000" && $NF!="0x10000" && $NF!="0x200000") bad++} END{exit(n==0||bad!=0)}' || { echo "Invalid ELF page alignment: $so" >&2; exit 1; }
done
rm -rf "$out" # A dedicated generated scratch directory; avoids stale class files in repeated builds.
mkdir -p "$out/generated" "$out/classes" "$out/dex" "$out/package/lib/arm64-v8a"
"$bt/aapt2" compile --dir "$src/res" -o "$out/resources.zip"
"$bt/aapt2" link -I "$platform" --manifest "$src/AndroidManifest.xml" --java "$out/generated" \
  -A "$src/assets" --auto-add-overlay -R "$out/resources.zip" -o "$out/base.apk"
mapfile -d '' -t files < <(find "$src/java" "$app/engine/java" "$out/generated" -name '*.java' -print0)
java -jar "$tools/ecj.jar" -source 1.8 -target 1.8 -encoding UTF-8 -proc:none \
  -bootclasspath "$platform:$bt/core-lambda-stubs.jar" -classpath "$tools/ort/classes.jar" \
  -d "$out/classes" "${files[@]}"
mapfile -d '' -t classes < <(find "$out/classes" -name '*.class' -print0)
"$bt/d8" --min-api 29 --lib "$platform" --output "$out/dex" "${classes[@]}" "$tools/ort/classes.jar"
cp "$out/dex/"*.dex "$out/package/"
cp "$native" "$out/package/lib/arm64-v8a/libblue_android.so"
cp "$tools/ort/jni/arm64-v8a/"*.so "$out/package/lib/arm64-v8a/"
(cd "$out/package" && zip -q -0 -r "$out/base.apk" .)
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Preserve your own signing credentials locally; never commit them.
if [ -z "${BLUEVOICE_KEYSTORE_PASSWORD:-}" ]; then
  read -rsp 'Local test keystore password (minimum 8 characters): ' BLUEVOICE_KEYSTORE_PASSWORD
  printf '\n' >&2
fi
[ "${#BLUEVOICE_KEYSTORE_PASSWORD}" -ge 8 ] || { echo 'A keystore password of at least 8 characters is required.' >&2; exit 1; }
export BLUEVOICE_KEYSTORE_PASSWORD
ks="$app/build/blue-test.keystore"
if [ ! -f "$ks" ]; then
  keytool -genkeypair -keystore "$ks" -storetype PKCS12 -storepass:env BLUEVOICE_KEYSTORE_PASSWORD -keypass:env BLUEVOICE_KEYSTORE_PASSWORD \
    -alias blue-test -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=BlueVoice local test'
fi
apk="$app/build/BlueVoice-arm64.apk"
"$bt/apksigner" sign --ks "$ks" --ks-pass env:BLUEVOICE_KEYSTORE_PASSWORD --key-pass env:BLUEVOICE_KEYSTORE_PASSWORD \
  --ks-key-alias blue-test --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$apk" "$out/aligned.apk"
"$bt/apksigner" verify --verbose --print-certs "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
"$bt/aapt" dump badging "$apk" > "$out/badging.txt"
"$bt/aapt" dump xmltree "$apk" AndroidManifest.xml > "$out/manifest.txt"
for label in 'ru.luna.bluetts' 'BlueService' 'android.intent.action.TTS_SERVICE' 'android.speech.tts'; do grep -F "$label" "$out/manifest.txt" >/dev/null; done
unzip -tq "$apk"
head -15 "$out/badging.txt"
sha256sum "$apk"
