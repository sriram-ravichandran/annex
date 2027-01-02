#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
case "$(uname -s)" in Darwin) host=darwin-x86_64;; Linux) host=linux-x86_64;; *) echo 'Use the PowerShell script on Windows'; exit 1;; esac
ndk="$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/$host/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk/aarch64-linux-android30-clang"
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export AR_aarch64_linux_android="$ndk/llvm-ar"
# NDK r27 defaults to 4 KiB. Keep the ARM64 shared object loadable on 16 KiB devices too.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$ndk/armv7a-linux-androideabi30-clang"
export CC_armv7_linux_androideabi="$CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"
export AR_armv7_linux_androideabi="$ndk/llvm-ar"
rustup target add aarch64-linux-android armv7-linux-androideabi
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a; do
  target="${pair%:*}"; abi="${pair#*:}"
  cargo build --locked --release -p annex-core --target "$target"
  mkdir -p "apps/wear/app/src/main/jniLibs/$abi"
  cp "target/$target/release/libannex_core.so" "apps/wear/app/src/main/jniLibs/$abi/"
done
