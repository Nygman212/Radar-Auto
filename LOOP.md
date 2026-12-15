# RadarHUD AA Test Loop Script Specification (`LOOP.md`)

> **Contributor & Test-Harness Specification**
> This document defines the self-contained JSON script format for RadarHUD's **AA Test Loop importer** (`schemaVersion = 1`, maximum file size **`256 KB` / `262,144` UTF-8 bytes**). Field names align directly with RadarHUD's existing telemetry and export conventions (`band`, `frequencyMhz`, `signalStrength`, `direction`, `speedMph`, `lat`, `lon`, `hardwareMuteCode`, `laserJammerConnected`, `laserJammerState`, `laserGunId`).

---

## 1. Timeline Model & Safety Invariants

- **Default Active-Drive Cadence (`195s` / `3:15`):**
  1. **Segment 1 — Active Navigation (`150s` / `2:30`):** Runs along the synthetic NY-9A North → Exit 10 → W 79th St Transverse → Columbus Ave → E 84th St corridor.
  2. **Segment 2 — Gated Arrival Debrief (up to `20s` hold):** Displays the arrival debrief card until either early tap-dismiss or the `20s` auto-dismiss timeout.
  3. **Segment 3 — Moving Free-Drive (`45s` / `0:45`):** Runs along the Manhattan Free-Drive path (E 84th St → Madison Ave → E 86th St → Park Ave) before a seamless cycle reset.
- **One-Way Laser Jammer Disarm Only:** RadarHUD strictly enforces one-way Laser Jammer disarm (`BTreqMUTE:4` / receive-only) and **never** defines an in-app Re-Arm command or UI action. Physical detector `3=1` re-arm prior to cycle reset is modeled strictly as a simulated hardware RX telemetry event (`LASER_JAMMER_HARDWARE_REARM_RX`).
- **Permanent Band & POI Guards:**
  - `KA`, `LASER`, and `POP` are permanently protected from lockouts (`BTreqMMEM` / hardware mute code `3`). Any beat pairing `hardwareMuteCode: 3` with `KA`, `LASER`, or `POP` has its mute code cleared with a non-fatal warning.
  - `0x03` User Marks remain strictly plot-only and are never written to lockouts.
- **Zero-Permission Import:** Custom JSON scripts are imported via Android's Storage Access Framework document picker (`ACTION_OPEN_DOCUMENT`) with no legacy storage permissions.

---

## 2. Top-Level JSON Fields

| Field | Type | Required | Default / Constraint | Description |
|---|---|---|---|---|
| `schemaVersion` | `Int` | **Yes** | Must be `1` | Schema contract version. Any missing, non-integer, or `!= 1` value triggers fallback to the built-in full-coverage script. |
| `scriptId` | `String` | No | `"custom_loop_script"` | Stable machine identifier for the script. |
| `title` | `String` | No | `"Custom AA Test Loop"` | Human-readable script title displayed in the importer summary. |
| `description` | `String` | No | `""` | Concise summary of what the script tests. |
| `defaultDetectorProfile` | `String?` | No | `null` (built-in default uses `"R8W"`) | Preferred detector profile baseline. Accepted values (case-insensitive): `"R8W"` (alias `"R8"`), `"R4W"` (alias `"R4"`), `"R9W"` (alias `"R9"`), `"V1_GEN2"` (alias `"V1"`), `"STANDALONE_GPS"` (alias `"STANDALONE"`). If `null` or omitted, the active runtime detector selector is preserved. |
| `loopDurationSec` | `Int` | No | `195` (clamped `30..3600`) | Total active-drive loop duration in seconds (`150s` Nav + `45s` Free-Drive for the default cadence). |
| `actions` | `Array<Action>` | **Yes** | Non-empty list | Ordered list of scripted beat actions. If missing or zero valid actions remain after validation, the codec falls back to the built-in full-coverage script. |

---

## 3. Beat Action Fields (`actions[]`)

