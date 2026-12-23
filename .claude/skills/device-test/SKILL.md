---
name: device-test
description: Run LaWallet's instrumented and end-to-end tests on an emulator without touching a real install. Use for tests in app/src/androidTest, or to check on a device something JVM tests can't (Keystore, NFC, native libraries, camera).
---

Reference: `docs/testing.md`, section "On a device".

1. `adb devices`. Use an emulator. A physical phone may hold a real wallet: ask the user before using one, and always name
   the device with `-s <serial>`.
2. Run the narrowest thing that answers the question:
   ```bash
   scripts/test-device.sh -s <serial> -c io.lawallet.wallet.SecretStoreTest   # one class, or Class#method
   scripts/test-device.sh -s <serial>                                         # everything
   ```
   It installs a separate `io.lawallet.wallet.e2e` copy and clears only that one.
3. To try something by hand, install a side-by-side copy: `./gradlew assembleDebug -PidSuffix=.preview`, then
   `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`.

Never run `connectedDebugAndroidTest` or uninstall `io.lawallet.wallet`: both wipe the wallet on that device. If an install
fails on a signature or version mismatch, stop and tell the user. Don't uninstall to get past it.

Report the device, its API level, and passed / failed / skipped counts, with the output of any failure.
