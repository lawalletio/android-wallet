# LaWallet for Android — Privacy Policy

_Last updated: October 22, 2026_

LaWallet is an open-source Lightning wallet client (MIT license, source at
https://github.com/lawalletio/android-wallet). This policy explains what the app handles and where it goes.

## What stays on your device
- **Your Nostr secret key** (if you create one or import an nsec), encrypted with a non-exportable Android
  Keystore key. It is never sent to any server and is excluded from backups and device transfers.
- **Preferences and caches**: the instance you use, your display currencies, language, payment sound, your
  recent activity, and recently used Lightning addresses.

## What the app sends, and to whom
- **Your LaWallet instance** (by default `beta.lawallet.io`; you can change it in Settings → Instance):
  - your Nostr public key and signed authentication events, used to sign in;
  - account actions you request, such as claiming a Lightning address, managing cards and remote wallets, and currency
    preferences.

  The instance operator's own privacy policy applies to data they hold.
- **Your wallet's Nostr relay (NWC)**: encrypted wallet requests (balance, invoices, payments, transaction history)
  go directly to the wallet you connected. The LaWallet server is not in the payment path.
- **Lightning services you choose to interact with**: when you pay a Lightning address, LNURL or invoice, or claim a
  voucher, the app talks directly to that service.
- **Exchange rates**: if you enable fiat currencies, rates are fetched from `api.yadio.io` (no account data is sent).
- **Images**: community logos, card designs and avatars are loaded from the URLs the instance provides.
- **Update checks**: when the app opens (at most once an hour) and when you tap Settings → Updates → Check for updates,
  it asks for the latest version. If you installed from Google Play, it asks Google Play. Otherwise it asks GitHub
  (`api.github.com`), and the update is downloaded from `github.com`. No account or wallet data is sent, only the
  request itself.

The app contains **no analytics or advertising SDKs**, and does not sell or share personal data. It includes an
optional crash reporter, off unless you turn it on (below).

## Crash reports (optional)
Off by default. If the app closes unexpectedly it asks once whether to send a report; you can also turn reports on or
off at any time in Settings → Diagnostics.

- **What is sent**: stack traces of crashes and freezes, the reason Android gave for closing the app, memory use, app
  and Android version, device model, and whether the payment listener and wallet relay were connected.
- **What is never sent**: your keys, wallet connection strings, invoices, payment amounts, balances, Lightning
  addresses, public keys, screenshots or the screens you visited. Exception messages are dropped before sending,
  and the app removes anything that looks like a key, invoice, address or URL from what remains.
- **Who processes it**: Functional Software, Inc. (Sentry), in the United States, on La Crypta's behalf. IP
  addresses are not stored with reports.
- **Retention**: up to 90 days.

Whether or not reports are on, the app keeps two things on your device for diagnosing problems:
- **Exit history:** why Android closed the app.
- **Activity trail:** which screens you opened, whether wallet requests succeeded and how long they took, wallet
  relay and network connectivity, memory use, and the stack of any crash.

The trail holds no keys, invoices, amounts, addresses, URLs or exception messages. Anything that looks like one is
removed before a line is written. Settings → Diagnostics shows the exit history, and its "Copy report" button
includes the trail. Neither leaves the device, unless
you copy them yourself or have crash reports turned on, in which case the trail is attached to reports.

## Permissions
- **Camera**: only to scan QR codes, while the scanner is open. Frames are processed on the device and never stored.
- **NFC**: to read Bolt card / LNURL-withdraw tags when you tap a card.
- **Notifications and foreground service**: to tell you about incoming and outgoing payments in real time. You can turn
  this off in Settings.
- **Biometrics / device lock**: to protect revealing your secret key.

## Passkeys
If you sign in with a passkey, your key is derived on the device from the passkey (WebAuthn PRF). Neither LaWallet nor
the instance receives it.

## Deleting your data
Settings → Remove wallet erases everything stored by the app on your device. Data held by your instance or wallet
provider is governed by them; to delete your account on the instance too, see [Account deletion](#account-deletion).

## Account deletion
### In the app
Open Settings → Security → Delete account and confirm. The instance deletes your account immediately: the account
record and linked public keys, Lightning addresses (the names become free again), remote wallet connections and their
forwarding and notification settings, passkeys, connected-app grants and preferences. Your cards are unpaired. Payment
records and activity logs the operator keeps for accounting stay on the instance, no longer linked to your account. The
app then signs out and erases everything it stored on your device. If one of your wallets still holds sats or doesn't
answer, the app lists it and asks again first: deleting the account loses your access to it.

### By email
If the app says your instance can't delete accounts yet, request it by email. For the default instance
(`beta.lawallet.io`, run by La Crypta):

1. Open the app, go to Settings → Security and copy your public key (`npub…`).
2. Email info@lacrypta.ar with the subject "Delete my LaWallet account" and include that `npub`.
3. We may ask you to confirm with a message signed by that key, to prove the account is yours.

We delete the same data listed above within 30 days of confirming the request, and reply when it's done. For other
instances, contact that community's operator.

Either way, Lightning payments already made can't be reversed and stay in the records of the wallets and nodes that
handled them. Funds held in a connected wallet stay with that wallet's provider: move them out before deleting.

## Contact
info@lacrypta.ar — or open an issue at https://github.com/lawalletio/android-wallet/issues
