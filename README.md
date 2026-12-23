# RadarHUD (`com.aistudio.radarhud.v8k2m`)

RadarHUD is an open-source (GPL-3.0) Android and Android Auto navigation, radar-detector telemetry, and driver situational-awareness cockpit built with Kotlin and Jetpack Compose.

> **Quick Install:** Download the latest signed APK and follow the Android Auto sideload guide in [`INSTALL_APK.md`](INSTALL_APK.md).

---


## Support the Project

RadarHUD is completely free to use as-is with no locked features or nag pop-ups. If you want to buy me a cup of coffee, you can send support via **PayPal** or **Zelle** to `radarhud@gmail.com`. Contributions go directly toward offsetting paid API key usage in Google AI Studio, especially when running **Carbon** passes after daily credits run out.
## Current Release: Build 112 (`112.11.21.2`)

- **112.11.21.2 Release (Build 112 — Phase 11.21.2 Road-Test Stability & Road Formatter Polish — Tag `v112.11.21.2` — `RadarAuto-v112.11.21.2.apk`):**
  - **Two-Tier Street & Shield Formatting:** Interstates stay shield-first (`I-287 E`), while US Highways, State Routes, and County Routes render street-first (`Boston Post Rd • [US-1 N]`, `Westchester Ave • [NY-119]`, `Bryant Ave • [CH-153]`); City Mode preserves the persistent current-street bar across shield extraction, route numbers are protected from house-number stripping, and `NEXT` / `THEN` pills ellipsize long names instead of dropping street text.
  - **Prompt Indoor Garage Mode & Street Latch:** Sustained detector or satellite GPS loss inside saved garage zones (`<= 15 mph`) arms Garage Mode promptly even when cached car/Wi-Fi location fixes continue, displays the Garage Mode badge in Free Drive, defaults saved garages to mute all bands (selectable in Settings, while unplanned road GPS loss leaves `Ka`/`Laser`/`POP` unmuted), holds the 2-second outdoor solid-lock release, latches saved garage addresses against perimeter street jumps across larger garage decks, and holds Home/Work driveway pins steady at `<= 5 mph`.
  - **OSM Overpass Sync, Stop Signs & MRCD Traffic Lights:** Compliant `RadarHUD` User-Agent and `Accept` headers with sequential `429`/`406` endpoint backoff, raised `>= 20 mph` directional stop-sign rolling-pass threshold so neighborhood rolling stops do not hide valid stop signs, and co-located traffic-light suppression restricted to actively rendered Red-Light Camera icons on the map.
  - **Intersection Turn Guard & Session Hygiene:** Pre-vertex incoming approach-bearing gate preventing premature `>= 35°` directional turn advances before completing the corner, idempotent vehicle-profile and map-theme transitions, and preserved session parsed-alert counts after clean BLE disconnect.
- **111.11.21.1 Release (Build 111 — Phase 11.21.1 — Tag `v111.11.21.1`):**
  - **One-Button Diagnostic `.zip` Export:** Play-compliant SAF export (`ACTION_CREATE_DOCUMENT`, zero legacy storage permissions) with remembered **Sanitized** (default) vs. **Full / Raw** modes and automatic secret redaction.
  - **Universal Road Formatter, Route Shields & Crossing Glyphs:** Interstate-first ordering with duplicate trailing cardinal stripping, non-Interstate street-first `[shield] N` badges on Android Auto and Phone (clean plain normalized fallback on native instrument clusters), deterministic whole-word abbreviations, US/Canada shield packs (capped at 2 concurrent shields), and silhouette-first Tunnel/Bridge crossing glyphs (including Tappan Zee Bridge / `TZB`).
  - **Session Band Pills Zero-Count Dash:** Displays `-` instead of `0` on empty `Ka`/`K`/`L`/`X`/`M`/`W` pills with locked tabular minimum widths across Android Auto and Phone.
  - **Garage Exit & Navigation Reliability:** Work-garage-safe 2-second per-source solid-lock Garage Mute release (Phone GNSS, vehicle `CAR_LOC`, or detector GPS independently at any speed), moving-speed (`> 5 mph`) city parallel-street blip rejection, directional turn-advance & watchdog protection, ETA remaining-time clamp, and `<= 150 ft` arrival-badge gating.
