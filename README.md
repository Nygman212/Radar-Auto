# RadarHUD (v33)

Android companion & Android Auto radar/navigation HUD built with Kotlin, Jetpack Compose, and the Jetpack Car App Library. Designed on a **Bring Your Own Key (BYOK)** model with zero hardcoded credentials or personal device identifiers.

## Architecture

- **Phone Companion UI (`com.example.phone`, `MainActivity`)**: Adaptive Material 3 Compose layout supporting compact handheld navigation and expanded tablet/foldable multi-pane views across Cockpit, Map, Heatmap, Performance, Garage, Devices, Settings, AI Co-Pilot, and Diagnostics.
- **Foreground Telemetry Service (`com.example.service.RadarForegroundService`)**: Runs continuous GPS/IMU sensor fusion, Uniden R8 BLE GATT streaming, WZSabre IPC polling, auto-lockout evaluation, trip recording, and downsampled telemetry logging.
- **Android Auto Surface (`com.example.auto.RadarCarAppService`, `RadarNavScreen`)**: Car App Library `NavigationTemplate` surface with live map rendering, threat banners, speedometer/radar gauge, single-slot telemetry gauge, and instrument cluster projection.
- **Local & Cloud Storage (`com.example.db`, `com.example.state`)**: Room SQLite database for alert encounters and telemetry history, DataStore Preferences for settings, vehicle profiles, and saved favorites.

## BYOK Setup (TomTom & Firebase)

1. **TomTom API Key (Required for TomTom Maps, Orbis Traffic, Routing, Matrix ETAs & Search)**:
   - Copy `.env.example` to `.env` (or configure `TOMTOM_API_KEY` in AI Studio Secrets).
   - Set:
     ```properties
     TOMTOM_API_KEY=your_tomtom_api_key_here
     ```
   - Exposed cleanly via `BuildConfig.TOMTOM_API_KEY` through the Secrets Gradle Plugin (`MapsConfig.kt`).

2. **Firebase AI Logic & App Check (Optional AI Co-Pilot & R8 Threat Triage)**:
   - Provide your own `app/google-services.json` from the Firebase Console for package `com.aistudio.radarhud.v8k2m`.
   - Firebase AI Logic (`Firebase.ai`) uses App Check (`AppCheckInit.kt`) with no embedded Gemini API keys in source code.

## Core Capabilities

- **Uniden R8 / R8w BLE + WZSabre v2.3 (`SABRE v1.2` IPC)**:
  - Dual-protocol Uniden R8w CSV (`6EB675AB` / `15005991`) and legacy binary (`B612` / `B611`) BLE parser with frequency-accurate K-band BSM filtering, GPS auto-lockouts, speed-based R8 mode automation, and 30-second Floating Instant Mute.
  - Real-time `SABRE v1.2` broadcast IPC integration with WZSabre v2.3 for ahead-on-my-road corridor filtering of police, hazard, and camera alerts, backed by a live TX/RX IPC trace and raw BLE hex inspector in Diagnostics.
- **Garage & Bluetooth Vehicle Profiles**:
  - Permanent **Garage** profiles and 45-day auto-pruned **Guest** profiles keyed by whitelisted car Bluetooth HFP MAC addresses or Android Auto `CarInfo`, with wearable filtering, custom vehicle avatars, map icon scaling, and > 5 mph passenger edit protection.
- **Performance Telemetry (Dual-Unit Benchmarks)**:
  - Simultaneous **Imperial** (`0–30`, `0–60`, `0–100 mph`, `1/8`, `1/4 mi`) and rounded **Metric** (`0–50`, `0–100`, `0–160 km/h`, `200`, `400`, `500 m`) recording on the exact same run, with per-vehicle filtering (`Global`, `Garage`, `Guest`, `Unassigned`) and scoped metric resets.
- **Phase 5 Single-Slot HUD Gauges & 25 MB FIFO Telemetry Export**:
  - Configurable single-slot speedometer companion gauge (**Altimeter only**, **G-force only**, **Both** tap-to-swap, or **None**) with `L / 1 / 2` trip buckets, parked zero-calibration, and fading comet trail.
  - 2-second downsampled G-force & altimeter ring buffer capped at **25 MB FIFO**, with Play-compliant Share Sheet and Storage Access Framework (SAF) export in CSV/JSON alongside 24-hour GPX 1.1 and GeoJSON session exports.
- **Android Auto SYNC 3 & SYNC 4A Support**:
  - Per-vehicle instrument cluster routing (`ClusterNavigationController`) supporting **SYNC 4A** (Smart Hybrid Gated TBT with configurable highway/surface thresholds) and **SYNC 3** (Continuous 1 Hz Full-Trip projection), plus vehicle headlight solar/auto-dark integration.
