#!/usr/bin/env bash
# Run in a Linux x86_64 environment. Downloads only official pinned build tools.
set -euo pipefail
app="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$app/../tools"
cd "$app/../tools"
tools="$PWD"
fetch() {
  local url="$1" file="$2" sha="$3"
  if [ ! -f "$file" ]; then
    curl -fL --retry 2 --max-time 900 "$url" -o "$file.part"
    mv "$file.part" "$file"
  fi
  printf '%s  %s\n' "$sha" "$file" | sha256sum -c
}
fetch https://dl.google.com/android/repository/build-tools_r35_linux.zip bt.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
fetch https://dl.google.com/android/repository/platform-35_r02.zip platform.zip 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
fetch https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.39.0/ecj-3.39.0.jar ecj.jar 01f5a92ac19bb2b3bf85e295a68f2c73c264369109158b566ce9b490af982948
fetch https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.24.3/onnxruntime-android-1.24.3.aar ort-1.24.3.aar 67397e4a970e75617f765d2015ceaf911917e1d822276cfb5792744e8085cbce
fetch https://dl.google.com/android/repository/android-ndk-r28c-linux.zip ndk.zip dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f
unzip -qo bt.zip -d sdk
unzip -qo platform.zip -d sdk
unzip -qo ort-1.24.3.aar -d ort-1.24.3
unzip -qo ndk.zip
export RUSTUP_HOME="$tools/rustup" CARGO_HOME="$tools/cargo"
if [ ! -x "$CARGO_HOME/bin/rustup" ]; then
  # rustup-init is a moving installer; rustup verifies the component hashes for the selected official toolchain.
  curl -fL --retry 2 https://static.rust-lang.org/rustup/dist/x86_64-unknown-linux-gnu/rustup-init -o rustup-init
  chmod +x rustup-init
  ./rustup-init -y --no-modify-path --default-toolchain 1.97.1 --profile minimal --target aarch64-linux-android
else
  "$CARGO_HOME/bin/rustup" toolchain install 1.97.1 --profile minimal --target aarch64-linux-android
fi
"$CARGO_HOME/bin/rustc" +1.97.1 --version
"$tools/android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang" --version
