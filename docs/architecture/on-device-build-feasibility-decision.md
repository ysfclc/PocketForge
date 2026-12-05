# On-device build feasibility decision

**Status:** Decision record — implementation blocked pending physical-device evidence  
**Date:** 2026-12-05  
**Baseline:** `main` at `0a406c6d9bcec7886619fc0435862d6132a48d19`  
**Scope:** Android local build execution for imported projects

## Decision

**Do not implement a general-purpose in-process Gradle runner yet.** Keep the executor boundary unimplemented and preserve the existing read-only preflight, verified snapshot preparation, and BuildRun persistence as separate capabilities.

The current Preview process probe is a prerequisite diagnostic only. It demonstrates a narrowly scoped attempt to launch Android ART and fixed system binaries. It does not establish that a standalone JDK, Gradle, Android SDK tools, project build scripts, or arbitrary executables can run reliably inside PocketForge on a physical device.

The next authorized engineering gate is a measured, target-device feasibility experiment. No project code may be executed as part of this gate. A harmless Gradle diagnostic task is permitted only after the fixed process probe has passed on the target device and a separately reviewed runtime-provisioning spike is approved.

## Evidence at decision time

Verified repository facts:

- Android app module: `android/app`; namespace/application ID `com.pocketforge.app`.
- Android configuration: compile SDK 35, target SDK 35, minimum SDK 26, Java/Kotlin bytecode target 17.
- Android Gradle Plugin 8.6.1, Kotlin Android plugin 2.0.20, Gradle wrapper 8.7.
- The repository's own development setup calls for JDK 17, Android platform 35, NDK 27.2.12479018 and the wrapper-declared Gradle distribution.
- Imported-project preflight is read-only. It inspects SAF metadata and bounded build-file text; it does not execute scripts or download dependencies.
- Snapshot preparation copies selected source into app-private storage, hashes a manifest and verifies the staged files. This is an input-integrity boundary, not a sandbox for executing untrusted build logic.
- BuildRun persistence exists, but no production executor launches builds or consumes snapshots.
- The current process probe is declared only in the debug manifest. It uses `/system/bin/app_process` to load a fixed Java entry point from the APK, then launches only `/system/bin/id` and `/system/bin/sleep 30`. It accepts no caller-supplied command or project path.
- The probe's documented physical-device acceptance procedure is still pending. CI success is not a substitute for this evidence.
- The current target test device is Redmi Note 12 Pro 5G, Android 14 / API 34 / ARM64. This is a test target, not proof of compatibility across Android devices.

## What the current probe proves — and does not prove

A successful run on the target phone would establish only that the app can start the fixed ART child entry point and the two allow-listed system binaries, observe their output/exit status, and exercise the Preview foreground-service lifecycle and cancellation under that device's current policy.

It would **not** establish:

- Availability or compatibility of a full OpenJDK/JDK distribution.
- That Gradle can execute on ART or that Android's runtime supplies the Java SE APIs and tools Gradle expects.
- That a downloaded ELF binary can execute from PocketForge's writable private storage.
- That Gradle's daemon and child process tree can be bounded, cancelled and recovered safely.
- That Android SDK/build-tools/NDK executables can run on the device.
- That a real Android project can compile, test, package or sign.
- That the device has sufficient sustained RAM, storage, thermal headroom or battery budget.
- That an OEM will permit long-running work under battery/background restrictions.
- That a successful build can produce an update-compatible artifact with trustworthy provenance.

## Architecture options

| Option | Locality and user experience | Principal constraints | Current decision |
|---|---|---|---|
| PocketForge launches a full JDK/Gradle toolchain directly | Best conceptual fit; one app and one mission lifecycle | ART is not a desktop/server JDK; executable placement and native binaries may be blocked; Gradle/AGP/SDK compatibility and resource limits are unproven | **Not approved** until device spike proves the complete toolchain path |
| Optional Termux adapter | Still on-device; reuses a maintained Linux/Android package environment | Separate app, explicit `RUN_COMMAND` permission and Termux external-app setting; separate private storage; explicit SAF/URI transfer; version and package detection; user setup | **Preferred fallback candidate**, not yet selected or implemented |
| Dedicated local companion app | On-device and independently permissioned; clearer isolation/ownership boundary | Requires a second installed app, a secure IPC protocol, scoped file transfer, lifecycle/result correlation and independent distribution | **Fallback candidate** if Termux contract or UX is inadequate |
| GitHub Actions / hosted runner | Mature Android build environment and broad compatibility | Source leaves device; network/account/service dependency; not local-first | Optional remote capability only; never a hidden fallback or substitute for local mode |

A Termux adapter must remain optional. PocketForge must not silently enable external execution, write Termux settings, assume cross-app private-file access, or interpolate project/user text into shell source. Any bridge must transfer only an explicitly approved immutable snapshot and return a run-correlated structured result.

A companion adapter must use explicit package identity, signature/handshake verification, narrowly scoped IPC, per-run authorization, bounded outputs, cancellation and result authentication. It must not expose a general ambient shell API.

## Staged experiment plan

### Gate 0 — existing fixed process probe

Run the existing Preview-only probe on the target Redmi device using the procedure in [Android process execution feasibility probe](android-process-execution-spike.md).

