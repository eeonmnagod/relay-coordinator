# DISCOM Relay Coordinator — Android App (Offline-First + OTA Sync)

Native Android (Kotlin + Jetpack Compose + Material 3 + SQLite) port of [`relay_app.py`](../relay_app.py) (`v1.3.0`, `applicationId = "com.relay_coordination"`) built for **100% offline substation field use** with **Play-Store-compliant Over-The-Air (OTA) rule & calculation engine updates**.

## How Zero-App-Update OTA Works

Whenever [`relay_app.py`](../relay_app.py) or [`ota/relay_engine.js`](../ota/relay_engine.js) changes on `main`:

1. **GitHub Actions Auto-Sync** ([`.github/workflows/ota-sync.yml`](../.github/workflows/ota-sync.yml)) runs [`scripts/sync_ota_from_python.py`](../scripts/sync_ota_from_python.py) to AST-extract constants, curves, MPPTCL defaults, hierarchy tiers/keywords, margins, and Google Sheet URLs into [`ota/relay_config.json`](../ota/relay_config.json), validates parity in Node.js ([`scripts/test_ota_parity.mjs`](../scripts/test_ota_parity.mjs)), bumps `bundleVersion` with SHA-256 checksums in [`ota/manifest.json`](../ota/manifest.json), and commits back to `main`.
2. **Offline-First App Startup**: The Android app seeds from `assets/ota/` inside the APK (so it works offline from day 1), and checks `manifest.json` silently in the background when online (or manually in **Data → Check OTA**).
3. **Verified & Cached Locally**: Downloaded `relay_config.json` and `relay_engine.js` are SHA-256 verified, smoke-tested inside a network-isolated offline `WebView` (`OtaJsEvaluator`), atomically cached in `filesDir/ota/`, and applied immediately to all audits, High-Set analytics, and TCC plots — **no APK reinstall or Play Store update required**.
4. **Native CI Builds** ([`.github/workflows/android-ci.yml`](../.github/workflows/android-ci.yml)): Runs JVM unit tests on every change under `android/` or `ota/`, and builds signed release APK/AAB artifacts when GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) are configured.

## Key Features (Synced with `relay_app.py`)

- **MPPTCL 132/33 kV Parent Substation Defaults & Cross-Substation Linking** (`400/1A`, `OC 300A`, `EF 80A`, `1.3s`, `TMS 0.1000`, `SOURCE` status).
- **Simultaneous OC & EF Hierarchical Audit** (`Audit` tab) with 5 KPI cards (`Total Audited`, `OC HS FAIL`, `OC TMS FAIL`, `100ms EF HS FAIL`, `EF TMS FAIL`), `Parent Relay` support, and EF High-Set capped by OC High-Set limit.
- **Interactive Log-Log TCC Plot** (`TCC Plot` tab, default `33 kV`, dashed MPPTCL curve, purple dotted NGR Max EF lines, red dashed Recommended HS line, drag/tap crosshair).
- **Margin Analytics & Hard Ceiling Solver** (`Analytics` tab) supporting comparison against MPPTCL Default with 1+ relays.
- **Offline SQLite v3 Storage & CSV Import/Export** (`Data` tab) supporting saved DISCOM CSVs, raw `Form Responses 1` CSVs (`O→0` cleanup), and optional public Google Sheets tab CSV fetch.

## Build & Test Locally

```bash
cd android
./gradlew testDebugUnitTest   # Runs JVM math, OTA config, & parsing tests
./gradlew assembleRelease     # Compact R8-shrunk APK
./gradlew bundleRelease       # Play Store signed AAB (package: com.relay_coordination)
```

Signing credentials are loaded from `keystore.properties` (pointing to `upload-keystore.jks`); both are excluded via `.gitignore` and never committed to git.
