#!/usr/bin/env bash
# Rebuilds native/shrincs-ffi (SHRINCS post-quantum signatures, for SHRINCSnet P2MR wallets): the native library per
# ABI into app/src/main/jniLibs, its generated Kotlin bindings (package org.shrincs) into app/src/main/java, and host
# libraries into app/src/test/resources (darwin-aarch64 here, linux-x86-64 through Docker) so JVM tests can sign and
# verify. All are committed, like the Payjoin Dev Kit (scripts/build-payjoin-ffi.sh).
#
# Needs rustup (stable, with the Android targets), cargo-ndk (`cargo install cargo-ndk`), an NDK, and Docker.
#   scripts/build-shrincs-ffi.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CRATE="$ROOT/native/shrincs-ffi"
NDK=${ANDROID_NDK_HOME:-$(ls -d "$HOME/Library/Android/sdk/ndk/"* | sort -V | tail -1)}
ABIS=(arm64-v8a armeabi-v7a x86_64)
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

export RUSTUP_TOOLCHAIN=stable ANDROID_NDK_HOME="$NDK"
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android >/dev/null
cd "$CRATE"
cargo ndk $(printf -- '-t %s ' "${ABIS[@]}") --platform 28 -o "$WORK/jni" build --release --lib

STRIP=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
for abi in "${ABIS[@]}"; do
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  "$STRIP" --strip-unneeded -o "$ROOT/app/src/main/jniLibs/$abi/libshrincs_ffi.so" "$WORK/jni/$abi/libshrincs_ffi.so"
done

# Host libraries for JVM tests (JNA finds them on the classpath under <os>-<arch>/); the bindings come from one.
cargo build -q --release --lib
cargo run -q --release --bin uniffi-bindgen -- generate --library target/release/libshrincs_ffi.dylib \
  --language kotlin --config uniffi.toml --out-dir "$WORK/kotlin" --no-format
mkdir -p "$ROOT/app/src/main/java/org/shrincs"
cp "$WORK/kotlin/org/shrincs/shrincs_ffi.kt" "$ROOT/app/src/main/java/org/shrincs/shrincs_ffi.kt"
mkdir -p "$ROOT/app/src/test/resources/darwin-aarch64" "$ROOT/app/src/test/resources/linux-x86-64"
cp target/release/libshrincs_ffi.dylib "$ROOT/app/src/test/resources/darwin-aarch64/"
docker run --rm --platform linux/amd64 -v "$CRATE":/src -v "$WORK":/out -w /src rust:1 \
  sh -c 'CARGO_TARGET_DIR=/tmp/t cargo build -q --release --lib && cp /tmp/t/release/libshrincs_ffi.so /out/'
cp "$WORK/libshrincs_ffi.so" "$ROOT/app/src/test/resources/linux-x86-64/"
echo "shrincs-ffi → jniLibs (${ABIS[*]}), org/shrincs/shrincs_ffi.kt, test resources (darwin-aarch64, linux-x86-64)"