Record each item with a pass/fail/not-tested result and evidence:

1. ART child entry point returns the expected marker and Java runtime properties.
2. `/system/bin/id` returns output and exit code 0.
3. Foreground notification appears and remains visible.
4. App backgrounding does not lose the running/result state.
5. The fixed 30-second child completes successfully.
6. Notification cancellation terminates the child and records cancelled.
7. Activity recreation does not duplicate or lose the run.
8. Force-stop/reopen reports interrupted and does not replay.
9. Record Android version, build fingerprint, battery policy and observed restrictions.

**Stop condition:** any unexplained process launch failure, incorrect result correlation, unbounded wait, inability to cancel, lost state, or unsafe release exposure. Do not proceed to toolchain experiments until resolved.

### Gate 1 — runtime and Gradle diagnostic feasibility

This is a separate, reviewed Preview-only spike; it is not part of the current probe and must not accept arbitrary project commands.

- Use a pinned, checksum-verified JDK 17 distribution only if its license and Android/ARM64 compatibility are reviewed.
- Install into a versioned app-private directory; verify archive size, hash, path traversal and extracted file inventory before use.
- First test runtime identity and a fixed Java diagnostic. Do not infer JDK capability from ART properties.
- Run the pinned Gradle 8.7 distribution with a PocketForge-owned, source-controlled minimal diagnostic project and no imported project code.
- Record JVM identity, Gradle version, daemon behavior, process tree, output limits, exit status, cancellation, storage delta, peak memory, elapsed time, thermal/battery observations and restart recovery.
- Network is disabled for the first diagnostic after all required distributions are staged. Any later dependency download test requires a separate explicit network-consent case.
- Run the experiment from a verified app-private staging directory, never from the user's mutable SAF source.
- Test executable placement in the actual target app sandbox. Do not assume that extraction implies executable permission.

**Stop condition:** Gradle cannot run on the supported runtime, required binaries cannot execute, process descendants cannot be controlled, logs/results cannot be bounded and correlated, or the device cannot sustain the workload within an agreed resource budget.

### Gate 2 — Android SDK toolchain

Only after Gate 1 passes:

- Provision pinned Android platform 35 and build-tools 35.0.0, with verified hashes and safe extraction.
- Check whether required SDK tools are compatible with the Android/ARM64 environment. Do not assume host Linux binaries are Android binaries.
- Run fixed, non-project diagnostics such as SDK package discovery and tool version output.
- Establish NDK/CMake/Rust requirements separately; native toolchains are not implied by a Java/Gradle pass.
- Capture disk, memory, thermal and cancellation evidence.

### Gate 3 — controlled sample project

Only after Gates 0–2 pass and the approval UX exists:

- Use a PocketForge-owned, minimal sample Android project with no third-party plugins or arbitrary scripts.
- Build a fixed debug variant from a verified snapshot with network disabled.
- Verify output path, package ID, version, SHA-256, signer and provenance.
- Repeat after process death, cancellation, low storage and app restart.
- Do not use a user's imported project until this controlled build is reproducible.

### Gate 4 — imported project pilot

Only after the controlled sample passes:

- Select one user-owned sample project and pin its immutable snapshot.
- Display the exact Gradle wrapper version, requested task/variant, JDK/SDK versions, expected network use, output and risks.
- Require explicit approval bound to that exact plan and snapshot.
- Execute once; capture bounded logs, exit status and all child-process outcomes.
- Verify the artifact and retain the evidence. No automatic retries of uncertain writes/build side effects.

## Security and product invariants

- Preflight remains read-only. Merely linking or inspecting a project never runs its scripts.
- Build scripts, Gradle plugins, wrapper JARs, compiler plugins and annotation processors are untrusted executable code.
- No arbitrary shell, command string, executable path or project-provided runner may be accepted from UI text, a model, Intent extras or network.
- Execution requires a verified immutable snapshot and explicit, per-run approval.
- The approval identifies project, snapshot hash, task, variant, toolchain, network policy, expected outputs and relevant side effects.
- Toolchain archives are pinned and verified before extraction/use; extraction rejects path traversal and unexpected files.
- Signing keys are never exposed to the project process or agent. Signing is a separate trusted operation.
- Logs and artifacts are bounded, app-private, run-correlated and recoverable. Process death must not replay an uncertain build automatically.
- No remote fallback. If the device cannot build locally, report the exact blocker and offer a separately approved remote capability only if the user explicitly chooses it.
- Do not advertise a local build capability as ready until a real imported Android project has built, passed verification and installed on a supported device.

## Current outcome

**NO-GO for implementation of a general local Gradle executor.**  
**GO for Gate 0 physical-device acceptance only.**

No executor, JDK download, SDK provisioning, project-script execution, permissions, manifest, app UI, database, signing configuration or workflow is changed by this decision record. The next code milestone depends on measured device evidence, not CI inference.

## Evidence to attach before changing this decision

- Completed Gate 0 checklist with target-device observations.
- Exact Preview APK commit, package ID and signing identity used for the test.
- Device/OS build information and test date.
- Raw bounded probe output and observed exit codes.
- Explicit list of passed, failed and untested cases.
- Reviewer decision authorizing Gate 1 as a separate milestone.
