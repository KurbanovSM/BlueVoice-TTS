# BlueV3 offline Russian Android bridge

Build from MamboTTS commit `30db70df89c540d646bd829695447003b2392ac5`, staged at `../../upstream/MamboTTS` relative to this directory. `prepare.py` creates an isolated derivative under `prepared` of blue-rs and renikud-plus-rs, excluding unused desktop GPU/worker/voice cloning code and making ORT intra-op threads explicitly configurable. The actual BlueV3 text preparation, Russian polyg2p (commit `cbb613499adcda2d3039861c7d347c902e60fbd0`), chunking, float32/INT8 ONNX flow and vocoder remain upstream code. CPU remains the default. Version 0.1.3 also supports an experimental ONNX Runtime NNAPI configuration on Android, with software NNAPI CPU disabled. No FP16 approximation is requested. It is not the browser WebGPU backend.

## Build

- Linux x86_64 Android NDK r28c, Rust 1.97.1 with `aarch64-linux-android` target, Python 3, JDK/Android packaging tools.
- ONNX Runtime Android AAR version 1.23.2 in `../../tools/ort.aar` (API 23).
- Run `../build/build-native.sh` from the engine directory; the script uses the prepared sources, pinned Cargo.lock and the isolated toolchain installed by the build bootstrap.
- Package `java/ru/luna/bluetts/Engine.java`, `lib/arm64-v8a/libblue_android.so` and `lib/arm64-v8a/libonnxruntime.so`. Android ABI arm64-v8a, minimum Android API 24. Ensure native shared libraries have correct alignment and are accessible to the app loader. No ORT Java classes are needed.

## Model layout

Use the official BlueV3 v3.0.1 manifest (checkpoint `bluev3-702000`). Download and verify official file hashes before installing. Flatten the following six files from `onnx_plain/`: `duration_predictor_style.onnx`, `text_encoder.onnx`, `vector_estimator.onnx`, `vocoder.onnx`, `tts.json`, `vocab.json`. Put voice JSONs in `voices/`, and all ten official `frontend/polyg2p_data` dictionary/model files in `polyg2p/`. Retain original model and data licenses/notices. `vector_estimator.int8.onnx` is optional if sourced from a matching trustworthy release; otherwise the FP32 graph is used. Do not mix model or voice revisions. No reference encoder, Python wheel, Hebrew ONNX model, or auxiliary NPZ required for Russian synthesis.

## Java ABI

`Engine.load(modelRoot, threads)` constructs the original CPU configuration (1–8 ONNX intra-op threads); `Engine.load(modelRoot, threads, true)` requests NNAPI for the four BlueV3 graphs with explicit ORT CPU fallback. `actualProvider()`, `fallbackReason()`, and `providerDetails()` expose execution evidence and fallback state. NNAPI support is device/driver-dependent. See [the graph/operator audit](../PROVIDER-AUDIT.md). `engine.synth(text, voiceId, steps, speed, pcm -> { ...; return true; })` performs actual local inference with fixed Russian language, manual steps 5–16, speed 0.5–2.0, guidance 4.0, model native 44,100 Hz mono PCM16. Callback gets completed chunks with inter-chunk silence included. False cancels before further chunks; it cannot interrupt a currently executing ONNX graph. Synthesis returns `true` on success, `false` on cancellation, throws on error; errors do not silently substitute audio. Call load, synthesis and release on a worker thread; Java serializes access to a handle. Call `release()` when no longer used. Voice is bare ID, e.g. `emma`.

Source license notices: upstream MamboTTS MIT (`../../upstream/MamboTTS/LICENSE`); BlueV3 weights and individual dictionaries/voice data retain original license conditions, which must accompany the model download or distribution. Do not distribute generated model packs here.