- **110.11.20.8 Release (Build 110 Hotfix — Tag `v110.11.20.8`):**
  - **Separate Parking Pin vs. Entrance Pin:** Keeps the indoor parked-spot pin and altitude separate from the street-side navigation Entrance Pin so returning to your car preserves the exact parked location.
  - **Pin Zone Street Override:** Optional street-name override in the Entrance Pin editor; leaving it blank defaults to `"Unknown"` inside no-GPS garages with instant real-road handoff on the first outdoor fix.
  - **No-GPS Garage Exit Cold-Start DR:** Seeds dead-reckoning departures with barometer altitude and keeps indoor breadcrumbs bounded until crisp outdoor GPS returns.
  - **Congested Motorway Guard:** Prevents residential street names and speed limits from bleeding onto the HUD during slow or stop-and-go highway traffic.
  - **Free-Drive EV Economy Persistence:** Retains EV efficiency readouts in Free-Drive after trip completion instead of resetting prematurely.
- **109.11.20.7 Release (Build 109 — Tag `v109.11.20.7`):**
  - **Address Formatting, Routing & Street Lock:** Refines address display formatting, TomTom routing and exit extraction, speed-limit query throttling on street unlocks, and favorite street-lock resolution during departure.
  - **Road Controls Sync Now Protection:** Manual **Sync Now** requests preempt in-flight background refreshes and protect cached road-control data from partial or interrupted overwrites.
  - **Garage-Exit Street Freeze & Stationary Cross-Street Hold:** Holds the departure street name smoothly during garage exit with post-turn refresh, prevents cross-street jitter while stopped at intersections, and improves interchange target disambiguation.
- **108.11.20.6 Release (Build 108 — Tag `v108.11.20.6`):**
  - **Routing & GPS-Loss Improvements:** Introduces the Outdoor Multi-Route Upgrade gate, advanced cross-street handling and navigation formatters, improved detector GPS-loss handling in the foreground service, and updated `INSTALL_APK.md` sideload instructions.
- **107.0.0 Release (Tag `v107.0.0`):**
  - **Build 107 Release Baseline:** Confirmed `versionCode = 107` / `versionName = "107.0.0"` release consolidating Phase 11 features—Share Intel Mode (`0.25° × 0.25°` privacy-scrubbed regional packs), Enthusiast Driver's Route (twisty routing on initial routes `> 5 mi`), directional stop-sign auto-ignore, streamlined 10-accordion Settings with motion-lock safety and `250–750 MB` offline map tile cache controls, and routing, BLE, and EV stability improvements.
- **106.11.20.5 Release (Phase 11.20.5):**
  - **Additive OSM Camera Sync & Sync Now Feedback:** OSM camera sync is now additive-by-default (fail-closed with an optional **Replace** mode), while Road Controls **Sync Now** bypasses throttling and shows live busy/completion feedback.
  - **HUD & Layout Polish:** Adds an Altimeter/G-Meter migration guard, `HOTSPOT AHEAD` narrow-screen letter-spacing fit, and compact **About** & Help Guide layout polish.
- **105.11.20.4 Release (Phase 11.20.4):**
  - **Share Intel Mode:** Regional `0.25° × 0.25°` grid-based community intel packs with automatic privacy scrubbing, export/import preview before applying, 1-tap **Remove Imported Pack** (per-`packId`), and strict `Ka` / `Laser` / `POP` protection (never locked out or suppressed).
  - **Enthusiast Driver's Route (Twisty Routing):** Automatically evaluates scenic/twisty routing options on initial route plans longer than `5 mi` with bounded detour caps and a live steering-wheel badge/pill across route overviews.
  - **Directional Stop-Sign Auto-Ignore & Unified Settings:** Directional stop-sign auto-ignore reduces non-relevant cross-street pins, **Settings** is unified into 10 accordions with collapsed sub-accordions and non-destructive Custom/Standard toggles, Projection-Only Passenger Motion Lock gates edits above `5 mph`, and offline map tile cache controls support selectable `250–750 MB` limits.
  - **Map, Routing, BLE & EV Stability:** RLC icons replace co-located traffic light icons, arrival and forward route-tail guards fail closed, screen-off BLE pairing/scan recovery is fixed, and EV efficiency displays smooth `Avg -.- • Ins -.-` placeholders before data arrives.
