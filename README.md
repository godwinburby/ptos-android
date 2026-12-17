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
| Android storage | Supplies PTOS_HOME for the selected workspace |

The original repository is included as a pinned Git submodule. The Android build stages the required source and assets from that revision; it does not modify the original repository.

## Build and test

The normal CI workflow builds a debug APK for internal development and device testing. Debug APKs are not the recommended family/friend distribution package.

A separate, manually triggered workflow builds a signed release APK from `main`, using the same persistent signing identity as the debug build. It publishes a versioned GitHub prerelease with:
- A clearly named APK, such as `PTOS-Android-v0.4.4.apk`.
- A SHA-256 checksum file.
- Release notes describing Android requirements and beta status.

The release workflow does not run automatically on every push. A new version should be published only after the release candidate has passed the agreed physical-device checks. Do not reuse an existing version tag; increment `versionCode` and `versionName` before publishing a later build.

## Installing for trusted testers

- Requires Android 11 (API 30) or newer.
- Download the APK from the versioned GitHub Release page and install it as a sideloaded app.
- Android may ask the recipient to allow installation from the browser or file manager used to open the APK.
- The app requests broad shared-storage access for its current workspace functionality. Recipients should grant it only if they understand and are comfortable with that access.
- Each tester should configure and use their own PTOS workspace. Do not send your personal workspace or backups to testers, and do not point multiple unrelated devices at the same live data folder.
- Keep an independent backup of important PTOS data before testing.

This is a trusted-tester beta, not a Play Store-ready distribution. Google Play distribution would require a separate review of storage permissions, privacy disclosures, policy compliance and release packaging.

## Safety and limitations

- The original PTOS repository is not modified by this work.
- No production data migration is part of this milestone.
- Do not copy live PTOS data into a test workspace.
- The prototype currently requests Android all-files access to validate shared-storage behaviour. This is for sideloaded testing only; revisit before any Play Store distribution.
- Native PTOS todo notifications are integrated for time-specific lead reminders and due-today/due-time alerts. Android schedules alarms from a read-only JSON adapter that uses PTOS’s own todo parser and configuration. WorkManager refreshes schedules periodically and after reboot; exact-alarm access and notification permission are user-controlled. Android may still delay alarms if exact-alarm access is declined or the device force-stops the app. Changes made outside PTOS Android are discovered on the next background reconciliation (normally within 15 minutes).
- A successful APK build does not establish physical-device acceptance.

## Android device-local UI preferences

The Android wrapper preserves only the PTOS theme and display-size choices across WebView storage loss:

- Theme: `ptos-theme` (`dark` or `light`; Auto is represented by no key).
- Display size: `ptos.uiScale` (`1.15`, `1.3`, or `1.5`; 100% is represented by no native mirror).

The native mirror is stored in the existing `ptos_android_settings` SharedPreferences file, under private keys `ui_theme_mirror` and `ui_scale_mirror`. Changes made through PTOS Settings are mirrored immediately through a small, validated JavaScript bridge. Lifecycle read-back on pause/stop provides an additional capture path. The bridge does not persist transient sidebar, todo, routine, widget, or Pomodoro state.

Before the PTOS page loads, the WebView opens a blank same-origin bootstrap document at `http://127.0.0.1:8765/`. It seeds a mirrored value only when that localStorage key is absent, then navigates to PTOS. This puts restoration ahead of the existing pre-paint theme and scale scripts. Existing non-empty WebView values always win over an older native mirror.

## Android app backup

Android Auto Backup is limited to the `ptos_android_settings.xml` SharedPreferences file. This retains non-secret app settings such as the selected workspace path and device-local UI preferences. WebView databases (including saved HTTP-auth credentials), WebView storage/cache, app files and old private workspace copies are not included. Android 11 uses `backup_rules.xml`; Android 12 and later use `data_extraction_rules.xml`.

Backup is a secondary recovery path, not a guarantee. Restoration depends on Android backup being enabled and available, the same signing identity, and a supported Google/device-transfer backup flow. The live PTOS workspace is not included in Android Auto Backup; maintain a separate PTOS backup.

## Android WebView integration

- JavaScript alerts, confirmations and prompts are handled by native dialogs.
- The Android Back button navigates WebView history before leaving the app.
- The WebView resizes for the on-screen keyboard and applies status/navigation/IME insets.
- HTML file inputs use Android's document picker. HTTP downloads attach PTOS authentication only to the local PTOS server; Blob-based exports are saved through MediaStore to Downloads.
- The Android minimum supported version is Android 11 (API 30).

The APK is signed with the repository's persistent keystore secrets so updates can install over an existing build. Pull-request and main-branch CI builds remain debug builds; the separate manual release workflow publishes versioned, signed beta APKs.
