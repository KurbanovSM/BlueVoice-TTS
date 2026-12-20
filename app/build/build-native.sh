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
lock=()
if [ -f Cargo.lock ]; then lock+=(--locked); fi
"$CARGO_HOME/bin/cargo" +1.97.1 build --release --target aarch64-linux-android "${lock[@]}"
