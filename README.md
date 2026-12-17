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

## Android device-local UI preferences

The Android wrapper preserves only the PTOS theme and display-size choices across
WebView storage loss:

- Theme: `ptos-theme` (`dark` or `light`; Auto is represented by no key).
- Display size: `ptos.uiScale` (`1.15`, `1.3`, or `1.5`; 100% is represented
  by no native mirror).

The native mirror is stored in the existing `ptos_android_settings`
SharedPreferences file, under private keys `ui_theme_mirror` and
`ui_scale_mirror`. Changes made through PTOS Settings are mirrored immediately
through a small, validated JavaScript bridge. Lifecycle read-back on pause/stop
provides an additional capture path. The bridge does not persist transient
sidebar, todo, routine, widget, or Pomodoro state.

Before the PTOS page loads, the WebView opens a blank same-origin bootstrap
document at `http://127.0.0.1:8765/`. It seeds a mirrored value only when that
localStorage key is absent, then navigates to PTOS. This puts restoration ahead
of the existing pre-paint theme and scale scripts. Existing non-empty WebView
values always win over an older native mirror.

Android Auto Backup is enabled. No `fullBackupContent` or
`dataExtractionRules` exclusions are configured, so Android's default backup
selection applies to eligible app-private data, including SharedPreferences
and WebView storage. Backup is a secondary recovery path, not a guarantee:
restoration depends on Android backup being enabled and available, the same
signing identity, and a supported Google/device-transfer backup flow. A
sideloaded reinstall with backup disabled or unavailable cannot recover app
private data from backup. The native mirror itself is also removed by uninstall
or `pm clear`; it does not independently survive either operation.

The live PTOS workspace remains outside this preference mechanism. No theme or
display-size setting is written to `config.toml`, and the canonical PTOS
repository and normal desktop-browser behaviour are unchanged.

## Android WebView integration

- JavaScript alerts, confirmations and prompts are handled by native dialogs.
- The Android Back button navigates WebView history before leaving the app.
- The WebView resizes for the on-screen keyboard and applies status/navigation/IME insets.
- HTML file inputs use Android's document picker. HTTP downloads use DownloadManager with the active WebView cookies and in-memory Basic Auth credentials; Blob-based exports are saved through MediaStore to Downloads.
- The Android minimum supported version is Android 11 (API 30).

## Android app backup

Android Auto Backup is limited to the `ptos_android_settings.xml` SharedPreferences file. This retains non-secret app settings such as the selected workspace path and device-local UI preferences. WebView databases (including saved HTTP-auth credentials), WebView storage/cache, app files and old private workspace copies are not included. Android 11 uses `backup_rules.xml`; Android 12 and later use `data_extraction_rules.xml`.

The APK is signed with the repository's persistent keystore secrets so updates can install over an existing build. On successful pushes to `main`, the workflow publishes a standalone APK release asset and also retains the Actions artifact and test reports. Pull-request builds do not publish releases.
