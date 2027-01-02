# RadarHUD

**A calm, high-awareness Android & Android Auto cockpit for radar detector users and everyday drivers.**

RadarHUD brings your Bluetooth radar detector, laser jammer status, turn-by-turn navigation, traffic-camera and road-control awareness, and vehicle telemetry into one glanceable screen. It was built to go beyond basic low-speed muting—silencing routine false-alert clutter while fusing live RF hardware, crowd alerts, and intersection intelligence so real threats and driving decisions stand out.

**Current Release:** `v122.11.21.12` (Build 122, `versionCode = 122`, package `com.aistudio.radarhud.v8k2n`) • **Platforms:** Android 8.0+ & Android Auto • **License:** [GPL-3.0](LICENSE)

> **Public Beta Status:** RadarHUD is actively road-tested every day—primarily on **Ford SYNC 4A** (15.5") paired with a **Uniden R8w**, alongside compact **800×480 SYNC 3** head-unit layouts. Head units, vehicles, and detector setups vary widely, so real-world drive feedback, bug reports, and hardware compatibility notes are always welcome!

---

## Getting Started & Installation

### 1. Pre-Play Store Sideloading (Android Auto)
Download the latest signed APK from [**GitHub Releases**](https://github.com/Nygman212/Radar-Auto/releases/latest) and follow the step-by-step guide in [**`INSTALL_APK.md`**](INSTALL_APK.md).

Because Android Auto checks the package installer source before showing third-party apps on a car display, install the APK using **KingInstaller**, `adb install -i com.android.vending`, or **UnknownAuto** (and enable **Unknown sources** in Android Auto Developer settings) so RadarHUD appears in your car's launcher. All GitHub Release APKs share package ID `com.aistudio.radarhud.v8k2n` and the same signing key for seamless in-place updates (with one-file `.zip` migration across `v8k2m -> v116 bridge -> v8k2n` documented in [**`INSTALL_APK.md`**](INSTALL_APK.md)).

### 2. Build From Source (or Google AI Studio)
RadarHUD compiles from a unified single-variant Gradle project with **zero API keys and no `google-services.json` required**:

```bash
cp .env.example .env
./gradlew :app:assembleDebug
```

- Run `./gradlew :app:testDebugUnitTest` to execute the unit test suite.
- Optional build-time keys can be placed in `.env` (see [`.env.example`](.env.example)) or entered anytime at runtime in **Settings → API Keys & Services**.
- An optional [`app/google-services.json.example`](app/google-services.json.example) is included for private Firebase setups; the build ignores missing Firebase configs automatically.
- **Want your own Play Store Internal Testing build?** You can fork this repo, import your fork into Google AI Studio, set a unique `applicationId` in `app/build.gradle.kts`, and publish privately to your own Google Play Console **Internal testing** track so Android Auto recognizes the install natively without sideloading tools.

---

## What's Live in `v122.11.21.12`

### Supported Hardware & Companion Feeds
- **Uniden Bluetooth Detectors (`R4`, `R8`, `R9`, and `R4w` / `R8w` / `R9w`):** Native BLE telemetry with live band, GHz frequency, signal bars, directional arrows (with automatic 360° omnidirectional styling on `R4`/`R4w`), two-way mute synchronization, hardware lockouts, remote User Marks, and **1-tap one-way laser jammer disarm** (displays `JAMMING`, `DISARMED`, or `RECEIVE ONLY` plus LIDAR Gun IDs; re-arming stays strictly on the physical detector).
- **Valentine One Gen2 & Gen1 ESP:** Bond-free BLE discovery for **V1 Gen2** (and **V1 Gen1** via V1connection LE) with bogey counters, directional arrows, junk/K-Verifier filtering, and V1 Analyzer modes.
- **Standalone GPS Mode (Non-BLE Detectors):** Full turn-by-turn navigation, cameras, road controls, crowd alerts, and GPS lockout guidance for drivers running standalone or non-BLE detectors (such as the Uniden R7).
- **External Laser Jammers & Optional WzSabre:** Parallel BLE support for external laser jammers, plus local on-device crowd alerts (police, speed traps, hazards, accidents, roadwork, weather) with **`±2 mph` speed-tier polling hysteresis** when the optional **WzSabre** companion app is installed—automatically hiding the Android Auto `REPORT` button when WzSabre is absent, and streamlining Phone **Heatmap** source-filter chips (hiding the standalone Radar chip when Waze-on-Heatmap is off while showing `All Alerts` and `SABRE` chips when enabled).
- **Android Auto Vehicle Integration:** Uses your car's built-in GPS, speed, and EV battery/range sensors where exposed by the head unit, falling back smoothly to phone GPS whenever needed.

### Quiet Ride & Fail-Safe Protection
- **Speed-Based Quiet Ride & Auto-Mute:** Low-speed quiet thresholds, optional mute-under-speed-limit with hysteresis, per-band auto-mute timers, and automaker-specific BSM K-band filtering.
- **Smart K & MRCD False-Alert Lockouts:** Manual and movement-gated automatic GPS lockouts for recurring false K/X/MRCD sources, bound to narrow frequency windows so real radar on a different frequency breaks through immediately.
- **Automatic Indoor Garage Mode & Fast 3–5s Outdoor Release:** When GPS drops inside a saved home or work garage at low speed, RadarHUD promptly silences stray indoor alerts while keeping multi-level concrete parking decks muted, then releases saved Garage Mute within 3–5 seconds upon exiting into open sky using confirmed outdoor satellite sky-lock and corroborated vehicle departure fixes—without waiting on slow windshield-detector cold GPS locks.
- **Fail-Open Safety Guarantees:** **`Ka`, `Laser`, and `POP` are permanently protected**—they can never be locked out on the road, silenced by timed auto-mutes, muted by unplanned road GPS loss, or suppressed by imported community packs. Brief Instant-On Ka hits hold a configurable ghost tail so quick trigger pulls don't vanish before you glance over.

### Road-Smart Navigation & Verified Intersection Intel
- **Turn-by-Turn Navigation, Cleaner Turn Cards & Route Shields:** Immediate active-navigation street tracking across turns, speed-limit shifts, and highway ramps; automatic 75-meter Free-Drive parked address refresh so starting street numbers do not linger after driving away; clean `NEXT` / `THEN` maneuver phrasing with fixed fork callouts, cleaned parenthesized exit/signage tokens, deduplicated co-signed US/State highway shields (such as `US-9W`), Tappan Zee Bridge naming, Interstate-only shield-first ordering, parkway `[EXIT]` badges, street-first county route shields, and duplicate street-echo removal on short final arrival legs while keeping exact destination house numbers visible; plus an Enthusiast **Twisty / Driver's Route** option on trips over 5 miles.
- **Compact Trip Pill ("Thin Nav") & Per-Mode ETA Deadbands:** Optional 1-line turn-card compaction during steady cruise (off by default in **Settings → HUD, Gauges & Timing**) with automatic turn-approach wake hysteresis, a 5-second new-leg hold, full-card expansion on high-priority alerts, a parked/low-speed (`<= 5 mph`) status-badge quick toggle, and independent **`±2` / `±3` / `±5 min` Quick Reroute / ETA Deadband** chips per driver mode.
- **Quick Reroute `+/-` ETA Delta Badges, Prompt Clearance & Post-Disconnect Walk Guard:** Route alternatives and 1-tap **Quick Reroute** cycles display signed green (**`-X min`** faster) and amber (**`+X min`** slower) ETA delta badges outside your chosen deadband (staying neutral inside the deadband), faster-route prompts maintain dynamic top and right-alert clearance so live alert cards stay unobstructed, and disconnecting from Android Auto freezes `< 3.5 mph` foot-walk reroutes and auto-ends remaining `< 1.0 mi` tails after 3 minutes while keeping vehicle-Bluetooth and standalone phone drives active.
- **Traffic Lights, Street-Matched Stop Signs & Faster OpenStreetMap Syncs:** OpenStreetMap-backed road controls within 0.5 miles enriched with parent-street names and road classes to filter out parking-lot and driveway stop bars along main arterials while rescuing T-junction and off-route detour stop signs (preserving traffic-light priority at signalized junctions), holding active stop-sign icons through the stop line, and capping distant forward clutter; plus compact **`RED LIGHT`** / **`SPEED CAM`** alert cards, two-pass behavioral stop-sign auto-hide (passed twice without stopping above `5.5 mph`, resetting after a valid stop and keeping manually locked pins protected), and faster North America & global OpenStreetMap syncs using exact tag filters, a prioritized North America Overpass server with automatic international fallbacks, and hardened error handling so cached cameras and road controls stay protected during mirror hiccups.
- **MRCD-Verified Red-Light Cameras:** Repeated confirmed MRCD radar passes at a signalized intersection promote it to a verified Red-Light Camera with a verified map ring. Live MRCD radar wins with a crisp crimson **`RLC`** HUD badge instead of double-chiming, and you can tap **"Not a Camera"** (or **"Restore Camera"**) while parked if an intersection only uses a standard radar traffic sensor.
- **Smooth Long-Drive Maps & Phone Thermal Saver:** Tuned Android Auto map and heatmap smoothness for long drives, plus an automatic phone-map thermal saver during active Android Auto projection with a 1-tap **60-second wake** button whenever you want to glance at the phone map.
- **Tunnel & Underground Garage Exits:** Barometer-seeded dead reckoning, separate indoor **Parking Pin** vs. street-side **Entrance Pin**, and steady street-name latching keep exits smooth until crisp outdoor GPS returns.

### EV Telemetry, Gauges & Multi-Car Garage
- **EV Arrival & Efficiency Estimates:** Live trip average and recent efficiency (`mi/kWh` or `km/kWh`), per-route arrival battery projections with signed energy deltas, low-range alerts, and **Preheat via Google Maps** charger handoff (triggering vehicle battery preconditioning while RadarHUD keeps running radar and voice alerts in the background).
- **Calibrated G-Force & Altimeter Gauges:** Full-bleed G-meter and barometer-fused altimeter with `Live (L)`, `Trip 1`, and `Trip 2` peak modes—blocking false peak G-force spikes from handling the phone while parked and unprojected, and automatically adapting across wide head units (side-by-side), mid-width displays (tap-to-swap), and compact 800×480 screens (auto-hidden for clarity).
- **Standard vs. Enthusiast Modes:** **Standard Mode** keeps defaults clean with simple master switches; **Enthusiast Mode** unlocks frequency readouts, granular tuning, Twisty Route, Pit Wall themes, and Performance benchmarks (0–60, 1/4 mile, braking runs). Complex settings lock automatically above 5 mph on Android Auto, with a passenger override when someone else is using the phone.
- **Multi-Car Garage, Adaptive AA Screen Geometry, Smooth Heading-Up Car-Position Glide & Custom `.zip` Themes:** Per-vehicle profiles with Bluetooth auto-switching, 16+ customizable top-down avatars (plus a ready-to-use Vapor Blue Mustang Mach-E starter car you can customize or remove anytime), automatic Android Auto geometry adaptation for rectangular, right-wing/teardrop, slanted/trapezoid, and circular/4-corner car displays with per-car **Advanced AA HUD & Dialog Trims**—including edge trims, dialog X/Y offsets, shareable copy/paste presets, and a parked/passenger-gated **Heading-Up Car Position** slider (`50%–80%`, default `68%`, saved across Garage and Master Backups) with speed hysteresis, smooth cubic ease-in-out camera gliding between the centered stationary view and the forward-look moving position across Android Auto and phone maps (resetting smoothly when stationary, panning, in North-Up mode, in Route Overview, or on Arrival Debrief), and a parked **`Preview Slide`** button to preview the slide down, pause, and float back to center—plus built-in themes and shareable custom `.zip` theme packs; see [**`THEME_SPEC.md`**](THEME_SPEC.md).
- **Push-to-Talk Voice Commands, `< 8 s` Alert Recap & Native Android Auto `NAVIGATE` Handoff:** Explicit push-to-talk (never always-on) voice control featuring a spoken **`< 8 s` 5-Minute Alert Recap** (`"What did I miss?"` / `"Alert recap"`, summarizing up to 3 recent alerts from the past 5 minutes with immediate live-alert audio preemption), active-mode catalog cockpit theme switching (`"Switch theme to ..."`), spoken voice help (`"What can I say?"`) plus a **Voice Commands Cheat Sheet** card on the **About** screen, 14 natural and enthusiast voice navigation phrases (keeping `"nearest"` and `"closest"` place searches working across all phrases) with 4-second auto-dismissing Android Auto voice banners, and native Android Auto `geo:` / `NAVIGATE` destination handoff (preserving Quiet Ride with zero automatic navigation voice prompts).
- **One-File `.zip` Master App Backup & Restore:** Export and restore your complete RadarHUD setup from **Settings → Trips & Storage**—or restore immediately on the **First-Install Welcome** screen when upgrading builds or switching phones—covering all settings, optional saved API keys, Garage vehicles and display trims, downloaded cameras, traffic lights & stop signs, heatmap history & lockouts, favorites, saved trips, performance runs, and custom themes in a single `.zip` archive.
- **1-Button Diagnostic Export & Persistent Activity Log:** Preserves recent diagnostic activity logs across background service restarts and exports a single portable **Sanitized Diagnostic `.zip`** (automatically redacting API keys and sensitive tokens, with an optional Full/Raw mode) via Android's standard file picker when sharing logs for troubleshooting.

### Local-First Privacy, Zero-Key Core & Share Intel
- **Zero-Key Core:** Works out of the box with OpenStreetMap/CARTO tiles (21-day offline cache, configurable `250–750 MB`), OSRM routing, Photon/Nominatim search, Open-Meteo weather, RainViewer radar, and ADS-B aerial patrol tracking—with zero developer servers, zero accounts, and zero ads.
- **Optional Encrypted BYOK Keys:** Add your own free-tier **TomTom** key (live traffic, Satellite/Hybrid maps, Matrix ETAs) or **Google Gemini** key (interactive AI Co-Pilot & drive briefs, with an **`Auto | Paid | Free`** API Key Tier selector, updated Gemini 4 Helium / Hydrogen defaults, automatic Free-tier fallback, and queue-safe timeouts) under **Settings → API Keys & Services**. Keys are encrypted on-device with Android Keystore AES-256-GCM and automatically fall back to free services if a daily quota is reached.
- **Privacy-Scrubbed Share Intel Packs:** Export and import regional `0.25°` Intel Packs with blurred coordinates, grouped hit counts, stripped neighborhood street names, 3-way road filters (`All Roads`, `Thin Surface`, `Highways Only`), a Home/Work overlap warning with 1-tap tile drop, Import Preview, and 1-tap pack removal.

---

## What's Coming Next

See [**`ROADMAP.md`**](ROADMAP.md) for the full release plan:

- **Silent Visual Turn Clarity (Build 123 — `v123.11.21.13`) & Optional True 3D Perspective View (Phase 11.23, `Builds 124–126`):** Clearer silent visual turn cues and an optional true 3D tilted driving perspective.
- **Phase 12 — OBD-II & Vehicle Telemetry:** Sleep-safe, plug-in-on-demand Bluetooth OBD-II support with VIN auto-ID, 4-corner TPMS, deeper EV battery PIDs, silent threshold watchdogs (no permanent gauge walls), and parked-only DTC scan/clear with archived CSV history.
- **Phase 13 — Google Play Store Release:** Official Google Play Store launch alongside the open-source GitHub release track.

---

## Documentation

| Guide | What's Inside |
| :--- | :--- |
| [**`INSTALL_APK.md`**](INSTALL_APK.md) | Step-by-step Android Auto sideloading guide (KingInstaller, ADB, UnknownAuto) |
| [**`manual.md`**](manual.md) | Complete owner's manual covering setup, hardware, HUD controls, lockouts, Share Intel, and troubleshooting |
| [**`ROADMAP.md`**](ROADMAP.md) | Completed Phase 11 closeout (`v122.11.21.12`), Phase 12 OBD-II plans, and Phase 13 Play Store release |
| [**`THEME_SPEC.md`**](THEME_SPEC.md) | Specification for building and importing custom `.zip` visual & audio theme packs |
| [**`PRIVACY.md`**](PRIVACY.md) | Local-only storage policy, bounded log retention, and foreground-only location guarantees |
| [**`CONTRIBUTING.md`**](CONTRIBUTING.md) | How to report bugs, share drive logs, and contribute pull requests |

---

## Support the Project

RadarHUD is completely free and open-source with no locked features or nag pop-ups. If it saves you a ticket or makes your daily commute quieter and you'd like to buy the developer a coffee, you can send optional support via **PayPal** or **Zelle** to `radarhud@gmail.com`.

---

## Credits & Acknowledgments

- **Countermeasure Community:** Special thanks to **@Vortex** and the [**RDForum**](https://www.rdforum.org/) community for detector protocol insights, road-testing knowledge, and enthusiast support.
- **Open Mapping & Data:** **OpenStreetMap** & **Overpass API** contributors, **OSRM**, **Photon / Nominatim**, **Open-Meteo**, **RainViewer**, and **adsb.fi / Airplanes.live**.
- **Optional Integrations:** **TomTom** (optional BYOK maps/traffic), **Google Gemini** (optional BYOK Co-Pilot), and **WzSabre** (optional local crowd-alert companion).

---

## License

Released under the **GNU General Public License v3.0 (GPL-3.0)**. See [`LICENSE`](LICENSE) for full details.
