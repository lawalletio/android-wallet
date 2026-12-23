---
name: release
description: Cut a LaWallet release, from the version tag to GitHub, Play internal track, social card, notes and Zapstore. Asks before every step that publishes.
disable-model-invocation: true
---

**Ask before every step marked PUBLISHES**, one at a time: say exactly what will become public, and wait for a yes. A yes to
one step is not a yes to the next. The repo is public, so notes and commits must not describe an unpatched flaw, and must
hold no keys, addresses or amounts from real wallets. No agent attribution anywhere.

## 1. Check
- On an up-to-date `main` with a clean tree and green CI (`gh run list --branch main --limit 5`).
- The version is higher than every existing tag: `git fetch --tags && git tag --sort=-v:refname | head -3`.
- `./gradlew assembleRelease` passes locally.

## 2. Tag: PUBLISHES (GitHub release, and the AAB to Play's internal track)
```bash
git tag vX.Y.Z && git push origin vX.Y.Z
```
`.github/workflows/release.yml` does the rest. `versionName` comes from the tag and `versionCode` is the commit count. Wait
for it (`gh run watch`), then check the release has the per-ABI APKs, the AAB and `SHA256SUMS.txt`.

## 3. Social card
Copy the last `docs/releases/v*.json` to `vX.Y.Z.json`: headline, one flagship feature, three cards, two screenshots from
`app/src/test/screenshots`. Run `scripts/release-image.py X.Y.Z`, look at the PNG, show it to the user, and commit both
on a branch. The look lives in `scripts/release-image/template.html`.

## 4. Notes
Copy the last `docs/releases/v*.md` to `vX.Y.Z.md` and write it from the release's PRs (`gh pr view <n>`):
- the card on top: `![LaWallet vX.Y.Z](https://github.com/lawalletio/android-wallet/releases/download/vX.Y.Z/lawallet-X.Y.Z-card.png)`
- a one-line pitch, then a `##` section per feature (flagship first), with `###` subsections and bullets that say what users
  get and how
- Fixes, Under the hood, Download, and GitHub's generated "What's Changed" list at the end

Show the user the draft before publishing it.

## 5. Card and notes: PUBLISHES (the GitHub release page)
```bash
cp docs/releases/vX.Y.Z.png "$TMPDIR/lawallet-X.Y.Z-card.png"
gh release upload vX.Y.Z "$TMPDIR/lawallet-X.Y.Z-card.png"
gh release edit vX.Y.Z --notes-file docs/releases/vX.Y.Z.md
```
The card's name must not contain `.apk`, so zsp and the in-app updater skip it. Pushing the branch and opening its PR also
publishes: ask.

## 6. Zapstore: PUBLISHES
The workflow is disabled, so this is manual, and only for the highest version (Zapstore takes GitHub's latest release):
```bash
scripts/publish-zapstore.sh
```
It opens a page where the **user** signs with their NIP-07 extension, so ask them to run it in their own terminal.

## 7. Report
Link the release, and say what was published, what wasn't, and what is left (promoting the Play track is manual, see
`PLAY_STORE.md`).