- **104.11.20.3 Release (Phase 11.20.3):**
  - **Routing & Maneuver Accuracy:** Along-route arrival and final-approach house-number guards prevent premature arrival when turns remain, split-junction maneuver progression checks turn alignment, entrance-pin origin snapping respects a 12 mph ceiling, reroutes preserve traversed route tails cleanly, and active-route traffic light icons cluster at ~50 m (stop signs at ~22 m) for display clarity.
  - **GPS-Loss-Only Garage Mode:** Saved garage mute zones activate only when indoor GPS signal is degraded or lost (keeping indoor 15/17 mph exit thresholds and 2.5 s spike-hold protection), remain unmuted under crisp outdoor GPS, and auto-release after consecutive crisp outdoor fixes.
  - **Android Auto & Phone Map Polish:** Android Auto favorites and startup chips route via Entrance Pins with rooftop/entrance deduplication, hotspot dismissals sync live to Android Auto and reset cleanly at trip end, omnidirectional lockout rings display full 360° coverage when heading-match is off, Android Auto road-control icons center inner artwork cleanly (~70% of the halo) across head-unit densities, and map surfaces improve marker/label reuse and pan auto-recenter timing (20 s moving / 150 s stationary).
  - **Breadcrumbs & Background Reliability:** Turn-aware breadcrumb capture, continuous active-session retention, and per-segment gap/jump splitting eliminate diagonal chords across both Android Auto and Phone maps; background hardening preserves Android Auto vehicle identification alongside unwhitelisted Bluetooth accessories, cleans up parked pins when expired guest profiles are pruned, preserves Waze-on-Heatmap globally across Standard and Enthusiast modes, and improves audio cue, plugin IPC, and tunnel dead-reckoning stability.
