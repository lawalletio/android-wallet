# LaWallet for Android

A native Android version of the [LaWallet](https://github.com/lawalletio/lawallet-nwc) `/wallet`, built with Kotlin and Jetpack Compose. It has the same screens, copy (English and Spanish) and features as the web wallet. It talks to any LaWallet instance (default: `https://beta.lawallet.io`), and you can change the instance under **Settings → Instance**.

## Features

- **Accounts:** create one with a fresh Nostr key (backup with an "I've saved it" confirmation), with a passkey, with an existing nsec or hex key, or through an Amber/NIP-55 signer.
- **Balance, send and receive:** everything goes straight to your wallet over NIP-47 (Nostr Wallet Connect). The LaWallet server never sits in the payment path.
  - Send to Lightning addresses, LNURL-pay (with LUD-12 comments) or bolt11 invoices. Payments are confirmed with swipe-to-pay.
  - Receive at your Lightning address, or create an invoice for an amount.
  - New accounts get a courtesy LNCurl NWC wallet automatically.
- **Realtime:** NWC notifications (kinds 23196/23197) trigger an in-app notice, a sound (chime or bananero) and a system notification. A foreground service keeps listening while the app is closed. Payments missed while offline are caught up with `list_transactions`.
- **Scan QR** (CameraX + ML Kit) and **deep links** (`lightning:`, `bitcoin:`, `lnurlw:`, `lnurlp:`, activation URLs) route to the right place:
  - invoice, address or LNURL-pay → the send flow
  - LUD-03 withdraw → the claim screen with the treasure-chest animation
  - card activation QR → card activation
- **NFC:**
  - On the invoice screen, tapping a Bolt card charges the displayed invoice.
  - Anywhere else, tapping an LNURL-withdraw tag opens the withdraw flow.
- **Cards:** list your cards, enable or disable tap payments, link a card to your wallet, and activate a card from a QR.
- **Lightning address:** check availability, claim it, and handle paid registration (402 → invoice → LUD-21 verify → claim).
- **Remote wallets:**
  - Connect an NWC string or create an LNCurl wallet. Set it as primary, pause, rename or delete it.
  - The detail screen shows the balance, connection string, receive protocols, forwarding plan and webhook notifications.
- **Onchain wallets (on this device only):**
  - Create or restore a BIP-39 wallet (BIP-44/49/84/86), import a watch-only xpub/ypub/zpub, descriptor or address, or set up a multisig vault (`wsh(sortedmulti)`, a key on this phone plus cosigners from Sparrow, Nunchuk, Coldcard or a hardware wallet).
  - Live balances over Electrum subscriptions (your server, per network, in Settings → Onchain). Signet for testing.
  - Receive to a rotating address; send with fee tiers, RBF on by default and Speed up for a pending send; PSBTs by animated BC-UR QR, file or text.
  - Pay `sp1…` silent payment addresses, and receive to one with a silent payment wallet (synced through a Frigate server).
  - Payjoin (BIP-77 and BIP-78) when the request supports it, and ₿names (BIP-353) with DNSSEC checked on the phone.
  - Quantum-resistant wallets on the SHRINCSnet test network (P2MR, SHRINCS signatures).
  - Built on BDK. Keys stay on the phone, wrapped with the Android Keystore; the Electrum server only sees scripthashes.
- **USDT wallets (on this device only):** create or import on Tron or Polygon, send to an address or a `user@domain`, and
  see how many transfers your fee coin (TRX or POL) still covers.
- **Cash out to an Argentine bank account:** pay an alias or CBU/CVU in pesos from Lightning, Bitcoin onchain or USDT on
  Polygon, and follow the order until the pesos arrive.
- **Home:** Lightning, Onchain and USDT pages, each with a price ticker, a live chart and the network's status.
- **Plugins (debug builds only for now):** add other kinds of wallet as sandboxed JavaScript, see [docs/plugins.md](docs/plugins.md).
- **Security:**
  - See your npub and role.
  - Reveal your nsec backup behind the device lock.
  - Manage passkeys (add, rename, delete).
  - Revoke connected OAuth apps.
  - Remove the wallet from the device.
- **Preferences:** display currencies (Yadio rates, reorderable), language (automatic / en / es), payment sound, background notifications.

The `.lottie` animation, the sounds and the logos come from the web app. The strings are generated from the web i18n (`scripts/i18n2xml.ts`).

## Build

You need Android Studio's JBR (JDK 21) and the Android SDK with platform 37.

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest          # JVM tests: crypto vectors, NWC client vs a fake wallet relay, API client, parsers
scripts/test-device.sh               # instrumented and e2e tests on an emulator, as a separate .e2e copy
./gradlew lintDebug assembleDebug    # debug APK → app/build/outputs/apk/debug/
./gradlew assembleRelease            # R8-minified release APK
```

Don't use Gradle's `connected…AndroidTest` tasks on a device with a real install: they uninstall the app and wipe its account.
More in [docs/testing.md](docs/testing.md).

Debug builds allow cleartext HTTP, so you can point the instance at a local dev server: `http://10.0.2.2:<port>` from the emulator. Release builds require HTTPS.

## Performance

- **Cold start:** the stored key is unwrapped off the main thread, and the session restores optimistically (no network
  wait). ML Kit and Emoji2 no longer initialize at startup. A launch splash is held only until the key is ready.
- **Rendering:** each page's light is rendered once into a quarter-resolution bitmap and blitted every frame. Frosted
  overlays blur a 0.4× copy of what's behind them. The balance roll recomposes only the number.
  On the reference emulator, jank in a scripted session dropped from 31% to 7%, and p90 frame time from 77 ms to 24 ms.
- **Baseline profile:** `./gradlew :app:generateReleaseBaselineProfile` regenerates
  `app/src/release/generated/baselineProfiles`. `:baselineprofile:connectedBenchmarkReleaseAndroidTest` measures startup
  and frame timing. Both install a side-by-side `.bench` build, so a real install is never touched.

## Signing and passkeys

To use passkeys and App Links, the instance must serve `/.well-known/assetlinks.json` listing this app's signing certificate. Server support for that is in lawallet-nwc PR #366 (`ANDROID_APP_PACKAGE` / `ANDROID_APP_CERT_SHA256`).

1. Sign with a **private** keystore that is never committed. Either point `LAWALLET_SIGNING_PROPERTIES` at a
   properties file kept outside the repo, or create `keystore.properties` at the repo root:

   ```properties
   storeFile=/absolute/path/lawallet-wallet.jks
   storePassword=…
   keyAlias=…
   keyPassword=…
   ```

   Both debug and release builds use it when it is present.
2. Give the instance the keystore's SHA-256 fingerprint.

Never register a publicly known debug key on a real instance: any app signed with it could obtain passkey PRF outputs, which means taking over the account.

## Layout

```
core/nostr   keys, bech32, events, NIP-04/44/98, signers
core/nwc     relay (reconnecting WebSocket), NIP-47 client
core/ln      bolt11, destination/LNURL/activation/NDEF parsing, Bolt card charge
core/btc     onchain: descriptors, Electrum, PSBT, payjoin, silent payments, SHRINCSnet
core/token   USDT on Tron and Polygon
core/plugin  JavaScript plugin runtime and registry
core/api     LaWallet REST client (NIP-98 → JWT session)
core/fx      currencies, keypad logic, Yadio rates
core/auth    passkeys (Credential Manager + PRF → HKDF), Amber, NIP-46 bunker
core/store   preferences, Keystore-wrapped secrets
core/diag    crash-report scrubber, activity trail, performance log
app/         session, wallet, onchain, USDT and cash-out repositories
service/     payment listener (foreground), notifications, sounds
ui/          theme, components, one screen file per /wallet route
```

Publishing steps are in [PLAY_STORE.md](PLAY_STORE.md). The privacy policy is [PRIVACY.md](PRIVACY.md).

MIT licensed.
