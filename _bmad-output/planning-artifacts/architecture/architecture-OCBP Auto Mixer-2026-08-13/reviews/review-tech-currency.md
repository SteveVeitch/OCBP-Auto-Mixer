# Tech-Currency Review — OCBP Auto Mixer Architecture Spine

- **Reviewer role:** Technology-currency reviewer (Architecture Reviewer Gate)
- **Date:** 2026-08-13
- **Artifact reviewed:** `ARCHITECTURE-SPINE.md` (created 2026-08-13)
- **Method:** Web research (JetBrains, GitHub, Maven Central, Google/Android docs, upstream project sites) for every named stack item; platform-fit and AD claims checked against vendor documentation and known industry practice. All version checks performed against sources dated within the last ~5 months of the authoring date.

## Stack verification

Every version pinned in the Stack table was independently confirmed against web sources. Summary:

| Name | Pinned | Confirmed current stable | Maintained / alive | Fit for stated use | Verdict |
| --- | --- | --- | --- | --- | --- |
| Kotlin | 2.4.10 | YES — latest stable, released 2026-07-14 (kotlinlang.org FAQ + GitHub tag). 2.4.20 planned Sep 2026; 2.4 is the active release line. | Yes (JetBrains) | KMP backbone, zero-platform sharedCore valid | OK |
| Compose Multiplatform | 1.11.1 | YES — latest stable (1.12.0 is still rc01/beta; 1.11.1 is top stable on the releases list). | Yes (JetBrains) | Windows 10+ x86-64/arm64 desktop + Android 5.0+ (API 21), 64-bit only. Compatible with latest Kotlin per official compatibility page; based on Jetpack Compose 1.11.2. | OK |
| SQLDelight | 2.3.2 | YES — latest release, 2026-03-16 (2.3.0/2.3.1 skipped for publication issues). | Yes but see finding H2 — ownership churn Square→Block→lysine-dev→Commonhaus (Jun 2026) | Android driver + JVM/desktop driver present; shared schema across targets is the intended use. NOTE: Android driver minSdk raised to 23 in 2.3.2. | OK (with governance note) |
| kotlinx.serialization | 1.11.0 | YES — latest stable, 2026-04-09 (based on Kotlin 2.3.20, forward-compatible with 2.4.x). | Yes (JetBrains) | KMP-standard persistence format — correct pick for cross-process + session save/restore. | OK |
| Oboe | 1.10.0 | YES — top of google/oboe releases, actively maintained (AGDK; docs refreshed Feb 2026). | Yes (Google) | Correct Android low-latency path: AAudio on API 27+, OpenSL ES fallback; Google's official "use Oboe" recommendation; 48 kHz + Oboe SRC is Google's own recommendation. | OK |
| SoundTouch | 2.4.1 (2.4.x) | YES — 2.4.1 is latest stable in git (2026-03-29); distro-packaged 2.4.1 (Arch, MacPorts). | Yes (single-maintainer, repo moved GitLab→Codeberg) | Does tempo/pitch/rate + BPM detection (BPM routines moved into the library in 2.4.0, exposed via SoundTouchDll API). LGPL-2.1 as claimed. | OK (latency caveat, finding H4) |
| Platforms | Fold7 / Win11 | N/A — hardware target, not a version pin. Fold7 runs Android (arm64); CMP desktop supports Windows 11 x86-64/arm64. | — | Fine. CMP desktop is JDK 11+ (JDK 17+ for jpackage packaging) — a build-side constraint, not a blocker. | OK |

**Not confirmed / asserted without a named technology (reality-gap items):**

| Claim | Status |
| --- | --- |
| Windows decode path — "Windows via the chosen desktop decoder" (AD-13, AD-18: "desktop WASAPI + decoder") | **No decoder library/technology is named or pinned anywhere in the spine or Stack table.** "Format support = what the platform decodes (… mp3/flac/wav …)" is asserted for Windows with no named stack. Windows' native answer is Media Foundation (WinRT interop needed from Kotlin/JVM), and FLAC support in MF is not a guaranteed constant across Windows versions. This is the single largest unverified commitment. |
| MP3 tag read/write library (AD-9: "BPM/key to the MP3 tag") | ID3v2 frames TBPM/TKEY exist (claim itself is real), but **no library is named** to read/write tags from Kotlin on either target. |
| BPM-key-quality source for FR-1.4/FR-3.1 | SoundTouch BPM detection is named (AD-16) and is real, but the upstream docs warn it misreports on complex/uneven bass patterns — a quality caveat for a DJ app, not just a version claim. |

