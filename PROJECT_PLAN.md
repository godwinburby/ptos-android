# PTOS Android — Project Plan

## Goal

Create a native Android application that runs the canonical PTOS application locally, reusing its Python business logic, Flask routes, templates and static assets. Keep the original PTOS repository independently usable on desktop, Termux and as a PWA.

## Architecture

- Canonical source: godwinburby/ptos, pinned as vendor/ptos.
- Android host: Kotlin Activity and WebView.
- Python runtime: Chaquopy.
- HTTP: Werkzeug server bound exclusively to 127.0.0.1.
- Application: existing ptos_web.app.
- Storage: explicit PTOS_HOME, set before importing any PTOS module.
- Android-only adapter and build staging live in this repository.

## Completed

- Created the separate Android repository and pinned the canonical PTOS source as a Git submodule.
- Built the initial Chaquopy + Flask + WebView APK.
- Installed and tested the initial prototype on a physical Motorola Edge 70.
- Confirmed Flask could write a disposable test file to shared Android storage.
- Added a Gradle staging task for PTOS Python modules, starter files, Jinja templates and static assets.
- Replaced the demonstration Flask page with an adapter that imports the real PTOS Flask application.
- Added a separate integration-test workspace with a marker-file safety check and demo-data seeding disabled.

## Current milestone: actual PTOS app on Android

The next debug APK must prove:

1. Gradle stages the pinned source and packages all required assets.
2. Chaquopy imports the existing PTOS modules.
3. PTOS initializes only in PTOS-Android-Integration-Test.
4. The existing Flask home page loads in Android WebView.
5. /android/health reports the isolated workspace.
6. Basic read/write operations work with disposable data.
7. No existing PTOS workspace is read, modified or migrated.

## Deliberately deferred

- Production data migration.
- User-selected SAF storage and import/export.
- Syncthing or multi-process shared-folder synchronization.
- Android-native notifications and reminder scheduling.
- Persistent background service and process-death recovery.
- Google Play distribution and permission-policy review.

## Safety rules

- Never modify the canonical PTOS repository as part of Android work.
- Never point the prototype at the user's live PTOS directory.
- Never overwrite an existing non-empty integration folder without its app marker.
- Never enable demo-data seeding in the Android integration test.
- Do not claim physical-device success based only on CI.
- Preserve PTOS's existing atomic-write and locking code; validate its behaviour on Android before synchronization is considered.
