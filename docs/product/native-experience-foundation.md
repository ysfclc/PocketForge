# PocketForge native experience foundation

**Status:** Design proposal; implementation has not started  
**Date:** 2026-12-04  
**Base:** `main` at `0a406c6d9bcec7886619fc0435862d6132a48d19`  
**Scope:** Native Android experience, product semantics and data-integrity boundaries

This document translates the existing product vision, scope, architecture and mission-execution invariants into a screen and interaction system. It does not redefine PocketForge as a general assistant, Android Studio replacement, web app or cloud build service.

## 1. Product goals and jobs

### Product outcome

PocketForge helps a builder turn a development objective into an **approved, traceable, tested and installable software change**, with local Android execution as the primary factory path.

The user should be able to:

1. Bring a project into PocketForge from a local Android folder or a GitHub repository.
2. Understand exactly which source and revision PocketForge is working against.
3. Describe an outcome, constraints and acceptance conditions in one mission.
4. Let PocketForge select compatible intelligence providers and scoped capabilities without hardcoded per-example workflows.
5. Review and approve consequential actions before they execute.
6. Observe real tool output, progress, logs, diffs and verification evidence.
7. Build from a verified private snapshot, inspect the APK's identity/signature/provenance, and install or update without losing project data.
8. Resume or recover safely after cancellation, app restart, process death, provider failure or device resource limits.

### Product principles

- Local-first; GitHub and hosted runners are optional capabilities, not dependencies for local builds.
- Local folders and GitHub repositories are equal project sources using one mission lifecycle.
- Intelligence providers reason; registered capabilities perform work. Never confuse a model's text with an executed action.
- No capability appears ready until its real adapter is configured and can report readiness.
- Project code is untrusted. Preflight is read-only; execution requires a verified snapshot and explicit approval.
- No hidden cloud fallback, ambient shell, ambient filesystem access or agent access to signing keys.
- Show evidence and source identity, not optimistic status labels.
- Preserve user files, app data, history and provenance through migrations and recovery.

## 2. Current entity model and target contracts

### Existing implemented records

| Record | Current fields / meaning | Current limitation |
|---|---|---|
| `WorkspaceProject` | id, name, description, optional SAF folder URI, source kind, GitHub repository/default branch/revision, created time | Source is represented by a string plus nullable fields; no explicit revision freshness or access state |
| `WorkspaceMission` | id, title, brief, optional project ID, free-form state, created time | No structured objective/constraints/acceptance; state is an unchecked string |
| `StoredProjectSnapshot` | snapshot ID, project link, private paths, manifest hash, file count/bytes, source fingerprints and metadata | Provenance exists, but snapshot state/verification evidence is not a first-class lifecycle record |
| `BuildRun` | project/task/state/timestamps/exit code/log reference/artifact path strings and optional snapshot provenance | Persistence only; no production UI or executor caller; artifact metadata is untyped |

The current Project and Mission records live in a SharedPreferences JSON store. Snapshot records use a separate SharedPreferences JSON index. BuildRun integrity is being hardened separately in PR #5.

### Target domain model

Keep the user-facing concepts small, but make the underlying records explicit and typed.

| Entity | Purpose | Required semantics |
|---|---|---|
| **Project** | Stable workspace identity | Has exactly one source type: LocalWorkspace or GitHubRepository |
| **ProjectPassport** | Intent and durable project context | Vision, constraints, architecture references, decisions and editable notes; never substitutes for source files |
| **SourceRevision** | Exact working input | Local snapshot/manifest or immutable Git commit; freshness and drift are explicit |
| **Mission** | Desired development outcome | Objective, project, source revision, constraints, acceptance criteria, risk class and lifecycle |
| **MissionRun** | One execution attempt | Durable status, checkpoints, selected provider, plan revisions and recovery metadata |
| **Provider** | Intelligence source | Model/agent identity, verified capabilities, context limits, availability and data policy |
| **Capability** | Executable operation | Versioned input/output contract, concrete adapter, readiness, scope, risk, limits and postcondition |
| **CapabilityGrant** | Permission to invoke a capability | Subject, capability, project/resource scope, expiry and approval reference |
| **Invocation** | One real tool execution | Inputs, grant, start/end, structured output, logs, exit status and idempotency/retry metadata |
| **Approval** | Human authorization | Exact proposed action, affected resources, risk, decision, actor and timestamp |
| **ChangeSet** | Proposed source mutation | Base revision, patch, changed paths, diff, review state and resulting revision |
| **BuildRun** | Build/test execution | Verified snapshot, toolchain manifest, task/variant, state transitions, logs and exit status |
| **Artifact** | Build output | Local URI, SHA-256, package ID, version, signer fingerprint, provenance and verification state |
| **Evidence** | Proof supporting a claim | Source, revision, invocation, test report, diff, artifact or device observation |
| **Decision** | Durable project choice | Decision text, rationale, status and ADR/reference |
| **ConnectorAccount** | External account binding | Provider, encrypted credential reference, scopes and connection state |

