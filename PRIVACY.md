# RadarHUD Privacy Policy & Data Safety Disclosure

**Last Updated:** December 2026  
**Package / Application ID:** `com.aistudio.radarhud.v8k2n` (and Google Play Store distribution variant)

RadarHUD is an open-source (GPL-3.0) Android and Android Auto navigation, telemetry, and radar detector companion application. It is engineered around a strict **local-first, zero-telemetry architecture**: RadarHUD operates no developer backend servers, requires no user accounts, includes no analytics or advertising SDKs, and never sells or shares personal data.

---

## 1. On-Device Data Storage

All user preferences, driving logs, and learned navigation data are stored exclusively on your Android device inside the app's private sandbox:

- **Preferences & Vehicle Profiles (`Jetpack DataStore`):** Display themes, audio settings, garage vehicle profiles (including optional per-vehicle EV battery capacity, baseline efficiency, and range-warning thresholds), and alert filter preferences are persisted locally in `radar_hud_settings.preferences_pb`.
- **Encounter History, Lockouts & Road Controls (`Room SQLite`):** Radar encounter history, stationary false-alert auto-mute zones, GPS-loss mute zones, learned stop-sign/traffic-light road controls, and imported/cached traffic camera coordinates are stored in a local Room SQLite database (`radar_alert_database`, schema `v7`). Users can export or import **Curated** backups (manual lockouts, GPS-loss mute zones, user road-control edits, and custom cameras) or **Full** backups (including auto-learned zones and cached OpenStreetMap cameras) via the system file picker while strictly excluding Android Keystore secrets (`ApiKeyVault`), and can inspect or clear local tables at any time in **Settings** (protected by a 1.5-second press-and-hold confirmation).
- **FIFO Rolling Buffers (Bounded Local Disk):**
  - **Downsampled Telemetry Log:** Capped at **25 MB** FIFO in private app storage.
  - **21-Day Offline Map Tile Cache:** Capped with a 21-day TTL in the app cache directory.
  - **Session Exports (`.gpx` / `.geojson`):** Capped at **20 MB** FIFO; shared only when you explicitly trigger an export via the Android system share sheet.
  - **BLE Ring Buffer:** Capped at **5 MB** FIFO in memory/cache.
- **Bring-Your-Own-Key (BYOK) Credentials (`EncryptedSharedPreferences`):** Optional user-supplied TomTom and Google Gemini API keys entered in **Settings → API Keys & Services (BYOK)** are encrypted at rest using Android Keystore AES-256 (`ApiKeyVault`), excluded from all JSON backups and cloud backups, and automatically redacted (`[REDACTED_KEY]`) from exported logs and clipboard snapshots.

---

## 2. Permissions & Google Play `ACCESS_FINE_LOCATION` Foreground Declaration (Jan 27, 2027 Alignment)

RadarHUD requests only the hardware permissions required to deliver real-time turn-by-turn navigation, speed-limit correlation, and Bluetooth Low Energy (BLE) radar detector telemetry:

### Precise Location (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`) & Foreground Location Service (`FOREGROUND_SERVICE_LOCATION`)
- **Purpose:** Used strictly while the app or Android Auto session is active to compute vehicle position, heading, ground speed, turn-by-turn navigation maneuvers, stationary K/X/MRCD false-alert lockouts, GPS-loss mute zones, and 0.5-mile road-control / traffic-camera lookahead corridors.
- **Foreground Execution Only (Jan 27, 2027 Google Play Policy Alignment):** RadarHUD does **not** request `ACCESS_BACKGROUND_LOCATION`. Location updates run exclusively inside a user-visible `connectedDevice` / `location` foreground service (`RadarForegroundService`) with an active system notification while navigating or connected to Android Auto / a radar detector, and terminate immediately when you end the session.
- **No Remote Location Tracking:** Your GPS coordinates are never transmitted to any developer-operated server.

