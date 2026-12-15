# RadarHUD Roadmap

This document outlines the current baseline, upcoming release phases, future feature ideas, and the final path toward an official Google Play Store release.

## Current Baseline: Build 87 (`87.11.15.1`)
* **Build 87 (`87.11.15.1`):** Fixes to diagnostics and loop testing importer. See LOOP.md.
* **Uniden R9W 8-Slot Parity & Deduplication:** Parses all 8 alert slots across both antenna groups (`0&0&0&0&...`), deduplicates repeated radar slots within `<= 3 MHz` and repeated laser slots by matching Gun ID while retaining the strongest copy and preserving locked-out (`3`) and `JAMMING` states, and ignores empty trailing 9th fields on radar slots 0 and 4.
* **Lockout Parity, Dual Response Prefixes & Quiet-Ride Guards:** Applies the `+5000` MHz MRCD offset on `BTreqMMEM:1` and `BTreqMMEM:0` unlock commands (while keeping `Ka`/`Laser`/`POP` permanently protected), decodes both `BTdnGDEND`/`BTdnSDEND` and `RDrptMUTE`/`RDrptMMEM` frames (including `1=0` Quiet-Ride refusal and `4=1`/`3=1` jammer updates), enforces a `1,250 ms` / `<= 3 MHz` returning-lockout (`1 -> 3`) anti-flash cache, and blocks outbound mute TX during Quiet Ride (`6`).
* **Laser Jammer Status & One-Way Disarm (`BTreqMUTE:4`):** Detects connected jammers on 9-field `LASER` frames, displays `JAMMING`, `DISARMED`, or `RECEIVE ONLY` (`RCV ONLY` compact) status alongside LIDAR Gun IDs (`DragonEye` variant collapse) and R9W laser arrows, omits minor-bogey arrows on `R4`/`R4W`, and provides one-way **DISARM** -> **MUTE** control with re-arming strictly on the physical detector.
* **Build 85 Support Card, Version Pill & Spoiler-Free Docs:** Preserves the `!BuildConfig.IS_PLAY_STORE`-gated honor-system support card (`radarhud@gmail.com` Zelle/PayPal), compact `"Version"` pill, refreshed 11.14e Help Guide subtitles, R9W Help Guide topic, and spoiler-free documentation.
* **Phone Map Performance & Marker Pooling (`F-10` / `F-11`):** Pauses inactive phone `MapView` instances cleanly during Android Auto projection or backgrounding (`shouldKeepPhoneMapActive`), and reuses bounded marker pools (`<= 32` road controls, `<= 64` WzSabre) and keyed LRU drawable caches with signature gating in the phone navigation canvas.
* **Curated & Full Room v7 JSON Backups (`F-12`):** Expands SAF JSON export/import (`HeatmapBackupCodec`) with a Curated default (alerts, mute zones, GPS-loss mute zones, user-locked/deleted road controls, and non-OSM cameras) plus an optional Full mode toggle (passive learned road controls + cached OSM cameras) and 3-tier conflict-resolution merging without exporting `ApiKeyVault` secrets.
* **Zero-Key OSRM Routing Clarity (`F-13`):** Displays a non-blocking **Free OSRM** warning indicator on Phone Route Overview, Android Auto Route Overview, and one-time per route `CarToast` when toll/highway avoidance or live traffic metadata is unavailable without a TomTom key, clearing immediately on TomTom recovery or route end.
* **Customizable Lockout Geometry & IO Ka Ghost Tail Parity:** Adds Enthusiast-siloed `Default Lockout Radius` (`100–300 m`), `Default Heading Cone` (`20°–60°`), and `IO Ka Ghost Tail` (`0–10 s`, default `6 s`) sliders alongside unified `IO HIT • Xs` / `IO • Xs` badge parity across Phone Cockpit and Android Auto.
* **BLE Discovery, W-Model Labels & HUD Foundation (Build 81 baseline):** Retained unbonded Uniden (`R8W@*`, `R4@*`, `R9@*`) and V1 Gen2 BLE discovery, visual-only `R4W`/`R8W`/`R9W` labels across Devices, Cockpit, and Copilot, frequency-window K/Ka attribution, mute re-latch protection, `.txt` GPX 1.1 exports, and top-HUD/heatmap zoom refinements.

---

## Future Ideas & Explorations
* **Expanded Multi-Detector & Hardware Support:** Additional detector adapters, deeper Valentine 1 Gen2 / ESP parity, and broader vehicle telemetry integration.
* **Reverse Lockout Sync:** Optional two-way lockout syncing once `0x03` User Mark pins are fully road-verified.
* **Community Themes & Quality-of-Life:** Additional cockpit themes, layout refinements across diverse Android Auto head units, and expanded backup/sharing workflows.
* **Map & Road-Control Intelligence:** Continued refinement of offline camera caches, map view selectors, and local traffic-light/stop-sign learning.

---

## Future Ideas & Explorations: OBD-II & Vehicle Telemetry
* **On-Demand, Sleep-Safe Operation:** Treat Bluetooth OBD-II adapters as optional, plug-in-on-demand sensors with zero nagging when unplugged, strictly read-only queries (SAE J1979 Mode 01 and read-only UDS Mode 22/21), clean teardown on disconnect or trip end so EV 12V batteries and CAN sleep states are protected, concurrent BLE safety alongside radar adapters, and an optional unplug reminder.
* **EV & Powertrain Telemetry:** Pull deeper EV metrics where exposed (displayed SoC, remaining kWh, HV battery voltage/current/kW draw and regen, pack and coolant temperatures, 12V status, and State of Health) alongside generic SAE J1979 ICE telemetry (speed, RPM, coolant/oil temps, throttle, 12V voltage), feeding live energy consumption into smarter arrival estimates.
* **Vehicle ID, Units & TPMS Table:** Identify vehicles automatically via Mode 09 VIN (WMI and model year) with CarInfo/Garage fallback and one-time unsupported-PID caching, store tire pressure internally in canonical kPa with Imperial (PSI) or Metric (bar/kPa) display conversion, and back manufacturer TPMS differences (Direct 4-Corner, Direct Unmapped, and Indirect/Warning-Flag) with a data-driven JSON PID registry.

## Final Phase: Official Google Play Store Release
Once the feature roadmap above is complete and road-tested, the final milestone is publishing a dedicated Google Play Store release alongside the open-source GitHub track:
* **Dual-Track Build Architecture:** Maintain the full-featured open-source build on GitHub/AI Studio while gating Play Store builds behind `BuildConfig.IS_PLAY_STORE` with a unique Play Store `applicationId` and dedicated release keystore.
* **Android Auto Compliance:** Lock Play Store builds to compliant native `NavigationTemplate` layouts, disable in-motion screen flashing, keep performance gauges phone-only, and enforce `CarUxRestrictions` while moving.
* **Zero-Key Out-of-the-Box Experience:** Ensure OSM/OSRM/Photon navigation and core radar telemetry pass Google Play's Minimum Functionality review with zero API keys entered, keeping TomTom and Gemini strictly optional via in-app BYOK settings.
* **Play Console Release Gate:** Finalize hosted `PRIVACY.md`, Data Safety and `ACCESS_FINE_LOCATION` declarations, App Access reviewer notes, Android Auto App Quality review, and the Closed Testing track rollout before Production launch.