| Field | Type | Required | Default / Range | Description |
|---|---|---|---|---|
| `id` | `String` | No | `"action_<index>"` | Unique identifier for the beat. Duplicate IDs are disambiguated with a warning. |
| `label` | `String` | No | `actionType` name | Short label shown for per-beat toggles and status displays. |
| `category` | `String` | No | Action type default | Grouping label (e.g., `"Navigation"`, `"Hazard"`, `"Risk"`, `"RoadControls"`, `"Radar"`, `"LaserJammer"`, `"GNSS"`, `"FreeDrive"`). |
| `enabled` | `Boolean` | No | `true` | Per-beat toggle (`true` executes the beat; `false` keeps the beat loaded but muted/skipped during replay). |
| `trigger` | `Object` | **Yes** | See Section 4 | Time-based (`elapsedSec` / `segmentSec`) and/or waypoint (`lat`, `lon`, `radiusMeters`) activation rule. |
| `actionType` | `String` | **Yes** | See Section 5 | Canonical beat action type enum value. Unknown values skip only that beat with a warning. |
| `band` | `String?` | No | `null` | Radar/laser band: `"KA"`, `"K"`, `"X"`, `"LASER"`, `"MRCD"`, `"GATSO"`, `"POP"`. |
| `frequencyMhz` | `Double?` | No | `null` (`100.0..100000.0`) | Frequency in MHz (e.g., `34712.0` for `34.712 GHz`, `24150.0` for `24.150 GHz`, `24100.0` for MRCD). |
| `signalStrength` | `Int?` | No | `null` (clamped `0..8`) | Signal bar strength (`0–8` scale). |
| `direction` | `String?` | No | `null` | Directional arrow: `"FRONT"`, `"SIDE"`, `"REAR"`, `"UNKNOWN"`. |
| `speedMph` | `Double?` | No | `null` (clamped `0.0..200.0`) | Target synthetic vehicle speed in mph for the beat window. |
| `lat` | `Double?` | No | `null` (`-90.0..90.0`) | Optional payload anchor latitude (e.g., Waze hazard, camera, or arrival coordinate). |
| `lon` | `Double?` | No | `null` (`-180.0..180.0`) | Optional payload anchor longitude. |
| `hardwareMuteCode` | `Int?` | No | `null` (`1..6`) | Uniden R8W/R9W `field[7]` hardware mute state code (e.g., `1` active, `3` returning lockout anti-flash, `6` Quiet-Ride mute guard). Cleared with a warning if paired with `KA`, `LASER`, or `POP`. |
| `laserJammerConnected` | `Boolean?` | No | `null` | Indicates whether an R9W laser jammer system is connected for the beat. |
| `laserJammerState` | `String?` | No | `null` | Jammer state: `"NONE"` (`"00"`), `"DISARMED"` (`"01"`), `"JAMMING"` (`"02"`), `"RECEIVE_ONLY"`. |
| `laserGunId` | `String?` | No | `null` (max 64 chars) | Raw LIDAR Gun ID or text label (e.g., `"DragonEye Compact"` to verify `"DragonEye"` variant collapse, or `"14"` for numbered `"LIDAR #14"` resolution). |
| `durationSec` | `Double?` | No | `null` (clamped `0.1..600.0`) | Active beat window length in seconds (e.g., `2.0` for `< 2.5s` IO Ka Ghost Tail burst). |
| `notes` | `String?` | No | `null` (max 256 chars) | Optional human-readable contributor notes. |

---

## 4. Trigger Modes (`trigger`)

Every beat requires a `trigger` object with **at least one** valid time field or a complete valid waypoint coordinate pair. A beat may supply both time and waypoint fields.

| Field | Type | Default / Range | Description |
|---|---|---|---|
| `elapsedSec` | `Double?` | `null` (`>= 0.0`) | Seconds elapsed from the start of the active loop cycle (`0.0..loopDurationSec`). |
| `segmentSec` | `Double?` | `null` (`>= 0.0`) | Seconds elapsed within the beat's active segment (e.g., `0..149` in Segment 1 Nav or `0..44` in Segment 3 Free-Drive). |
| `lat` | `Double?` | `null` (`-90.0..90.0`) | Waypoint trigger latitude (requires `lon`). |
| `lon` | `Double?` | `null` (`-180.0..180.0`) | Waypoint trigger longitude (requires `lat`). |
| `radiusMeters` | `Double` | `35.0` (clamped `5.0..500.0`) | Geofence proximity radius in meters for waypoint triggers. |

