# Preview signing CI verification

The PocketForge CI pipeline is triggered by pull-request events, pushes to `main`, and manual dispatch.

For a same-repository pull request, a new commit on its head branch produces a `pull_request` synchronize run. That run is the intended way to validate repository Actions secrets for a pull-request build; a push to a non-main branch alone does not match the workflow's push filter.

The Preview signing check is successful only when all of the following happen in the same run:

1. `Prepare persistent Preview signing key` reports that the persistent key is available.
2. The decoded PKCS#12 contains exactly one private-key entry.
3. APK assembly and signature verification succeed.
4. `Enforce persistent Preview signing identity` passes against the approved certificate fingerprint.
5. The emulator process-probe tests pass.
6. Build provenance attestation and the APK/SBOM artifact upload complete.

If the signing step reports that secrets are unavailable, the run may still assemble an emulator-only APK with a temporary runner key. That output is not an update-safe Preview artifact and must not be distributed or installed over an existing Preview build.

Never put secret values in source, commit messages, workflow logs, issues, or chat. Do not replace the approved Preview key to make a run pass.
