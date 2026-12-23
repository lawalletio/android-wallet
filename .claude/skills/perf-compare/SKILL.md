---
name: perf-compare
description: Measure LaWallet's performance before and after a change with scripts/perf-report.py. Use for any change to UI, animation, navigation or startup, or when asked whether something got faster or smoother.
---

Reference: `docs/performance.md` (commands under "Workflow", limits under "Targets").

1. Pick one device and one build type for both runs. Prefer an emulator. Don't drive the user's phone without asking.
   Release builds decide whether something is smooth; debug only compares with debug.
2. Before the change: `clear`, run the affected flow 3 to 5 times, `pull --label before`.
3. After it: install, `clear`, the same flow the same number of times, `pull --label after`.
4. `scripts/perf-report.py compare` on the two files.

`clear` needs a debuggable build. On a release build, pull a fresh log right before the flow and narrow the report with
`--since-min`.

Report the device, build type, visits per route, and before → after for enter jank, jank at rest, p90 and frozen frames,
against the targets. With few visits or a difference within run-to-run noise, say it is inconclusive. If you couldn't
measure, say so instead of estimating.