### Required invariants

- A Project has one source discriminator, not a bag of nullable source fields. Reject impossible combinations.
- A Mission must identify its project and source revision before execution. Drafts may be incomplete, but cannot become Ready without required fields.
- Mission, MissionRun, BuildRun and Artifact are different entities. Do not overload one state or record to represent all four.
- State transitions are explicit finite-state machines. Unknown states and illegal transitions fail closed.
- An Artifact is not installable merely because a file exists. It must pass package, signature, hash, provenance and compatibility checks.
- Every displayed status must be derived from a current persisted observation, with its source and timestamp. Never hardcode a green state.
- Corrupt or unknown persisted data must be surfaced and preserved for recovery; never turn parse failure into an empty collection and overwrite the original.
- Persisted schema changes require versioned migrations and round-trip tests. SharedPreferences JSON is a bootstrap store, not the long-term mission journal.

### Data-integrity findings to address before execution wiring

1. `WorkspaceStore.readArray()` converts malformed JSON to an empty array. A later write can erase unreadable Project or Mission history.
2. `ProjectSnapshotStore.read()` also converts malformed JSON to an empty array and skips incomplete records. This can hide missing index entries or cause subsequent writes to replace unreadable history.
3. `WorkspaceStore` uses asynchronous `apply()` without checking the persistence outcome, accepts free-form mission states, and silently does nothing when a state-update ID is missing.
4. `ProjectSnapshotStore.remove()` deletes the directory before the index write; a failed index write can leave a stale record pointing at a deleted snapshot.
5. BuildRunStore now has stronger fail-closed behavior, but SharedPreferences is synchronous and non-transactional. Move the durable mission journal and related records to a versioned transactional store before a real executor is connected.

No migration or persistence implementation is included in this design-only milestone.

## 3. Design tokens

The current UI defines colors inline in `MainActivity` and uses custom TextViews, LinearLayouts and dialogs. The following tokens establish a coherent visual language without requiring a framework migration.

### Color roles

Dark is the initial default for the developer-workspace aesthetic; light mode is equally supported. Components consume semantic roles only, never raw palette values.

| Semantic role | Dark | Light |
|---|---|---|
| Background | `#0B1118` | `#F4F7FB` |
| Surface | `#111B27` | `#FFFFFF` |
| Surface raised | `#172435` | `#EEF3F8` |
| Border | `#29384A` | `#D8E1EC` |
| Text primary | `#E9EFF7` | `#172333` |
| Text secondary | `#A4B3C5` | `#63748A` |
| Text disabled | `#66768A` | `#8A98A9` |
| Accent | `#86A5FF` | `#3E65C7` |
| Accent container | `#1C2C4A` | `#E5ECFF` |
| Positive / success | `#69DDBA` | `#1C8058` |
| Warning | `#E6B45E` | `#98631A` |
| Danger | `#EF8585` | `#B54545` |
| Information | `#7EB7EA` | `#2D6EA8` |

Status color is always paired with text and an icon/shape; color alone never communicates state. Avoid luminous gradients and large saturated hero panels.

### Typography

Use the platform system font with a restrained scale:

- Display: 28sp / 34sp, medium.
- Page title: 22sp / 28sp, semibold.
- Section title: 18sp / 24sp, semibold.
- Body: 16sp / 24sp.
- Secondary body: 14sp / 20sp.
- Label: 12sp / 16sp.
- Dense metadata: 11sp / 14sp, only where essential.

Support system font scaling. Do not use letter-spaced all-caps for ordinary navigation, body labels or every card heading.

### Layout and motion

- Spacing scale: 4, 8, 12, 16, 24, 32, 40, 48dp.
- Corner radii: 8dp controls, 12dp compact surfaces, 16dp cards, 24dp sheets/dialogs.
- Elevation: 0dp base, 1dp raised, 3dp overlay; use borders and tonal surfaces before shadows.
- Motion: 120ms feedback, 180ms component transition, 260ms screen transition. Respect system animator settings and reduced-motion expectations.
- Minimum touch target: 48 × 48dp.
- Content width: 720dp maximum on expanded layouts; centered readable columns.
- Phone layout: one primary column; avoid horizontal overflow. Larger layouts may use a content/detail split where it improves the task.
- Insets: edge-to-edge content with correct status/navigation bar contrast and gesture-safe spacing.

