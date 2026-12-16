# PTOS Android

Native Android host for the existing PTOS application.

The canonical PTOS application remains in [godwinburby/ptos](https://github.com/godwinburby/ptos) and must continue to work independently on Windows, Linux, Termux and as a PWA.

## Principles

- Reuse existing PTOS Python business logic and the Flask/Jinja/HTML/CSS/JavaScript interface wherever practical.
- Do not rewrite working business logic in Kotlin.
- Keep the original `ptos` repository authoritative; Android-specific code belongs here.
- Preserve text-file formats, TOML configuration, schemas and existing file-safety mechanisms.
- Never overwrite, migrate or modify existing user data without explicit approval and a verified backup.
- Bind the local Flask server to loopback only; never expose it to the LAN.
- Prefer user-configurable shared Android storage when permissions and filesystem behaviour allow it; provide app-private storage as a fallback.
- Do not claim Syncthing compatibility until cross-process locking, atomic writes and real-device behaviour have been tested.

## Intended architecture

| Component | Responsibility |
|---|---|
| Kotlin | Android lifecycle, permissions, storage selection, notifications and app shell |
| Chaquopy | Embedded Python runtime |
| Existing PTOS Python modules | Application logic and data operations |
| Flask + Werkzeug | Local HTTP server bound to 127.0.0.1 |
| Android WebView | Displays the existing PTOS web interface |
| Android storage layer | Configures PTOS_HOME and handles import/export |

The intended source relationship is a pinned Git submodule at `vendor/ptos`, pointing to the canonical PTOS repository. Build-time staging will package only the Python modules and web assets needed by Android.

## Milestones

1. Source audit.
2. Minimal Python + Flask + WebView + text-file APK prototype.
3. PTOS integration.
4. Android storage and safe import/export.
5. Synchronization investigation.
6. Physical-device validation.
7. Reproducible GitHub Actions builds and APK distribution.

## Safety

- The original PTOS repository is not modified by work here unless separately approved.
- No production data migration or destructive operation is part of the prototype.
- A successful Gradle build is not sufficient acceptance: test on a physical device.
- Use disposable test data until the prototype passes acceptance tests.

## Prototype scaffold

The initial Kotlin + Chaquopy + Flask + WebView scaffold is now present. Its first test writes only `prototype-test.txt` into a separate `PTOS-Android-Prototype` folder. On Android 11 and later it requests the special all-files-access permission for this isolated prototype test; older Android versions use app-specific external storage. This permission choice is for sideloaded prototype evaluation only and must be reviewed before any Google Play distribution.

The scaffold has not yet been confirmed by a successful Gradle build or a physical-device test. See [PROJECT_PLAN.md](PROJECT_PLAN.md) for detailed scope and acceptance criteria.
