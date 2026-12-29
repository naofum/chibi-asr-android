#!/usr/bin/env bash
# Builds libchibi_runtime.so for the three Android ABIs and copies them into
# the Android library module. Requires rustup targets and an Android NDK r26+.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  if [[ -d "$sdk/ndk" ]]; then
    ndk="$sdk/ndk/$(ls "$sdk/ndk" | sort -V | tail -n 1)"
  fi
fi
if [[ -z "$ndk" || ! -d "$ndk" ]]; then
  echo "Android NDK not found. Set ANDROID_NDK_HOME." >&2
  exit 1
fi

host_tag="linux-x86_64"
if [[ "$(uname -s)" == "Darwin" ]]; then host_tag="darwin-x86_64"; fi
clang="$ndk/toolchains/llvm/prebuilt/$host_tag/bin/clang"
if [[ ! -x "$clang" ]]; then
  echo "clang not found: $clang" >&2
  exit 1
fi

api="${CHIBI_ANDROID_API:-26}"
targets=(
  "aarch64-linux-android:arm64-v8a:aarch64-linux-android$api"
  "armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi$api"
  "x86_64-linux-android:x86_64:x86_64-linux-android$api"
)

for entry in "${targets[@]}"; do
  IFS=: read -r triple abi clang_target <<< "$entry"
  env_name="$(echo "$triple" | tr 'a-z-' 'A-Z_')"
  export "CARGO_TARGET_${env_name}_LINKER=$clang"
  export "CARGO_TARGET_${env_name}_RUSTFLAGS=-C link-arg=--target=$clang_target"
  echo "Building $triple ($abi)..."
  (cd "$root" && cargo build --release --locked --target "$triple" -p chibi-runtime-bridge)
  dest="$root/android/src/main/jniLibs/$abi"
  mkdir -p "$dest"
  cp "$root/target/$triple/release/libchibi_runtime.so" "$dest/libchibi_runtime.so"
  echo "  -> android/src/main/jniLibs/$abi/libchibi_runtime.so"
done
