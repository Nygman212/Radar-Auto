# RadarHUD (v63.9.9.5)

Android companion and Android Auto radar/navigation HUD built with Kotlin, Jetpack Compose, and the Jetpack Car App Library. Built around a **Bring Your Own Key (BYOK)** architecture with zero hardcoded credentials or personal vehicle identifiers.

## Architecture

- **Jetpack Compose Phone Companion:** Adaptive Material 3 interface across `Cockpit`, `Map`, `Heatmap`, `Co-Pilot`, `Perf`, `Garage`, `Devices`, `Settings`, and `About`, with siloed `Enthusiast` and `Standard` experience modes.
- **RadarForegroundService (`com.example.service.RadarForegroundService`):** Continuous foreground telemetry engine coordinating GPS/IMU sensor fusion, barometer-filtered elevation, multi-detector BLE streaming, WzSabre IPC, directional and omnidirectional auto-lockouts, and ring-buffered logging.
- **Android Auto Surface (`NavigationTemplate` HUD):** Driver-focused heads-up display for Ford SYNC 3, SYNC 4A, and standard Android Auto head units with dynamic `visibleArea` safe corners, live turn guidance, radar threat banners, telemetry pod, and 1 Hz instrument cluster projection.
- **Room + DataStore + Encrypted Vault Persistence:** Room SQLite database for radar encounter heatmaps and lockout rules, DataStore Preferences for vehicle profiles, experience snapshots, and theme selections, and an Android Keystore-encrypted API Key Vault (`vault/api_keys.enc`, excluded from cloud backup).

## Core Features

### Multi-Detector BLE (`RadarDetectorAdapter`) & WzSabre v2.3 (`SABRE v1.2` IPC)
- **Unified Adapter Contract:** Supports Uniden **R4/R4w** (omnidirectional radius lockouts), **R8/R8w**, and **R9/R9w** (directional arrow lockouts) over BLE GATT with reliable `2C86686A` command writes, post-handshake TX queueing, telemetry heartbeats, and `0&0&0&0` alert-clear parsing.
- **Signal Hygiene & Filtering:** Screen-off pocket BLE discovery, integer MHz frequency normalization (including sub-24 GHz K-band such as `K 23.936 GHz`), per-profile **X-Band Alert Threshold** slider (`2–8` bars, default `4`), manufacturer-aware K-band BSM filtering (with 24.125 / 24.150 GHz police safeguards), GPS/directional auto-lockouts, and speed-based sensitivity modes.
- **Alert Controls, Waze Filters & Voice:** Floating 30-second Instant Mute, hands-free voice commands (`mute`, `unmute`, and `lockout` for K/X/MRCD with Ka/Laser safety refusal), and ahead-on-my-road WzSabre alerts filtered upstream by 7 **Waze Alert Filters** available in both **Standard** and **Enthusiast** modes (with **Stopped Car on Shoulder** defaulting to OFF).
- **Devices BLE Hex Console:** Live raw BLE hex packet inspection in `Devices` backed by disk-persisted rolling logs (`5 MB` / 3,000-frame FIFO cap) with `.txt` export and clear actions.

### Android Auto HUD & Cockpit
- **Guidance & Turn Stack:** Always-on Primary Turn Card paired with Light/Dark theme-aware `NEXT`/`THEN` cascading pills, Top HUD Text Scaling (`1.0x / 1.15x / 1.30x`), Smart Home/Work Startup Destination Chips, Favorite **Entrance Pin** coordinate overrides, and live-GPS reroute protection (`< 3 mph` stationary automatic reroute lockout and heading guards).
- **Threat & Session Telemetry:** Compact `SESSION` counter badges (`Ka`, `K`, `L`, `X`, `M`, `W`), explicit `MUTED` reason badges (`LOCKOUT`, `<= LIM`, `LOW SPD`, `GPS LOSS`), clean multi-bogey radar cards, and a unified Altimeter + Full-Bleed Telemetry Grid G-Meter pod.
- **Mapping, Cluster & Saved Trips:** 7-day Satellite-cased breadcrumbs with dimmed passed-route trail, 21-day TomTom tile caching, Continuous 1 Hz Full-Trip instrument cluster projection, and **Saved Trips** supporting a **30-trip FIFO cap** with up to **5 pinned trips** protected from eviction and a **`0.30 mi` / `3 min` / `3 mph`** auto-save filter.

