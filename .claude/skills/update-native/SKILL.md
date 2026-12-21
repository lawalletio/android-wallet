---
name: update-native
description: Rebuild or upgrade LaWallet's committed native libraries and their generated Kotlin bindings - the Payjoin Dev Kit (org.payjoindevkit) and SHRINCS (org.shrincs, native/shrincs-ffi) - or change JNA or BDK.
---

Generated, never edited by hand: `app/src/main/java/org/payjoindevkit`, `app/src/main/java/org/shrincs`,
`app/src/main/jniLibs`, and the host libraries in `app/src/test/resources/{darwin-aarch64,linux-x86-64}`.

1. Read the header of the script for what it needs (rustup, cargo-ndk, an NDK, and Docker for SHRINCS). If a tool is missing,
   ask before installing it.
2. Build from a pinned version. These libraries sign transactions, so read the upstream changes before moving a pin:
   ```bash
   scripts/build-payjoin-ffi.sh [tag]   # its default tag is the pin: update it in the script
   scripts/build-shrincs-ffi.sh         # the pins are the `rev`s in native/shrincs-ffi/Cargo.toml
   ```
3. All three ABIs (arm64-v8a, armeabi-v7a, x86_64) and both bindings must change together. A binding from another version
   fails at run time with a checksum error, not at compile time.
4. Check:
   ```bash
   ./gradlew testDebugUnitTest assembleRelease
   "$ANDROID_HOME"/build-tools/37.0.0/zipalign -c -P 16 4 app/build/outputs/apk/release/app-release.apk
   ```
   `zipalign` checks where the `.so` files sit in the APK. Their own segments need 16 KB too: `llvm-readelf -lW <lib>` must show
   an alignment of `0x4000` or more on every `LOAD` line, for arm64-v8a and x86_64.
5. JVM tests load SHRINCS but not the Android payjoin library: try a payjoin and a SHRINCSnet signature on an emulator
   (skill `device-test`).

JNA and BDK: `bdk-android` and `bdk-jvm` share one version in `gradle/libs.versions.toml`, so wait until both are published.
Keep the JNA keep rules in `app/proguard-rules.pro`.
