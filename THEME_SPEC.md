# RadarHUD Universal Theme Engine Specification (Schema v1)

RadarHUD supports shareable, ephemeral **`.zip` theme packs** that restyle the cockpit palette, card geometry, bundled typography, navigation route accent, telemetry gauges, top-down map vehicle artwork, and optional alert audio cues / TTS callout templates across both the Phone UI and Android Auto.

> **Ephemeral Isolation Guarantee:** Importing, activating, switching, or deleting a theme pack **never** mutates your saved Garage `VehicleProfile` records or Performance tab avatars. Switching back to **Default** immediately restores your saved Garage vehicle and stock HUD without deleting installed packs.

---

## 1. Packaging & Security Rules

Theme packs must be distributed and imported as standard **`.zip`** archives via the top-of-Garage **`Theme: <Active> ▾ → Import`** bar (available in both **Standard** and **Enthusiast** modes; the built-in **Pit Wall** suite remains **Enthusiast-only**).

| Rule | Requirement |
| :--- | :--- |
| **Archive format** | `.zip` only. Standalone `.json` files are rejected. |
| **Manifest path** | `theme.json` at the root of the `.zip` archive with `"schemaVersion": 1`. |
| **Payload size cap** | `<= 5 MB` total uncompressed payload (and `<= 6 MB` compressed archive, max `256` entries). |
| **Path hygiene** | All referenced image and audio assets must use relative paths under `assets/...` (forward slashes only). Path traversal (`../`), leading `/` or `\`, drive prefixes, and UNIX symlinks (`S_IFLNK`) are rejected. |
| **Mandatory visual gate** | Every pack must include **at least one** valid wired vehicle PNG in `assets/` **or** a `ui` block whose palette/geometry/typography materially differs from the built-in **Default** theme. |
| **Install cap & sorting** | Up to **10** custom themes installed at once (`Import (X/10)`). Built-in themes (**Default**, plus **Pit Wall** in Enthusiast mode) are pinned above a divider in the Garage theme picker; installed custom themes sort **A–Z** by display name. |
| **In-place updates** | Importing a `.zip` whose `id` matches an already-installed custom theme cleanly replaces it in place (even when at `10/10` slots) while preserving the user's selected swatch index if still valid. |

### Recommended Folder Tree

```text
night_gt_pack.zip
├── theme.json
└── assets/
    ├── car_base.png           # Top-down vehicle sprite (auto-trimmed & normalized to 256×256)
    ├── car_roof_down.png      # Optional convertible open-top layer (shown when dry & >= 62°F)
    ├── car_stripes.png        # Optional racing stripe overlay
    ├── car_alert_flash.png    # Optional bogey-reactive flash overlay
    ├── car_cobalt.png         # Optional per-swatch PNG variant
    ├── pre_cue.ogg            # Optional custom pre-cue (<= 500 ms, <= 128 KB, .ogg or .wav)
    └── post_cue.wav           # Optional custom post-cue (<= 1000 ms, <= 256 KB, .ogg or .wav)
