# RadarHUD Complete User Manual

**Application:** RadarHUD (`com.aistudio.radarhud.v8k2m`)  
**Version:** 113.11.21.3 • **Platforms:** Android (API 26+) & Android Auto  
**License:** GNU General Public License v3.0 (GPL-3.0)

---

## Table of Contents

1. [Overview & Architecture](#1-overview--architecture)
   - [1.1 What Is RadarHUD?](#11-what-is-radarhud)
   - [1.2 Zero-Key Default vs. Optional BYOK API Keys](#12-zero-key-default-vs-optional-byok-api-keys)
   - [1.3 Build Editions: Enthusiast vs. Play Store](#13-build-editions-enthusiast-vs-play-store)
   - [1.4 Local-First Privacy Architecture](#14-local-first-privacy-architecture)
2. [Getting Started & Initial Setup](#2-getting-started--initial-setup)
   - [2.1 Required Permissions](#21-required-permissions)
   - [2.2 First-Install Setup Wizard](#22-first-install-setup-wizard)
   - [2.3 Driver Modes: Standard vs. Enthusiast](#23-driver-modes-standard-vs-enthusiast)
   - [2.4 Motion Safety & Passenger Override](#24-motion-safety--passenger-override)
3. [Android Auto App Guide](#3-android-auto-app-guide)
   - [3.1 Connecting to Android Auto](#31-connecting-to-android-auto)
   - [3.2 Two Android Auto Layout Modes](#32-two-android-auto-layout-modes)
   - [3.3 Custom Edge-to-Edge HUD Anatomy & Touch Map](#33-custom-edge-to-edge-hud-anatomy--touch-map)
   - [3.4 Play-Compliant NavigationTemplate Layout](#34-play-compliant-navigationtemplate-layout)
   - [3.5 Navigation Lifecycle on Android Auto](#35-navigation-lifecycle-on-android-auto)
   - [3.6 3-Tier Adaptive Telemetry Pod](#36-3-tier-adaptive-telemetry-pod)
   - [3.7 Reporting Incidents via WzSabre](#37-reporting-incidents-via-wzsabre)
   - [3.8 EV Charging & Battery Preconditioning Handoff](#38-ev-charging--battery-preconditioning-handoff)
   - [3.9 Android Auto Sub-Screens Reference](#39-android-auto-sub-screens-reference)
   - [3.10 Instrument Cluster Turn-by-Turn Support](#310-instrument-cluster-turn-by-turn-support)
4. [Phone Companion App Guide](#4-phone-companion-app-guide)
   - [4.1 Adaptive Phone, Foldable & Tablet Navigation](#41-adaptive-phone-foldable--tablet-navigation)
   - [4.2 Global Quick-Mute Controls](#42-global-quick-mute-controls)
   - [4.3 Cockpit Screen](#43-cockpit-screen)
   - [4.4 Map & Navigate Screen](#44-map--navigate-screen)
   - [4.5 Heatmap & Auto-Mute Intelligence](#45-heatmap--auto-mute-intelligence)
   - [4.6 Performance Screen (Enthusiast Mode)](#46-performance-screen-enthusiast-mode)
   - [4.7 Garage & Vehicle Customization](#47-garage--vehicle-customization)
   - [4.8 Devices Screen](#48-devices-screen)
   - [4.9 AI Co-Pilot Screen](#49-ai-co-pilot-screen)
   - [4.10 Settings Deep Dive](#410-settings-deep-dive)
   - [4.11 About Screen](#411-about-screen)
5. [Radar Detector Hardware & Threat Engine](#5-radar-detector-hardware--threat-engine)
   - [5.1 Supported Hardware Profiles](#51-supported-hardware-profiles)
   - [5.2 Directional vs. Omni Lockouts & Auto-Lockout](#52-directional-vs-omni-lockouts--auto-lockout)
   - [5.3 BSM Filtering & K-Band Verifier](#53-bsm-filtering--k-band-verifier)
   - [5.4 Quiet Ride, Auto-Mute & Garage Dead-Zone Muting](#54-quiet-ride-auto-mute--garage-dead-zone-muting)
   - [5.5 Non-Negotiable Safety Guarantees (Ka & Laser)](#55-non-negotiable-safety-guarantees-ka--laser)
6. [WzSabre Companion Integration](#6-wzsabre-companion-integration)
7. [Cockpit Themes, Pit Wall & Custom Theme Packs](#7-cockpit-themes-pit-wall--custom-theme-packs)
   - [7.1 Built-In Themes & Pit Wall Customizer](#71-built-in-themes--pit-wall-customizer)
   - [7.2 Importing Custom `.zip` Theme Packs](#72-importing-custom-zip-theme-packs)
   - [7.3 Non-Themeable Safety Elements](#73-non-themeable-safety-elements)
8. [Hands-Free Voice Commands Reference](#8-hands-free-voice-commands-reference)
9. [Diagnostics & Developer Tools](#9-diagnostics--developer-tools)
10. [Data Storage, Backups, Exports & Privacy](#10-data-storage-backups-exports--privacy)
11. [Troubleshooting & FAQ](#11-troubleshooting--faq)

---

## 1. Overview & Architecture

### 1.1 What Is RadarHUD?

**RadarHUD** is an open-source Android and Android Auto countermeasure, telemetry, and navigation application. It brings together real-time Bluetooth radar detector telemetry, crowd-sourced road alerts (via the local `WzSabre` companion app), speed and red-light camera alerts, ADS-B aerial patrol tracking, offline-cached mapping, and full turn-by-turn navigation—both on your phone and projected directly onto your vehicle's Android Auto head unit and digital instrument cluster.

You can run RadarHUD in two primary ways:
- **With a Bluetooth Radar Detector:** Connects natively over BLE to **Uniden R4 / R8 / R9** or **Valentine One Gen2** (and **V1 Gen1 ESP** via V1connection LE) to display live bands, frequencies, signal strength bars, directional arrows, multi-bogey tracking, and GPS auto-lockouts.
- **Standalone GPS Mode (No Detector):** Runs full turn-by-turn navigation, speed limits, speed/red-light cameras, Waze/WzSabre alerts, aerial patrol tracking, weather radar, telemetry gauges, and enforcement risk scoring without any external hardware.

### 1.2 Zero-Key Default vs. Optional BYOK API Keys

RadarHUD works immediately on first launch with **zero API keys, zero accounts, and zero subscriptions**:

| Capability | Zero-Key Default (Built-In) | Optional BYOK Upgrade |
| :--- | :--- | :--- |
| **Map Tiles** | OpenStreetMap / CARTO Dark & Light vector-styled raster tiles with a 21-day offline disk cache | **TomTom API Key:** Unlocks Satellite & Satellite Hybrid map views |
| **Address & POI Search** | Nominatim & Photon geocoders | **TomTom API Key:** Unlocks TomTom Fuzzy Search, along-route POI search, and live EV charger stall availability |
| **Routing & Alternatives** | OSRM turn-by-turn routing with alternate paths | **TomTom API Key:** Unlocks traffic-aware TomTom Routing, Matrix v2 live traffic ETAs on Favorites, and Silent Faster Route offers |
| **Live Traffic** | Static road network | **TomTom API Key:** Unlocks Orbis real-time traffic flow lines and live traffic incident badges |
| **Weather & Solar Headlights** | Open-Meteo (ambient temp, precipitation, sunrise/sunset) & RainViewer precipitation radar | Included in Zero-Key |
| **Cameras & Road Controls** | OpenStreetMap/Overpass-backed Road Controls (pluggable source provider, dedicated `10 / 15 / 25 mi` radius, 7-day Wi-Fi refresh, passive GPS learning retired, RLC/MRCD sync retained) + 0.5-mi stop signs (clustered at ~22 m) & traffic signals (clustered at ~50 m) | Optional custom Overpass URL & Keystore-encrypted Bearer API key |
| **Aerial Patrol Tracking** | adsb.fi & Airplanes.live ADS-B aircraft orbit detection | Included in Zero-Key |
| **AI Co-Pilot & Smart Tagging** | Disabled when no key is set | **Gemini API Key:** Unlocks interactive AI Co-Pilot Q&A, spoken drive briefs, and automated encounter tagging |

> **Automatic Quota Fallback:** If your optional TomTom API key reaches its daily rate limit, RadarHUD automatically places that specific endpoint on cooldown until midnight UTC and transparently falls back to OSM/OSRM so navigation is never interrupted.

### 1.3 Build Editions: Enthusiast vs. Play Store

RadarHUD is compiled in two Gradle build flavors:
- **Enthusiast Edition (Default / Open-Source Build):**
  - Renders the custom edge-to-edge Android Auto tactical HUD overlay by default.
  - Includes an optional Play-Compliant AA Layout option.
- **Play Store Edition (`playStore` flavor):**
  - Locks Android Auto to the Google Play-compliant `NavigationTemplate` layout.

### 1.4 Local-First Privacy Architecture

- **Zero Developer Servers:** RadarHUD has no developer-hosted backend, no login accounts, no ad SDKs, and no usage analytics.
- **On-Device Storage Only:** Trips, heatmaps, lockouts, garage profiles, and settings remain strictly on your device inside Room SQLite and `SharedPreferences`.
- **Keystore Encryption:** Optional TomTom, Gemini, and Overpass API keys are stored inside Android Keystore–backed AES-256-GCM storage (`ApiKeyVault`), masked in the UI, and scrubbed from all diagnostic exports, Full System Snapshots (`API Key: [SET]` / `[NONE]`), and crash logs.
- **Foreground Location Only:** RadarHUD never requests `ACCESS_BACKGROUND_LOCATION`. GPS tracking operates strictly while the app is open or while the visible Android Foreground Service notification is active.

---

## 2. Getting Started & Initial Setup

### 2.1 Required Permissions

When launching RadarHUD for the first time (or viewing **Settings → System Health**), grant the following permissions for full functionality:

1. **Precise Location (`ACCESS_FINE_LOCATION`):** Required for GPS speed, speed-limit lookup, navigation, lockouts, and map positioning.
2. **Bluetooth / Nearby Devices (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`):** Required to scan for and maintain BLE telemetry links with Uniden or Valentine One detectors, and for Garage Bluetooth auto-switching when entering a paired car.
3. **Notifications (`POST_NOTIFICATIONS` on Android 13+):** Required to display the foreground monitoring notification while driving or using Android Auto.
4. **Microphone (`RECORD_AUDIO` — Optional):** Required only if you use hands-free Voice Commands.
5. **Unrestricted Battery Usage (Recommended):** Recommended in Android App Info so the OS does not throttle GPS or BLE telemetry while the screen is off and connected to Android Auto.

### 2.2 First-Install Setup Wizard

On a genuine fresh install (never interrupting existing users upgrading from an older version, and never blocking Android Auto from launching), RadarHUD presents a quick **3-step First-Install Setup Wizard**:

1. **Step 1 — Driving Mode:** Choose between **Standard Mode** (Recommended clean baseline for daily driving) or **Enthusiast Mode** (full telemetry, frequencies, benchmarks, and granular tuning).
2. **Step 2 — Maps & AI:** Confirms that Zero-Key OSM/OSRM maps work immediately, with an optional shortcut to enter TomTom or Gemini BYOK keys later in Settings.
3. **Step 3 — Radar Hardware:** Select your preferred detector path:
   - **Auto-Detect Hardware** (scans for both Uniden and Valentine One BLE devices)
   - **Uniden (R4 / R8 / R9)**
   - **Valentine One (V1 Gen2 / V1connection LE)**
   - **No Detector (Standalone GPS)**

Tap **Start Driving** to complete setup, or tap **Skip** at any step to proceed immediately with quiet defaults (**Standard** or baseline **Enthusiast** defaults: Vapor Blue Mach-E avatar, shimmer off, alert flashes off).

### 2.3 Driver Modes: Standard vs. Enthusiast

You can switch between **Standard** and **Enthusiast** at any time in **Settings → Driver Mode** (while stopped or with Passenger Override active). Switching is **100% non-destructive**: RadarHUD saves separate profile snapshots (`standardProfile` and `enthusiastProfile`), so toggling to Standard for a guest driver or commuter trip never erases your custom Enthusiast tuning.

| Feature | Standard Mode | Enthusiast Mode |
| :--- | :--- | :--- |
| **Navigation & Core Safety** | Full TBT nav, Speed Limits, Cameras, WzSabre alerts, Auto-Lockouts, Voice Commands | Full TBT nav, Speed Limits, Cameras, WzSabre alerts, Auto-Lockouts, Voice Commands |
| **Radar Display** | Clean band labels & signal bars (hides raw GHz frequencies and radar gun family names) | Full multi-bogey frequency readouts (e.g., `34.725 GHz`), gun family classification, & session band hit counters |
| **Performance Tab** | Hidden | Visible (0–60, 0–100, 1/8 & 1/4 mile, 0–X–0 Accel-Brake, telemetry gauges) |
| **HUD Telemetry Gauge Pod** | Defaults to `None` (clean canvas) | Configurable (`G-Force`, `Altimeter`, `Both`, or `None`) |
| **City / Highway Hysteresis** | Locked to `<= 38 mph` (City) / `>= 55 mph` (Highway) with 3-second dwell | Fully customizable thresholds |
| **Corridor & Polling Tuning** | Locked to tested Standard presets (Highway: 6.0 mi lookahead / 1.5 mi alert / 45m width / 15s SABRE poll; City: 2.5 mi / 0.8 mi / 30m / 25s) | Granular sliders for lookahead, alert radius, corridor width, polling cadence, turn-preview distance, and lockout pass count (2–8) |
| **Quiet & Auto-Mute** | Simplified Auto-Mute (`4s` X/K, `10s` Ka/MRCD) and Low-Speed Quiet (`25 mph` default) | Full per-band Auto-Mute, Silent Low-Level, Silent X/K, BSM Manufacturer Filter Drawer, and Mute Under Limit |
| **Cockpit Themes** | Default theme & custom Garage avatars | Unlocks built-in **Pit Wall** motorsport theme suite (with 5 race classes) and custom `.zip` theme packs |

### 2.4 Motion Safety & Passenger Override

Whenever your vehicle is moving faster than **5 mph**, RadarHUD automatically locks complex configuration screens on the phone companion app—including **Driver Mode switching**, **Garage vehicle edits**, **API Key entry**, **Road Control / Waze filter changes**, and **Camera Database imports**.

- If a passenger is operating the phone while underway, tap **"I'm a Passenger"** in the safety prompt to unlock editing for the current session.
- The override remains active until the app restarts or you manually re-lock it.
- On Android Auto, Google's native `CarUxRestrictions` independently enforces keyboard lockouts and menu depth limits while the vehicle is in motion.

---

## 3. Android Auto App Guide

### 3.1 Connecting to Android Auto

1. Connect your phone to your vehicle via USB or Wireless Android Auto.
2. Open **RadarHUD** from the Android Auto launcher.
3. RadarHUD automatically:
   - Starts its foreground telemetry service (`RadarForegroundService`).
   - Synchronizes Day/Night UI mode with your car's headlight/dashboard lighting sensor (`CarContext.isDarkMode`).
   - Switches your active **Garage Vehicle Profile** automatically if your car's Bluetooth device is linked in Garage.
   - Accepts external `geo:` navigation intents (for example, launching a destination from Google Assistant or another app).

### 3.2 Two Android Auto Layout Modes

Depending on your build edition and settings, RadarHUD runs one of two Android Auto interface modes:

1. **Custom Edge-to-Edge HUD Overlay (Default in Enthusiast Edition):** Renders an edge-to-edge interactive map canvas with custom tactical overlays anchored safely inside your head unit's visible area—including cascading Turn/NEXT/THEN maneuver cards, Driving Session panel, Enforcement Risk badge, Right Action Rail, bottom-right Speed/Limit/Radar Gauge, Adaptive Telemetry Pod, and lower-left Waze `REPORT` pill.
2. **Play-Compliant `NavigationTemplate` Layout (Default in Play Store Edition; toggleable in Enthusiast Diagnostics):** Uses Android Auto's native `NavigationTemplate` routing banner and bottom-left ETA Travel Estimate card, paired with a compact 4-button ActionStrip and right-side tactical radar/Waze alert cards.

### 3.3 Custom Edge-to-Edge HUD Anatomy & Touch Map

```text
+-----------------------------------------------------------------------------+
| [TOP-LEFT]                                                      [TOP-RIGHT] |
|  ┌─────────────────────────────┐         ┌───────────────────────────────┐  |
|  │ Turn Arrow  Dist  Road Name │         │ SESSION / STINT (Free-Drive)  │  |
|  │ NEXT / THEN Sub-Pills       │         │ Street • City, ST • AVG • ALT │  |
|  │ [END TRIP] (when navigating)│         │ TIME | AVG | MAX | Ka K L X M │  |
|  └─────────────────────────────┘         └───────────────────────────────┘  |
|  ┌─────────────────────────────┐         ┌───────────────────────────────┐  |
|  │ Waze Hazard Pill (Tap=Mute) │         │ Multi-Bogey Radar Alert Card  │  |
|  └─────────────────────────────┘         │ (Tap=Mute up to 30s)          │  |
|  ┌─────────────────────────────┐         └───────────────────────────────┘  |
|  │ Startup Home/Work Chips     │         ┌───────────────────────────────┐  |
|  └─────────────────────────────┘         │ Hotspot Countdown Card        │  |
|                                          └───────────────────────────────┘  |
|                                                                [RIGHT RAIL] |
|  [TOP-CENTER / FLOATING]                                        ┌────────┐  |
|  ┌──────────────────────────┐                                   │ Search │  |
|  │ Faster Route Offer (+Xm) │                                   │ Detour │  |
|  └──────────────────────────┘                                   │ /Bands │  |
|                                                                 │ Config │  |
|                                                                 └────────┘  |
| [BOTTOM-LEFT]                                                [BOTTOM-RIGHT] |
|  ┌──────────┐ ┌───────────┐  ┌───────────────┐ ┌─────────────────────────┐  |
|  │  RISK    │ │  REPORT   │  │ G-Force / Alt │ │  SPD | LIMIT | RADAR    │  |
|  │ (Mute)   │ │  (Waze)   │  │ Telemetry Pod │ │  Footer Status Ticker   │  |
|  └──────────┘ └───────────┘  └───────────────┘ └─────────────────────────┘  |
+-----------------------------------------------------------------------------+
```

#### Interactive Touch Targets on the Android Auto Map Canvas

Every key HUD element responds directly to single taps on your head unit touchscreen:

| HUD Element | Tap Action |
| :--- | :--- |
| **Enforcement Risk Circle Badge** | Toggles **Unified HUD Mute** (mutes/unmutes active radar and road alerts). Displays a crossed-out mute state when silenced. |
| **Multi-Bogey Radar Alert Card** | Mutes the active radar bogey for up to **30 seconds** with immediate toast confirmation. |
| **Waze / Road Alert Hazard Banner** | Silences and dismisses the active crowd-sourced road alert (cycles to the next queued alert if present). |
| **Turn Card `END TRIP` Button** | Immediately ends active route guidance while keeping radar, camera, and WzSabre monitoring running. |
| **Startup Destination Chips (`Home` / `Work`)** | One-tap launches navigation to your saved Home or Work favorite; tap `×` to dismiss. |
| **Faster Route Prompt** | Accepts the faster alternative route immediately (automatically dismisses after 30 seconds if ignored). |
| **Right Action Rail — `Search`** | Opens **Destination Search** (`DestinationSearchScreen`). |
| **Right Action Rail — Smart Context Button** | Shows **`Detour`** while actively navigating (calculates fastest detour around congestion/incidents), or **`Radar Bands`** while free-driving (opens `CarRadarBandDashboardScreen`). |
| **Right Action Rail — `Settings`** | Opens **Car Settings** (`CarSettingsScreen`). |
| **Lower-Left `REPORT` Pill** | Opens the 2×3 WzSabre incident reporting overlay *(automatically hidden when WzSabre is not installed)*. |
| **Detector Status Pill** | When disconnected, tapping triggers an immediate 8-second BLE scan for your configured radar detector. |
| **Telemetry Pod (Tier 2 Single-Swap)** | When set to `Both` on mid-width screens, tapping swaps instantly between the **G-Force Meter** and **Altimeter**. |
| **Garage Dead-Zone Banner** | Appears inside the Driving Session panel upon repeated GPS loss at home/work; tap to save the garage dead zone and auto-mute radar there. |
| **Native ActionStrip (Top Edge)** | Opens **Map Layers & Theme** (`CarMapThemeScreen`). |
| **Native MapActionStrip** | Standard Android Auto map controls: **`PAN`**, **Zoom In (`+`)**, **Zoom Out (`-`)**, and **Recenter**. |

### 3.4 Play-Compliant NavigationTemplate Layout

When **Play-Compliant AA Layout** is enabled (default on the Play Store build, or enabled under Diagnostics in the Enthusiast build):
- **Turn Guidance & ETA:** Rendered by Android Auto's native `NavigationTemplate` top Routing Card and bottom-left Travel Estimate bar (color-coded by traffic delay: **Green** for 0–3 min delay, **Yellow** for 4–10 min, **Red** for 11+ min).
- **4-Icon ActionStrip:** Provides direct access to **Search**, **Recenter**, **Mute/Unmute**, and **Settings** *(Settings locks automatically while moving if required by `CarUxRestrictions`)*.
- **MapActionStrip:** Provides **`PAN`**, **Zoom In**, **Zoom Out**, and **Recenter**.
- **Right-Side Tactical Stack:** Radar multi-bogey cards, Waze alerts, and Hotspot countdowns cleanly stack beneath the compact top-right Session card so they never collide with Android Auto's native left-side Routing Card.

### 3.5 Navigation Lifecycle on Android Auto

1. **Startup Destination Chips:** When you launch Android Auto without an active route, RadarHUD checks your Home and Work favorites (geofenced so the location you are already within 500 m of is omitted) and displays quick-launch chips. Favorites and startup chips route via **Entrance Pins** with rooftop/entrance deduplication, and entrance-pin origin snapping respects a 12 mph ceiling. They auto-dismiss after driving 500 meters or after 45 seconds.
2. **Route Overview Overlay:** Selecting a destination opens an interactive overview showing all calculated route alternatives (`1`, `2`, `3`...) on the map with duration and distance callouts:
   - Tap any route card or tap directly on an alternative route polyline on the map to switch routes.
   - Tap **Go** (emerald) to start immediately, or wait for the automatic start countdown to complete.
   - Tap **Cancel** to return to Free-Drive.
3. **Active Turn-by-Turn Guidance:**
   - Displays primary turn arrow, distance countdown, street name, and lane/maneuver instructions, plus cascading **NEXT** and **THEN** preview pills.
   - Along-route arrival and final-approach house-number guards prevent premature arrival when turns remain (`<= 150 ft` arrival-badge gating), split-junction maneuver progression checks turn alignment with directional turn-advance & watchdog protection, moving-speed (`> 5 mph`) city parallel-street blip rejection keeps guidance steady, ETA remaining-time stays clamped accurately, and reroutes preserve traversed route tails cleanly.
   - **Two-Tier Street & Shield Formatting:** Interstates stay shield-first (`I-287 E`), while US Highways, State Routes, and County Routes render street-first (`Boston Post Rd • [US-1 N]`, `Westchester Ave • [NY-119]`, `Bryant Ave • [CH-153]`); City Mode preserves the persistent current-street bar across shield extraction, route numbers are protected from house-number stripping, and `NEXT` / `THEN` pills ellipsize long names instead of dropping street text.
   - **Unified Intersection Intelligence (`RLC > Traffic Light > Cross-Street Stop Sign`):** Subordinate cross-street stop signs within 28 m of active signalized or red-light-camera intersections are suppressed (preserving `USER_LOCKED` pins), next-leg stop signs behind sharp `>= 45°` turns are deferred until approach, and active route road names are passed immediately on road-control recomputes.
   - **MRCD-Verified Red-Light Camera Promotion & RF-Wins Alert De-Duplication:** Traffic lights matched to confirmed MRCD hotspots (40 m / ±40° heading, 25 m headingless fallback, `>= 2` passes or immediate on `USER_LOCKED`) are promoted and merged with Overpass RLCs within 45 m into a single MRCD-ring verified icon across Android Auto, Phone Navigate, and Heatmap. Motion-locked 1-tap **"Not a Camera"** demote / **"Restore Camera"** controls auto-revert if the MRCD hotspot is deleted, muted, or tagged false. Live MRCD RF wins within 15 s / 150 m and attaches a non-clipping **`RLC`** badge on active MRCD HUD alerts.
   - **Garage Exit & Navigation Reliability:** Includes post-loss solid-lock release hardening for saved garages, pre-vertex incoming approach bearing & parallel-corridor reroute reset, same-road slight-right interchange continuation cleanup, and active-navigation Favorite-zone street-override protection.
   - **Intersection Turn Guard & Session Hygiene:** Pre-vertex incoming approach-bearing gate prevents premature `>= 35°` directional turn advances before completing the corner; vehicle-profile and map-theme transitions are idempotent, and session parsed-alert counts are preserved after a clean BLE disconnect.
   - **Session Band Pills:** Empty `Ka`/`K`/`L`/`X`/`M`/`W` pills display `-` instead of `0` with locked tabular minimum widths across Android Auto and Phone.
   - Active-route traffic light icons cluster at **~50 m** (stop signs at **~22 m**) for display clarity, with road-control inner artwork centered cleanly (~70% of the halo) across head-unit densities. Co-located traffic-light suppression applies only to actively rendered Red-Light Camera icons on the map, and directional stop-sign rolling-pass filtering uses a raised `>= 20 mph` threshold so neighborhood rolling stops do not hide valid stop signs.
   - **Speed Auto-Zoom** smoothly adjusts map zoom based on your speed and upcoming turns; panning or tapping Zoom manually pauses Auto-Zoom (`ZOOM PAUSED` shown in the footer ticker) until you tap **Recenter** or auto-recenter triggers (**20 s** moving / **150 s** stationary).
   - **Average Speed Zone Bar:** Inside average-speed enforcement zones, shows your live average speed, zone limit, and recommended exit speed (`AVG ZONE X mph (Lim Y) • Exit <= Z mph`).
   - **Silent Faster Route Offer:** When TomTom routing finds an alternative saving **3 minutes or more**, a non-intrusive prompt appears for 30 seconds. Tap to accept or ignore to stay on your current route.
4. **End-of-Trip Arrival Debrief:**
   - Upon arriving at your destination, RadarHUD frames your full driven route on the map and displays the **Trip Summary Overlay** (duration, distance, average/max speed, and radar/Waze encounters).
   - A **20-second auto-dismiss bar** counts down across the bottom of the card.
   - **1st Tap** anywhere on the card pauses the countdown so you can read your trip stats; **2nd Tap** dismisses the debrief and returns to Free-Drive.

### 3.6 3-Tier Adaptive Telemetry Pod

On Android Auto screens in Enthusiast Mode (when **Telemetry Gauge Slot** is not set to `None`), RadarHUD automatically measures your head unit's usable canvas width and selects the optimal layout tier so gauges never overlap the Speed/Radar pod or Action Rail:

- **Tier 1 — Dual Side-by-Side (Wide Head Units, e.g., 12"+ / Ford SYNC 4A):** Displays both the circular **Live G-Force Meter** (with peak dot & vector trail) and the wide **Altimeter Elevation Profile** simultaneously.
- **Tier 2 — Single / Tap-to-Swap (Standard Widescreen Head Units):** Displays one gauge at a time. If your slot mode is set to `Both`, tap the gauge directly on the head unit screen to toggle between G-Force and Altimeter.
- **Tier 3 — Automatically Hidden (Compact / Tight 800×480 Screens, e.g., SYNC 3):** Hides the telemetry pod to guarantee unobstructed visibility of speed, speed limit, radar alerts, and navigation maneuvers.

### 3.7 Reporting Incidents via WzSabre

If the local **WzSabre** companion app is installed on your phone, a **`REPORT`** pill appears at the lower-left of the Android Auto HUD:
- Tap **`REPORT`** to open the 2×3 quick-report grid:
  1. **Police**
  2. **Speed Trap**
  3. **Crash**
  4. **Hazard**
  5. **Roadwork**
  6. **Weather**
- Tap any tile to submit the report immediately through WzSabre/Waze. The overlay automatically dismisses after **12 seconds** if no option is tapped, or tap outside/Cancel to close it immediately.
- If **WzSabre is not installed**, the `REPORT` pill is hidden automatically to keep the HUD clutter-free.

### 3.8 EV Charging & Battery Preconditioning Handoff

When navigating or browsing **Route POIs → EV Charging** (`CarPoiScreen`):
- Selecting any charging station opens **`CarEvChargerDetailScreen`**, showing distance, address, and (with a TomTom API key) live connector power and stall availability.
- **`NAVIGATE`:** Routes directly to the charger inside RadarHUD.
- **`PREHEAT VIA GOOGLE MAPS`:** Specifically designed for EVs with navigation-triggered HV battery preconditioning (such as Ford Mustang Mach-E / SYNC 4A). Tapping this hands the charger destination off to Google Maps on Android Auto so the vehicle's thermal management system begins warming the battery, while **RadarHUD's Foreground Service remains active in the background** to keep your radar detector BLE alerts, voice announcements, and WzSabre warnings running uninterrupted.

### 3.9 Android Auto Sub-Screens Reference

All Android Auto menus strictly adhere to Google's 6-row driving-safety limit:

| Screen | How to Open | Controls & Options |
| :--- | :--- | :--- |
| **Destination Search** (`DestinationSearchScreen`) | Right Rail `Search` or ActionStrip `Search` | Live autocomplete (3+ characters, 350 ms debounce; keyboard collapses automatically above 5 mph), **Favorites** with live Matrix v2 traffic ETAs, **Recents**, and **Voice Command** trigger. |
| **Car Settings** (`CarSettingsScreen`) | Right Rail `Settings` or ActionStrip `Settings` | (1) Theme cycle (`System / Day / Night`), (2) Spoken TTS Alerts toggle, (3) Map Style & Orientation → `CarMapThemeScreen`, (4) Quiet & Silent Alert Filters → `CarDrivingFiltersScreen`, (5) Radar BLE Scan, (6) WzSabre Manual Poll. ActionStrip: Mute/Unmute + Search. |
| **Map Style & Overlays** (`CarMapThemeScreen`) | ActionStrip Map Layers or Car Settings | 4 map themes (`Auto`, `Night`, `Day`, `Satellite Hybrid`), **Route POIs** → `CarPoiScreen`, and Traffic/Routing view: Orientation (`Heading-Up / North-Up`), Orbis Live Traffic toggle, Speed Auto-Zoom toggle, Route Avoids (`None / Tolls / Highways / Both`), RF Heatmap overlay, SABRE Trap Heatmap overlay. ActionStrip opens **HUD & Camera Settings**. |
| **HUD & Camera Settings** (`CarHudAndCameraSettingsScreen`) | ActionStrip from Map Style screen | 7-Day Breadcrumbs toggle, Clear Trail, Altitude in Session Pill toggle, Speed Cameras toggle, Red-Light Cameras toggle, and **Headlights & Cluster TBT** → `CarClusterAndHeadlightSettingsScreen`. |
| **Cluster & Headlight Settings** (`CarClusterAndHeadlightSettingsScreen`) | From HUD & Camera Settings | Vehicle Avatar Headlight Mode (`Auto Solar / Car Headlights / Always On / Always Off`), Solar Offset slider (`0–100 min`), and Instrument Cluster Turn-by-Turn toggles. |
| **Route POIs** (`CarPoiScreen`) | From Map Style screen | 6 quick-search categories (**EV Charging**, **Gas**, **Restaurants**, **Banks**, **Coffee**, **Rest / Parking**) plus a **"Stops Ahead"** along-route pit-stop picker. |
| **Driving Filters** (`CarDrivingFiltersScreen`) | From Car Settings | Silent Low-Level Alerts toggle, Silent X/K Band cycle, Auto-Lockout False K/X toggle, Mute All Under Speed Limit toggle, Low-Speed Quiet MPH cycle (`Off / 20 / 25 / 35 / 45 mph`), and **Quick Actions** → `CarQuickActionsScreen`. |
| **Quick Actions** (`CarQuickActionsScreen`) | From Driving Filters | Nearest Road Alert **Confirm** / **Not There**, **Drop User Mark** (Uniden R8/R9), **60s Instant Mute**, **Report Police Ahead**, **Lockout Active K/X Alert**, **Stop Route / Search**, and **Voice Command**. ActionStrip: Maps + Radar Band Dashboard. |
| **Radar Band Dashboard** (`CarRadarBandDashboardScreen`) | Right Rail `Radar Bands` (free-drive) or Quick Actions | Live 8-segment visual signal meters for **Ka**, **K**, and **X**, full spectrum graphic (Car API >= 4), Laser / Speed / Link status row, plus one-tap **Mute** and **User Mark** buttons. ActionStrip: Telemetry + Settings. |
| **Radar Telemetry** (`RadarTelemetryScreen`) | ActionStrip from Radar Band Dashboard | Live BLE link state, packet counter, RSSI, live band/frequency/direction/bars, Speed vs. Speed Limit color zone (`Normal`, Orange `+1..8%`, Red `> 8%`), Spatial Filter mode, and nearest ahead WzSabre alert & IPC status. |

### 3.10 Instrument Cluster Turn-by-Turn Support

On vehicles supporting Android Auto's Navigation Cluster API (e.g., Ford SYNC 4A, modern VW/Audi, BMW, Volvo, etc.), RadarHUD pushes real-time turn maneuvers, lane guidance, distance-to-turn countdowns, and route ETA directly to the driver's digital gauge cluster behind the steering wheel (`ClusterNavigationController`). You can inspect live outgoing cluster packets in **Diagnostics → Live Cluster TBT Packet Mirror**.

---

## 4. Phone Companion App Guide

### 4.1 Adaptive Phone, Foldable & Tablet Navigation

RadarHUD automatically adapts its layout to your screen width:
- **Compact Phones (`< 600dp`):** Displays a 4-tab bottom navigation bar (**Cockpit**, **Map**, **Heatmap**, **Settings**) plus a **`More`** button that opens a clean bottom sheet for **Performance** *(Enthusiast Mode only)*, **Garage**, **Devices**, **Co-Pilot**, and **About**.
- **Unfolded Foldables & Tablets (`>= 600dp`):** Displays a persistent left-side **`NavigationRail`** with direct one-tap access to all primary and secondary screens, and switches Cockpit, Heatmap, Garage, Settings, and About into rich **2-column layouts**.

### 4.2 Global Quick-Mute Controls

- **Instant Mute FAB:** A floating action button on the Cockpit screen provides a one-tap **60-second Instant Mute** with a live countdown badge; tap again to unmute early.
- **Volume Key Quick Mute:** When enabled in **Settings → Audio & Voice**, pressing your phone's physical **Volume Up** or **Volume Down** button while RadarHUD has focus immediately mutes any active radar bogey without looking at the screen.

### 4.3 Cockpit Screen

The **Cockpit** is your real-time phone dashboard and monitoring hub:
- **Service & Hardware Header:** Displays monitoring service status (Start/Stop), connected detector badge (model, signal RSSI, mute state), active Driver Mode badge, and active Garage Vehicle pill.
- **Multi-Bogey Radar Telemetry Card:** Lists every simultaneously tracked radar signal with band, signal strength bars, directional arrow (Front / Side / Rear on R8/R9/V1 Gen2), frequency in GHz *(Enthusiast Mode)*, threat classification, and one-tap **Mute** or **Lockout** actions.
- **Enforcement Risk & Speed Telemetry Cards:** Displays GPS speed, posted speed limit, heading, altitude, Enforcement Risk score (0–100), and live **G-Force / Altimeter** telemetry tiles *(Enthusiast Mode)*.
- **Nearby Road Alerts (WzSabre) Card:** Lists active Waze alerts ahead along your heading/corridor with distance, bearing, and one-tap **Confirm (`Still There`)** / **Dismiss (`Not There`)** buttons.
- **Favorite Speed Dials:** One-tap shortcuts to launch navigation to Home, Work, or pinned favorites with live TomTom Matrix v2 ETAs (when configured).
- **Saved Trips History:** Stores up to **30 recent trips** in FIFO order (you can **pin up to 5 favorite trips** so they are never evicted). Tap any trip to review stats or export.

### 4.4 Map & Navigate Screen

The **Map** tab delivers full interactive phone navigation with the exact same routing, map themes, and overlay engine as Android Auto:
- **Search Sheet (`NavigateSearchSheet`):** Search addresses, businesses, or POIs; filter by quick categories; access **Recents** and **Favorites**; or start hands-free **Voice Search**.
- **Favorite Entrance Pins & Separate Parking Pin:** When saving or editing a Favorite (such as a large shopping center, office park, or home driveway), you can fine-tune the exact **entrance pin** on the map so routing ends at the actual driveway rather than the building centroid. Indoor **Parking Pins** stay separate from Entrance Pins so your parked spot and altitude are preserved. An optional **Pin Zone Street Override** is available in the Entrance Pin editor—leaving it blank defaults to `"Unknown"` inside no-GPS garages with instant handoff to the real road name on the first outdoor fix.
- **Interactive Route Overview:** Compare multiple routes side-by-side before tapping **Go**. On initial route plans longer than **5 miles**, **Enthusiast Driver's Route** (twisty routing) evaluates scenic/twisty alternatives within bounded detour caps and highlights them with updated badges and route pills.
- **Live Map Overlays:** Renders your customized top-down Garage vehicle avatar (with dynamic headlights, brake lights, reactive halo, and weather-actuated convertible/sunroof), 7-day `#22D3EE` breadcrumbs (with turn-aware capture, continuous active-session retention, and per-segment gap/jump splitting across both Android Auto and Phone maps to eliminate diagonal chords), speed/red-light cameras, WzSabre alert pins, RainViewer precipitation radar, Orbis traffic flow, ADS-B aircraft orbits, and RF/SABRE heatmaps.
- **Map Controls & Reliability:** Improved marker/label reuse, automatic pan recentering (**20 s** moving / **150 s** stationary), parked-pin cleanup when expired guest profiles are pruned, and improved audio cue, plugin IPC, and tunnel dead-reckoning stability. Android Auto vehicle identification is preserved alongside unwhitelisted Bluetooth accessories.
- **Parked-Pin & Compact Layout Polish:** Automatically suppresses the parked-pin UI within `120 ft` (`36.6 m`) of Home, keeps a zero-overlap bottom control row, and adapts cleanly to `< 400 dp` slab screens.
- **HUD Speed Gauge Overlay:** Compact floating speed, limit, and radar status pod overlaid cleanly on the phone map.

### 4.5 Heatmap & Auto-Mute Intelligence

The **Heatmap** tab visualizes every historical radar hit and crowd-sourced speed trap so you can identify true enforcement corridors versus recurring false alarms:
- **Interactive Heatmap Map Card:** Toggle between **RF Radar Encounters** (color-coded by band), **WzSabre Police/Trap Hotspots** (preserved globally across Standard and Enthusiast modes, with tappable SABRE corridor circles), and **Active GPS Lockout Rings** (omnidirectional lockout rings display full 360° coverage when heading-match is off).
- **Collapsed Accordions & List-to-Map Focus:** Organized into collapsed **Verified/Manual Road Controls**, **Auto-Mute Suggestions**, and **Mute Zones** accordions with direct list-to-map focus when tapping an entry.
- **Zoom-Gated Road Control Overrides:** At zoom `>= 16.5`, long-press the map to **Add** or **Hide** Road Control overrides (with a `25 m` resolver and a guarded **Delete & Ignore** confirmation dialog).
- **Cluster Inspector Sheet:** Tap any cluster on the map to view encounter count, frequency histogram (`RadarFrequencyChartCard`), directional spread, and time-of-day distribution.
- **Review & Lockout Management:**
  - Promote a recurring false K/X cluster directly into a permanent **GPS Lockout**.
  - Review, edit, or delete existing manual and auto-learned lockouts.
  - Inspect **Auto-Mute Intelligence** suggestions (clusters that have triggered repeatedly at identical coordinates and frequencies).
- **Share Intel Mode (0.25° × 0.25° Grid Packs):** Export and import regional intel packs with automatic privacy scrubbing, pre-apply export/import previews, and 1-tap **Remove Imported Pack** (per-`packId`). Shared packs never lock out or suppress **Ka**, **Laser**, or **POP** alerts.
- **Backup & Restore:** Export your entire Heatmap and Lockout database to a portable `.json` file, or import a backup when switching phones.

### 4.6 Performance Screen (Enthusiast Mode)

Available exclusively in **Enthusiast Mode** (via `More → Performance` or the tablet NavigationRail):
- **Acceleration & Braking Timers:** GPS + IMU-fused precision timing for:
  - **0–60 mph** (or **0–100 km/h**)
  - **0–100 mph** (or **0–160 km/h**)
  - **1/8 Mile** & **1/4 Mile** trap speed and elapsed time
  - **0–X–0 Accel-Brake** run timing
- **Live G-Force & Altimeter Gauges:** Full-size phone canvas views with peak longitudinal/lateral G tracking and elevation gain/loss history.
- **Run History:** Automatically records completed runs locally with peak speed and timestamp so you can compare sessions.

### 4.7 Garage & Vehicle Customization

Access **Garage** from `More → Garage` (or the left NavigationRail) to manage unlimited vehicle profiles and personalize your top-down map avatar across both Phone and Android Auto.

#### Multi-Vehicle Bluetooth Auto-Switching
- Create separate profiles for every car or motorcycle you drive (e.g., daily EV, weekend convertible, track car, truck).
- Tap **Link Bluetooth Device** on any vehicle card to bind it to your car's Bluetooth head unit MAC/name. Whenever your phone connects to that car, RadarHUD automatically activates that vehicle's profile, avatar, and preferences.
- Export or import your entire Garage configuration as `.json`.

#### 16 Top-Down Vehicle Avatars
1. **5 Featured Models:**
   - **Ford Mustang Mach-E** (supports racing stripes)
   - **Ford Mustang** (Fastback or Convertible soft-top with selectable fabric color: Black, Tan/Saddle, White, Burgundy/Red; selectable cabin interior: Black, Coral/Carmine Red, Tan/Cream; supports racing stripes)
   - **Ford Flex** (Body-Color 4-pane Vista Roof or Gloss Black cap; Roof Rails: None, Black, Silver)
   - **BMW E93** (Retractable body-color hardtop convertible with authentic 10-color BMW factory palette and selectable interior)
   - **Lucid Air** (Glass Canopy or Solid Metal roof; Platinum Chrome or Stealth Dark cant-rail arch trim; authentic 8-color Lucid factory palette)
2. **10 Generic Archetypes (Garage 2.0):**
   - **Station Wagon** (Roof styles, rails, cargo box, stripes)
   - **Sedan** (Roof styles, stripes)
   - **Hot Hatch** (Roof styles, rails, stripes, Special Mod: *Rear Hatch Spoiler*)
   - **Sports Coupe / Supercar** (Roof styles, stripes, Special Mod: *Rear Wing*)
   - **Muscle Car** (Solid/Gloss Black/Sunroof, stripes, Special Mod: *Hood Scoop*)
   - **Convertible / Roadster** (Soft-top roof & interior customization, stripes)
   - **Crossover / EV Fastback** (Roof styles, rails, cargo box)
   - **SUV / 4x4** (Roof styles, rails, cargo box, Special Mod: *Roof Rack & Rear Spare*)
   - **Pickup Truck** (Crew Cab / Regular Cab, Short Bed / Long Bed, roof styles, rails, stripes, Special Mod: *Tonneau Cover*)
   - **Motorcycle** (Stripes + Rider Helmet Color: Body Match, Pearl White, Stealth Black, Racing Red, Cobalt Blue, Titanium Silver)
3. **Mystery (`?`) 5-Pack:**
   - **1966 Batmobile** (3-stage speed-reactive jet exhaust: pilot glow `<= 50 mph`, orange afterburner `51–74 mph`, shock-diamond plume `> 74 mph`, plus ~3 Hz alert beacon strobe)
   - **1974 Bluesmobile** (alternating alert strobe beacon)
   - **Wienermobile** (alternating ketchup-red & mustard-amber ~3 Hz alert flash)
   - **UFO Flying Saucer** (brushed silver disc by day; pulsing glowing dome at night that accelerates during alerts)
   - **DeLorean Time Machine** (flux surge animation above `74 mph` and on active alerts)
   - Includes a **Test Animations** switch on the Garage preview card to preview 88 mph overdrive and alert effects while parked.

#### Paint, Roof, Headlights & Reactive Telemetry Effects
- **Factory & Custom Paint:** Choose from model-authentic factory swatches or open the **HSV Custom Color Picker** (`#RRGGBB` hex input) for both body paint and racing stripes.
- **Paint Finish:** `Gloss`, `Matte`, or `Metallic`.
- **Roof & Weather Actuation:** On convertibles and sunroof-equipped models, choose **`Auto (Weather)`**, **`Top Down / Open`**, or **`Top Up / Closed`**. In `Auto (Weather)` mode, RadarHUD uses live Open-Meteo ambient weather to automatically retract the roof when dry and above your configurable minimum temperature (`45°F–80°F`, default `56°F`), and closes it automatically if precipitation starts.
- **Headlight Color Temperature:** `Cool LED (6000K)`, `Warm Halogen (3200K)`, or `French Yellow (2800K)`.
- **Reactive Telemetry Effects (Opt-In, OFF by default):**
  - **Reactive Brake Lights:** Illuminates red taillights on your map avatar when decelerating harder than `-0.15G` (releases at `-0.08G`) while moving above `3 mph`.
  - **Reactive Alert Halo:** `Off`, `Alert Pulse` (pulses perimeter halo during active radar/Waze alerts), or `Night Glow + Alert`.
  - **High-Speed Slipstream:** Subtle aerodynamic airflow streaks above your configurable minimum speed threshold.

#### Garage Theme Section
The Garage also hosts the **Cockpit Theme Picker** (with live preview, **Pit Wall** customizer, and custom `.zip` theme pack importer). See [Section 7](#7-cockpit-themes-pit-wall--custom-theme-packs).

### 4.8 Devices Screen

Manage your radar detector and companion hardware links under `More → Devices`:
- **Hardware Selector:** Switch between **Auto-Detect**, **Uniden (R4/R8/R9)**, **Valentine One (V1 Gen2 / V1connection LE)**, or **Standalone GPS**.
- **BLE Scanner & Saved Device Binding:** Scan nearby BLE devices, pair/connect, view live RSSI signal strength, firmware/capability flags (directional arrows, user mark support, frequency readout), and forget saved devices.
- **Quick Hardware Commands:** Test **Mute**, **Unmute**, and **Drop User Mark** directly from the phone.
- **WzSabre Status Card:** Displays whether WzSabre is installed, last IPC heartbeat timestamp, active alert count, and a one-tap **Poll Now** button.

### 4.9 AI Co-Pilot Screen

When you provide an optional **Gemini API Key** in Settings, `More → Co-Pilot` unlocks:
- **Interactive Threat & Route Q&A:** Ask natural-language questions about your current enforcement corridor, recent radar frequencies, recurring false alerts, or local speed-trap patterns.
- **Spoken Drive Briefings:** Request a quick summary of upcoming risk zones and active alerts.
- **Automated Encounter Tagging:** Uses Gemini to categorize ambiguous radar encounters in your history.
- If no Gemini key is configured, the screen clearly explains how to add one in **Settings → API Keys & Integrations** and never sends data externally.

### 4.10 Settings Deep Dive

Settings are organized into a streamlined **10-accordion / sub-accordion** layout with **motion-lock safety** gating complex edits above 5 mph:

1. **Driver Mode & Units:**
   - Switch between **Standard** and **Enthusiast** modes (non-destructive profile silos).
   - Toggle **Imperial (mph / mi / ft / °F)** vs. **Metric (km/h / km / m / °C)**.
2. **Radar & Countermeasures (`SettingsRadarSection`):**
   - **Auto-Mute** timers (X/K vs. Ka/MRCD), **Low-Speed Quiet** threshold, **Mute All Under Speed Limit**, **Silent Low-Level Alerts**, and **Silent X/K Band**.
   - **Auto-Lockout Engine:** Enable/disable automatic GPS lockouts for repeated false K/X alerts and set the required pass count (**2–8 passes** in Enthusiast Mode).
   - **BSM Manufacturer Filter Drawer (`SettingsBsmFilterDrawer`):** Fine-tune Blind Spot Monitor K-band rejection profiles (Honda/Acura, Mazda, GM, Toyota/Lexus, Audi/VW, etc.) and **K-Band Verifier** sensitivity.
   - **City / Highway Hysteresis & Corridor Sliders** *(Enthusiast Mode)*: Tune lookahead distance, alert trigger distance, corridor width, and adaptive polling intervals.
3. **Navigation, Cameras & Road Controls (3-Accordion Split — balanced 4/4 unfolded layout with Standard/Enthusiast parity):**
   - **Navigation & Map:** **Map Theme** (`Auto`, `Night`, `Day`, `Satellite`, or `Satellite Hybrid` — *Satellite requires TomTom key*), **Map Orientation** (`Heading-Up` / `North-Up`), **Speed Auto-Zoom**, **Route Avoidances** (Tolls, Highways, Ferries), **Orbis Live Traffic**, **RainViewer Precipitation Radar**, **7-Day `#22D3EE` Breadcrumbs**, **RF / SABRE Heatmaps**, **Enforcement Risk Score**, **ADS-B Aerial Patrol**, and **Offline Map Tile Cache** (`SettingsMapTileCacheCard`).
   - **Cameras & WzSabre:** Speed Camera and Red-Light Camera alerts (RLC/MRCD sync retained), plus a collapsed **Waze Filters** sub-dropdown for toggling the 7 Waze alert categories individually (`Police`, `Speed Trap`, `Crash`, `Hazard`, `Roadwork`, `Weather`, `Traffic Jam`) and dismissed pin retention.
   - **Offline Map Tile Cache (`SettingsMapTileCacheCard`):** Manage cached tiles with selectable **250–750 MB** size limits.
   - **Road Controls:** OpenStreetMap/Overpass-backed Stop Signs & Traffic Signals with a pluggable source provider, dedicated `10 / 15 / 25 mi` refresh radius, **directional stop-sign auto-ignore**, and 7-day Wi-Fi refresh (passive GPS learning retired).
4. **Audio & Voice (`SettingsAudioVoiceSection`):**
   - **Spoken TTS Announcements:** Master toggle, audio focus/ducking behavior, speech rate, and voice selection.
   - **Alert Tones:** Synthesized audio tone frequencies, volume/ducking, and Instant-On (IO) Ka priority chime.
   - **Volume Key Quick Mute:** Enable physical volume buttons to mute active bogeys.
   - **Voice Commands:** Enable/disable microphone recognition and tune wake/button behavior.
5. **Appearance & HUD (`SettingsAppearanceSection`):**
   - App theme (`System / Dark / Light`), HUD altitude pill toggle, telemetry gauge slot selector (`None / G-Force / Altimeter / Both` — Enthusiast Mode), ambient lockout rings on map, and vehicle avatar headlight mode (`Auto Solar / Car Headlights / Always On / Always Off` + solar offset `0–100 min`).
6. **API Keys & Integrations (`SettingsApiKeysSection`):**
   - Securely enter, test, or clear your optional **`TOMTOM_API_KEY`** and **`GEMINI_API_KEY`**.
   - Keys are encrypted via Android Keystore, masked to the last 6 characters after saving, and can be cleared individually at any time.
7. **System Health (`SettingsSystemHealthSection`):**
   - Live permission checklist (Location, Bluetooth, Notifications, Microphone, Battery Optimization) with one-tap deep links to Android Settings.
   - Storage monitors and export buttons for the **25 MB FIFO Telemetry Log**, **20 MB Session Exports**, and **Offline Map Tile Cache**.

### 4.11 About Screen

Open `More → About` to view the app version, GPL-3.0 license details, open-source attributions (OSM, OSRM, Open-Meteo, RainViewer, Overpass, adsb.fi), and privacy summary.

---

## 5. Radar Detector Hardware & Threat Engine

### 5.1 Supported Hardware Profiles

| Detector | Connection Method | Directional Arrows | Frequency Readout | User Mark TX | Notes |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Uniden R8 / R8w** | Native BLE GATT | Front / Side / Rear | Yes (GHz) | Yes | Full multi-bogey telemetry, remote Mute & User Mark |
| **Uniden R9 / R9w** | Native BLE GATT | Front / Side / Rear | Yes (GHz) | Yes | Full custom-installed directional telemetry + Laser hooks |
| **Uniden R4 / R4w** | Native BLE GATT | Omni (Non-directional) | Yes (GHz) | Yes | Automatically uses omni-directional lockout & HUD styling |
| **Valentine One Gen2** | Native BLE | Front / Side / Rear | Yes (GHz) | — | ESP protocol decoding via native V1 Gen2 BLE |
| **Valentine One Gen1** | BLE via V1connection LE | Front / Side / Rear | Yes (GHz) | — | Supported through the V1connection LE dongle |
| **Standalone GPS** | None | — | — | — | Full nav, cameras, WzSabre, ADS-B, & risk scoring |

### 5.2 Directional vs. Omni Lockouts & Auto-Lockout

RadarHUD's **Lockout Engine** silences recurring stationary false alarms (such as grocery store automatic doors on K-band or X-band) without compromising protection against real enforcement:
- **Manual Lockout:** Tap **Lockout** on an active K/X alert in Cockpit, Quick Actions, or via Voice Command (`"lockout"` / `"false alert"`).
- **Auto-Lockout:** When enabled, RadarHUD tracks repeated K/X detections within the same GPS radius and frequency bucket. Once the pass threshold is reached (default in Standard Mode; configurable **2–8 passes** in Enthusiast Mode), the source is automatically locked out.
- **Frequency-Windowed Protection:** Lockouts are bound to a narrow frequency window around the false source. If a police radar unit operates in the same geographic area on a different frequency (or any Ka/Laser band), the alert **breaks through immediately**.
- **Directional Awareness:** On arrow-capable detectors (R8/R9/V1 Gen2), lockouts account for heading and signal direction to avoid suppressing opposing-direction traps.

### 5.3 BSM Filtering & K-Band Verifier

Modern vehicles with radar-based Blind Spot Monitoring (BSM) frequently emit K-band signals around `24.125–24.250 GHz`. RadarHUD includes:
- **BSM Manufacturer Filter Drawer:** Selectively suppresses known BSM frequency signatures from specific automakers while leaving legitimate K-band police frequencies untouched.
- **K-Band Verifier:** Analyzes signal stability, duration, and frequency drift to distinguish moving BSM emitters from stationary or approaching police K-band radar.

### 5.4 Quiet Ride, Auto-Mute & Garage Dead-Zone Muting

- **Low-Speed Quiet Ride:** Automatically mutes lower-priority radar audio below your chosen speed threshold (`Off`, `20`, `25`, `35`, or `45 mph`) so parking lots and drive-thrus stay peaceful.
- **Mute All Under Speed Limit:** Optionally suppresses alert audio whenever your GPS speed is at or below the posted speed limit.
- **Auto-Mute:** Automatically lowers alert volume after the initial alert chime (Standard defaults: `4s` for X/K, `10s` for Ka/MRCD).
- **Prompt Indoor Garage Mode & Street Latch:** Sustained detector or satellite GPS loss inside saved garage zones (`<= 15 mph`) arms Garage Mode promptly even when cached car/Wi-Fi location fixes continue, displays the **Garage Mode** badge in Free Drive, defaults saved garages to mute all bands (selectable in Settings, while unplanned road GPS loss leaves `Ka`/`Laser`/`POP` unmuted), holds the work-garage-safe **2-second** per-source outdoor solid-lock release (Phone GNSS, vehicle `CAR_LOC`, or detector GPS independently at any speed), latches saved garage addresses against perimeter street jumps across larger garage decks, and holds Home/Work driveway pins steady at `<= 5 mph`. When you park inside a covered garage or underground lot where GPS repeatedly drops out, RadarHUD offers a one-tap banner inside the Driving Session panel to save that spot as a **Garage Dead Zone**.

### 5.5 Non-Negotiable Safety Guarantees (Ka & Laser)

Certain safety invariants are strictly enforced across all modes, themes, and voice commands:
- **Ka-Band & Laser Cannot Be Locked Out:** Attempting to lock out a Ka-band or Laser alert via UI or voice command is safely refused so you never accidentally blind yourself to primary police enforcement bands.
- **Instant-On (IO) Ka Ghost Tail:** Brief Instant-On Ka bursts hold a **6-second Ghost Tail** on the HUD so you don't miss a quick 1-second trigger pull.
- **Threat Color Protection:** Critical threat colors (Ka/Laser crimson/amber, Risk >= 70 red, `END TRIP` red, live detector emerald) can never be hidden or washed out by any custom theme.

---

## 6. WzSabre Companion Integration

RadarHUD integrates with the separate **WzSabre (v2.3+)** companion app using local on-device Android broadcast IPC (no cloud proxy required):

- **Zero-Footprint Graceful Hiding:** If WzSabre is not installed on your device, RadarHUD automatically hides the lower-left `REPORT` pill on Android Auto and disables SABRE polling without errors or broken buttons.
- **7 Filterable Waze Alert Categories:** Independently toggle `Police`, `Speed Trap`, `Crash`, `Hazard`, `Roadwork`, `Weather`, and `Traffic Jam` in **Settings → Navigation & Overlays**.
- **Ahead-Corridor Filtering (`AheadFilter`):** Only alerts positioned ahead of your travel heading and within your active Highway/City corridor width trigger banners and voice prompts, eliminating alerts from parallel frontage roads or opposite highway lanes.
- **Two-Way Crowd Voting:** Confirm active traps (**`Still There`**) or clear gone hazards (**`Not There`**) via the Cockpit card, Android Auto Quick Actions, or hands-free Voice Commands. Hotspot dismissals sync live to Android Auto and reset cleanly at trip end.
- **Correlated Threat Escalation:** When a WzSabre Police/Speed Trap report coincides spatially with an active radar detector hit, RadarHUD upgrades the warning to a **Correlated Confirmed Threat** with priority visual and voice callouts.

---

## 7. Cockpit Themes, Pit Wall & Custom Theme Packs

### 7.1 Built-In Themes & Pit Wall Customizer

Access themes under **Garage → Cockpit Themes** (`GarageThemeSection`):

1. **Default Theme:** High-contrast obsidian navy (`#090E18`) with electric cyan accents (`#00E5FF`), Space Grotesk headers, and JetBrains Mono telemetry.
2. **Pit Wall Theme (Enthusiast Mode):** Motorsport pit-wall aesthetic (`#0B0D11`, amber `#F59E0B` accents, Ice White route line, `"STINT"` session title, pit-radio squelch pre-cue, and race-engineer TTS callouts such as *"Pit wall, Ka radar ahead"* and *"Marshals reported ahead"*).
   - **Pit Wall Race-Car Customizer:** Ephemerally replaces your map avatar with one of **5 Motorsport Race Classes** (without altering your saved Garage profiles), complete with **27 curated team liveries** and custom 1–2 digit car numbers (`0–99`):
     - **Open-Wheel Formula** *(Scuderia Red #16, Papaya Orange #4, Silver Arrow #44, Racing Bull Navy #1, British Racing Green #14, Alpine Blue #10, Stealth Carbon #88)*
     - **Stock Car** *(The Intimidator #3, The King #43, Rainbow Warrior #24, Yellow/Red Classic #22, Midnight Racer #9, Trackhouse Teal #1)*
     - **Endurance Prototype** *(Heritage Gulf #2, Truffle Pink #92, Rotary Charge #55, Martini White #17, Le Mans Tricolor #51, British Prototype #7)*
     - **World Rally Stage** *(Subie Blue & Gold #55, Alpine White/Red #4, Night Stage Dark #11, Gravel Yellow #33)*
     - **Grand Prix Bike** *(Factory Red #63, Racing Blue #20, Neon Green #10, Orange Repsol #93)*
   - Toggle **Pit Wall Race Car Avatar** off at any time if you want the Pit Wall HUD colors/audio while keeping your regular Garage car on the map.

### 7.2 Importing Custom `.zip` Theme Packs

RadarHUD supports **Universal Theme Engine v1** community theme packs (up to **10 custom themes** installed simultaneously):
- Tap **Import Theme Pack (`.zip`)** in **Garage → Cockpit Themes**.
- Each `.zip` pack contains a validated `theme.json` (`schemaVersion: 1`) with a unique lowercase `username.theme_name` ID and optional custom PNG top-down vehicle layers (`base`, `roofDown`, `sunroofOpen`, `stripes`, `alertFlash`) and short audio cues (`<= 500 ms` pre-cue, `<= 1000 ms` post-cue).
- Theme packs can customize UI surfaces, border width (`1.0–3.0 dp`), corner radius (`4–20 dp`), bundled fonts (`Inter`, `Space Grotesk`, `JetBrains Mono`), high-contrast route colors (`Electric Cyan`, `Ice White`, `Neon Mint`, `Electric Violet`), gauge trail/fill colors, session card title (up to 10 chars), custom TTS phrase templates, and 18 built-in procedural audio cue presets (e.g., `rwr_chirp`, `sonar_ping`, `pit_radio_chirp`, `cb_roger_beep`, `laser_zap`, `euro_hilo`).
- See `/THEME_SPEC.md` in the repository for the full theme creator specification.

### 7.3 Non-Themeable Safety Elements

All themes are strictly ephemeral and **never mutate your saved Garage profiles**. Furthermore, the theme engine strictly locks critical safety indicators so they remain instantly recognizable:
- Radar Ka / K / X / Laser threat colors
- High-risk enforcement score (`>= 70`) crimson alerts
- `END TRIP` button red styling
- Live detector connected emerald indicator

---

## 8. Hands-Free Voice Commands Reference

Trigger voice recognition from the Phone Map screen, Android Auto Destination Search, or Android Auto Quick Actions. RadarHUD parses commands locally first for instant zero-latency execution:

| Action | Example Spoken Phrases | Notes |
| :--- | :--- | :--- |
| **Mute Active Alert** | `"mute"`, `"mute radar"`, `"mute bogey"`, `"quiet"`, `"silence"` | Silences active radar & audio alerts |
| **Unmute Radar** | `"unmute"`, `"resume radar"` | Immediately restores radar audio |
| **Lockout False Alert** | `"lockout"`, `"mark false"`, `"false alert"` | Locks out active K/X alert; **safely refuses Ka/Laser** |
| **Confirm Road Alert** | `"still there"`, `"confirm police"`, `"thumbs up"` | Sends positive WzSabre confirmation for nearest alert |
| **Dismiss Road Alert** | `"not there"`, `"all clear"`, `"cop gone"` | Clears nearest WzSabre alert as no longer present |
| **Report Police Ahead** | `"report police"`, `"report speed trap"` | Submits a Police / Speed Trap report via WzSabre |
| **Drop User Mark** | `"user mark"`, `"drop mark"` | Sends a GPS User Mark TX command to Uniden R8/R9 |
| **Stop Navigation** | `"stop route"`, `"cancel navigation"` | Ends active route guidance while keeping radar active |
| **Navigate / Find Place** | `"navigate to <place>"`, `"drive to <place>"`, `"find nearest <place>"` | Searches and starts routing to the spoken destination |
| **Threat Summary** | `"threat summary"`, `"summarize radar"`, `"threat level"` | Reads back current corridor risk & active bogeys |
| **Spoken Drive Brief** | `"brief me"`, `"drive brief"` | Generates a quick spoken briefing (enhanced if Gemini key set) |
| **Save / End Trip** | `"save trip"`, `"end trip"` | Saves and closes the active trip log |
| **AI Co-Pilot Fallback** | Any other natural question | Routed to AI Co-Pilot if a Gemini API key is configured |

---

## 9. System Diagnostics & Support

RadarHUD provides robust system health monitoring, permission checklists, telemetry storage monitors, and troubleshooting support tools. Access system status and logs under **Settings → System Health**.

---

## 10. Data Storage, Backups, Exports & Privacy

RadarHUD enforces strict bounded FIFO (First-In, First-Out) storage limits so local data never grows unbounded on your phone:

| Data Store | Retention / Size Cap | Format & Export Location |
| :--- | :--- | :--- |
| **Downsampled Telemetry Log** | **25 MB** FIFO cap | Exportable via **Settings → System Health** or **Diagnostics** |
| **One-Button Diagnostic `.zip` Export** | User-triggered (SAF `ACTION_CREATE_DOCUMENT`, zero legacy storage permissions) | Remembered **Sanitized** (default) vs. **Full / Raw** modes with automatic secret redaction |
| **Offline Map Tile Cache** | **21-day** rolling TTL (**250–750 MB** limit) | Manage/clear in **Settings → Navigation & Map → Offline Map Tile Cache** |
| **Session Geospatial Exports** | **20 MB** FIFO cap | **GPX 1.1** & **GeoJSON** via **Diagnostics** |
| **BLE Diagnostic Ring Buffer** | **5 MB** FIFO cap | Shareable text/hex log via **Diagnostics → BLE Console** |
| **Saved Trips History** | **30 trips** FIFO (up to **5 pinned**) | View/pin/delete on **Cockpit** |
| **Crash Ring Buffer** | **3 slots** | Copy/clear in **Diagnostics** |
| **Heatmap & Lockout Backup** | User-triggered | Portable `.json` export/import in **Heatmap** |
| **Garage Profiles Backup** | User-triggered | Portable `.json` export/import in **Garage** |
| **OSM Speed/Red-Light Cameras** | Regional offline cache + Weekly Wi-Fi sync | Managed in **Diagnostics → OSM Traffic Camera Cache** (radius, Sync Now, optional Overpass URL & encrypted API key) |

---

## 11. Troubleshooting & FAQ

### My radar detector won't connect over Bluetooth
1. Confirm **Nearby Devices / Bluetooth** permission is granted in **Settings → System Health**.
2. Make sure your detector's Bluetooth radio is enabled (e.g., Uniden R8/R4 Bluetooth ON in detector menu; V1 Gen2 BLE active; V1 Gen1 connected to V1connection LE).
3. Close any other radar companion app (such as Highway Radar, JBV1, or R8 Companion) that may already hold an exclusive BLE GATT connection to the detector.
4. Open **Devices**, select your hardware type (or **Auto-Detect**), and tap **Scan**. On Android Auto, you can also tap the **Detector Status Pill** on the HUD to trigger an immediate 8-second scan.

### The Waze `REPORT` button is missing on Android Auto
- This is intentional behavior: RadarHUD automatically hides the `REPORT` pill whenever the **WzSabre** companion app is not installed. Once WzSabre (v2.3+) is installed and configured, the pill appears automatically.

### Why are some Settings or Garage buttons locked while driving?
- Above **5 mph**, RadarHUD engages its **Motion Safety Lock** to prevent distracted phone editing. If you are a passenger, tap **"I'm a Passenger"** in the dialog to unlock editing for the current session.

### Why don't I see the G-Force or Altimeter pod on my Android Auto screen?
Check three things:
1. Ensure you are in **Enthusiast Mode** (Standard Mode defaults the telemetry slot to `None`).
2. Verify **Settings → Appearance & HUD → Telemetry Gauge Slot** is set to `G-Force`, `Altimeter`, or `Both`.
3. On compact **800×480** head units (such as Ford SYNC 3), RadarHUD's **Tier 3 adaptive policy** automatically hides the telemetry pod to keep speed, speed limit, and turn instructions unobstructed.

### Why did my map switch from Satellite / TomTom traffic back to standard OSM maps?
- Satellite views, live Orbis traffic, and Matrix v2 ETAs require an optional **TomTom API Key** in **Settings → API Keys & Integrations**.
- If you already entered a key, you may have hit your TomTom free-tier daily quota. RadarHUD automatically falls back to OSM/OSRM until midnight UTC and resumes TomTom automatically once the cooldown clears. Check **Diagnostics → API & Tile Cache Health** for live cooldown status.

### How do I precondition my EV battery while still getting RadarHUD alerts?
- Search for your charger under **Android Auto → Map Layers → Route POIs → EV Charging**, tap the station, and select **`PREHEAT VIA GOOGLE MAPS`**. Google Maps will take over cluster routing to trigger your vehicle's HV battery heater, while RadarHUD's Foreground Service stays alive in the background for continuous radar detector and WzSabre voice alerts.

### Does RadarHUD track my location in the background when I'm not driving?
- **No.** RadarHUD does not request `ACCESS_BACKGROUND_LOCATION`. GPS tracking runs only while the app is open on screen or while the visible Foreground Service notification is running during an active drive or Android Auto session.
