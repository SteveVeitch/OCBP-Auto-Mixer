# Run: v1.0.0 release verified + README closeout + listening-pass checklist — 2026-11-10

## Summary

Ran the v1.0.0 release pipeline and verified the release end-to-end: discovered the release had
already been published 2026-11-09 with raw template notes, rebuilt byte-identical artifacts from
the same clean commit, and replaced the placeholder notes with real ones (feature summary across
Epics 1–7, corrected 4-ABI install line, the 1,449-test verification table, APK signature
results). Then updated the README to reflect the 2026-11-09 sprint closeout and the published
release, and authored the outstanding live-listening-pass checklist (CAP-1/2/3 replay + 7-4/7-5
physical evidence) against the release build. Committed both.

## Agents

### 🔧 build / primary agent (bmad-help → release run → verification → README + checklist)
**Tools used:** skill (2×: bmad-help, write-run-logs), shell (~14×), read (9×), grep (4×), glob (3×), edit (5×), write (2×), question (1×)
**Files changed:** `README.md`, `dist\release-notes-v1.0.0.md` (gitignored), `_bmad-output/test-artifacts/listening-pass-checklist-v1.0.0.md`
**Commands run:** `uv run --no-project python _bmad/scripts/resolve_config.py`; `cmd /c make-release.bat 1.0.0` (background); `gh release view/edit/api/repo view`; `Get-FileHash`; `aapt dump badging`; `apksigner verify --verbose --print-certs`; PowerShell zip inspection; test-result XML aggregation; `git add/commit/log`

#### Actions
- **State survey (bmad-help):** established 79/79 stories done, epics 1–7 closed, clean tree;
  surfaced the four open directions (live listening pass, v1.0.0 release, small-fix batch,
  retros); user chose the release, then README + checklist.
- **Release run:** verified prerequisites (`app.versionName=1.0.0`/`versionCode=1`, root
  `keystore.properties` → `keystore/ocbp-release.jks` present, `gh` authenticated) and ran
  `make-release.bat 1.0.0` — tests → signed APK + Windows jpackage image → staging → draft
  creation. All green: **803 + 167 + 479 = 1,449 tests, 0 failures** (4 opt-in skips).
- **Release-state discovery:** `gh api` showed `draft: false`, `published_at` 2026-11-09 08:45Z —
  the pipeline had been run once already right after commit `c53afbd`; today's run took the
  "release exists" branch and clobber-uploaded fresh assets. Local SHA-256 digests matched the
  GitHub asset digests exactly (byte-identical rebuild from the same clean commit).
- **Defect found and fixed:** the published release carried the raw
  `tools/release-notes-template.md` (placeholders "(summarize commits…)", `<version>` heading).
  Wrote real notes into `dist\release-notes-v1.0.0.md` and applied via
  `gh release edit v1.0.0 --notes-file` — feature summary (library, decks/control surface, AUTO
  MIX engine, structure-aware mixing, sessions/Android Auto, presentation, the pipeline itself),
  corrected install line (aapt confirms all four ABIs: arm64-v8a, armeabi-v7a, x86, x86_64),
  README carry-over limitations, verification table, APK checks.
- **Artifact verification:** `aapt badging` → `versionName='1.0.0'` / `versionCode='1'`;
  `apksigner verify` (JDK 17 via JAVA_HOME) → verifies, v1 JAR + v2 APK schemes, one self-signed
  release signer; zip layout → `OCBPAutoMixer.exe` at root, 208 entries.
- **README touch-up (5 edits):** status table now reflects 79/79 closed + a v1.0.0 Release row
  (7.1–7.5 structure-aware row); closure paragraph names the 2026-11-09 owner-decision round;
  debug-APK line now points at the signed release 1.0.0 build; new "Latest recorded verification
  — 10 November 2026 (v1.0.0 release run)" section with the 1,449-test table + APK checks
  (instrumented suites explicitly not part of the release gate; 30 October table kept as
  history); "Open review findings" → "Deferred review findings (owner-triaged 2026-11-09)".
- **Listening-pass checklist:** authored
  `_bmad-output/test-artifacts/listening-pass-checklist-v1.0.0.md` from the
  `spec-epic7-live-session-followups` SPEC success signals + the 2026-11-08 evidence companion:
  Pass A (CAP-1 kick-on-the-bar ear check over the 7 evidence transitions), Pass B (CAP-2
  gain/EQ readback + glow + takeover/hand-back), Pass C (CAP-3 expected mm:ss totals table +
  the SPEC's required screenshot), Pass D (7-4/7-5 audible run-up, long-blend crash check,
  committed/stale markers). Setup section flags the separate-cache trap: Windows anchors
  already re-derived (264-row CAP-1 sweep), Fold7 cache needs its own warm-up — un-re-derived
  tracks are a known false fail on Pass A.
- **Commit:** `e32cfff` with both files.

#### Narrative

The session's real value was verification discipline rather than building: the release had
already existed, so the work was proving the published artifacts are the right ones (digest
match against a clean-tree rebuild), catching the one genuine defect (template notes on a
published release), and closing the documentation gap the 2026-11-09 closeout left behind (README
still describing nine stories as in `review`). The checklist deliberately grounds every check in
the SPEC's own success signal and the evidence companion's numbers rather than inventing new
acceptance criteria, and preserves the honest-boundary language (physical evidence outstanding,
not claimed).

## Test Results

✅ 1,449 passed, 0 failed, 4 opt-in skipped — `:sharedCore:jvmTest` (803/0/0),
`:platformAudio:desktopTest` (167/0/4), `:composeApp:desktopTest` (479/0/0), run by
`make-release.bat` against clean `c53afbd`. APK: `apksigner verify` passes (v1+v2 schemes).

## Commits

- `e32cfff` `docs: README status closeout + v1.0.0 verification; listening-pass checklist` —
  2 files, +143/−8. Not pushed at session end.
- Release itself unchanged: `v1.0.0` tag remains on `c53afbd` (published 2026-11-09).

## Notes

- **Follow-up 1:** push `e32cfff` to origin when ready (`git push origin master`).
- **Follow-up 2:** the listening pass is the remaining open human verification — run
  `listening-pass-checklist-v1.0.0.md` on Windows + Fold7; a full pass closes the SPEC's success
  signal and the 7-4/7-5 physical-evidence deferrals in `deferred-work.md`.
- Fold7 note: release APK install keeps app data (`install -r`); its separate cache needs the
  CAP-1 warm-up (spot-check via nearest-to-play ordering, or paused Scan Library) before Pass A
  judgments on that device.
- Discovered behavior worth remembering: `make-release.bat` is idempotent against an existing
  release (clobber-uploads identical assets) but does not warn that the target release is
  already published — a re-run on a published release silently refreshes it.