## Platform-fit sanity checks

- **Compose Multiplatform on Windows desktop** — Confirmed. CMP 1.11.1 supports Windows 10+ (x86-64 and arm64) as a first-class desktop target; Jetpack Compose native on Android + Skia-based desktop on Windows is exactly the AD-1 framing.
- **Oboe = Android low-latency path** — Confirmed. Google recommends Oboe for lowest latency (AAudio API 27+ / OpenSL ES fallback); the spine's 48 kHz anchor + Oboe aligns with Google's own "use 48000 Hz or the Oboe sample rate converter" guidance.
- **SQLDelight has Android + JVM/native drivers** — Confirmed (Android driver, JDBC/sqlite-driver for desktop JVM). Shared schema compiling for Android + Desktop is the documented model.
- **kotlinx.serialization is KMP-standard** — Confirmed; the de-facto standard cross-platform serialization, correct for AD-12's cross-target + cross-process persistence rule.
- **SoundTouch does tempo/pitch** — Confirmed; WSOLA-style time-stretch + rate transposition, plus BPM estimation since 2.4.0. LGPL-2.1.

## AD reality-checks (sound engineering, not just versions)

- **AD-14 lock-free single audio thread** — The pattern itself is sound and matches Android's own guidance ("avoid priority inversion… consider non-blocking algorithms", Oboe callback guidance). The problem is its *interaction with AD-13*: see finding H1. The invariant "never calls platform APIs" cannot coexist with a decoder stage that calls platform codecs on that same thread.
- **AD-15 48 kHz anchor** — Sound. Matches Oboe/AAudio recommendations; resampling at the decode port (before time-stretch) is a defensible fixed-rate strategy; Windows WASAPI shared/exclusive mode at 48 kHz is routine. The bitrate note (192/256 kbps vs sample rate) is a correct clarification.
- **AD-13 platform decode path** — The *principle* (defer ffmpeg-native burden, use platform codecs) is sound for MP3/AAC/WAV on both platforms; on Windows it is unverified until a decoder is named (finding H1/H3). Android's MediaCodec/MediaExtractor covers mp3/flac/wav as stated.
- **AD-16 SoundTouch in the pull-based render graph** — SoundTouch documents ~100 ms algorithmic i/o latency for time-stretch and it is a comparatively heavy, buffering algorithm. In a pull-based graph driven from the audio callback, this latency is not free and interacts with the clock-less "mix at time t" model (the control thread computes what *should* play at t, but stretch processing contributes up to ~100 ms of pipeline latency). The spine does not address latency compensation for the stretch stage. Not a disqualifier — a design obligation (finding H4).
- **AD-17 Android Auto as media-session adapter** — The *projection* model is correct and matches Android Auto's constraints (media app surfaces now-playing/play/pause/skip; no EQ/crossfader on the car UI). What is uncommitted is the session stack: current Android Auto media-app guidance requires a `MediaSession` + `MediaBrowserService` (legacy) or, the maintained path, Media3 `MediaLibraryService`/`MediaSessionService` with a `MediaSession` — and Media3 sessions can wrap a *custom* Player implementation, which is exactly what a custom DSP engine needs. AD-17 names "media-session adapter" but does not commit to Media3 vs legacy media-compat, and does not name the background-service/foreground-service obligations (FOREGROUND_SERVICE_MEDIA_PLAYBACK, `mediaPlayback` FGS type) that AD-5's "kept alive in background" depends on.
- **AD-9 MP3 tag write** — ID3v2 `TBPM` (BPM) and `TKEY` (initial key) frames are real, so the interop claim is valid; the tag library is unspecified (finding H5).

## Findings

### CRITICAL
(none)

### HIGH

- **H1 — AD-13 (platform decode) and AD-14 (audio thread never calls platform APIs) are contradictory, and decode-on-the-audio-thread is a known glitch source.** The render graph's input stage is "decoder" (AD-2) and decoding is delegated to platform native codecs (AD-13: Android MediaCodec/MediaExtractor, Windows decoder), but AD-14 requires the single audio thread to "never block, never allocate, never call platform APIs." MediaCodec dequeue/queue calls are platform APIs with variable millisecond-scale latency (documented by ExoPlayer's own work: buffer dequeue/queue can take several ms on some devices; codec errors are a real class of failure). Standard DJ-engine practice is a decode-ahead/reader thread feeding a PCM ring buffer that the render callback consumes. The spine must either add that stage or soften the "never calls platform APIs" invariant; as written the two ADs cannot both hold. No web check needed to confirm the contradiction — it is internal; the external evidence (ExoPlayer/MediaCodec timing analysis) confirms why the contradiction matters.

