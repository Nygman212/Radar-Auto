# RadarHUD Roadmap

This document outlines the current baseline, upcoming release phases, future feature ideas, and the final path toward an official Google Play Store release.

## Current Baseline: Build 81 (`81.11.13`)
* **Uniden BLE Discovery:** Pairing-mode matching for unbonded detectors advertising suffixed names (`R8W@*`, `R8@*`, `R4@*`, `R9@*`, with or without the `Uniden` prefix) even when the service UUID is omitted, plus unfiltered manual and screen-on scanning.
* **Valentine 1 Gen2 BLE:** Bond-free discovery for `V1G2*` and the ESP service UUID, non-connectable advertisement filtering, corrected notify UUID handling, and strict FIFO startup handshakes.
* **W-Model Labels & Mute State:** Preserved `W` model suffixes (`R4W`, `R8W`, `R9W`) across Devices, Cockpit, Copilot, and Diagnostics, alongside reactive Devices mute timers.
* **Band Attribution & Mixed-Band Mute:** Frequency-window reconciliation keeping 24 GHz K-band hits separate from concurrent Ka alerts, and fixes for mixed K/Ka mute suppression.
* **Android Auto HUD & Map Polish:** Fixed `CONFIRMED` badge clipping on 720p displays, initial top-HUD drop before Coolwalk settles, transitional heatmap zoom seams, slow highway-mode retention, direction-aware Free Drive street numbers, and `.txt` GPX 1.1 exports.

---

## Phase 11.14: Maintenance, Backups & Routing Polish
* **Phone Map Performance:** Pause inactive phone `MapView` instances cleanly and pool map markers in the navigation canvas to reduce battery drain and frame stutter.
* **Complete JSON Backups:** Expand backup export and import so GPS-loss mute zones and user-locked or deleted road controls round-trip alongside lockouts and vehicle profiles.
* **Zero-Key Routing Clarity:** Add a clear indicator when using zero-key OSRM routing so drivers know when toll/highway avoidance or live traffic metadata is limited compared to TomTom.

---

## Phase 11.15: Uniden R9W, Lockout Parity & Laser Jammer Disarm
* **Uniden R9W 8-Slot Support:** Parse all 8 alert slots across both antenna groups, deduplicate repeated signals (within 3 MHz on radar, same Gun ID on laser) while preserving the strongest copy and locked-out state, and ignore empty trailing 9th fields on radar slots 0 and 4.
* **Hardware Lockout & Quiet-Ride Polish:** Add the `+5000` MRCD frequency offset, hardware unlock support (`BTreqMMEM:0`), support for both `BTdnGDEND`/`BTdnSDEND` and `RDrptMUTE`/`RDrptMMEM` response prefixes, a short (~1 to 1.5 s) anti-flash cache for returning locked-out signals, and guards preventing mute writes against Quiet Ride alerts.
* **Laser Jammer Status & One-Way Disarm:** Detect connected jammers on laser frames, show `JAMMING`, `DISARMED`, or `RECEIVE ONLY` status, display LIDAR Gun IDs matching the detector screen (collapsing DragonEye variants to "DragonEye") with R9W laser direction arrows, and track physical-button mode changes. While jamming, display a large **DISARM** button (with tap-anywhere disarm) sending `BTreqMUTE:4` and switching to **MUTE** once disarmed. Re-arming stays strictly on the physical detector.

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