## 4. Component inventory

Each component has defined loading, disabled, error and interaction states where relevant.

| Component | Responsibility | Required states |
|---|---|---|
| AppShell / PrimaryNavigation | Workspace, Missions, Factory destinations | selected, unselected, compact/expanded |
| PageHeader | Title, context and one primary action | default, loading, action-disabled |
| ProjectCard | Project identity, source type, revision freshness and access | local, GitHub, permission-lost, stale, unavailable |
| SourceBadge | Explicit Local / GitHub identity | never inferred from folder name |
| RevisionChip | Commit SHA or snapshot identity | pinned, changed, unknown |
| MissionCard | Objective, project, acceptance completeness and lifecycle | draft, ready, blocked, running, needs review, done |
| MissionComposer | Objective, constraints, target and acceptance | incomplete, valid, blocked, saving, saved |
| RunTimeline | Ordered plans, approvals, invocations and results | queued, running, paused, interrupted, completed, failed |
| ApprovalSheet | Exact action, scope, side effects and expiry | pending, approved, rejected, expired |
| CapabilityRow | What a tool can do and why it is/isn't available | ready, needs grant, unavailable, blocked |
| ProviderCard | Provider identity and verified capabilities | connected, disconnected, unsupported, rate-limited |
| DiffViewer | Changed files and line-level changes | loading, review, stale base, approved |
| LogViewer | Bounded stdout/stderr with timestamps and copy/export | streaming, complete, truncated, unavailable |
| BuildProgress | Current stage, resource use, cancellation | queued, preparing, running, cancelling, interrupted |
| ArtifactCard | APK identity, hash, signer, provenance and install action | verifying, verified, rejected, incompatible |
| EmptyState | Explain the missing prerequisite and one next action | first-use, filtered-empty, no-permission |
| RecoveryBanner | Explain uncertain or interrupted operations | recoverable, unknown outcome, manual review |
| InlineNotice | Non-blocking warnings and confirmed outcomes | info, success, warning, error |

Avoid decorative dashboard widgets that have no decision or action behind them. Every visible status must link to the evidence that produced it.

## 5. Information architecture and screen contracts

Keep the existing three primary destinations for now: **Workspace**, **Missions**, **Factory**. Do not add a Nexus tab until provider/capability management is real and useful. Provider and grant management can live in a dedicated settings/mission context surface in the first implementation.

### Workspace

**Job:** choose or establish the project that work will target.

- Project list: local and GitHub projects share one list; source type and revision are explicit.
- Primary actions: New project, Link local folder, Connect GitHub.
- Project detail / Passport: intent, source identity, pinned revision, permission health, recent missions, snapshots, decisions and scoped files.
- Local project overview: permission status, detected project structure, read-only preflight and snapshot history.
- GitHub project overview: repository, branch, pinned commit, freshness, directory/file browser and approved write history.

States:
- First use: explain the two project-source choices and the local-first promise.
- Empty: one clear action to link or create a project.
- Permission lost: explain exactly which Android grant is missing and how to restore it.
- Stale GitHub revision: show old and current commit; require explicit refresh/rebase choice.
- Provider/network unavailable: preserve local data and show the exact unavailable operation.
- Import/inspection error: retain the Project record and offer retry; never imply the folder was linked if its grant was not persisted.

### Mission composer and Missions

**Job:** describe the desired outcome, not select a hardcoded workflow.

Required fields before Ready:
- Outcome/objective.
- Target Project.
- Source revision/checkpoint.
- Constraints and forbidden changes.
- Acceptance conditions / how success will be verified.

Optional context:
- Relevant files or directories.
- Preferred provider, if the user chooses to constrain it.
- Network/data-sharing boundary.
- Deadline or resource budget.

States:
- Draft: incomplete but saved.
- Ready: required fields validated and source revision available.
- Blocked: explicit missing capability, permission, source or toolchain.
- Awaiting approval: show the exact proposed action and scope.
- Running: timeline of real invocations and observed outputs.
- Needs review: diff, test result or artifact requires user decision.
- Interrupted: recover from the last durable checkpoint; do not replay uncertain writes.
- Succeeded / failed / cancelled: final evidence, not merely a model summary.

Mission detail is the durable record. A chat transcript may support the work but is not the source of truth.

### Factory

**Job:** turn a reviewed source revision into a verified artifact.