- **H2 — The Windows decode path is unnamed and therefore unverified.** AD-13 and AD-18 say "desktop WASAPI + decoder" and "format support = what the platform decodes (mp3/flac/wav etc.)", but no Windows decoder technology is pinned anywhere (no stack row, no AD binding). The Windows-native answer is Media Foundation (needs WinRT/JNA interop from Kotlin/JVM), and FLAC-over-MF has historically been inconsistent across Windows builds. "The chosen desktop decoder" is an explicit open commitment on the target that carries NFR-1 parity weight. Name it (e.g., Media Foundation via a pinned interop lib, or a portable decoder) and reality-check format coverage before building.

- **H3 — Android Auto session stack is unspecified (AD-17).** The projection principle is right, but the current Google requirement is a `MediaSession` backed by `MediaBrowserService` or Media3 `MediaLibraryService`/`MediaSessionService`; legacy media-compat is effectively deprecated in favor of Media3, and a custom DSP engine must implement a custom Media3 `Player`. AD-17 does not commit to Media3, does not mention the custom-Player requirement, and does not capture the background-foreground-service obligations (`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `mediaPlayback` FGS type) that AD-5 ("kept alive in background", NFR-4) depends on. Committing this decision now avoids a redesign later.

### MEDIUM

- **M1 — SoundTouch's ~100 ms algorithmic latency is unaccounted for in the clock-less mix model.** Upstream documents ~100 ms i/o latency for the time-stretch algorithm (WSOLA). The control thread computes "what the mix should be at time t" with no stretch-latency compensation, and the pull-based graph runs SoundTouch inside the render callback, where a heavy buffering algorithm is a glitch risk if not fed/read in proper-sized chunks. This is solvable (per-deck pre-buffered stretch stage with latency compensation), but it should be an explicit AD, not an implicit one.
- **M2 — SQLDelight ownership/maintenance churn.** Version 2.3.2 is current, but the project left Square/Block, passed through lysine-dev, and joined the Commonhaus Foundation (announced 2026-06-17); releases have been gappy (2.3.0/2.3.1 skipped for publication issues; long no-release stretches in 2024–2025) and maintainers openly describe a thin, load-bearing release process. Also note the 2.3.2 Android-driver minSdk bump to 23 (irrelevant for Fold7, relevant if minSdk < 23 is ever desired). Not a reason to switch — SQLDelight remains the strongest KMP SQL option — but the spine should record it as a monitored risk.
- **M3 — SoundTouch BPM quality caveat for the analysis lane.** AD-16 routes analysis-lane BPM estimation to SoundTouch. Upstream docs state the detector keys on bass/drum patterns < 250 Hz and "a lower-than-expected BPM figure may be reported for music with uneven or complex bass patterns." For a DJ library index and beat-grid foundation, that is a real accuracy risk (FR-3.1). Plan for validation/normalization (e.g., BPM range clamping, optional corroboration) rather than trusting raw output.
- **M4 — MP3 tag read/write library is unnamed.** AD-9's tag interop is valid (ID3v2 TBPM/TKEY frames exist) but no tag library is committed for either target. With metadata + tag-writing in the sharedCore surface, this dependency should be pinned and its Android+JVM support checked.

### LOW

- **L1 — CMP 1.11.1 vs Kotlin 2.4.10 pairing.** Official compatibility statement: "the latest Compose Multiplatform is always compatible with the latest version of Kotlin"; both pins are the latest stable as of authoring, so the pairing is current. Just note the Kotlin 2.4.20 (Sep 2026) and CMP 1.12 stable cycles are imminent; the pins are right today but will age quickly — re-verify at build time.
- **L2 — "Only 64-bit platforms" (CMP) + JDK 17-for-jpackage constraints** are build/deploy notes worth recording in the spine's operational envelope (all targets here are 64-bit, so no impact).

## Verdict

**All six pinned versions are confirmed by web research as the current stable releases at the authoring date (2026-08-13), each technology is alive and fits its stated role; the remaining risk is not stale versions but three uncommitted/unverified engineering decisions (Windows decoder, Android Auto media stack, decode-on-audio-thread contradiction) that must be closed before implementation.**

Verdict: **CONDITIONAL PASS** — stack is tech-current and reality-checked; resolve H1–H3 (and record M1–M4 as design obligations) before story breakdown.
