# Monitoring

How the app finds out why it crashed or was killed, and what leaves the phone. The original reasoning and service
comparison are in [monitoring-plan.md](monitoring-plan.md) (historical); frames, start time and request latency are in
[performance.md](performance.md).

## On the device, always

| What | Where | Notes |
|---|---|---|
| Exit history | `Diagnostics.recordExits`, last entries in `Prefs` | why Android closed the app (`ApplicationExitInfo`, API 30+), with a 128-byte summary of the state it died in (`fgs`, `relay`, `ui`, uptime, heap, native) |
| Trail | `core/diag/Trail.kt` → `files/diag/trail.log`, previous run in `trail.prev.log` | one redacted line per screen (route pattern), wallet request, relay or network change, memory trim and crash (classes and frames, never messages) |
| Performance log | `core/diag/Perf.kt` | [performance.md](performance.md) |

Settings → Diagnostics shows the exits; **Copy report** adds the trails, already redacted.

## Sentry

Project `la-crypta/lawallet-android` (US region), set up in `Diagnostics.initSentry`.

- **When it runs:** only in builds with a DSN (`-PsentryDsn`; CI passes it, local and F-Droid builds have none) and with
  the crash-reports preference on. While `BuildConfig.BETA` is true the preference is always on and its switch is
  disabled; with `BETA` false it is off until the user turns it on.
- **Environments:** `production` for release builds, `debug` for debug builds. Alerts only watch `production`.
- **On:** JVM crashes, ANRs, native crashes (tombstones), release-health sessions, logs (our `exit.*` lines only) and
  traces (20% in release, all in debug, which also profiles).
- **Off:** default PII, screenshots, view hierarchy, user-interaction breadcrumbs, and the raw ANR thread dump (an
  attachment the scrubber can't see). The Gradle plugin only uploads the R8 mapping; it adds no integrations and no
  bytecode instrumentation, because OkHttp URLs carry invoices.
- **Exit events:** an abnormal exit is sent as `exit.<reason>` on the next launch, grouped by reason and by whether the
  app was in use (`active`) or in the background (`cached`), with the dead run's last 60 trail lines when they match.
  Normal exits are only a log line. ANRs and native crashes come from the SDK instead, so they aren't sent twice.

## What may be sent

Everything goes through `core/diag/Scrubber.kt`, an **allowlist**: exception messages, user, request, server name,
installation id, extras, unknown tags, contexts and breadcrumb categories are dropped, and what remains is redacted
(keys, invoices, URLs, addresses, amounts). `ScrubberTest` pins it. Add a tag or category only with a test, and check the
SDK's changed defaults on every Sentry upgrade.

In code: `Diagnostics.nonFatal(e)` for unexpected exceptions (not `IOException`), `Trail.add(category, message)` for
breadcrumbs, `Diagnostics.event(name)` for a named event.

## Reading a crash

Release frames are obfuscated. The Release workflow uploads each build's mapping to Sentry (and the AAB's to Play).
For a pasted report, use the `mapping.txt` in that version's `release` artifact of the Release workflow, while GitHub
still keeps it.
