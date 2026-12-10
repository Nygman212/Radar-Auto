# RadarHUD (`com.aistudio.radarhud.v8k2m`)

Open-source Android & Android Auto radar detector companion HUD with multi-detector BLE telemetry (Uniden & Valentine One ESP), smart GPS lockouts, Waze IPC, and Bring-Your-Own-Key (BYOK) routing & AI.

## Core Features

* **Multi-Detector BLE (`RadarDetectorAdapter`) & WzSabre v2.3 (`SABRE v1.2` IPC):**
  * Extensible detector adapter supporting **Uniden R4/R4w** (omnidirectional radius lockouts), **R8/R8w**, and **R9/R9w**, plus **Valentine One V1 Gen2** (native BLE) and **V1 Gen1 ESP via V1connection LE**, with a Hardware Selector (**Auto-Detect**, **Uniden**, **Valentine One V1 Gen2**) and screen-off pocket discovery.
  * **V1 Analyzer Modes** (`All Bogeys`, `Logic`, `Advanced Logic`), **K-Verifier** false-alert junk filtering, bidirectional **remote mute**, integer MHz frequency normalization, manufacturer-aware K-band BSM filtering, per-profile **X-Band Alert Threshold** (`2–8`, default `4`), stationary re-lock coalescing, GPS/directional auto-lockouts, speed-based sensitivity automation, 30-second Instant Mute, and hands-free voice commands (`mute`, `unmute`, `lockout` with Ka/Laser safety refusal).
  * Ahead-on-my-road **WzSabre** corridor alerts with persistent distance countdowns, auto-dismissal, and 7-toggle **Waze Alert Filters** (including Car Stopped on Shoulder).
  * Live **Devices** BLE raw hex console (`5 MB` / `3,000`-frame FIFO cap) with one-tap `.txt` export and clear.

* **Android Auto HUD (SYNC 3 & SYNC 4A):**
  * `NavigationTemplate` HUD featuring an always-on Primary Turn Card + theme-aware `NEXT` / `THEN` cascading maneuver pills, Top HUD Text Scaling (`1.0x / 1.15x / 1.30x`), Smart Home/Work startup destination chips, and Favorite **Entrance Pin** coordinate overrides for exact garage or ramp routing.
  * Compact `SESSION` counter bar (`Ka`, `K`, `L`, `X`, `M`, `W`), explicit `MUTED` radar badges, unified barometer-filtered Altimeter + Full-Bleed Telemetry Grid G-Meter (`L / 1 / 2` trip buckets) with 4-way peak pips and directional edge glow.
  * 7-day Satellite-cased breadcrumbs (`20 MB` FIFO cap) with multi-vertex live tail, 21-day TomTom tile caching, Continuous `1 Hz` Full-Trip instrument cluster projection across all vehicles, tiered tunnel dead reckoning with defensive `CarHardware` wheel-speed fallback, and solar + rain-activated headlights.

* **Garage 2.0 & Universal Theme Engine:**
  * Permanent **Garage** and 45-day auto-pruned **Guest** Bluetooth vehicle profiles with pinned live preview and multi-open collapsible editor sections, 10 vehicle bodies, custom HSV/Hex paint & Gloss/Matte/Metallic finishes, racing stripes, weather-automated convertible/sunroof & cargo box, Reactive Effects (`G-Force Brake Lights + CHMSL`, `Alert Perimeter Halo` cross-theme flash gate, `Aero Slipstream Streaks`), and SAF JSON Garage backup/restore.
  * SAF `.zip` **Custom Theme Packs** available in both **Standard** and **Enthusiast** modes with interactive dark-asphalt preview chips (`Night Headlights`, `Test Alert Flash`, `Preview Open`, `Test Theme Audio`) and independent `Theme Car Avatar`, `Theme Audio Cues`, and `Theme Voice Prompts` switches (see [`THEME_SPEC.md`](THEME_SPEC.md)).
  * Enthusiast-exclusive **Pit Wall Motorsport Suite** featuring 5 race classes, 27 liveries, 3 ephemeral preview chips, custom car numbers, and wet-track FIA rain lights.

* **Experience Modes, Performance & Exports:**
  * Siloed **Enthusiast** and **Standard** experience modes with independent setting snapshots and an **About** tab housing a built-in Help Guide.
  * Dual-unit Imperial & Metric GPS benchmarks (`0–60 mph`, `1/4 mi`, `0–X–0` Accel-Brake) with per-vehicle filtering and Global record-owner mini avatars.
  * `25 MB` FIFO telemetry ring buffer (CSV & JSON export), **Saved Trips** (`30`-trip FIFO cap, up to `5` pinned trips, `0.30 mi` / `3 min` / `3 mph` auto-save filter), and 24-hour **GPX 1.1** (`application/gpx+xml`) & **GeoJSON** session exports.

## Bring Your Own Key (BYOK) Setup

RadarHUD runs out of the box with zero API keys using free/open defaults (osmdroid/OSM tiles, OSRM routing, Photon geocoding, Uniden & Valentine One ESP BLE telemetry, and WzSabre IPC) and supports two optional BYOK paths:

1. **In-App Settings (Zero-Key / Prebuilt APK):**
   * Open **Settings → API Keys & Integrations** to enter your own **Google Gemini** (direct REST API) and/or **TomTom** keys (plus up to 3 custom keys). Keys are encrypted on-device via Android Keystore and masked to their last 6 characters.
2. **Self-Compiled Source Builds (`.env`):**
   * Copy `.env.example` to `.env` in the project root and populate `TOMTOM_API_KEY` and/or `GEMINI_API_KEY` before building with Gradle (`./gradlew assembleDebug`). `.env` and local Firebase configs (`app/google-services.json`, `firebase_applet_config.xml`) are git-ignored.

## Permissions & Companion Apps

* **Required Android Permissions:** Precise Location (including Background Location for active drives), Nearby Devices / Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`), Notifications, and Microphone (optional, for hands-free voice commands).
* **Battery Optimization:** Set RadarHUD to **Unrestricted** in Android App Info to prevent background BLE/GPS throttling.
* **Optional Companion:** Install **WzSabre** (`app.sabre.wzsabre`) for live Waze crowd-sourced hazard and police corridor alerts.

## License

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see the [`LICENSE`](LICENSE) file for details.
