# RadarHUD Sample Theme Packs (`schemaVersion: 1`)

Sample `.zip` theme packs for testing custom theme import, A-Z sorting, the 10-slot custom theme cap, in-place `id` overrides, locked artwork vs. per-swatch PNGs, and audio cues in RadarHUD.

## Sample Packs

| Archive | Theme `id` / Version | Visual & Swatch Behavior | Route & Headlights | Audio (`preCue` -> `postCue`) |
| :--- | :--- | :--- | :--- | :--- |
| `QBranch66.zip` | `radarhud.q_branch_64` (`v1.0`) | 4 per-swatch PNGs (`Silver Birch`, `British Racing Green`, `Tuxedo Black`, `Midnight Navy`) + left-hand drive ejector roof panel + 3.0 Hz alert flash | `ice_white` / `warm_halogen` | `telemetry_double_beep` -> `uk_two_tone` (`radar_omni` uses system voice) |
| `QBranch66v2.zip` | `radarhud.q_branch_64` (`v1.0.1`) | 4 per-swatch PNGs (`Silver Birch`, `British Racing Green`, `Tuxedo Black`, `Midnight Navy`) + fixed right-hand drive ejector roof panel (shows roof shift on `v1.0` -> `v1.0.1` overwrite) + 3.0 Hz alert flash | `ice_white` / `warm_halogen` | `telemetry_double_beep` -> `uk_two_tone` (`radar_omni` uses system voice) |
| `sea-spy-77.zip` | `radarhud.sea_spy_77` | Locked artwork (`colorSwatches: []`), stripes, 2.0 Hz sonar-teal alert flash | `neon_mint` / `french_yellow` | `sonar_ping` -> `euro_hilo` |
| `starship-66.zip` | `radarhud.starship_66` | Locked artwork (`colorSwatches: []`), stripes, 2.5 Hz red-alert flash | `electric_cyan` / `warm_halogen` | `sonar_ping` -> `retro_chime` |
| `galaxy-bridge-87.zip` | `radarhud.galaxy_bridge_87` | Locked artwork (`colorSwatches: []`), stripes, 3.0 Hz shield flash | `electric_violet` / `cool_led` | `telemetry_double_beep` -> `laser_zap` |
| `citron-mini-77.zip` | `radarhud.mr_bean_77` | Locked artwork (`colorSwatches: []`), RHD Mini with roof rack stripes and 2.5 Hz amber hazards/beams | `neon_mint` / `warm_halogen` | `arcade_blip` -> `uk_two_tone` |
| `striped-tomato-76.zip` | `radarhud.striped_tomato_76` | Locked artwork (`colorSwatches: []`), crimson coupe with stripes and 3.0 Hz roof beacon/beams | `ice_white` / `warm_halogen` | `cb_mic_click` -> `siren_wail` |
| `night-scanner-82.zip` | `radarhud.knight_2000` | Locked artwork (`colorSwatches: []`), black wedge coupe with 3.5 Hz forward scanner sweep | `electric_cyan` / `cool_led` | `rwr_chirp` -> `retro_chime` |
| `hazzard-69.zip` | `radarhud.hazzard_69` | Locked artwork (`colorSwatches: []`), 1969 fastback coupe with stripes and 2.5 Hz high-beam/perimeter flash | `electric_cyan` / `warm_halogen` | `cb_mic_click` -> `siren_yelp` |
| `plan-a-van-83.zip` | `radarhud.ateam_van_83` | Locked artwork (`colorSwatches: []`), 1983 van with stripes and 3.0 Hz quad roof-lamp/high-beam flash | `electric_cyan` / `warm_halogen` | `intercom_click` -> `squelch_tail` |
| `mystery-van-69.zip` | `radarhud.mystery_van_69` | Locked artwork (`colorSwatches: []`), teal van with roof flowers (`stripes`) and 2.5 Hz alert pulse | `neon_mint` / `warm_halogen` | `arcade_blip` -> `retro_chime` |
| `heist-mini-69.zip` | `radarhud.italian_job_69` | 3 per-swatch PNGs (`Tartan Red`, `Old English White`, `Island Blue`) + stripes + 3.0 Hz alert flash | `ice_white` / `warm_halogen` | `intercom_click` -> `euro_hilo` |

## Quick Test Notes

- **1.0 to 1.0.1 Overwrite Test:** Import `QBranch66.zip` (`v1.0`, left-hand drive ejector) first, then import `QBranch66v2.zip` (`v1.0.1`, right-hand drive ejector) over it to verify in-place `id` replacement and confirm the roof seam shifts cleanly without taking a second slot[span_1](start_span)[span_1](end_span).
- **A-Z Sort & Cap:** Built-in themes stay pinned at the top, custom packs sort A-Z by display name, and new IDs cap at `10/10` slots[span_2](start_span)[span_2](end_span).
- **Full Schema Details:** See `THEME_SPEC.md` in the repository root.