- **101.11.20 Release (Phase 11.20A):** OpenStreetMap/Overpass-backed Road Controls (pluggable source provider, dedicated `10 / 15 / 25 mi` radius, 7-day Wi-Fi refresh, passive GPS learning retired, RLC/MRCD sync retained); Phone Heatmap revamp with collapsed **Verified/Manual Road Controls**, **Auto-Mute Suggestions**, and **Mute Zones** accordions, zoom-gated (`>= 16.5`) long-press Add/Hide overrides with a `25 m` resolver and guarded Delete & Ignore dialog, list-to-map focus, and tappable SABRE corridor circles; **Settings** 3-accordion split (**Navigation & Map**, **Cameras & WzSabre** with collapsed **Waze Filters** sub-dropdown, and **Road Controls**, balanced 4/4 unfolded layout with Standard/Enthusiast parity); and Phone Map 7-day `#22D3EE` breadcrumbs, `120 ft` (`36.6 m`) Home parked-pin UI suppression, zero-overlap bottom row, and `< 400 dp` slab-screen polish.
- **100.11.19.5 Release:** Android Auto ETA fit, garage/driveway street-lock, alert-flicker buffering, and reroute tail-continuity polish update featuring compact `a`/`p` 12-hour meridiem formatting (`0.85x`) with constrained `etaContainer` monospace text fitting to eliminate left-clipping on long ETAs (`2h 59m • 12:59p`); garage & long-driveway street locking (`60 m` corridor radius, bare-locality rejection, garage mute-zone street fallback & house-number promotion, `> 8 mph` release & follow-camera auto-resume); `2.5 s` `SecondaryAlertClearBuffer` anti-flicker hold for secondary bogeys and Waze/road hazard banners with instant replacement, primary-promotion deduplication, and immediate clear on dismissal/disconnect/teardown; and preserved traversed route tails with `<= 140 m` seam bridging and shared-stem deduplication across same-destination reroutes/detours (resetting cleanly on new destinations).
- **99.11.19.4 Release:** Garage departure & map-entry stability update featuring zero-accuracy `CAR_LOC` normalization, `15 mph` Garage Mute exit hysteresis, `8 s` BLE mute TX cooldown, and Cold-Start Parked-Pin departure escape (`> 60 m` or `> 8 mph`); automatic Android Auto follow-camera recovery on garage exit, clean Favorite/Garage street-lock release on departure, and Entrance Pin trip-start origin snapping (`<= 12 mph` / Garage Mute); unobstructed `Street | Satellite / Hybrid` toggle (moved to bottom-start), adaptive Emerald/Cyan teardrop Parked Car Pin with tap-to-focus, 1 Hz compact live car icon, `28 dp` dark-halo road-control markers, persistent floating Breadcrumbs toggle pill, and touch-locked pan-to-aim Entrance Pin picker with `"lat, lon"` paste; ~1.5x (`28 dp`) dark-halo AA Stop Sign / Traffic Light markers locked upright, restored `am`/`pm` 12-hour suffixes (`0.85x`), and full 12h/24h clock parity across AA and Saved Trips; Telemetry CSV/JSON exports default to `Last 24h` newest-first, continuous hysteresis climb/descent tracking across Live/Trip 1/Trip 2 with restart-safe peak preservation, accurate parked/fallback accelerometer status, and automatic routine BLE heartbeat pruning.
- **98.11.19.3 Release:** Smooth Android Auto motion and mute-priority logic update featuring single-source `CAR_LOC` arbitration (2-second freshness window suppressing Phone GNSS ping-pong), ~30 fps lockstep pose interpolation, and throttled map overlay rebuilds; mute-reason priority ladder (`User Tap > Garage/GPS Loss > Lockout > Under Speed Limit > Quiet Ride > Detector Mute`) with a 1.5-second hysteresis latch; Geofence Garage Mute triggering at `<= 12 mph` inside saved zones (retaining mute on crisp GPS fixes with `15 m` exit hysteresis), 1-tap `150 m` Garage Mute Zone toggle in saved Favorites (gated above `5 mph`), `60 m` Favorite street-name lock, and bare state-name prefix stripping; global 12h/24h Time Format toggle below Imperial/Metric, compact 3-line Android Auto active-trip nav card (`15m • 6:54a` / `06:54`, title-case `Avg` / `Ins`), `Tight` highway follow-zoom default (one-time migration preserving user overrides), and `20+` HUD hotspot count badge cap.
- **97.11.19.2 Release:** Uniden & Valentine One hardening and Android Auto viewport polish update featuring BLE scan recovery (`SCAN_FAILED_ALREADY_STARTED`), preferred detector MAC persistence, and strict Uniden vs. Valentine One adapter isolation; unified live and disconnected detector status labels (`V1 LIVE`, `R8W LIVE`, `NO R8`, `NO V1`, `NO DETECTOR`); compact Android Auto viewport support with single-row `SESSION` bar on shorter displays, auto-hiding `SESSION` during active radar alerts with a 6-second restore cushion, and progressive `MUTED` badge fit; global Phone Alert Card Size (`Standard`, `Large`, `XL`), muted-gray alert styling, laser timed auto-mute exclusion, and cleaner Cockpit laser display; Uniden R4/R8/R8W/R9W laser jammer & protocol parity, movement-gated auto-lockout learning (`>= 5 mph` and `>= 50 m`), and Valentine One Gen1/Gen2 bar calibration, mute detection, and reconnect hardening.
- **95.11.19 Release:** Uniden laser & mute-sync refinement update featuring bench-verified **R4/R8/R9W laser protocol** with LIDAR Gun IDs (`LTI 20/20` / `Stalker`), Pulse auto-disarm and **Receive-Only** (`-1`) state handling, **4-second post-mute silence holdover** to prevent TX noise bleed, silent R8 front-panel mute synchronization, and plain Uniden laser HUD rendering (suppressing signal bars and arrows while preserving V1 Gen2 laser detail).
- **91.11.18 Release:** Live EV efficiency & navigation polish update adding Trip Avg + rolling Recent `mi/kWh` (`km/kWh` in Metric) readouts across Android Auto and Phone Cockpit, cached route EV arrival estimates across 1-second route overview updates without flickering, enlarged `25sp` Android Auto alt-route pills with signed `+/- X.X%` energy deltas and dimmed overview heatmaps rendered underneath the pills, per-profile **Highway Follow-Zoom** (`Wide` default vs. `Tight` `14.8` floor across `45–50 mph` when Speed Auto-Zoom is enabled), full non-BSM `SESSION` band-counter parity (including locked-out and Quiet-Ride hits once per encounter), `< 10 mph` driveway street-switch debouncing (`>= 2.5 s` / `>= 25 m` with `20 m` route-start preference), 3-decimal GHz hotspot formatting (`24.119 GHz`), persisted OSM camera sync logs, and **Vortex** / **RDForum** attribution inside `About → Mapping & Alert Credits`.
- **89.11.16.1 Release:** Road-test & EV route/summary refinement pass featuring single-tick cold-start & garage-exit max-speed spike clamping, spatial speed-limit caching with `55 -> 65 -> 55` blip debouncing and instant road-change updates, residential house-number refresh on street turns and `< 25 mph` driving, unified EV `mi/%` consumption with larger Android Auto ETA/delta pills, per-route arrival projections (`⚡ -X% • Y%` on AA route cards, `⚡ ~X% used • Y% arrival` on phone route suggestions, and `⚡ X% used` on trip summaries, hidden automatically on ICE/hybrid vehicles), mid-route `< 300 ft` turn preview preservation, `I-95 S` shield deduplication, compact `MRCD 24.1 • 7×` hotspot banners, immediate instrument cluster `updateTrip()` flushes on step changes, anti-ping-pong BLE mute arbitration (`>= 1,500 ms` TX cooldown + `RDrespNAK` backoff) with Quiet-Ride (`6`) GPX parity and clean R8w teardown, smooth monotonic GPX tracks across `<= 120 s / <= 25 m` stops, live `TRIP_1`/`TRIP_2` rollover with garage-exit altitude clamping, and persisted OSM camera sync logs.
- **Garage Starter-Car Tip:** RadarHUD pre-loads a **Vapor Blue Mustang Mach-E** as a ready-to-use example car so new users can use, customize, or test with it right away (EV readouts never apply to ICE vehicles). After pairing or adding your own car in **Garage**, toggle **Keep in Garage** on, move it to **#1** with **↑ / ↓** for standalone launches, and optionally delete the example starter car anytime via **1.5-second hold-to-forget**.

