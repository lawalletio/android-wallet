# Testing

| Layer | Where | Runs in CI | Command |
|---|---|---|---|
| Unit (pure logic, parsers, crypto, API client) | `app/src/test` | yes | `./gradlew testDebugUnitTest` |
| Robolectric (`Prefs`, `Session`, `OnchainStore`, repositories) | `app/src/test` | yes | same |
| Compose flows (Onboarding, Home, Send, Receive, CashOut, Settings, …) | `app/src/test/.../ui/flows` | yes | same |
| Screenshot goldens (Roborazzi) | `app/src/test/screenshots` | no (local) | `./gradlew verifyRoborazziDebug` |
| Instrumented (Keystore, NFC intents, real runtime) | `app/src/androidTest` | no (local) | `scripts/test-device.sh` |
| End to end (full journeys on a device) | `app/src/androidTest/.../e2e` | no (local) | `scripts/test-device.sh` |

Run one class: `./gradlew testDebugUnitTest --tests 'io.lawallet.wallet.app.SessionTest'`, or
`scripts/test-device.sh -c io.lawallet.wallet.SecretStoreTest` on a device.

## Fakes

`app/src/sharedTest/java` is compiled into both `test` and `androidTest`, so JVM and device tests share one set:

- `core/FakeNwcWallet`: a relay and NIP-47 wallet service on MockWebServer. It holds a balance, pays and creates
  invoices, and sends payment notifications. `history` gives it a list of payments to serve page by page.
- `testing/FakeInstance`: a LaWallet instance on MockWebServer. Its account's wallet is a `FakeNwcWallet`. Every
  response is a settable field (addresses, remote wallets, swaps, bank accounts, rates…). `offline = true` drops every
  request, and `requests` records each call for assertions. `answer = { req -> … }` replaces any response (null: the
  usual one), for a refusal, a lost answer or a route it doesn't have; `ok(body)` and `error(code, message)` build them.
  `FakeInstance.invoice(sats, description)` builds a valid BOLT11 invoice.
- `testing/FakeElectrumServer`: an Electrum server with a chain a test extends. A container starts with
  `TestContainer.NO_SERVER` for every chain (a closed port), so a wallet never asks a public one: point it at the fake
  with `c.onchain.setElectrum(chain, server.url)`.
- `testing/FakeTokenChain`: a USDT network in memory.
- `testing/FakeQuickJs` and `testing/FakePluginServer` (JVM only): plugins. QuickJS publishes no desktop library, so its
  native calls are shadowed (`@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])`) and a test writes the
  plugin in Kotlin: `FakeQuickJs.bundle("login" to { … })` returns the bundle's text, and `FakePluginServer` publishes it
  under a manifest URL, a GitHub repository or the dev server. Our side is real; the engine itself (the prelude's JS, the
  memory limit, modules) is tested on a device, in `JsPluginTest` of `androidTest`.
- `testing/TestContainer`: a real `AppContainer` pointed at a `FakeInstance`, plus `loginThrowaway()`. On the JVM it
  installs `FakeAndroidKeyStore`, because Robolectric has no Keystore. Its HTTP client only reaches localhost, over
  IPv4 (the fakes don't listen on `::1`, and a connection to a free port there can end up connected to itself).

Nothing in a test reaches a real instance, relay or wallet. `robolectric.properties` runs the tests on a plain
`Application` for that reason: `LaWalletApp` would start the whole app against the real instance. The few that are
about it (`AppStartTest`, `MainActivityFlowTest`) ask for it with `@Config` and install
`testing/NoInternet` first, which closes the way to every host but this machine. Keys are throwaway
(`FakeInstance.throwawaySecret()`). Never paste a real nsec, NWC string or address into a test: the privacy rule in
`AGENTS.md` applies to tests too.

Production code only bends for tests through defaults: `AppContainer(context, scope, http)`, `AppLock(…, auth)`,
`Updater(…, selfUpdate)`, and the `internal` setters on `LaWalletApp.container` and `Session.profileRelays`.

Flow tests extend `FlowTest`: `launch()` shows the app on a bare activity, `launch(activity = intent)` starts the app's
own `MainActivity` with an intent, and `go(route)` opens a screen over Home. Wait for a condition (`waitForTag`,
`waitUntil`, `eventually`), never for a time, except to show that something did not happen.

## Coverage

[Kover](https://github.com/Kotlin/kotlinx-kover) measures the JVM tests (not the on-device ones), without generated code
(`org.payjoindevkit`, `org.shrincs`, serializers, `BuildConfig`, `R`).

```bash
./gradlew koverVerifyDebug        # fails below the floor in app/build.gradle.kts; CI runs it on every PR
./gradlew koverHtmlReportDebug    # app/build/reports/kover/htmlDebug/index.html
./gradlew koverXmlReportDebug     # the same, for scripts
```

The floor is 89% of lines, over a point under the 90.5% measured in December 2026 (it moves by a few tenths between runs). It is
there so coverage doesn't drop: raise it when new tests lift the total, never lower it to get a PR through.

## Screenshots

Flow tests call `captureRoboImage()` at key states, in English and Spanish. Plain `testDebugUnitTest` only writes the
images; it doesn't compare them.

```bash
./gradlew verifyRoborazziDebug     # fails on any visual diff (report: app/build/outputs/roborazzi)
./gradlew recordRoborazziDebug     # after an intended UI change: rewrite goldens, review the PNG diff, commit
```

Screens with countdowns, timestamps or random keys are asserted but not captured.

## On a device

`scripts/test-device.sh [-s serial] [-c Class[#method]]` builds a side-by-side `io.lawallet.wallet.e2e` copy
(`-PidSuffix=.e2e`), installs it and its test APK, clears only that copy, and runs `am instrument`. The real
`io.lawallet.wallet` install and its account are never touched. By default it uses the first emulator `adb devices`
lists. Don't use `connectedDebugAndroidTest`: it uninstalls the app afterwards.

The e2e tests start a `FakeInstance` inside the app process (127.0.0.1) and swap `LaWalletApp.container` for a
`TestContainer` before `MainActivity` starts.

## Regression tests

A `fix(...)` commit ships with a test that fails without the fix. It is named `regression_<sha>_<what>` and carries a
`// regression: <sha> <subject>` comment, so `grep -r "regression: "` lists what is pinned.

Robolectric's biometric shadow always reports a device lock, so the "no device lock" path of `AppLock` is only
checked by hand. A biometric prompt can't be passed on an emulator without enrolled credentials either.
