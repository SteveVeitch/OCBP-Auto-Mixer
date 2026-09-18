# AGENTS.md

## What this is
BMad Spec-Driven Development (SDD) workspace for the **OCBP Auto Mixer** app — a Kotlin
Multiplatform hands-free auto-DJ for Android (Fold7) and Windows 11. This is a working
codebase, not a greenfield planning space: features are built by running BMad skills, and
every decision artifact lands under `_bmad-output/`:
- `planning-artifacts/` — PRDs, architecture, epics (`epics.md`, `SDD-GATE.md`)
- `implementation-artifacts/` — story files (`<key>.md`) + `sprint-status.yaml`
- `test-artifacts/` — test designs/reviews/traceability
- `routines/logs/` — session run logs

`opencode.json` `instructions` points at `_bmad-output/planning-artifacts/epics.md` and
`SDD-GATE.md`. `epics.md` exists and is injected on every session; `SDD-GATE.md` is produced
by the SDD flow — don't create or "fix" either by hand; produce changes via the BMad skills.

## Code layout
Three KMP modules with a hard dependency rule — no module reaches across its level (AD-18).
See README.md for the full architecture and current status.

- `composeApp/` — shared Compose UI that reads state and emits commands; thin Android / desktop roots
- `sharedCore/` — pure zero-platform decision core: MixerState + command pipeline/reducer, auto-DJ picker/scheduler, analysis resolver, sidecar + session persistence
- `platformAudio/` — thin platform sinks: decoders (MediaCodec / JavaSound+JLayer), analysis kernels + detection port, per-target audio engines (Oboe native / fixed-buffer desktop)

All four MVP epics are complete and code-reviewed through the Epic 4 cross-target parity
gate; current work is the post-MVP Epic 5 stories (5-1..5-4).

## Workflow
Canonical path: bmad-prd → bmad-create-epics-and-stories → bmad-spec / bmad-create-story →
bmad-dev-story → bmad-code-review. `bmad-dev-auto` is the unattended loop (self-reviews +
commits). `bmad-loop` orchestrates runs under `.bmad-loop/runs/`.
Talk to named agents (John/PM, Winston/Architect, Sally/UX, Amelia/Dev, Murat/Test) via
their bmad-agent-* skills when a role perspective is wanted.

## Commands & tooling
- Windows shell — there is no `python3`. Run BMad helper scripts with:
  `uv run --no-project python {project-root}/_bmad/scripts/<script>.py ...`
  (`.claude/settings.json` hooks use this pattern; `uv` 0.11.x is installed.)
- **All compilation must use the Gradle-provisioned JDK 17**, never a later JVM:
  `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` (Temurin
  17.0.20). Every module pins `jvmToolchain(17)` / `JVM_17`, and the repo build
  scripts (`build-all.bat`, `run-windows-client.bat`, `run-android-emulator.bat`,
  `buildDesktopSoundTouch` in `platformAudio/build.gradle.kts`) set `JAVA_HOME` to
  this provisioned JDK when unset. Do NOT set `JAVA_HOME` — or let Gradle fall back
  to a JVM on PATH — to a newer JDK (e.g. the `ocbp-tools\jdk-21.0.12+8` under
  `%LOCALAPPDATA%`); ad hoc `gradlew` runs must export `JAVA_HOME`
  (or `org.gradle.java.home`) to the provisioned JDK 17 path above first.
- Verification: desktop is the primary automated test surface —
  `.\gradlew.bat :sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest`;
  Android instrumented tests via `:platformAudio:connectedDebugAndroidTest` and
  `:composeApp:connectedDebugAndroidTest` (see README.md).
- Git repo on branch `master` with remote `https://github.com/SteveVeitch/OCBP-Auto-Mixer.git`
  (`git` 2.55 installed). Story `baseline_commit` is the real HEAD SHA at story start.
- `.bmad-loop/policy.toml` is machine-specific and gitignored — never commit it.
- `.claude/settings.json` SessionStart/Stop/SessionEnd/PreCompact hooks run
  `.bmad-loop/bmad_loop_hook.py` via uv; keep `uv` on PATH.

## Config layering
- `_bmad/config.toml` is installer-managed — treat as read-only; edits are overwritten.
- Team overrides: `_bmad/custom/config.toml` (committed).
- Personal overrides: `_bmad/custom/config.user.toml` (gitignored).
- Skills read merged config from `_bmad/bmm/config.yaml` (user: Steve, skill level:
  intermediate).
- `project_name` is `OCBP Auto Mixer`; a durable `[core] project_name` override lives in
  `_bmad/custom/config.toml` so the correct name survives installer regeneration of the
  base files.

## Skills
- Full BMad suite: `.agents/skills/` (this environment). `.claude/skills/` holds only the
  small loop subset — do not assume the two are in sync.
- End sessions with `.opencode/skills/write-run-logs` → `_bmad-output/routines/logs/`.

## Story conventions (bmad-dev-story)
- Story files: `_bmad-output/implementation-artifacts/<key>.md`, keys like
  `2-27-reset-decks` (epic-story descriptive slugs).
- Statuses: `ready-for-dev` → `in-progress` → `review` (→ `done`); tracked in
  `sprint-status.yaml`, not just the story file.
- Only touch a story file's allowed sections (frontmatter `baseline_commit`, task
  checkboxes, Dev Agent Record, File List, Change Log, Status).
- Red-green-refactor; never mark a task done without passing tests; never implement beyond
  the story's tasks/ACs.
- Deprecated `bmad-create-prd`/`bmad-create-architecture`/`bmad-edit-prd`/`bmad-validate-prd`
  are folded into `bmad-prd` / `bmad-architecture`.