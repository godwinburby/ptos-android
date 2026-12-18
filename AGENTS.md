# PTOS Android — Agent Instructions

## Release workflow

Use the single unified GitHub Actions workflow: `.github/workflows/android-build.yml`.

- Pull requests targeting `main`: run regression and safety tests, then build and upload a debug APK for testing.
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

## Development workflow

1. Inspect the existing implementation and relevant tests before changing anything.
2. Make focused changes on a feature branch; do not work directly on `main`.
3. Open a pull request targeting `main`.
4. Wait for all required checks to finish and pass.
5. Summarize the changes and check results; wait for explicit user approval before merging.
6. After merging, verify the main-branch workflow completed successfully.
7. Verify the published GitHub Release, APK asset, checksum asset, and permanent latest-release URL before saying the release is ready.
8. Never claim a build, merge, or publication succeeded until GitHub confirms it.

## Project safeguards

- Keep the original PTOS repository and its desktop implementation untouched.
- Do not introduce architectural changes, unrelated features, or scope expansion without approval.
- Preserve the Android app's shared workspace, authentication, file-locking, and backup safeguards.
- Shared live workspace: `/storage/emulated/0/ptos-data`.
- Backup location: `/storage/emulated/0/ptos-backups`.
- Never overwrite, migrate, or delete user data without explicit authorization and verified backups.
- Do not change existing data formats or workspace behaviour without approval.
