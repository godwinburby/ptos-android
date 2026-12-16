# PTOS Android

Native Android host for the existing PTOS application. The canonical application remains in https://github.com/godwinburby/ptos and must continue to work independently on Windows, Linux, Termux and as a PWA.

## Principles

- Reuse the existing PTOS Python business logic and Flask/Jinja/HTML/CSS/JavaScript interface.
- Do not rewrite working business logic in Kotlin.
- Keep the original PTOS repository authoritative; Android-specific code belongs here.
- Preserve text-file formats, TOML configuration, schemas and existing file-safety mechanisms.
- Never overwrite, migrate or modify existing user data without explicit approval and a verified backup.
- Bind the local Flask server to loopback only; never expose it to the LAN.
- Use a separate, clearly marked integration-test workspace until storage and import/export are deliberately designed.
- Do not claim Syncthing compatibility until cross-process locking, atomic writes and real-device behaviour have been tested.

## Architecture

| Component | Responsibility |
|---|---|
| Kotlin | Android lifecycle, permissions and app shell |
| Chaquopy | Embedded Python runtime |
| vendor/ptos | Pinned canonical PTOS source |
| Gradle staging task | Stages required Python modules, starters, templates and static assets |
| Existing PTOS modules | Application logic and data operations |
| Flask + Werkzeug | Local HTTP server bound to 127.0.0.1 |
| Android WebView | Displays the existing PTOS web interface |
| Android storage | Supplies PTOS_HOME for the isolated test workspace |

The original repository is included as a pinned Git submodule. The Android build stages the required source and assets from that revision; it does not modify the original repository.

## Current integration milestone

The Android adapter sets PTOS_HOME and PTOS_BACKUP_DIR before importing PTOS, uses a dedicated PTOS-Android-Integration-Test folder, refuses to use an unmarked non-empty folder, initializes without demo data, imports the existing ptos_web.app, and serves it on 127.0.0.1. It also provides /android/health.

Gradle stages ptos.py, ptos_service.py, ptos_todo.py, ptos_widgets.py, starters/, web_templates/ and web_static/ from the pinned submodule. The staged directory is generated during the build and is not committed.

## Build and test

GitHub Actions builds a debug APK. Install it only for the isolated integration test. The expected shared workspace is /storage/emulated/0/PTOS-Android-Integration-Test. If shared-storage access is unavailable, Android uses the app-specific external files directory instead.

Acceptance requires the actual PTOS home screen to load on a physical Android device, core read/write flows to work against disposable data, and the Android health endpoint to report the isolated workspace. A successful Gradle build alone is not acceptance.

## Safety and limitations

- The original PTOS repository is not modified by this work.
- No production data migration is part of this milestone.
- Do not copy live PTOS data into the test workspace.
- The prototype currently requests Android all-files access to validate shared-storage behaviour. This is for sideloaded testing only; revisit before any Play Store distribution.
- Background reminders, Android notifications, lifecycle recovery, SAF import/export and Syncthing are not yet integrated.
- A successful APK build does not establish physical-device acceptance.
