# Linux x86_64 local test build (no Google Play publishing)

Requirements: JRE 21 including keytool, curl, unzip, zip, GNU binutils (readelf), C compiler and basic standard C build utilities, around 10–15GB temporary disk space. Linux x86_64 only; Windows users can use WSL2. If present, use the bundled prepared engine source (default CPU, experimental Vulkan vector estimator and Android NNAPI) and Cargo.lock. It is not necessary to download model weights to package the APK.

1. `./bootstrap.sh` downloads pinned public Android SDK build tools/platform, ECJ and ONNX Runtime AAR, Android NDK, and Rust 1.97.1 to the sibling tools folder. SHA256s reflect the exact build archives; no existing tools or model blobs are embedded in the project archive.
2. `./build-native.sh` builds the genuine ARM64 Rust JNI library; it must export the Engine JNI functions used by Java.
3. `./build-apk.sh` compiles the Java and resources, packages the native runtime, aligns the APK with 16KiB pages, generates a local test signing key, signs the APK, verifies signature/alignment, and inspects manifest. Output: `BlueVoice-arm64.apk` in build/. A locally generated key is unique to each environment; to install updates, preserve that key securely. It must not be added to a source archive.
4. Use only a compatible Android arm64 device, API 29 or later; install manually or with Android Debug Bridge if desired. Build and packaging checks are not device/runtime synthesis validation.

Model downloads/voice packs should be tested on-device using the app's documented flow; do not treat successful signing as proof of speech synthesis.

Local signing uses a password you supply at the hidden prompt (or via the BLUEVOICE_KEYSTORE_PASSWORD environment variable for CI). The repository contains no fixed password, signing key or credentials. The key must stay outside version control.

Native Vulkan: `build-native.sh` verifies the 9,216-byte upstream numeric self-check fixture and fetches it from the pinned MamboTTS revision if missing. It is not a model weight or audio recording. The APK embeds the expected numeric self-check; the source bundle intentionally excludes binary files. The Rust cargo lockfile pins wgpu and its build dependencies.
