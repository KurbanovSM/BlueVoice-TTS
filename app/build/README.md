# Linux x86_64 local test build (no Google Play publishing)

Requirements: JRE 21 including keytool, curl, unzip, zip, GNU binutils (readelf), C compiler and basic standard C build utilities, around 10–15GB temporary disk space. Linux x86_64 only; Windows users can use WSL2. If present, use the bundled prepared engine source (default CPU, experimental Vulkan vector estimator and Android NNAPI) and Cargo.lock. It is not necessary to download model weights to package the APK.

1. `./bootstrap.sh` downloads pinned public Android SDK build tools/platform, ECJ and ONNX Runtime AAR, Android NDK, and Rust 1.97.1 to the sibling tools folder. SHA256s reflect the exact build archives; no existing tools or model blobs are embedded in the project archive.
2. `./build-native.sh` builds the genuine ARM64 Rust JNI library; it must export the Engine JNI functions used by Java.
3. `./build-apk.sh` compiles the Java and resources, packages the native runtime, aligns the APK with 16KiB pages, requires explicit signing credentials, signs the APK, verifies signature/alignment, and inspects manifest. Output: `BlueVoice-TTS-0.2.0-arm64.apk` in build/. A locally generated key is unique to each environment; to install updates, preserve that key securely. It must not be added to a source archive.
4. Use only a compatible Android arm64 device, API 29 or later; install manually or with Android Debug Bridge if desired. Build and packaging checks are not device/runtime synthesis validation.

Model downloads/voice packs should be tested on-device using the app's documented flow; do not treat successful signing as proof of speech synthesis.

For an independent build, generate your own PKCS12 keystore (alias bluevoice), store its password in a private file, then run `BLUEVOICE_LOCAL_BUILD=1 BLUEVOICE_KEYSTORE=/safe/key.p12 BLUEVOICE_PASSWORD_FILE=/safe/password.txt ./build-apk.sh`. This is not an update to the official APK; its signature is different. Never overwrite an official installation or delete its data to test another signer. By default the script verifies the maintainer signature. The repository contains no fixed password, signing key or credentials. The key must stay outside version control.

Native Vulkan: `build-native.sh` verifies the 9,216-byte upstream numeric self-check fixture and fetches it from the pinned MamboTTS revision if missing. It is not a model weight or audio recording. The APK embeds the expected numeric self-check; the source bundle intentionally excludes binary files. The Rust cargo lockfile pins wgpu and its build dependencies.

## 0.1.7 test package
Package ru.luna.bluetts.v1 is installed beside the legacy app. The code/JNI namespace remains ru.luna.bluetts. The 0.1.7 build preserves the v0.1.5 tested native ARM64 library (SHA256 65cf96dd3669e1414149f920db19136e061f8cffaffbac42e83cc1199619affa), which is compatible because the 0.1.6/0.1.7 changes are Java/UI only. Build from the prepared source with build-native.sh or provide a verified compatible artifact via NATIVE_LIB. Public source does not include signing material or model weights. Backed-up keystore and password are required; script rejects a replacement signature. New certificate SHA256 fdc5abd709488647fd6b533b543840a922cf5e8d7da0e7521599e507714d3a2e.
