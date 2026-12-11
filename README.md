# RadarHUD (`com.aistudio.radarhud.v8k2m`)

RadarHUD is an open-source (GPL-3.0) Android and Android Auto navigation, radar-detector telemetry, and driver situational-awareness cockpit built with Kotlin and Jetpack Compose.

---

## Key Capabilities

- **Zero-Key Out-of-the-Box Navigation & Telemetry:**
  - **Map Tiles:** OpenStreetMap and CARTO dark/light vector-raster tiles with a 21-day offline disk cache.
  - **Search & Turn-by-Turn Routing:** Nominatim geocoding/reverse-geocoding and OSRM turn-by-turn route geometry with automatic rerouting and instrument cluster navigation metadata.
  - **Weather & Environmental Layers:** Open-Meteo ambient weather, sunrise/sunset headlight state, and RainViewer precipitation radar tiles.
  - **Traffic Cameras & Road Controls:** Direct OpenStreetMap Camera Download (Offline Regional Cache with Weekly Wi-Fi Auto-Refresh) in **Settings → Map, Cameras & Navigation** with selectable `25 / 50 / 100 mi` radius, 1-tap refresh, 1.5-second hold-to-clear protection, and automatic merge with live WzSabre cameras when installed.
- **Optional Bring-Your-Own-Key (BYOK) Upgrades:**
  - Enter personal free-tier API keys directly in **Settings → API Keys & Services** (encrypted on-device via Android Keystore `EncryptedSharedPreferences` in `ApiKeyVault`) or via `.env` at build time:
    - **TomTom API Key (`TOMTOM_API_KEY`):** Unlocks `Satellite` and `Hybrid` map views, TomTom turn-by-turn routing, and live traffic flow/incident overlays with automatic per-endpoint quota cooldown fallback to OSM/OSRM.
    - **Google Gemini API Key (`GEMINI_API_KEY`):** Unlocks AI Copilot threat briefings and natural-language voice report tagging via direct Gemini REST (`generativelanguage.googleapis.com`).
- **Multi-Detector Bluetooth Low Energy (BLE) Telemetry:**
  - Native GATT adapters for **Uniden R4 / R8 / R9** and **Valentine One Gen2** (`V1Gen2Adapter`), plus **Auto-Detect** mode.
  - Live band (`Ka`, `K`, `X`, `Laser`, `MRCD`), GHz frequency readout, signal strength bars, front/side/rear directional arrows, remote mute, and GPS stationary false-alert auto-lockout learning.
- **Optional WzSabre Companion Integration:**
  - Receives local broadcast IPC alerts for police, hazards, accidents, and road closures when the optional WzSabre companion plugin is installed.
  - Dismissed alerts remain pinned on the map in a muted grayed-out style until passed (`> 150 ft`) or expired while suppressing banner and audio repeat.
  - Automatically hides the map `REPORT` button when WzSabre is not installed.
- **Map View Selector & Opt-In 0.5-Mile Road-Control Pins:**
  - Switch between `Street`, `Satellite`, and `Hybrid` map views in **Settings** or via the compact Phone Map pill (capability-gated by active map provider).
  - Opt-in **Traffic Light & Stop Sign Pins** render upcoming road controls within 0.5 miles along your active route or heading cone, with optional passive stop-pattern learning (`>= 3` confirmed passes) and a 1.5-second press-and-hold database reset.
- **Cockpit Themes & Custom `.zip` Theme Packs:**
  - Includes five built-in cockpit themes (**Default**, **Retro**, **Outrun**, **Pit Wall**, and **Clean EV**) plus offline `.zip` theme pack import/management. See [`THEME_SPEC.md`](THEME_SPEC.md) for the complete asset and JSON specification.

---

## Two-Flavor Gradle Build (`enthusiast` & `playStore`)

RadarHUD compiles from a single unified `src/main/` source tree across two product flavors in the `distribution` dimension:

1. **`enthusiast` (Default Flavor — GitHub / XDA / Google AI Studio):**
   - `BuildConfig.IS_PLAY_STORE = false`
   - Full custom edge-to-edge Android Auto HUD overlay renderer alongside an optional Play-Compliant Android Auto layout preview toggle.
   - Build tasks: `./gradlew :app:assembleEnthusiastDebug` or `./gradlew :app:testEnthusiastDebugUnitTest`
2. **`playStore` (Google Play Store Distribution Flavor):**
   - `BuildConfig.IS_PLAY_STORE = true`
   - Locks Android Auto to the Google Play-compliant `NavigationTemplate` layout (`playCompliantAaLayoutEnabled = true`) and strips internal replay/injection test harnesses.
   - Supports an optional custom application ID override via `-PplayStoreApplicationId=com.yourorg.radarhud` or the `PLAY_STORE_APPLICATION_ID` environment variable without altering `defaultConfig`.
   - Build tasks: `./gradlew :app:assemblePlayStoreDebug` or `./gradlew :app:testPlayStoreDebugUnitTest`

---

## Quick Start & Local Build

1. Clone the repository. No API keys or `google-services.json` file are required to build or run:
   ```bash
   cp .env.example .env
   ./gradlew :app:assembleEnthusiastDebug
   ```
2. *(Optional)* Add your personal `TOMTOM_API_KEY` or `GEMINI_API_KEY` to `.env`, or enter them at runtime inside **Settings → API Keys & Services**.
3. *(Optional)* See [`app/google-services.json.example`](app/google-services.json.example) if configuring an optional private Firebase project; the build ignores missing `google-services.json` automatically.

---

## Privacy & License

- **Privacy Policy & Data Safety:** See [`PRIVACY.md`](PRIVACY.md) for details on local-only Room/DataStore/EncryptedSharedPreferences storage, bounded FIFO logs (25 MB telemetry / 20 MB exports / 5 MB BLE ring buffer), and Google Play `ACCESS_FINE_LOCATION` foreground service compliance.
- **License:** Released under the [GNU General Public License v3.0 (GPL-3.0)](LICENSE).
