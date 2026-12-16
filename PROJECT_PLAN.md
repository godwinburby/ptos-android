# PTOS Android — Project Plan

## Objective

Package the existing PTOS application as a native Android app while reusing its Python logic and web interface. Keep this Android implementation separate from the canonical PTOS repository.

## Repository relationship

- Canonical source: https://github.com/godwinburby/ptos
- Android host: https://github.com/godwinburby/ptos-android
- Consume the canonical source as a pinned submodule under `vendor/ptos`.
- Keep Android integration and build scripts in this repository.
- Update the submodule deliberately after reviewing upstream changes.

## Technical approach to validate

- Kotlin Android application.
- Chaquopy embedded Python runtime.
- Existing Flask application served locally using Werkzeug.
- Bind server only to `127.0.0.1`, preferably on an available dynamic port.
- Android WebView loads the local interface.
- Set `PTOS_HOME` before importing PTOS modules because paths may be initialized at import time.
- Stage required Python source, templates and static assets into the Android Python package at build time.
- Exclude desktop-only modules and dependencies (Tkinter, tray integrations and desktop webview).
- Verify dependency, Python, Android Gradle Plugin, Gradle, Kotlin and JDK compatibility against current official documentation before selecting final versions.

## Storage design

Preferred mode: user-configurable shared Android storage, where the required Android permission is granted and filesystem behaviour passes tests.

Fallback: app-private storage.

The app must:
- Never silently create a second live data set when an existing folder is selected.
- Show the resolved data path and active storage mode.
- Check read/write access before startup.
- Preserve directory layout and file formats.
- Test locks, atomic replacement, rename behaviour and concurrent writes on the actual target filesystem.
- Offer explicit import/export through Android's Storage Access Framework where appropriate.
- Never treat a SAF document URI as a normal POSIX path without a compatible adapter.
- Never use live user data during prototype testing.

## Prototype acceptance tests

The first APK is accepted only when all work on a physical Android device:

1. Install and launch without Termux.
2. Start embedded Python and a Flask/Werkzeug server.
3. Bind only to loopback and load the local page in WebView.
4. Write a disposable test record to the selected test data folder.
5. Read that record after closing and reopening the app.
6. Confirm the same file is visible in an Android file manager when shared storage is selected.
7. Handle permission denial and revocation without data loss.
8. Stop/restart cleanly and recover if the app process is killed.
9. Preserve existing data and never perform an implicit migration.

## Lifecycle and background work

The app must not assume Flask remains alive indefinitely. Kotlin owns startup, health checks, restart/recovery and WebView reload. Review PTOS background threads (housekeeping, reminders, external file watcher and startup backup) individually. Use Android-native scheduling and notifications where appropriate; do not blindly invoke desktop or Termux notification commands.

## Data integrity and synchronization

Before enabling concurrent Termux/native-app access or Syncthing:
- Verify lock semantics across processes on the exact shared-storage filesystem.
- Verify atomic writes and rename/replace semantics.
- Test simultaneous reads and writes, interrupted writes and recovery.
- Establish a backup and conflict-recovery procedure.
- Start with one writer at a time.

Syncthing support is an investigation milestone, not an assumed capability.

## Explicit non-goals for the first prototype

- Rewriting PTOS business logic in Kotlin/Java.
- Replacing text-file storage with a database.
- Rebuilding the UI.
- Syncing live data.
- Publishing to Google Play.
- Running a permanent foreground service solely to keep Flask alive.

## Approval gates

- Architecture and scope are approved before substantial implementation.
- No changes to the canonical PTOS repository without separate explicit approval.
- No live-data migration, overwrite or destructive action without explicit approval and verified backup.
- Review the prototype on the physical device before integrating the full application.
