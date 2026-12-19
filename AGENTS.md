# PTOS Android — Agent Instructions

## Repository responsibilities

- The PTOS repository is the source of truth for the shared PTOS application code.
- This repository packages the pinned PTOS source into the Android application and owns Android-specific code, integration, signing, and release distribution.
- Do not repeat PTOS development or create an Android pull request merely to import a new PTOS submodule commit.

## PTOS-only update workflow

When changes have already been committed and pushed to the PTOS repository:

1. Read the latest PTOS commit and update the `vendor/ptos` submodule pointer to that exact commit SHA.
2. Make one focused submodule-update commit directly on Android `main` (no feature branch or pull request for a submodule-only update).
3. Push the commit to `main`. The unified Android workflow will run the required regression and safety tests, build the signed release APK, calculate its SHA256 checksum, and publish the next GitHub Release.
4. Verify the workflow, release, APK, checksum, and permanent download URL before saying the release is ready.

The submodule must remain pinned to an exact commit SHA. Never use an unpinned moving branch as the release source.

## Android-specific code changes

For changes to Android-owned code or configuration (Kotlin, Gradle, Android permissions, storage integration, Android UI, or the build/release workflow):

1. Inspect the existing implementation and relevant tests.
2. Make focused changes on a feature branch; do not work directly on `main`.
3. Open a pull request targeting `main`.
4. Wait for all required checks to finish and pass. Pull requests run regression and safety tests and build/upload a debug APK; they do not publish a release.
5. Summarize the changes and check results; wait for explicit user approval before merging.
6. After merging, verify the main-branch workflow completed successfully and published the signed release when applicable.

A PR that changes only `vendor/ptos` is unnecessary and is excluded from the PR workflow. If a PR includes Android-owned changes as well as a submodule update, normal PR checks apply.

## Unified GitHub Actions workflow

Use the single workflow: `.github/workflows/android-build.yml`.

- Pull requests targeting `main` that include Android-owned changes: run regression and safety tests, then build and upload a debug APK.
- Pushes or merges to `main`: run the same required tests, determine the next version from the latest published release, build a signed release APK, calculate its SHA256 checksum, and publish a GitHub Release marked as latest.
- Do not publish a release if tests or the signed build fail. The previous published release and permanent download link must remain usable.
- Serialize main-branch release runs to prevent concurrent runs from selecting the same version.
- Do not add a separate release workflow or manually create tags/releases unless explicitly requested.
- Preserve the existing signing configuration and GitHub Actions secrets.

## Distribution

Permanent APK download URL:

https://github.com/godwinburby/ptos-android/releases/latest/download/PTOS-Android.apk

- Every release must attach `PTOS-Android.apk` and `PTOS-Android.apk.sha256`.
- Mark the newly published release as latest.
- Keep the permanent download URL unchanged so previously shared links continue to work.

## Project safeguards

- Keep the original PTOS repository and its desktop implementation untouched.
- Do not introduce architectural changes, unrelated features, or scope expansion without approval.
- Preserve the Android app's shared workspace, authentication, file-locking, and backup safeguards.
- Shared live workspace: `/storage/emulated/0/ptos-data`.
- Backup location: `/storage/emulated/0/ptos-backups`.
- Never overwrite, migrate, or delete user data without explicit authorization and verified backups.
- Do not change existing data formats or workspace behaviour without approval.
