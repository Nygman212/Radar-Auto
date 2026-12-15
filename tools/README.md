# RadarHUD CLI & Test-Harness Tools (`tools/`)

Standalone Python utilities for contributors and bench/Open Headunit testers. These scripts run outside the Android app (for example, in Termux against exported session files in `~/storage/downloads/`) using only the Python standard library, leaving the Android APK untouched.

## `export_to_loop.py`

Converts exported RadarHUD **GPX 1.1** (`.gpx` or `.txt`) or **GeoJSON** session files into valid `schemaVersion = 1` JSON loop scripts (`<= 256 KB` / `262,144` UTF-8 bytes) conforming to [`../LOOP.md`](../LOOP.md).

### What It Does

- **Splits Multi-Drive Exports:** Breaks 24-hour exports into numbered drive segments on stationary/time gaps (default `5.0` minutes) and prints each drive's duration, band summary, road names, and busiest alert window so you know which drive to pick.
- **Caps Test Loops to 5–7 Minutes (`300–420s`):** Auto-centers a `360s` (`06:00`) slice (configurable via `--window-sec`) around the densest encounter cluster instead of exporting a 30-minute commute, without padding short drives with dead air.
- **Explicit Time Codes:** Prints a full `MM:SS` and `elapsedSec` timeline before saving, tagging every beat as `[SRC HH:MM:SSZ]`, `[INJECTED @MM:SS]`, or `[AUTO RX]`.
- **Repeatable Beat Injection:** Injects laser jammer sequences, multi-bogey radar stacks, `< 2.5s` Instant-On `Ka` bursts, lockout/Quiet-Ride checks, Waze hazards, road-control cameras, overspeed spikes, reroutes, or GPS loss recovery beats via CLI flags, interactive mode (`-i`), or an external JSON beat file (`--extra-beats`).
- **Built-In `LOOP.md` Safety & Schema Self-Check:** Enforces one-way laser disarm invariants (auto-appending simulated hardware `3=1` RX re-arm prior to cycle reset when laser beats are present), blocks `hardwareMuteCode: 3` on `KA`/`LASER`/`POP`, guarantees unique beat IDs, and validates UTF-8 size `<= 256 KB`.

### Quick Start in Termux

1. **Inspect all drives in a 24-hour export first (read-only):**

```bash
python3 tools/export_to_loop.py ~/storage/downloads/"RadarHUD GPX 1.1 Session Export (Last 24h).txt" --list
```

2. **Interactive mode (choose drive, 5–7m window, and inject beats with prompts):**

```bash
python3 tools/export_to_loop.py ~/storage/downloads/"RadarHUD GPX 1.1 Session Export (Last 24h).txt" -i
```

3. **One-shot CLI export with multiple injected beats at explicit time codes:**

```bash
python3 tools/export_to_loop.py ~/storage/downloads/"RadarHUD GPX 1.1 Session Export (Last 24h).txt" \
  --drive 5 \
  --window-start auto \
  --window-sec 360 \
  --inject "laser@01:30:gun=DragonEye Compact,state=JAMMING" \
  --inject "io-ka@02:45:freq=34712" \
  --inject "bogey@03:30:band=K,freq=24150,sig=6,dir=REAR" \
  --inject "lockout@04:10"
```

### Key CLI Flags

| Flag | Default | Description |
| :--- | :--- | :--- |
| `--list` | `false` | Print detected drives, band counts, roads, and best windows without writing a file. |
| `--drive <N>` | busiest | Select `1`-based drive segment from the export. |
| `--gap-minutes <M>` | `5.0` | Time gap in minutes used to split multi-drive exports. |
| `--window-start <auto\|MM:SS\|sec>` | `auto` | Start offset inside the chosen drive (`auto` picks the densest encounter cluster). |
| `--window-sec <30..420>` | `360` | Maximum active loop duration in seconds (`300–420` recommended for 5–7 min bench runs). |
| `--profile <NAME>` | `R8W` | Detector profile baseline (`R8W`, `R4W`, `R9W`, `V1_GEN2`, `STANDALONE_GPS`). |
| `--inject <SPEC>` | none | Repeatable beat spec: `<type>@<MM:SS\|auto>[:k=v,...]`. Types: `laser`, `bogey`, `io-ka`, `lockout`, `quiet-ride`, `waze`, `camera`, `overspeed`, `reroute`, `gps-loss`. |
| `--extra-beats <PATH>` | none | Merge a JSON array of custom `LOOP.md` actions into the generated script. |
| `--no-arrival` | `false` | Omit the Segment 2 `GATED_ARRIVAL_DEBRIEF` hold. |
| `--no-auto-rearm-rx` | `false` | Skip auto-appending `LASER_JAMMER_HARDWARE_REARM_RX` when laser beats exist. |
| `-i`, `--interactive` | `false` | Guided prompt flow for drive selection, slicing, and beat injection. |
| `-o`, `--output <PATH>` | `~/storage/downloads/` | Explicit output `.json` file path. |

### Importing Into RadarHUD

1. Run `export_to_loop.py` so the generated `*_loop.json` file is saved into `~/storage/downloads/` (or your `-o` path).
2. Load the `.json` file via RadarHUD's **AA Test Loop importer** (Android Storage Access Framework `ACTION_OPEN_DOCUMENT` picker — zero extra storage permissions required).
3. Simulated runs remain strictly isolated from saved trips, statistics, breadcrumbs, and lockouts. See [`../LOOP.md`](../LOOP.md) for the full JSON schema contract.