- **88.11.16 Release:** EV battery/range & dynamic arrival estimation (`CarHardware` Free-Drive + compact `⚡ %` active-trip AA readout, low-energy escalation, `< 50 mi / < 80 km` Amber and `< 20 mi / < 32 km` Red alert tiers, and collapsible Garage EV setup + Phone Cockpit cards), quick reroute `60 s / 300 m` rejected-corridor expiry & straight-ahead ETA guard, `< 1.5 mph` stationary breadcrumb drift suppression with monotonic distance-proportional GPX/polyline timestamps, `<= limit - 2` / `>= limit + 3` (`2,000 ms` dwell, `1,500 ms` cooldown) speed-limit auto-mute hysteresis with `10 s / 150 m / <= 35°` MRCD in-motion coalescing, R8w non-alert `4d3f832c` / `c05217f8` frame silencing + startup GATT deduplication, and trip-scoped WzSabre dismissal across polls with grayed-out map pins until passed (`> 150 ft`).
- **Zero-Key Out-of-the-Box Navigation & Telemetry:**
  - **Map Tiles:** OpenStreetMap and CARTO dark/light vector-raster tiles with a 21-day offline disk cache, automatic lifecycle/Android Auto pause gating, and pooled marker/drawable rendering.
  - **Search & Turn-by-Turn Routing:** Nominatim geocoding/reverse-geocoding and OSRM turn-by-turn route geometry with automatic rerouting, instrument cluster navigation metadata, and warning-only **Free OSRM** fallback notices when live traffic routing or toll/highway avoidances cannot be guaranteed.
  - **Weather & Environmental Layers:** Open-Meteo ambient weather, sunrise/sunset headlight state, and RainViewer precipitation radar tiles.
  - **Traffic Cameras & Road Controls:** Speed and Red-Light Camera proximity alert toggles live in **Settings → Map, Cameras & Navigation**, backed by automatic regional OpenStreetMap camera cache refreshes (`25 / 50 / 100 mi` radius, Weekly Wi-Fi Auto-Refresh) merged with live WzSabre cameras when installed.