### Bluetooth Low Energy (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`)
- **Purpose:** Used solely to discover and maintain a direct GATT connection with supported radar detectors (Uniden R4 / R4W / R8 / R8W / R9 / R9W and Valentine One Gen2) for real-time frequency, band, signal strength, directional arrow, and connected laser-jammer status telemetry.
- **Location Derivation:** Bluetooth scanning is configured with `neverForLocation` where supported and is never used to infer physical location.

### Android Auto `CarHardware` & On-Device Motion Sensors (`CAR_SPEED`, `CAR_FUEL`, `CAR_MILEAGE`, Accelerometer, Barometer)
- **Purpose:** When projected on Android Auto, optional `CarHardwareManager` speed/odometer/energy properties provide wheel-speed dead-reckoning fallback during tunnels or GPS dropouts, fuel-level awareness, and EV battery/range and arrival-percentage estimation. On phone hardware, local accelerometer and barometer readings power the phone-only G-meter and altimeter gauges. All vehicle and sensor telemetry is processed strictly on-device and never uploaded.

### Microphone (`RECORD_AUDIO` — Optional)
- **Purpose:** Requested only when you explicitly tap the voice destination search or voice report/mute button to transcribe a spoken address or command via Android's system speech recognizer. Audio is never recorded in the background.

---

## 3. External Network Requests (Zero-Key Default & Optional BYOK)

RadarHUD works out of the box with zero API keys using public open-data endpoints, and optionally connects to TomTom or Google Gemini only when you supply your own API key:

1. **Zero-Key Default Providers:**
   - **OpenStreetMap / CARTO (`tile.openstreetmap.org`, `basemaps.cartocdn.com`):** Map tiles along your viewport.
   - **Nominatim (`nominatim.openstreetmap.org`) & OSRM (`router.project-osrm.org`):** Address search, reverse geocoding, and route geometry calculation.
   - **Overpass API (`overpass-api.de`):** Regional speed/red-light camera nodes and traffic-signal/stop-sign road-control geometry near your active viewport.
   - **Open-Meteo (`api.open-meteo.com`) & RainViewer (`api.rainviewer.com`):** Local ambient weather conditions and precipitation radar tiles.
   - **adsb.fi / Airplanes.live:** Public ADS-B transponder telemetry within your active range ring when the optional aircraft layer is enabled.
2. **Optional User-Supplied BYOK Providers (Sent Only When Configured by User):**
   - **TomTom APIs (`api.tomtom.com`):** When you provide a personal TomTom API key, viewport tile requests, routing queries, and live traffic incident bounding boxes are sent directly from your device to TomTom under your key.
   - **Google Gemini REST API (`generativelanguage.googleapis.com`):** When you provide a personal Gemini API key, sanitized route/threat context strings are sent directly to Google's Gemini endpoint to generate brief driving summaries. Your API key and prompts never pass through any intermediate proxy.
3. **Optional Local Companion IPC (`WzSabre`):**
   - If the optional WzSabre plugin is installed on your device, RadarHUD communicates with it strictly via local Android broadcast/OrderedBroadcast IPC on the device. If absent, WzSabre features remain dormant.
4. **Voluntary Honor-System Project Support (`!BuildConfig.IS_PLAY_STORE` Builds Only):**
   - Non-Play Store source/open-source builds (`BuildConfig.IS_PLAY_STORE = false`) display optional honor-system **PayPal** and **Zelle** (`radarhud@gmail.com`) support links inside Setup/About with zero accounts, ads, nag dialogs, or donation tracking; only a local boolean preference (`hasMarkedSupportGiven`) is stored on-device if tapped. Play Store builds (`BuildConfig.IS_PLAY_STORE = true`) omit these links entirely.

---

## 4. Data Deletion & User Control

You have complete, offline control over your data at all times:
- **In-App Controls:** Clear saved API keys, imported camera databases, learned road controls, false-alert lockout zones, or exported session files directly inside **Settings**.
- **Full Removal:** Uninstalling RadarHUD or clearing app storage in Android Settings permanently erases all local databases, cached map tiles, and encrypted keys from your device.