---

## 5. Supported Beat Action Types (`actionType`)

| `actionType` | Category | Purpose |
|---|---|---|
| `NAV_CORRIDOR_START` | `Navigation` | Launches Segment 1 corridor guidance + rapid compound turn sequence (`< 350 ft`). |
| `WAZE_HAZARD` | `Hazard` | Injects a Waze police/hazard alert over an active heatmap cluster. |
| `OVERSPEED_RISK_SPIKE` | `Risk` | Injects an overspeed corridor spike and elevated Enforcement Risk score. |
| `ROAD_CONTROL_CAMERA` | `RoadControls` | Exercises Road Controls (`🚦` traffic light / `🛑` stop sign) + co-located MRCD / RLC camera alerts. |
| `MULTI_BOGEY_STACK` | `Radar` | Transitions from single-bogey to stacked multi-bogey radar telemetry (`Ka` + `K`). |
| `IO_KA_GHOST_TAIL` | `Radar` | Fires a `< 2.5s` Instant-On `34.712 GHz` (`34712.0 MHz`) Ka burst followed by RF drop to verify `0–10s` `IO HIT • Xs` persistence. |
| `LASER_JAMMER_SEQUENCE` | `LaserJammer` | Exercises R9W Laser Jammer `JAMMING` (`02`) → `DISARMED` / `RECEIVE_ONLY` (`01`) transitions with LIDAR Gun IDs (including `"DragonEye"` variant collapse and numbered LIDAR gun IDs). |
| `LASER_JAMMER_HARDWARE_REARM_RX` | `LaserJammer` | Models the physical detector's RX-only `3=1` re-arm telemetry prior to cycle reset (strictly inbound RX state; never an in-app Re-Arm command). |
| `LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE` | `Radar` | Verifies returning-lockout (`1 -> 3`) anti-flash suppression (`hardwareMuteCode: 3`) and Quiet-Ride (`field[7] == 6`) mute guard (`hardwareMuteCode: 6`). |
| `ROUTE_OFF_COURSE_REROUTE` | `Navigation` | Injects a brief route off-course recalculation and guidance recovery. |
| `GPS_LOSS_RECOVERY` | `GNSS` | Injects brief GNSS signal loss (dead-reckoning + GPS-loss mute) followed by `< 15m` lock recovery. |
| `GATED_ARRIVAL_DEBRIEF` | `Navigation` | Triggers Segment 2 `ARRIVED` state and gated arrival debrief card (up to `20s` auto-dismiss or early tap-dismiss). |
| `MOVING_FREE_DRIVE` | `FreeDrive` | Runs Segment 3 (`45s`) moving Free-Drive along Manhattan surface streets prior to cycle reset. |

---

## 6. Validation & Safe Fallback Behavior

`LoopScriptCodec.parseAndValidate(rawJson)` never throws uncaught exceptions:

1. **Root Fallback Triggers** (falls back cleanly to `LoopScriptSchema.defaultFullCoverageScript()` with `usedFallback = true` and `fatalError` populated):
   - Empty or blank input.
   - Input exceeds **`256 KB`** (`262,144` UTF-8 bytes).
   - Malformed root JSON or non-object root.
   - Missing, non-integer, or unsupported `schemaVersion` (must equal `1`).
   - Missing/non-array `actions`, or **zero valid actions** remaining after per-beat validation.
2. **Per-Beat Partial-Validity Handling** (non-fatal warnings; remaining valid beats still execute):
   - Unknown `actionType`, non-object beat entry, or a beat missing both a valid time trigger and a complete valid waypoint is **skipped** (`skippedActionCount` incremented) with a descriptive warning.
   - Missing optional fields receive safe defaults (`enabled = true`, `radiusMeters = 35.0`, generated `id`/`label`/`category`).
   - Out-of-range numeric values (`loopDurationSec`, `signalStrength`, `speedMph`, `durationSec`, `radiusMeters`) are clamped to safe bounds with a warning.
   - Unknown extra JSON properties are safely ignored for forward compatibility.

---

## 7. Copy-Pasteable Example Script