- **Optional Bring-Your-Own-Key (BYOK) Upgrades:**
  - Enter personal free-tier API keys directly in **Settings → API Keys & Services** (encrypted on-device via Android Keystore `EncryptedSharedPreferences` in `ApiKeyVault`) or via `.env` at build time:
    - **TomTom API Key (`TOMTOM_API_KEY`):** Unlocks `Satellite` and `Hybrid` map views, TomTom turn-by-turn routing, and live traffic flow/incident overlays with automatic per-endpoint quota cooldown fallback to OSM/OSRM.
    - **Google Gemini API Key (`GEMINI_API_KEY`):** Unlocks AI Copilot threat briefings and natural-language voice report tagging via direct Gemini REST (`generativelanguage.googleapis.com`).
- **Multi-Detector Bluetooth Low Energy (BLE) Telemetry:**
  - Native GATT adapters for **Uniden R4 / R4W / R8 / R8W / R9 / R9W** (with R9W 8-slot dual-antenna parsing, `<= 3 MHz` / same-Gun-ID deduplication while retaining strongest signal & locked-out/`JAMMING` state, radar slot 0/4 empty 9th-field guard, and R4/R4W directional arrow omission) and **Valentine One Gen2** (`V1Gen2Adapter` with direct bond-free connectable discovery), plus **Auto-Detect** mode.
  - Live band (`Ka`, `K`, `X`, `Laser`, `MRCD`, `Gatso`), GHz frequency readout, signal strength bars, directional arrows, MRCD `+5000` MHz hardware mute memory (`BTreqMMEM:1` / `BTreqMMEM:0` unlock), dual `BTdnGDEND`/`BTdnSDEND` & `RDrptMUTE`/`RDrptMMEM` response decoding, `1,250 ms` returning-lockout (`1 -> 3`) anti-flash cache, Quiet-Ride (`6`) mute-TX block, and GPS stationary false-alert auto-lockout learning (`Ka`, `Laser`, and `POP` remain permanently protected).
  - **Laser Jammer Status & One-Way Disarm (`BTreqMUTE:4`):** Detects connected laser jammers on 9-field `LASER` frames, displays `JAMMING`, `DISARMED`, or `RECEIVE ONLY` (`RCV ONLY` on compact Android Auto cards) with LIDAR Gun IDs (`DragonEye` variant normalization) and R9W front/rear laser arrows, tracks physical-button changes, and provides a prominent one-way **DISARM** control (tap card or button) transitioning to **MUTE** (re-arming stays strictly physical-detector-only).
  - **Driver Mode Isolation & Enthusiast Tuning:** **Standard Driver Mode** uses calibrated defaults (`150 m` lockout radius, `45°` heading cone, `6 s` IO Ka ghost tail); **Enthusiast Mode** unlocks granular sliders for lockout radius (`100–300 m`), heading cone (`20°–60°`), and IO Ka ghost-tail hold (`0–10 s` / `Off`) with live `IO HIT • Xs` / `IO • Xs` HUD countdown badges.
- **Heatmap Analytics & Room v7 JSON Backup / Restore:**
  - **Heatmap → Export / Import JSON** supports both **Curated** backups (manual lockouts, GPS-loss mute zones, and user road-control edits) and **Full** backups (also preserving auto-learned lockouts and cached OSM cameras) with timestamped 3-tier conflict merging while strictly excluding Keystore secrets (`ApiKeyVault`).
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

## Gradle Build

RadarHUD compiles from a single unified `src/main/` source tree with no `productFlavors`, controlled via `BuildConfig.IS_PLAY_STORE` inside `defaultConfig`:

1. **Default Build (`BuildConfig.IS_PLAY_STORE = false` — GitHub / XDA / Google AI Studio):**
   - Full custom edge-to-edge Android Auto HUD overlay renderer alongside an optional Play-Compliant Android Auto layout preview toggle.
   - Build & test tasks: `./gradlew :app:assembleDebug` or `./gradlew :app:testDebugUnitTest`
