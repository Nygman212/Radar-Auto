# RadarHUD Sample Theme Packs (`schemaVersion: 1`)

This folder holds 11 sample `.zip` theme packs for testing custom theme import, A-Z sorting, the 10-slot custom theme cap, in-place `id` overrides, locked artwork vs. multi-swatch PNGs, weather layers, and audio cues in RadarHUD.

## Sample Packs

| Archive | Theme `id` | Visual & Swatch Behavior | Route & Headlights | Audio (`preCue` -> `postCue`) |
| :--- | :--- | :--- | :--- | :--- |
| `q-branch-64.zip` | `radarhud.q_branch_64` | 4 per-swatch PNGs (`Silver Birch`, `British Racing Green`, `Tuxedo Black`, `Midnight Navy`) + flush roof seam + 3.0 Hz alert flash | `ice_white` • `warm_halogen` | `telemetry_double_beep` -> `uk_two_tone` (`radar_omni` uses system voice) |
| `sea-spy-77.zip` | `radarhud.sea_spy_77` | Locked artwork (`colorSwatches: []`), stripes, 2.0 Hz sonar-teal alert flash | `neon_mint` • `french_yellow` | `sonar_ping` -> `euro_hilo` |
| `starship-66.zip` | `radarhud.starship_66` | Locked artwork (`colorSwatches: []`), stripes, 2.5 Hz red-alert flash | `electric_cyan` • `warm_halogen` | `sonar_ping` -> `retro_chime` |
| `galaxy-bridge-87.zip` | `radarhud.galaxy_bridge_87` | Locked artwork (`colorSwatches: []`), stripes, 3.0 Hz shield flash | `electric_violet` • `cool_led` | `telemetry_double_beep` -> `laser_zap` |
| `citron-mini-77.zip` | `radarhud.mr_bean_77` | Locked artwork (`colorSwatches: []`), classic RHD Mini with roof rack stripes and 2.5 Hz amber hazards/beams | `neon_mint` • `warm_halogen` | `arcade_blip` -> `uk_two_tone` |
| `striped-tomato-76.zip` | `radarhud.striped_tomato_76` | Locked artwork (`colorSwatches: []`), crimson coupe with stripes and 3.0 Hz roof beacon/beams | `ice_white` • `warm_halogen` | `cb_mic_click` -> `siren_wail` |
| `night-scanner-82.zip` | `radarhud.knight_2000` | Locked artwork (`colorSwatches: []`), black wedge coupe with 3.5 Hz forward scanner sweep | `electric_cyan` • `cool_led` | `rwr_chirp` -> `retro_chime` |
| `mystery-van-69.zip` | `radarhud.mystery_van_69` | Locked artwork (`colorSwatches: []`), teal cab-over van with stripes and 2.5 Hz pulse | `neon_mint` • `warm_halogen` | `arcade_blip` -> `retro_chime` |
| `heist-mini-69.zip` | `radarhud.italian_job_69` | 3 per-swatch PNGs + stripes + 3.0 Hz flash | `ice_white` • `warm_halogen` | `intercom_click` -> `euro_hilo` |

> Note: Check the exact filenames and IDs for the remaining two `.zip` packs in your 11-file set and add a row for each so this table stays complete.

## Quick Test Notes

- **A-Z Sort & Cap:** Built-in themes stay pinned at the top, custom packs sort alphabetically by display name, and new IDs cap at `10/10` slots.
- **In-Place Override:** Re-importing a `.zip` with an existing `id` updates that slot in place even when all 10 slots are full.
- **Full Schema Details:** See [THEME_SPEC.md](../../THEME_SPEC.md) in the repository root.