```json
{
  "schemaVersion": 1,
  "scriptId": "example_ny9a_radar_laser_bench",
  "title": "NY-9A Radar & Laser Bench Script",
  "description": "Compact custom loop testing IO Ka ghost tail, DragonEye/LIDAR jammer disarm, returning lockout, and gated arrival.",
  "defaultDetectorProfile": "R8W",
  "loopDurationSec": 195,
  "actions": [
    {
      "id": "corridor_launch",
      "label": "NY-9A Corridor + Compound Turns",
      "category": "Navigation",
      "enabled": true,
      "trigger": { "elapsedSec": 0.0, "segmentSec": 0.0 },
      "actionType": "NAV_CORRIDOR_START",
      "speedMph": 24.0,
      "lat": 40.7642,
      "lon": -73.9964,
      "durationSec": 150.0
    },
    {
      "id": "waze_over_heatmap",
      "label": "Waze Police Over Heatmap",
      "category": "Hazard",
      "enabled": true,
      "trigger": { "elapsedSec": 20.0, "lat": 40.7821, "lon": -73.9766, "radiusMeters": 40.0 },
      "actionType": "WAZE_HAZARD",
      "lat": 40.7821,
      "lon": -73.9766,
      "durationSec": 14.0
    },
    {
      "id": "io_ka_burst",
      "label": "IO Ka 34.712 GHz Ghost Tail",
      "category": "Radar",
      "enabled": true,
      "trigger": { "elapsedSec": 78.0, "segmentSec": 78.0 },
      "actionType": "IO_KA_GHOST_TAIL",
      "band": "KA",
      "frequencyMhz": 34712.0,
      "signalStrength": 8,
      "direction": "FRONT",
      "durationSec": 2.0,
      "notes": "2.0s (<2.5s) burst then RF drop to verify 0-10s IO HIT ghost tail"
    },
    {
      "id": "laser_dragoneye_jam",
      "label": "Laser Jammer (DragonEye -> Disarmed)",
      "category": "LaserJammer",
      "enabled": true,
      "trigger": { "elapsedSec": 92.0, "segmentSec": 92.0 },
      "actionType": "LASER_JAMMER_SEQUENCE",
      "band": "LASER",
      "signalStrength": 8,
      "direction": "FRONT",
      "laserJammerConnected": true,
      "laserJammerState": "JAMMING",
      "laserGunId": "DragonEye Compact",
      "durationSec": 6.0
    },
    {
      "id": "returning_lockout_k",
      "label": "K-Band Returning Lockout (1 -> 3)",
      "category": "Radar",
      "enabled": true,
      "trigger": { "elapsedSec": 106.0, "segmentSec": 106.0 },
      "actionType": "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
      "band": "K",
      "frequencyMhz": 24150.0,
      "signalStrength": 3,
      "direction": "SIDE",
      "hardwareMuteCode": 3,
      "durationSec": 5.0
    },
    {
      "id": "hw_rearm_rx_reset",
      "label": "Simulated Hardware 3=1 RX Re-Arm",
      "category": "LaserJammer",
      "enabled": true,
      "trigger": { "elapsedSec": 145.0, "segmentSec": 145.0 },
      "actionType": "LASER_JAMMER_HARDWARE_REARM_RX",
      "band": "LASER",
      "laserJammerConnected": true,
      "laserJammerState": "NONE",
      "durationSec": 2.0,
      "notes": "Simulated physical detector RX 3=1 state event prior to cycle reset"
    },
    {
      "id": "arrival_debrief",
      "label": "Gated Arrival Debrief",
      "category": "Navigation",
      "enabled": true,
      "trigger": { "elapsedSec": 150.0, "lat": 40.7794, "lon": -73.9602, "radiusMeters": 25.0 },
      "actionType": "GATED_ARRIVAL_DEBRIEF",
      "lat": 40.7794,
      "lon": -73.9602,
      "speedMph": 0.0,
      "durationSec": 20.0
    },
    {
      "id": "free_drive_loop",
      "label": "Moving Free-Drive (45s)",
      "category": "FreeDrive",
      "enabled": true,
      "trigger": { "elapsedSec": 150.0, "segmentSec": 0.0 },
      "actionType": "MOVING_FREE_DRIVE",
      "speedMph": 24.0,
      "durationSec": 45.0
    }
  ]
}
```