2. **Play Store Compliance Build (`BuildConfig.IS_PLAY_STORE = true`):**
   - Activated via `-PisPlayStore=true` or the `IS_PLAY_STORE=true` environment variable while keeping `defaultConfig` (`applicationId`, `namespace`, and `signingConfigs`) intact.
   - Locks Android Auto to the Google Play-compliant `NavigationTemplate` layout (`playCompliantAaLayoutEnabled = true`) and disables internal replay/injection test harnesses.
   - Build & test tasks: `./gradlew :app:assembleDebug -PisPlayStore=true` or `./gradlew :app:testDebugUnitTest -PisPlayStore=true`

---

## Build & Install Your Own Copy (Google AI Studio + Android Auto)

Because Android Auto restricts projection apps to packages installed through Google Play, the cleanest way to run your own build (and customize it) without sideloading hacks is to fork this repository, compile it in Google AI Studio, and install it via your own Google Play Console **Internal Testing** track.

### Prerequisites
* A free **GitHub** account
* Access to **Google AI Studio**
* A **Google Play Developer account** (one-time $25 registration fee) — required only for the private Internal Testing track so Android Auto recognizes the install natively

### Steps (Works Directly on an Android Phone)
1. **Fork this repository:** Tap **Fork** at the top of this page to create your own writable copy on GitHub.
2. **Open Google AI Studio:** Go to `aistudio.google.com/apps` in Chrome (enable **Desktop site** if you are on a phone).
3. **Import your fork:** Tap the **`+`** button in the Build prompt box → **Import from GitHub**, authorize GitHub, and select your forked repository. Wait for the initial Android build to finish.
4. **Set a unique `applicationId` (Required):** Google Play rejects duplicate package names across all accounts, including private Internal Testing tracks. In the AI Studio chat box, run:
   > Change `applicationId` in `defaultConfig` inside `app/build.gradle.kts` to `com.yourname.radarauto` (keep `namespace = "com.example"` and all Kotlin package folders unchanged), then rebuild to verify.
5. **Sync to your fork (Optional):** Under **Settings → GitHub**, link to your fork so you can keep backups and pull future upstream updates.
6. **Publish to your Play Internal Testing track:** Open **Settings → Publish → Publish to Play Store** and sign in to your Google Play Developer account. AI Studio signs the build automatically and pushes it to your **Internal testing** track (no Google review required; live in minutes).
7. **Install on your phone:** Open Google Play Console → your app → **Testing → Internal testing**, add your own Gmail address to the tester list, and open the opt-in link on your phone to install from Google Play.
8. **Configure optional API keys (BYOK):** Core radar telemetry and free OSM/OSRM navigation work out of the box with no keys. To enable optional TomTom traffic/routing or Gemini AI Co-Pilot, open the app and go to **Settings → API Keys & Integrations** to paste your own keys (stored locally with Android Keystore encryption), or supply `TOMTOM_API_KEY` and `GEMINI_API_KEY` in `.env` / AI Studio Secrets before compiling.

> **Note on public Play Store listings:** Keep personal builds on your **Internal testing** track. Submitting a minimally modified fork to public Play Store Production will trigger Play's repetitive-content and Android Auto manual reviews.

## Quick Start & Local Build

1. Clone the repository. No API keys or `google-services.json` file are required to build or run:
   ```bash
   cp .env.example .env
   ./gradlew :app:assembleDebug
   ```
2. *(Optional)* Add your personal `TOMTOM_API_KEY` or `GEMINI_API_KEY` to `.env`, or enter them at runtime inside **Settings → API Keys & Services**.
3. *(Optional)* See [`app/google-services.json.example`](app/google-services.json.example) if configuring an optional private Firebase project; the build ignores missing `google-services.json` automatically.

---

## Privacy & License

- **Privacy Policy & Data Safety:** See [`PRIVACY.md`](PRIVACY.md) for details on local-only Room/DataStore/EncryptedSharedPreferences storage, bounded FIFO logs (25 MB telemetry / 20 MB session GeoJSON & GPX `.txt` exports / 5 MB BLE ring buffer), and Google Play `ACCESS_FINE_LOCATION` foreground service compliance.
- **License:** Released under the [GNU General Public License v3.0 (GPL-3.0)](LICENSE).


## Building from Source
- Build the debug APK/bundle with `./gradlew :app:assembleDebug`.
- If building outside a fresh Android Studio setup, ensure a `debug.keystore` is present.