Sections:
1. Readiness: device/runtime support, available toolchains, free storage and required downloads.
2. Input: project, immutable verified snapshot, task, variant, network policy and expected output.
3. Approval: exact commands/capabilities and side effects before untrusted build logic executes.
4. Execution: foreground progress, bounded logs, cancellation and process-death recovery.
5. Verification: output file, SHA-256, package ID, version, min/target API, signer fingerprint and provenance.
6. Delivery: install/update compatibility, explicit user confirmation, and retained artifact history.

States:
- No project / no snapshot.
- Snapshot invalid or source drifted.
- Toolchain absent / incompatible / provisioning.
- Insufficient storage.
- Permission missing.
- Awaiting approval.
- Running / cancelling / interrupted.
- Build failed with classified cause and relevant log excerpt.
- Artifact verification failed (never offer install).
- Verified artifact; install/update only when package and signing identity are compatible.
- Installed with package/version and observed result.

PocketForge's own CI build status is a separate diagnostic from an imported project's local build status. Never blend the two.

### Diagnostics and provider management

- Process probe remains a Preview-only diagnostic, not a primary Factory action and not evidence of Gradle/JDK readiness.
- Provider selection is based on declared, tested capabilities and current readiness.
- Capability grants show the exact project/path/operation scope, expiry and revocation.
- A disconnected provider or missing adapter must be shown as unavailable, not represented by a simulated response.

## 6. Implementation order

This is deliberately sequenced to protect data semantics and avoid cosmetic redesign over unsafe foundations.

1. **Persistence integrity:** fail closed on malformed Project, Mission and Snapshot data; preserve original bytes for recovery; validate finite states; define schema versions and migrations; add non-destructive round-trip tests.
2. **Domain contracts:** source discriminators, mission acceptance schema, revision identity, run/invocation/artifact relationships and state machines.
3. **Design primitives:** semantic light/dark tokens, typography, spacing, shapes, controls, cards, navigation, notices and accessible states.
4. **Workspace flows:** project list, local/GitHub identity, Passport and source-health states.
5. **Mission flows:** composer, queue, mission detail, approvals and run timeline; do not imply execution until a real engine exists.
6. **Factory flows:** snapshot, toolchain readiness, run lifecycle, logs, verification and artifact delivery, each backed by a real adapter.
7. **Provider/capability management:** readiness, scoped grants, invocation evidence and recovery.
8. **Polish and resilience:** large text, narrow/wide layouts, light/dark, TalkBack, rotation, process death, low storage and network loss.

Do not perform a full UI rewrite or introduce Compose solely for appearance. First establish stable semantic components and testable contracts; choose or retain the native rendering approach based on implementation cost and accessibility evidence.

## 7. Acceptance gates

### Gate A — visual and interaction quality

- Coherent light and dark screenshots on the target Redmi Note 12 Pro 5G (Android 14), plus narrow phone and expanded-width layouts.
- No clipped/overflowing content at normal and enlarged font scale.
- 48dp touch targets, meaningful accessibility labels, TalkBack order and visible focus.
- Every screen has defined empty, loading, error, disabled, success and recovery states.
- No decorative status or button that implies a capability that is not available.
- No stale static CI/test counts or hardcoded "green" claims.

### Gate B — semantic and data integrity

- Corrupt records are surfaced and preserved; no silent empty-array fallback or destructive rewrite.
- Project source identity and revision are explicit and round-trip correctly.
- Mission Ready state requires validated objective, project, revision and acceptance conditions.
- Every approval is bound to the exact action and resource scope.
- Every execution result is observed from a real adapter and linked to its invocation.
- Build inputs come only from a verified immutable snapshot.
- Artifact install is blocked on hash/package/signature/provenance mismatch.
- Cancellation and process-death recovery do not replay uncertain writes or corrupt history.
- Migrations and backup/restore preserve records and provenance.

### Current gate status

- Product boundary: **defined in existing product docs**.
- Current entity contracts: **incomplete; bootstrap records only**.
- Design tokens/component library: **not implemented**.
- Screen IA: **specified here; not implemented**.
- Gate A: **not passed** — no target-device visual acceptance.
- Gate B: **not passed** — Project/Snapshot stores still have fail-open parsing and no production mission engine.
- APK delivery: **separate blocker** — the current Preview pipeline built and verified an APK but used a temporary debug key; persistent signing enforcement and artifact upload were skipped because the two Preview signing secrets were unavailable. The release workflow is separate, manually dispatched on protected `main`, and has not been verified in this checkpoint.

## 8. Scope boundaries for this milestone

This branch is design documentation only. It does not change application code, schemas, signing configuration, workflows, package IDs or release state. PR #5 remains an independent BuildRun history-integrity change and must not absorb unrelated UX work.
