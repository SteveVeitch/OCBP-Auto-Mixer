# AGENTS.md

## What this is
BMad Spec-Driven Development (SDD) workspace for the **OCBP Auto Mixer** Android app.
There is NO application code yet — work happens by running BMad skills, not by writing
code ad hoc. Every artifact lands under `_bmad-output/`:
- `planning-artifacts/` — PRD, epics, SDD-GATE.md
- `implementation-artifacts/` — story files (`<key>.md`) + `sprint-status.yaml`
- `test-artifacts/` — test designs/reviews/traceability
- `routines/logs/` — session run logs
- project knowledge in `docs/`

`opencode.json` `instructions` points at `_bmad-output/planning-artifacts/epics.md` and
`SDD-GATE.md`. These do NOT exist until the SDD flow generates them — don't create or
"fix" them by hand; produce them via the BMad skills.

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
- NOT a git repo yet: `git rev-parse HEAD` fails, so story `baseline_commit` will be
  `NO_VCS` until `git init` runs. `git` 2.55 is installed.
- `.bmad-loop/policy.toml` is machine-specific and gitignored — never commit it.
- `.claude/settings.json` SessionStart/Stop/SessionEnd/PreCompact hooks run
  `.bmad-loop/bmad_loop_hook.py` via uv; keep `uv` on PATH.

## Config layering
- `_bmad/config.toml` is installer-managed — treat as read-only; edits are overwritten.
- Team overrides: `_bmad/custom/config.toml` (committed).
- Personal overrides: `_bmad/custom/config.user.toml` (gitignored).
- Skills read merged config from `_bmad/bmm/config.yaml` (user: Steve, skill level:
  intermediate).
- Stale identity: `project_name: OCBP Racer` in `_bmad/config.toml`/`bmm/config.yaml` is a
  leftover — harmless, don't edit those files; override in `_bmad/custom/` if it matters.

## Skills
- Full BMad suite: `.agents/skills/` (this environment). `.claude/skills/` holds only the
  small loop subset — do not assume the two are in sync.
- End sessions with `.opencode/skills/write-run-logs` → `_bmad-output/routines/logs/`.

## Story conventions (bmad-dev-story)
- Story files: `_bmad-output/implementation-artifacts/<key>.md`, keys like `1-2-user-auth`.
- Statuses: `ready-for-dev` → `in-progress` → `review` (→ `done`); tracked in
  `sprint-status.yaml`, not just the story file.
- Only touch a story file's allowed sections (frontmatter `baseline_commit`, task
  checkboxes, Dev Agent Record, File List, Change Log, Status).
- Red-green-refactor; never mark a task done without passing tests; never implement beyond
  the story's tasks/ACs.
- Deprecated `bmad-create-prd`/`bmad-create-architecture`/`bmad-edit-prd`/`bmad-validate-prd`
  are folded into `bmad-prd` / `bmad-architecture`.
