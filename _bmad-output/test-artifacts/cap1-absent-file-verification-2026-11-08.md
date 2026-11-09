# CAP-1 matrix-audit addendum (2026-11-09)

Session: `bmad-build` on `spec-epic7-live-session-followups` story 1 (harden downbeat anchor
selection + library re-derivation).

The spec's I/O matrix has an audit-scan row with an error-handling cell: *absent-file rows are
skipped and noted, and the pass never fails on them*. The full 264-row sweep exercised the
LOW_CONFIDENCE skip path (47 rows) but never the absent-file branch (all audio files were present
locally), so this focused run was executed to cover it:

- **Setup**: copy of export `977.json` as a temp-dir row id `900001` with `track_uri` pointing at a
  nonexistent file (BOM-free UTF-8). A first attempt saved with a UTF-8 BOM surfaced the probe's
  other guard branch instead — `unreadable export (JsonDecodingException) - skipped, noted` — which
  is bonus coverage of the unreadable-export path (matrix: "pass never fails").
- **Run**: `.\gradlew.bat :platformAudio:desktopTest --rerun-tasks --tests '*RealLibraryDownbeatAuditProbeTest'`
  with `OCBP_DOWNBEAT_AUDIT=1`, `OCBP_DOWNBEAT_AUDIT_ROWS_DIR=<temp rows dir>`,
  `OCBP_DOWNBEAT_AUDIT_IDS=900001`, provisioned JDK 17.
  (A first attempt used `cleanTest`, which did not force execution — task stayed up-to-date;
  `--rerun-tasks` did.)
- **Result**: `BUILD SUCCESSFUL in 23s`; `tests=1 failures=0 errors=0` (JUnit XML timestamp
  2026-11-09T00:32:06). Table output:
  `900001 | When We Murder Sound | old anchor 572640 | file absent - skipped, noted`
  and summary `swept 0 MEASURED rows ... 1 rows skipped-noted, 0 rows stuck-noted`;
  involved-track lines printed `NOT re-derived (absent export/file or focused sweep only)` without
  failing the pass — the "never fails" requirement, demonstrated.

**Evidence integrity note**: the probe persists its table after every row (hardened harness), so
this focused run momentarily rewrote the main evidence file `cap1-downbeat-audit-2026-11-08.txt`
with its 2-line table. It was restored from a pre-run backup and hash-verified byte-identical to
the complete 264-row sweep, which remains the story's main audit artifact. The focused-run table
also lives at `cap1-downbeat-audit-focused-2026-11-08.txt` and the full-sweep snapshot at
`cap1-downbeat-audit-full-sweep-2026-11-08.txt`.
