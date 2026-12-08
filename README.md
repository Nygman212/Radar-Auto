# RadarHUD (v61.9.9.3)

Android companion and Android Auto radar/navigation HUD built with Kotlin, Jetpack Compose, and the Jetpack Car App Library. Built around a **Bring Your Own Key (BYOK)** model with zero hardcoded credentials or personal vehicle identifiers.

## Architecture

- **Jetpack Compose Phone Companion:** Adaptive Material 3 interface across `Cockpit`, `Map`, `Heatmap`, `Co-Pilot`, `Perf`, `Garage`, `Devices`, `Settings`, and `About`, with siloed `Enthusiast` and `Standard` experience modes.
- **RadarForegroundService (`com.example.service.RadarForegroundService`):** Continuous foreground telemetry engine coordinating GPS/IMU sensor fusion, barometer-filtered elevation, multi-detector BLE streaming, WzSabre IPC, directional and omnidirectional auto-lockouts, and ring-buffered logging.
- **Android Auto Surface (`NavigationTemplate` HUD):** Driver-focused heads-up display for Ford SYNC 3, SYNC 4A, and standard Android Auto head units with live turn guidance, radar threat banners, full-bleed telemetry pod, and 1 Hz instrument cluster projection.
- **Room + DataStore Persistence:** Room SQLite database for radar encounter heatmaps and lockout rules, paired with DataStore Preferences for vehicle profiles, experience snapshots, and theme selections.

## Core Features

### Multi-Detector BLE (`RadarDetectorAdapter`) & WzSabre v2.3 (`SABRE v1.2` IPC)
- **Unified Adapter Contract:** Supports Uniden **R4/R4w** (omnidirectional radius lockouts), **R8/R8w**, and **R9/R9w** (directional arrow lockouts) over BLE GATT with an extensible `RadarDetectorAdapter` interface.
- **Signal Hygiene & Discovery:** Screen-off pocket BLE discovery, integer MHz frequency normalization, manufacturer-aware K-band BSM filtering (with 24.125 / 24.150 GHz police safeguards), stationary re-lock coalescing, GPS/directional auto-lockouts, and speed-based sensitivity modes.
- **Alert Controls & Voice:** Floating 30-second Instant Mute, hands-free voice commands (`mute`, `unmute`, and `lockout` for K/X/MRCD with Ka/Laser lockout safety refusal), and ahead-on-my-road WzSabre corridor alerts (`SABRE v1.2` IPC) with auto-dismissal.
- **Devices BLE Hex Console:** Live raw BLE hex packet inspection in `Devices` backed by a 5 MB / 3,000-frame FIFO cap with `.txt` export and clear actions.

### Android Auto HUD (SYNC 3 & SYNC 4A)
- **Guidance & Turn Stack:** Always-on Primary Turn Card paired with Light/Dark theme-aware `NEXT`/`THEN` cascading pills, Top HUD Text Scaling (`1.0x / 1.15x / 1.30x`), Smart Home/Work Startup Destination Chips, and Favorite **Entrance Pin** coordinate overrides for exact garage or ramp routing.
- **Threat & Session Telemetry:** `SESSION` counter bar (`Ka`, `K`, `LSR`, `X`, `MRCD`, `W`), explicit `MUTED` radar badges, and a clean unified telemetry pod combining a barometer-filtered Altimeter with a Full-Bleed Telemetry Grid G-Meter featuring 4-way peak pips and directional edge glow.
- **Mapping, Cluster & Headlights:** 7-day Satellite-cased breadcrumbs with multi-vertex live tail, 21-day TomTom tile caching, Continuous 1 Hz Full-Trip instrument cluster projection, reroute timeout and anti-detour guardrails, in-garage `CarHardware` wheel-speed dead-zone fallback, and solar + rain-activated headlights.

### Garage 2.0 & Universal Theme Engine
- **Garage & Guest Profiles:** Permanent `Garage` and 45-day auto-pruned `Guest` Bluetooth vehicle profiles with a pinned live car preview and multi-open collapsible editor sections (`Color & Finish`, `Stripes`, `Vehicle Model`, `Roof/Trim`, `Reactive Effects`, `Map Scale & Storage`), plus SAF JSON Garage backup/restore.
- **Vehicle Customization & Reactive Effects:** 10 vehicle bodies, custom HSV/Hex paint with Gloss/Matte/Metallic finishes, panel-clipped racing stripes, weather-automated convertible/sunroof & cargo box, and Reactive Effects (`G-Force Brake Lights + CHMSL`, `Alert Perimeter Halo` acting as a cross-theme flash gate, and `Aero Slipstream Streaks`).
- **Universal Theme Engine (`.zip`) & Pit Wall:** Import shareable SAF `.zip` Custom Theme Packs in both **Standard** and **Enthusiast** modes (see [`THEME_SPEC.md`](THEME_SPEC.md); `schemaVersion: 1`), alongside the Enthusiast-exclusive **Pit Wall Motorsport Suite** (5 race classes, 27 grid liveries, custom race numbers, and wet-track FIA rain light).

### Experience Modes, Performance & Exports
- **Experience Modes:** Siloed `Enthusiast` and `Standard` modes preserving independent preference snapshots.
- **Performance Benchmarks:** Dual-unit Imperial & Metric capture (`0–30`, `0–60`, `0–100 mph`, `0–X–0` Accel-Brake, `1/8 mi`, `1/4 mi`, and Metric equivalents) with Global record-owner mini avatars and 2-second hold-to-reset.
- **FIFO Storage & Exports:** 25 MB FIFO telemetry buffer with CSV/JSON export, 20 MB FIFO breadcrumb/export storage with on-demand clear, and 24-hour GPX 1.1 (`application/gpx+xml`) and GeoJSON trip exports.

## BYOK Setup & Permissions

1. **TomTom API Key (`.env` / AI Studio Secrets):**
   ```properties
   TOMTOM_API_KEY=your_tomtom_api_key_here
   ```
   Injected into `BuildConfig.TOMTOM_API_KEY` via the Secrets Gradle Plugin for maps, Orbis traffic, search, speed limits, and routing.
2. **Firebase / Gemini Credentials (`app/google-services.json`):**
   Place your own `app/google-services.json` in `app/` to enable Firebase AI Logic (`Firebase.ai`) Co-Pilot briefings, Q&A, and encounter tagging with App Check.
3. **Permissions & System Settings:**
   - Grant **Fine Location**, **Bluetooth Scan/Connect**, **Notifications**, and **Microphone** (for voice commands).
   - Set **Android Settings > Apps > Battery > Unrestricted** for RadarHUD (and optional **WzSabre**, `app.sabre.wzsabre`) so background telemetry and IPC stay reliable.