```

---

## 2. Theme ID Format & Versioning

Every custom theme must declare a globally unique, lowercase, dot-namespaced `id` following `<username>.<theme_name>`:

- **Regex:** `^[a-z0-9][a-z0-9_-]{4,23}\.[a-z0-9][a-z0-9_-]{4,29}$`
- **Username segment:** `5–24` characters (lowercase letters, digits, `_`, `-`, starting with `[a-z0-9]`).
- **Theme name segment:** `5–30` characters (lowercase letters, digits, `_`, `-`, starting with `[a-z0-9]`).
- **No silent rewriting:** Invalid IDs (uppercase letters, spaces, missing dot, or too short/long) are rejected outright during import.
- **Keep IDs versionless:** Put release numbers in `"version"` (e.g., `"1.2.0"`), **not** inside `"id"` (use `"apexdriver.night_gt"`, not `"apexdriver.night_gt_v2"`), so future updates cleanly overwrite your existing slot in place.
- **Reserved IDs & Prefixes:** Built-in and internal identifiers (such as `default`, `standard`, `pit_wall`, `motorsport`, `system`, `builtin`, and any ID starting with `system.` or `builtin.`) are reserved and cannot be claimed by custom packs.

---

## 3. `theme.json` Schema Reference (`schemaVersion: 1`)

Omitted optional fields fall back to safe defaults; numeric and string values outside allowed bounds are safely clamped on import.

### 3.1 Top-Level Metadata

| Field | Type | Constraints / Default |
| :--- | :--- | :--- |
| `schemaVersion` | `Int` | **Required.** Must be `1`. |
| `id` | `String` | **Required.** Matches `<username>.<theme_name>` regex. |
| `name` | `String` | **Required.** Display name (`<= 48` chars). |
| `author` | `String` | Optional (`<= 48` chars, default `"Unknown"`). |
| `version` | `String` | Optional (`<= 24` chars, default `"1.0.0"`). |

### 3.2 `ui` — Palette, Geometry, Typography, Route & Gauges

> **Day Mode Readability:** Custom `backgroundColor`, `cardSurfaceColor`, and `borderColor` apply in full during Night/Dark mode. When the app is in **Day** mode, RadarHUD automatically uses glare-safe light card/canvas surfaces while keeping your theme's adapted accent color, border width, corner radius, typography, route preset, and vehicle/audio settings.

| Field | Type | Allowed Values / Clamps | Default |
| :--- | :--- | :--- | :--- |
| `backgroundColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#090E18"` |
| `cardSurfaceColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#161F30"` |
| `borderColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#2B3952"` |
| `borderWidthDp` | `Float` | Clamped `1.0` .. `3.0` | `1.0` |
| `cornerRadiusDp` | `Int` | Clamped `4` .. `20` | `12` |
| `headerAccentColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#00E5FF"` |
| `routeColorPreset` | `String` | One of the 4 presets below | `"electric_cyan"` |
| `headerFont` | `String` | `inter`, `space_grotesk`, `jetbrains_mono` | `"space_grotesk"` |
| `telemetryFont` | `String` | `inter`, `space_grotesk`, `jetbrains_mono` | `"jetbrains_mono"` |
| `gauges.gForceTrailColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#00E5FF"` |
| `gauges.altimeterLineColor` | `String` | 6-digit hex (`#RRGGBB`) | `"#00E5FF"` |
| `gauges.altimeterFillColor` | `String` | 6- or 8-digit hex (`#AARRGGBB`) | `"#3300E5FF"` |

#### Navigation Route Color Presets (`routeColorPreset`)

| JSON Key | Display Name | Hex |
| :--- | :--- | :--- |
| `electric_cyan` | Electric Cyan (Default) | `#00E5FF` |
| `ice_white` | Ice White | `#F8FAFC` |
| `neon_mint` | Neon Mint | `#2DD4BF` |
| `electric_violet` | Electric Violet | `#A855F7` |

*(High-risk / congested traffic overlays along the route always retain their protected amber/orange/crimson safety tints.)*

### 3.3 `labels` — HUD Labels

| Field | Type | Constraints | Default |
| :--- | :--- | :--- | :--- |
| `sessionCardTitle` | `String` | Max `10` chars (trimmed) | `"SESSION"` |

### 3.4 `vehicle` — Top-Down PNG Layers, Lighting & Swatches