### Garage, Paint Catalog, Custom Themes & Pit Wall
- **Standardized Editor Order & Profiles:** Permanent `Garage` and 45-day auto-pruned `Guest` Bluetooth vehicle profiles with a pinned live preview, SAF JSON backup/restore, and standardized section order: **Vehicle Model** → **Color & Finish** (neutral generic paint names on generic models, preserving Ford, BMW E93, and Lucid Air factory palettes) → **Stripes** (including **Motorcycle**) → **Roof, Trim & Cabin**, **Reactive Effects**, and **Map Scale & Storage**.
- **Universal Theme Engine (`.zip`) & Pit Wall Preview:** Import shareable SAF `.zip` Custom Theme Packs in both **Standard** and **Enthusiast** modes with shared-bounds 256×256 sprite normalization (see [`THEME_SPEC.md`](THEME_SPEC.md); `schemaVersion: 1`), or activate the Enthusiast **Pit Wall Motorsport Suite** featuring 3 ephemeral preview chips (**Daytime DRL / Night Headlights**, **Preview Wet Track**, **Test Alert Flash**) that reset cleanly on exit.

### AI Co-Pilot, Performance & Exports
- **AI Co-Pilot (Direct Gemini REST):** Live drive threat briefs, interactive radar Q&A with active multi-bogey mute-reason context, encounter tagging, and voice briefings powered directly by the Gemini REST API (`x-goog-api-key`) using your configured key.
- **Experience Modes & Performance:** Siloed `Enthusiast` and `Standard` modes with independent preference snapshots, plus Dual-Unit GPS benchmarks (`0–30`, `0–60`, `0–100 mph`, `0–X–0`, `1/8 mi`, `1/4 mi`, and Metric equivalents) and 2-second hold-to-reset.
- **FIFO Storage & Exports:** 25 MB FIFO telemetry buffer with CSV/JSON export, 20 MB FIFO breadcrumb storage, and 24-hour GPX 1.1 (`application/gpx+xml`) and GeoJSON trip exports with monotonic timestamp ordering and current-road encounter attribution.

## BYOK Setup & Permissions

RadarHUD supports **two BYOK paths**—both using your own keys with zero external account setup required:

1. **In-App Key Vault (Zero-Key APK Builds — Recommended for Most Users):**
   - Install or launch RadarHUD without any compile-time keys, then open **Settings → API Keys & Integrations** (or tap the setup button in **Co-Pilot**).
   - Enter your **Google Gemini API Key** (`aistudio.google.com`) and/or **TomTom API Key** (`developer.tomtom.com`), plus up to **3 hidden custom integration keys**.
   - Keys are encrypted on-device with **Android Keystore AES-GCM**, masked to the **last 6 characters** in the UI and redaction filter, excluded from cloud backup, and validated in-place without discarding cached map tiles.
2. **Compile-Time `.env` Keys (Optional for Self-Compiled Source Builds):**
   ```properties
   TOMTOM_API_KEY=your_tomtom_api_key_here
   GEMINI_API_KEY=your_gemini_api_key_here
   ```
   Injected into `BuildConfig` at build time for maps, Orbis traffic, search, routing, and Co-Pilot. Any in-app key saved in **Settings → API Keys & Integrations** takes priority over `.env` and can be cleared back to the `.env` fallback at any time.
3. **Permissions & System Settings:**
   - Grant **Fine Location**, **Bluetooth Scan/Connect**, **Notifications**, and **Microphone** (for voice commands).
   - Set **Android Settings > Apps > Battery > Unrestricted** for RadarHUD (and optional **WzSabre**, `app.sabre.wzsabre`) so background telemetry and IPC stay reliable.
