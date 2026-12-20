#!/usr/bin/env bash
set -euo pipefail
app="$(cd "$(dirname "$0")/.." && pwd)"
tools="$(cd "$app/../tools" && pwd)"
export RUSTUP_HOME="$tools/rustup" CARGO_HOME="$tools/cargo"
ndk="$tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk/aarch64-linux-android24-clang"
export CC_aarch64_linux_android="$ndk/aarch64-linux-android24-clang"
export CXX_aarch64_linux_android="$ndk/aarch64-linux-android24-clang++"
export AR_aarch64_linux_android="$ndk/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-Clink-arg=-Wl,-z,max-page-size=16384"
cd "$app/engine"
# Upstream's 9 KiB numeric self-check fixture is the only non-source input
# for Vulkan shader validation. It is not a voice, a model or a recording.
fixture=prepared/bluetts-engine/selfcheck/golden.bin
expected=0c1760083d882693ec29f629d1689f411c61fd34cfa827e860242f479f134bdc
if ! printf '%s  %s\n' "$expected" "$fixture" | sha256sum --status -c 2>/dev/null; then
  mkdir -p "$(dirname "$fixture")"
  curl -fsSL --retry 2 --max-time 60 'https://raw.githubusercontent.com/maxmelichov/MamboTTS/30db70df89c540d646bd829695447003b2392ac5/crates/bluetts-engine/selfcheck/golden.bin' -o "$fixture.part"
  printf '%s  %s\n' "$expected" "$fixture.part" | sha256sum -c
  mv "$fixture.part" "$fixture"
fi
lock=()
if [ -f Cargo.lock ]; then lock+=(--locked); fi
"$CARGO_HOME/bin/cargo" +1.97.1 build --release --target aarch64-linux-android "${lock[@]}"