All vehicle PNGs should face **straight UP (North / 12 o'clock)** on a transparent background (max source dimension `4096×4096 px`).

#### Automatic 256×256 Normalization & `1.0x–2.5x` Scale Parity
On import, RadarHUD inspects opaque pixel bounds across `layers.base` and all same-resolution overlay layers (`roofDown`, `sunroofOpen`, `stripes`, `alertFlash`), computes a shared union bounding box so stacked overlays remain pixel-aligned, trims excess transparent margin, and centers each asset onto a **`256×256` transparent PNG** (`236 px` target content span). At runtime, `ThemeVehicleOverlayCompositor` applies a canonical **`0.72x` car-body footprint calibration** (`CANONICAL_CAR_BODY_SCALE_CALIBRATION`) so `.zip` sprites trimmed to ~92% (`236/256 px`) canvas fill match the ~65–68% inner canvas fill of built-in Garage `VehicleAvatarSilhouetteRenderer` silhouettes before applying the active vehicle's **Map Icon Scale (`1.0x–2.5x`)** once across both Phone and Android Auto.

| Field | Type | Allowed Values / Clamps | Default |
| :--- | :--- | :--- | :--- |
| `ephemeralOverride` | `Boolean` | Always forced `true` (never edits Garage profiles) | `true` |
| `headlightTemp` | `String` | `cool_led`, `warm_halogen`, `french_yellow` | `"cool_led"` |
| `alertFlashColor` | `String` | 6-digit hex (`#RRGGBB`) used if `alertFlash` PNG is omitted | `"#00E5FF"` |
| `alertFlashHz` | `Float` | Clamped `1.5` .. `3.5` Hz | `2.5` |
| `layers.base` | `String?` | Relative `assets/*.png` path | `null` |
| `layers.roofDown` | `String?` | Optional `assets/*.png` (dry & `>= 62°F`) | `null` |
| `layers.sunroofOpen` | `String?` | Optional `assets/*.png` (dry & `>= 62°F`, fallback if `roofDown` absent) | `null` |
| `layers.stripes` | `String?` | Optional `assets/*.png` rendered above base/roof | `null` |
| `layers.alertFlash` | `String?` | Optional `assets/*.png` pulsed at `alertFlashHz` during live radar/police alerts | `null` |
| `colorSwatches` | `List<Swatch>` | Up to `10` entries `{ "name", "hex", "asset"? }` | `[]` |

#### Locked Artwork Rule vs. Paint Swatches
- **Locked Artwork (`colorSwatches` omitted, `null`, or `[]`):** Garage **hides** the theme color picker completely and renders `layers.base` in its exact baked-in livery/colors with zero tinting.
- **Per-Swatch PNG (`colorSwatches[i].asset` provided):** Renders that specific normalized PNG untouched whenever the user selects that swatch dot.
- **Tint Swatch (`colorSwatches[i].asset` omitted/`null`):** Multiplies `layers.base` by `colorSwatches[i].hex`.

#### Live Dark-Asphalt Mini-Preview & Independent Theme Toggles (v61)
Inside the top-of-Garage active theme card, packs with vehicle artwork display a **Live Dark-Asphalt Mini-Preview** stage with ephemeral preview-only chips (resetting automatically when switching themes or leaving Garage):
- **Daytime DRL / Night Headlights:** Starts in Daytime DRL (`Headlights OFF`) and toggles live headlight beams using the pack's `headlightTemp` (`cool_led`, `warm_halogen`, or `french_yellow`).
- **Test Alert Flash:** Pulses `layers.alertFlash` at `alertFlashHz` (`1.5–3.5 Hz`) strictly in the preview stage—even if the active Garage car's `Alert Perimeter Halo` is set to `Off`.
- **Preview Open:** Shown conditionally only when the pack provides `layers.roofDown` or `layers.sunroofOpen`.
- **Test Theme Audio:** Parked-only (`< 3 mph`) audition button for pre/post cues and sample TTS phrasing.

Users also get three independent persisted theme toggles without editing any Garage profile:
- **`Theme Car Avatar`:** Turn off to keep your saved Garage vehicle avatar on the map while keeping the custom theme's HUD palette, route accent, and audio active.
- **`Theme Audio Cues`:** Enable or disable the theme's pre-alert and post-alert cues.
- **`Theme Voice Prompts`:** Enable or disable the theme's custom TTS callout phrasing (falls back to standard RadarHUD voice when off).

---

## 4. `audio` — Pre/Post Cues & TTS Callout Templates

Users control cue playback with the **Theme Audio Cues** and **Theme Voice Prompts** toggles in the top-of-Garage Theme card; the specific cue sounds and templates are defined by the theme pack.

| Field | Type | Constraints / Limits | Default |
| :--- | :--- | :--- | :--- |
| `preCuePreset` | `String` | Built-in pre-cue-eligible preset key (see table below) | `"none"` |
| `postCuePreset` | `String` | Built-in preset key (see table below) | `"none"` |
| `preCueFile` | `String?` | Optional `assets/*.ogg` or `assets/*.wav`, **`<= 500 ms`**, **`<= 128 KB`** | `null` |
| `postCueFile` | `String?` | Optional `assets/*.ogg` or `assets/*.wav`, **`<= 1000 ms`**, **`<= 256 KB`** | `null` |
| `ttsTemplates` | `Object` | Optional per-alert templates (`<= 160` chars each) + `use_system_voice` | `{ "use_system_voice": true }` |

### Automatic Duration Trimming & Safe Fallbacks
- If `preCueFile` exceeds **`500 ms`** or `postCueFile` exceeds **`1000 ms`**, RadarHUD automatically trims the clip to the slot cap, applies a smooth **`35 ms` linear fade-out** at the cut boundary, stores the trimmed clip as `.wav`, and displays a **non-blocking warning** in the import summary dialog.
- If a custom audio file exceeds its byte cap (`128 KB` pre-cue / `256 KB` post-cue), uses an unsupported format, or cannot be decoded, import succeeds with a **non-blocking warning** and runtime playback falls back cleanly to `preCuePreset` / `postCuePreset`.

### Built-In Audio Cue Presets

| Preset Key | Display Name | Pre-Cue (`<= 500 ms`) | Post-Cue (`<= 1000 ms`) | Nominal Duration |
| :--- | :--- | :---: | :---: | :---: |
| `none` | None | Yes | Yes | 0 ms |
| `cb_mic_click` | CB Mic Click | Yes | Yes | 45 ms |
| `intercom_click` | Intercom Click | Yes | Yes | 55 ms |
| `cb_roger_beep` | CB Roger Beep | Yes | Yes | 80 ms |
| `arcade_blip` | Arcade Blip | Yes | Yes | 130 ms |
| `pit_radio_chirp` | Pit Radio Chirp | Yes | Yes | 135 ms |
| `squelch_tail` | Squelch Tail | Yes | Yes | 150 ms |
| `pit_radio_squelch` | Pit Radio Squelch | Yes | Yes | 165 ms |
| `telemetry_double_beep` | Telemetry Double Beep | Yes | Yes | 170 ms |
| `rwr_chirp` | RWR Chirp | Yes | Yes | 180 ms |
| `laser_zap` | Laser Zap | Yes | Yes | 210 ms |
| `geiger_burst` | Geiger Burst | Yes | Yes | 220 ms |
| `sonar_ping` | Sonar Ping | Yes | Yes | 260 ms |
| `retro_chime` | Retro Chime | Yes | Yes | 280 ms |
| `uk_two_tone` | UK Two-Tone | Yes | Yes | 420 ms |
| `euro_hilo` | Euro Hi-Lo | Yes | Yes | 440 ms |
| `siren_yelp` | Siren Yelp | **No** (Post-cue only) | Yes | 680 ms |
| `siren_wail` | Siren Wail | **No** (Post-cue only) | Yes | 760 ms |

### `ttsTemplates` Keys & Placeholders

Supported placeholder tokens: `{band}`, `{direction}`, `{frequency}`, `{distance}`, `{road}`, `{callsign}`.

| JSON Key | Triggered Alert |
| :--- | :--- |
| `radar_front` | Front radar bogey |
| `radar_rear` | Rear radar bogey |
| `radar_side` | Side radar bogey |
| `radar_omni` | Direction-unknown radar bogey |
| `instant_on_ka` | Instant-On / POP radar trigger |
| `laser` | Laser / LIDAR alert |
| `police_report` | Crowdsourced police / speed trap report |
| `correlated_threat` | Correlated multi-source radar + police threat |
| `aircraft` | Orbiting patrol aircraft overhead |
| `camera` | Speed or red-light camera ahead |
| `use_system_voice` | `Boolean` (default `true`). Set `false` to mute spoken callouts and play only theme cues when Theme Audio Cues is enabled. |

---

## 5. Protected Non-Themeable Safety Elements

For driver safety and glanceability, the following elements are strictly locked and **cannot** be overridden by any theme pack:

1. **Tactical Threat Colors:** Active **Ka / Laser** crimson red, **K / X** amber, **`RISK >= 70`** red badges, **`END TRIP`** red actions, and **emerald green** live detector connection status.
2. **Audio Suppression & Ducking Gates:** Manual Mute, 30-second Instant Mute, GPS-Loss Garage Mute, Standalone Lockout Zones, low-speed quiet suppression, mute-under-speed-limit, and Android navigation audio focus ducking.
3. **Per-Vehicle `Alert Perimeter Halo: Off` Flash Suppression:** When the active Garage vehicle sets **Alert Perimeter Halo** to **Off** under Reactive Effects, live map bogey/police alert flashes are suppressed across all themes—including custom `.zip` `layers.alertFlash` overlays—while the Garage **Test Alert Flash** preview chip remains available for inspection.
4. **Phonetic `"K [pause] A"` Spacing:** Every spoken utterance containing `Ka` / `KA` / `K A` is automatically split with a `120 ms` silence break between `K` and `A` so TTS voices never mispronounce `Ka` as *"car"*.
5. **Garage & Performance Isolation:** Saved Garage vehicles, scales, paint/stripe selections, and Performance tab avatars remain completely untouched by theme packs.

---

## 6. Complete Reference `theme.json` Template

```json
{
  "schemaVersion": 1,
  "id": "apexdriver.night_gt",
  "name": "Night GT",
  "author": "ApexDriver",
  "version": "1.0.0",
  "ui": {
    "backgroundColor": "#0A0E17",
    "cardSurfaceColor": "#141B29",
    "borderColor": "#2D3B55",
    "borderWidthDp": 1.5,
    "cornerRadiusDp": 10,
    "headerAccentColor": "#2DD4BF",
    "routeColorPreset": "neon_mint",
    "headerFont": "space_grotesk",
    "telemetryFont": "jetbrains_mono",
    "gauges": {
      "gForceTrailColor": "#2DD4BF",
      "altimeterLineColor": "#38BDF8",
      "altimeterFillColor": "#3338BDF8"
    }
  },
  "labels": {
    "sessionCardTitle": "NIGHT RUN"
  },
  "vehicle": {
    "ephemeralOverride": true,
    "headlightTemp": "french_yellow",
    "alertFlashColor": "#2DD4BF",
    "alertFlashHz": 2.5,
    "layers": {
      "base": "assets/car_base.png",
      "roofDown": "assets/car_roof_down.png",
      "stripes": "assets/car_stripes.png",
      "alertFlash": "assets/car_alert_flash.png"
    },
    "colorSwatches": [
      { "name": "Midnight Carbon", "hex": "#1E293B", "asset": "assets/car_base.png" },
      { "name": "Cobalt Blue", "hex": "#2563EB", "asset": "assets/car_cobalt.png" }
    ]
  },
  "audio": {
    "preCuePreset": "telemetry_double_beep",
    "postCuePreset": "squelch_tail",
    "preCueFile": "assets/pre_cue.ogg",
    "postCueFile": "assets/post_cue.wav",
    "ttsTemplates": {
      "radar_front": "Front {band} contact, {frequency}.",
      "radar_rear": "Rear {band} contact.",
      "radar_side": "Side {band} contact.",
      "radar_omni": "{band} contact nearby.",
      "instant_on_ka": "Instant on K A radar!",
      "laser": "Laser alert ahead!",
      "police_report": "Police reported {distance} ahead.",
      "correlated_threat": "Confirmed radar threat ahead.",
      "aircraft": "Patrol aircraft overhead.",
      "camera": "Traffic camera ahead.",
      "use_system_voice": true
    }
  }
}
```
