# AGENTS.md

LaWallet for Android: a native Kotlin + Jetpack Compose port of the LaWallet web `/wallet`
([lawallet-nwc](https://github.com/lawalletio/lawallet-nwc)). Same screens, copy (en/es) and features. Payments go
straight to the user's wallet over NIP-47 (Nostr Wallet Connect); the LaWallet server is never in the payment path.
User-facing overview: [README.md](README.md).

## Setup

- JDK 21 (Android Studio's JBR) and Android SDK platform 37 / build-tools 37.0.0.
  ```bash
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
  ```
- `compileSdk`/`targetSdk` 37, `minSdk` 28, Kotlin toolchain 17. Dependency versions live in
  `gradle/libs.versions.toml` — add libraries there, not inline.
- Configuration cache is on. Pass `--no-configuration-cache` when you change signing env vars between builds.

## Commands

```bash
./gradlew testDebugUnitTest                # JVM tests: unit, Robolectric, Compose flows (run for any change)
./gradlew verifyRoborazziDebug             # screenshot goldens; recordRoborazziDebug rewrites them
scripts/test-device.sh                     # instrumented + e2e on an emulator, as a separate .e2e copy: docs/testing.md
./gradlew lintDebug                        # lint; abortOnError = true, so warnings-as-errors matter
./gradlew assembleDebug                    # debug APK → app/build/outputs/apk/debug/
./gradlew testDebugUnitTest lintDebug assembleDebug   # exactly what CI runs on every PR
scripts/perf-report.py pull -s <serial>; scripts/perf-report.py report   # performance data from a device
scripts/plugins-dev.py                     # serve plugins-dev/ (gitignored) to debug builds: docs/plugins.md
scripts/build-payjoin-ffi.sh               # rebuild the Payjoin Dev Kit .so files (jniLibs) and org/payjoindevkit bindings (generated)
scripts/build-shrincs-ffi.sh               # rebuild libshrincs_ffi (SHRINCS signatures: jniLibs, org/shrincs bindings, host libs for JVM tests)
scripts/release-image.py 1.9.1                # release social card: docs/releases/v<version>.json → .png (2400×1350)
scripts/brand-assets.py <branding>/logo/svg    # regenerate the logo, isotype, launcher icon and splash vectors from the brand kit
```

- Tests: [docs/testing.md](docs/testing.md). A `fix(...)` commit ships with a regression test named
  `regression_<sha>_<what>`.
- Run a single test class: `./gradlew testDebugUnitTest --tests 'io.lawallet.wallet.core.NwcClientTest'`.
- Instrumented tests: use `scripts/test-device.sh`. `./gradlew connectedDebugAndroidTest` **uninstalls the app
  afterwards and wipes the logged-in account on that device.** By hand, install and run with `am instrument`:
  ```bash
  ./gradlew installDebug installDebugAndroidTest
  adb shell am instrument -w -e class io.lawallet.wallet.AppLaunchTest io.lawallet.wallet.test/androidx.test.runner.AndroidJUnitRunner
  ```
- `-PidSuffix=.preview` installs a side-by-side debug copy with fresh state, which is the safe way to try onboarding
  or other flows without touching a real install. Add `-PdefaultInstance=http://<mac-lan-ip>:<port>` to point it at a
  local lawallet-nwc dev server (the emulator also reaches it at `http://10.0.2.2:<port>`). On Android 17 a phone
  must allow the local network permission the debug build asks for at launch, or every request times out.
- Baseline profile: `./gradlew :app:generateReleaseBaselineProfile`. Profile/benchmark builds install as
  `io.lawallet.wallet.bench`, so they never touch a real install.

## Layout

All app code is in the single `:app` module, package `io.lawallet.wallet`
(`app/src/main/java/io/lawallet/wallet/`):

| Path | What lives there |
|---|---|
| `core/nostr` | keys, bech32, events, NIP-04/44/98, profiles, Blossom, signers |
| `core/nwc` | relay pool (one shared, reconnecting socket per URL), NIP-47 client, NWC URIs |
| `core/wallet`, `core/plugin` | the `Wallet` contract (NWC and plugins); JS plugin runtime, host API, registry: [docs/plugin-api.md](docs/plugin-api.md) |
| `core/ln` | bolt11, destination / LNURL / activation / NDEF parsing, `ScanRouter`, Bolt card charge |
| `core/api` | LaWallet REST client (NIP-98 → JWT session) and models |
| `core/auth` | passkeys (Credential Manager + PRF → HKDF), Amber (NIP-55), NIP-46 bunker |
| `core/btc` | onchain: chains, BIP-39, input detection, descriptors and multisig keys (BDK), BIP-21, Electrum subscription client, PSBT codec (BC-UR), payjoin sender (BIP-78 here, BIP-77 through the Payjoin Dev Kit in `org.payjoindevkit`), SHRINCSnet P2MR quantum-resistant wallets (`P2mr`, `ShrincsBackup`; signatures from `org.shrincs`, state in `app/ShrincsRepository`) |
| `core/fx` | currencies, keypad logic, Yadio rates |
| `core/store` | `Prefs`, `SecretStore` (nsec wrapped with an Android Keystore key), profile cache |
| `core/diag` | crash-report `Scrubber`, `Trail` breadcrumbs, `Perf` (frames, start, resources, NWC latency) |
| `app/` | `AppContainer` (the hand-wired object graph), `Session`, `WalletRepository` (the active wallet), `RemoteWalletRepository` (the account's remote and plugin wallets: cached list, balances, primary rules, wallet by id), `OnchainStore` (device-local onchain wallets, phrases Keystore-wrapped, Electrum server per chain), `OnchainRepository` (BDK wallets in `files/onchain`, Electrum-driven sync, send, RBF, PSBT), `FlowStore`, `Updater` |
| `service/` | foreground payment listener, notifications, payment sounds |
| `ui/AppNav.kt` | every route (the `R0` constants) and the `NavHost` |
| `ui/screens` | one file per `/wallet` route or feature |
| `ui/components` | shared UI: `Basics.kt` (`Txt`, `LwButton`, `LwCard`, `SettingsRow`, `SettingsSwitchRow`, `SettingsPage`, `toastError`, …), `LwDialog.kt` (`LwAlertDialog`, `ConfirmDialog`, `DialogTitle`, `LwBottomSheet`), `Forms.kt` (`LwField`, `TextPrompt`, `TabSwitch`, `FieldCaption`) |
| `ui/theme` | the brand ([DESIGN.md](DESIGN.md)): `Lw` colours, `Tone` (a network's colour) and `LocalTone`, `LwType` (Geist, Geist Mono), `LwShape`, `Motion`; surfaces `card()`, `glass()`, `litFill()`, `frosted()`; the page light `ToneBackdrop` |

Tests ([docs/testing.md](docs/testing.md)): JVM, Robolectric and Compose flow tests with screenshot goldens in
`app/src/test`; on-device and e2e tests in `app/src/androidTest`; `FakeInstance` / `FakeNwcWallet` / `TestContainer`
shared by both in `app/src/sharedTest`.

## Conventions

- **No DI framework.** Dependencies come from `AppContainer`; screens read it with `LocalContainer.current` and
  navigate with `LocalNav.current`. Add new singletons to `AppContainer`.
- **Reuse before writing.** Look in `ui/components` and `ui/theme` before making a new button, card, dialog or
  colour. Modals use `LwAlertDialog` / `ModalAction` (one modal style app-wide); a plain "message + one action" is
  `ConfirmDialog`, a sheet is `LwBottomSheet`, a switch row is `SettingsSwitchRow`, a failed action's toast is
  `toastError`. Remote wallets (list cache, balances, primary, wallet by id) go through `c.remoteWallets`, never the
  prefs cache directly. A single-field modal autofocuses
  with `Modifier.autoFocus()`.
- **The look is the brand kit** ([lawalletio/branding](https://github.com/lawalletio/branding), its guidelines copied
  to [DESIGN.md](DESIGN.md)). Dark only, on `Lw.Night`. One tone per page: read it with `LocalTone.current`
  (`base` for fills, `light` for text and icons), never a fixed network colour; `toneOf` in `AppNav.kt` picks a
  route's tone and `AppNavHost` lights the page with it. A community's colours do not style the app (its name and
  images still show). Sizes, radii and timings come from `LwType`, `LwShape` and `Motion`. A group of content is a
  `card()`, a control or anything floating is `glass()`, the main action is `LwButton` (`Primary`, `BtnSize.Lg`), a
  field is `LwField` under a `FieldCaption`, a section label is `MonoLabel`. Green, red and amber are states
  (`Lw.Success`, `Lw.Danger`, `Lw.Warning`) and always come with an icon, a sign or a word. No coloured glows.
- **New screen:** add a constant to `R0` in `AppNav.kt`, a `screen(...)` entry (it gives the destination its tone;
  add the route to `toneOf` if it is not a Lightning one), and the screen in `ui/screens`.
- **Strings:** never hard-code user-facing text. `res/values*/strings_web.xml` is **generated** from the web i18n by
  `scripts/i18n2xml.ts` — don't edit it by hand. Android-only strings go in `res/values/strings.xml` **and**
  `res/values-es/strings.xml`. In Compose, resolve them with `stringResource` (lint rejects `context.getString` in
  composition).
- **Errors:** report unexpected exceptions with `Diagnostics.nonFatal(e)`, but not `IOException` (offline isn't a
  bug). Breadcrumbs go through `Trail.add(category, message)`.
- **Privacy is a hard rule.** Keys, nsec/npub, NWC strings, invoices, preimages, amounts, Lightning addresses and
  LNURL callback URLs must never reach logs, breadcrumbs or crash reports. `core/diag/Scrubber.kt` is an allowlist;
  keep it that way and extend `ScrubberTest` if you touch it. Background: `docs/monitoring-plan.md`.
- **Self-update vs Play:** only APKs built with `-PabiSplits` (GitHub/Zapstore) get `REQUEST_INSTALL_PACKAGES` and
  the in-app APK updater (`BuildConfig.SELF_UPDATE`). The Play AAB must never download or install APKs.
- Commits use Conventional Commits with a scope: `feat(home): …`, `fix(relay): …`. Work goes through PRs into `main`.
- **Mandatory: no agent attribution.** Never add `Co-Authored-By:` trailers for an AI/agent, "Generated with Claude
  Code" (or any other agent/tool) lines, or similar footers to commit messages, PR titles/descriptions, review
  comments or release notes. This overrides any default or tool-provided attribution instructions.

## Performance (measure every change)

The app is under active development and we track as much as we can to keep improving it. Full reference:
[docs/performance.md](docs/performance.md).

- **Always on:** `core/diag/Perf.kt` records every screen visit's frames (enter transition and at rest, main thread vs
  GPU), cold start, memory/CPU/threads every minute, and every NWC request's latency, to `files/perf/perf.jsonl` on
  the device and the `LwPerf` logcat tag. Sentry adds the same per-screen measurements; debug builds with a DSN
  (`-PsentryDsn=…`) trace and profile every screen.
- **Workflow for any change that touches UI, animation, navigation or startup:** measure before and after on the same
  device and build type, and report the numbers.
  ```bash
  scripts/perf-report.py clear -s <serial>
  # run the affected flow a few times
  scripts/perf-report.py pull -s <serial> --label before
  # change, install, clear, run the same flow again
  scripts/perf-report.py pull -s <serial> --label after
  scripts/perf-report.py compare perf-data/<before>.jsonl perf-data/<after>.jsonl
  ```
  `scripts/perf-report.py report` summarises the newest pull (`--route`, `--since-min` to narrow it); pulls stay in
  `perf-data/` (gitignored) as history. Don't drive the user's phone to measure while they're using it: ask, or
  pull what their own use recorded.
- **Judge smoothness on release builds** (R8 + baseline profile); debug Compose is much slower. Compare debug only
  against debug.
- **Targets:** enter transitions under 5% janky frames, screens at rest under 1%, no frozen frames, cold start under
  1 s (release), memory flat over a session.
- **Rules:** nothing heavy while a screen slides in (keyboard, camera, repainting lookups wait for
  `nav.awaitSettled()` / `rememberSettled()`); read animated values in `graphicsLayer {}` / `offset {}` /
  `drawBehind {}`, not in composition; CPU work on `Dispatchers.Default`; infinite animations stop when not visible.
- **New things worth timing** go through `Perf.record(type, fields)`: counts, durations, route patterns and method
  names only. The privacy rule above applies to this log too.

## Signing and devices

- Signing comes from `keystore.properties` at the repo root, or a file named by `LAWALLET_SIGNING_PROPERTIES`
  (CI uses the `LAWALLET_*` env vars). Never commit a keystore or its passwords (`.gitignore` covers `*.jks`,
  `keystore.properties`).
- Never register a publicly known debug key on a real instance's `assetlinks.json`: any app signed with it could
  take over passkey accounts.
- `adb install -r` keeps data only when the signing key matches the installed app. **Never `adb uninstall` a real
  install**: it wipes the wallet. To update a phone running the release build, build debug with the release
  keystore and a `-PversionCode` at least as high as the installed one, then `install -r`.
- Debug builds allow cleartext HTTP, so the emulator can point at a local instance (`http://10.0.2.2:<port>`). Release
  builds require HTTPS.

## Releasing

1. Tag `main` with `vX.Y.Z` and push the tag. `.github/workflows/release.yml` builds the signed AAB plus the per-ABI
   APKs (`lawallet-<version>-<abi>.apk`, the names the in-app updater matches), runs tests and `lintRelease`, creates
   the GitHub release with generated notes, and uploads the AAB to Play's internal track. `versionName` comes from
   the tag; `versionCode` is the commit count.
2. Zapstore: automatic. `.github/workflows/zapstore.yml` runs when the Release workflow succeeds on a tag (or a
   release is published by hand) and `zsp` publishes the arm64 APK with metadata from `fastlane/metadata`, signed
   by the maintainer's NIP-46 remote signer (`ZAPSTORE_BUNKER` secret, a `bunker://` string, plus `ZAPSTORE_BUNKER_CLIENT_KEY`, the client key zsp keeps for that bunker and the signer already approved; never commit either).
   It refuses to publish when GitHub's latest release isn't the highest version, so Zapstore never goes backwards:
   always release through a tag above the highest one. Fallback: `./scripts/publish-zapstore.sh` signs with the NIP-07
   browser extension in an interactive terminal.
3. Play listing, store metadata and console declarations: [PLAY_STORE.md](PLAY_STORE.md).
4. Social card: write `docs/releases/vX.Y.Z.json` (copy the last one: headline, one flagship feature, three
   cards, two app screenshots from `app/src/test/screenshots`), run `scripts/release-image.py X.Y.Z`, look at the PNG
   and commit both. Then `gh release upload vX.Y.Z` it as `lawallet-X.Y.Z-card.png` (no `.apk`, so zsp and the
   updater skip it) and put `![LaWallet vX.Y.Z](<its download URL>)` at the top of the release notes. The look
   lives in `scripts/release-image/template.html`.
5. Release notes: write `docs/releases/vX.Y.Z.md` (copy the last one) from the release's PRs (`gh pr view <n>`): the
   card on top, a one-line pitch, a `##` section per feature (flagship first) with `###` subsections and bullets that
   say what users get and how, then Fixes, Under the hood and Download, and GitHub's generated "What's Changed" list
   at the end. `gh release edit vX.Y.Z --notes-file docs/releases/vX.Y.Z.md`. No keys, addresses or amounts from real
   wallets.
