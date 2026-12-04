# RadarHUD (v53.0)

Android companion and Android Auto radar/navigation HUD built with Kotlin, Jetpack Compose, and the Jetpack Car App Library. Built around a **Bring Your Own Key (BYOK)** model with zero hardcoded credentials or personal vehicle identifiers.

## Architecture

- **Jetpack Compose Phone Companion**: Adaptive Material 3 companion interface offering `Enthusiast` and `Standard` siloed experience modes tailored to driver preference, featuring an `About` tab with an integrated user Help Guide.
- **RadarForegroundService (`com.example.service.RadarForegroundService`)**: Continuous background telemetry service executing GPS/IMU sensor fusion, multi-detector BLE streaming, WzSabre IPC messaging, directional and omni auto-lockout evaluation, and high-frequency sensor buffer management.
- **Android Auto Surface (`NavigationTemplate` HUD)**: Jetpack Car App Library `NavigationTemplate` integration providing a driver-focused heads-up display, live turn-by-turn guidance, threat radar gauge banners, single-slot telemetry monitoring, and instrument cluster projection.
- **Room + DataStore Persistence**: Room SQLite database handling alert encounter histories, lockout records, and telemetry logs, alongside DataStore Preferences for vehicle profiles, garage settings, and user preferences.

## BYOK Setup

RadarHUD operates entirely with user-supplied credentials:

1. **TomTom API Key (`.env`)**:
   - Provide your own TomTom Maps API key for mapping, Orbis traffic feeds, search, and routing services.
   - Configure in `.env` (or via AI Studio Secrets):
     ```properties
     TOMTOM_API_KEY=your_tomtom_api_key_here
     ```
   - Injected safely via the Secrets Gradle Plugin into `BuildConfig.TOMTOM_API_KEY`.

2. **Local Firebase Credentials (`app/google-services.json`)**:
   - Place your personal `app/google-services.json` in the `app/` module for Firebase AI Logic (`Firebase.ai`) threat analysis and App Check integrity verification.
   - No cloud API keys or private secrets are bundled into the codebase or source repository.

## Core Features

- **Multi-Detector `RadarDetectorAdapter`**:
  - Unified adapter supporting Uniden R4/R4w, R8/R8w, and R9/R9w radar detectors over BLE.
  - Specialized Uniden R4/R4w omnidirectional radius lockouts, paired with directional arrow lockouts for R8/R9 series.
  - Frequency integer MHz normalization across all hardware variants.
  - Manufacturer-grade K-band Blind Spot Monitoring (BSM) filtering and 30-second floating Instant Mute control.
- **WzSabre v2.3 Integration (`SABRE v1.2` IPC)**:
  - Real-time ahead-on-my-road corridor filtering for law enforcement, traffic hazards, and speed enforcement cameras via `SABRE v1.2` broadcast IPC.
- **Garage & 45-Day Guest Bluetooth Vehicle Profiles**:
  - Auto-switching vehicle profiles keyed to whitelisted in-car Bluetooth HFP MAC addresses or Android Auto connection metadata.
  - Permanent Garage vehicles alongside automatically pruned 45-day Guest profiles.
  - Customizable top-down vehicle avatars with proportional map scaling and passenger safety edit restrictions.
- **Dual-Unit Imperial/Metric Performance Benchmarks**:
  - Simultaneous dual-unit capture recording Imperial (`0–30`, `0–60`, `0–100 mph`, `1/8 mi`, `1/4 mi`) and Metric (`0–50`, `0–100`, `0–160 km/h`, `200 m`, `400 m`, `500 m`) acceleration intervals within a single benchmark pass.
  - Performance filtering by vehicle profile and session.
- **Single-Slot G-Force & Altimeter Gauges**:
  - Configurable companion HUD gauge featuring single-slot Altimeter and G-force readouts with `L / 1 / 2` trip bucket tracking, parked zero-level calibration, and peak-hold indicators.
  - Ring-buffered 25 MB FIFO telemetry export supporting CSV and JSON formats via the Android Share Sheet and Storage Access Framework (SAF).
  - High-resolution 24-hour GPX and GeoJSON trip session exports.
- **Android Auto SYNC 3 & SYNC 4A Cluster Projection**:
  - Continuous Full-Trip cluster projection optimized for Ford SYNC 3 (1 Hz full-trip updates) and SYNC 4A displays.
  - Multi-tiered dead reckoning for tunnels, covered bridges, and parking garages.
  - Automated EV battery preheat handoff triggering route-aware battery conditioning upon approaching high-speed charging waypoints.
