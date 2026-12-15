#!/usr/bin/env python3
"""Convert GPX/GeoJSON session exports into LOOP.md schemaVersion=1 JSON scripts."""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

MAX_SCRIPT_BYTES = 256 * 1024  # 262,144 UTF-8 bytes
MIN_WINDOW_SEC = 300  # 5 minutes
MAX_WINDOW_SEC = 420  # 7 minutes
DEFAULT_WINDOW_SEC = 360  # 6 minutes

SUPPORTED_BANDS = {"KA", "K", "X", "LASER", "MRCD", "GATSO", "POP"}
SUPPORTED_DIRECTIONS = {"FRONT", "SIDE", "REAR", "UNKNOWN"}
SUPPORTED_PROFILES = {"R8W", "R4W", "R9W", "V1_GEN2", "STANDALONE_GPS"}
SUPPORTED_JAMMER_STATES = {"NONE", "JAMMING", "DISARMED", "RECEIVE_ONLY"}


@dataclass
class TrackPoint:
    timestamp: datetime
    lat: float
    lon: float
    speed_mph: float | None = None


@dataclass
class EncounterEvent:
    timestamp: datetime
    lat: float | None
    lon: float | None
    band: str | None = None
    frequency_mhz: float | None = None
    signal_strength: int | None = None
    direction: str | None = None
    speed_mph: float | None = None
    label: str = ""
    raw_desc: str = ""


@dataclass
class DriveSegment:
    index: int
    start: datetime
    end: datetime
    points: list[TrackPoint]
    encounters: list[EncounterEvent]

    @property
    def duration_sec(self) -> int:
        return max(15, int((self.end - self.start).total_seconds()))


@dataclass
class InjectedBeatSpec:
    kind: str
    time_code: str | None = None
    band: str | None = None
    frequency_mhz: float | None = None
    signal_strength: int | None = None
    direction: str | None = None
    speed_mph: float | None = None
    laser_gun_id: str | None = None
    laser_jammer_state: str | None = None
    hardware_mute_code: int | None = None
    duration_sec: float | None = None


def parse_iso_timestamp(raw: str | None) -> datetime | None:
    if not raw:
        return None
    text = raw.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
        if dt.tzinfo is None:
            return dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except ValueError:
        return None


def parse_time_code_sec(raw: str | None, max_sec: int) -> float | None:
    if raw is None:
        return None
    val = raw.strip().lower()
    if not val or val == "auto":
        return None
    if val.startswith("@"):
        val = val[1:].strip()
    if ":" in val:
        parts = val.split(":")
        if len(parts) != 2:
            raise ValueError(f"Invalid MM:SS time code '{raw}'.")
        mins = int(parts[0])
        secs = float(parts[1])
        total = mins * 60.0 + secs
    else:
        total = float(val)
    if total < 0.0:
        total = 0.0
    if total > float(max_sec):
        total = float(max(0, max_sec - 2))
    return round(total, 1)


def format_mm_ss(sec: float) -> str:
    total = max(0, int(round(sec)))
    mins, rem = divmod(total, 60)
    return f"{mins:02d}:{rem:02d}"


def clamp_int(val: Any, lo: int, hi: int, default: int) -> int:
    try:
        n = int(round(float(val)))
        return max(lo, min(hi, n))
    except (TypeError, ValueError):
        return default


def clamp_float(val: Any, lo: float, hi: float, default: float) -> float:
    try:
        x = float(val)
        if math.isnan(x) or math.isinf(x):
            return default
        return max(lo, min(hi, x))
    except (TypeError, ValueError):
        return default


def haversine_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))


def normalize_profile(raw: str | None) -> str:
    if not raw:
        return "R8W"
    u = raw.strip().upper()
    aliases = {
        "R8": "R8W",
        "R8W": "R8W",
        "R4": "R4W",
        "R4W": "R4W",
        "R9": "R9W",
        "R9W": "R9W",
        "V1": "V1_GEN2",
        "V1_GEN2": "V1_GEN2",
        "STANDALONE": "STANDALONE_GPS",
        "STANDALONE_GPS": "STANDALONE_GPS",
    }
    return aliases.get(u, "R8W")


def normalize_band(raw: str | None) -> str | None:
    if not raw:
        return None
    u = raw.strip().upper()
    mapping = {
        "KA": "KA",
        "K": "K",
        "X": "X",
        "LASER": "LASER",
        "MRCD": "MRCD",
        "MRCT": "MRCD",
        "GATSO": "GATSO",
        "MULTARADAR": "MRCD",
        "POP": "POP",
    }
    return mapping.get(u)


def normalize_direction(raw: str | None) -> str:
    if not raw:
        return "UNKNOWN"
    first_token = re.split(r"[-–>]+", raw.strip().upper())[0].strip()
    if first_token in SUPPORTED_DIRECTIONS:
        return first_token
    if first_token in {"F", "FWD", "AHEAD"}:
        return "FRONT"
    if first_token in {"R", "BWD", "BEHIND"}:
        return "REAR"
    if first_token in {"S", "SIDE_L", "SIDE_R"}:
        return "SIDE"
    return "UNKNOWN"


def parse_encounter_desc(name: str, desc: str) -> tuple[str | None, float | None, int | None, str, float | None]:
    combined = f"{name} {desc}".strip()
    band: str | None = None
    freq_mhz: float | None = None
    sig: int | None = None
    direction = "UNKNOWN"
    speed_mph: float | None = None

    m_band = re.search(r"\bBand=([A-Za-z0-9_]+)", combined, re.IGNORECASE)
    if m_band:
        band = normalize_band(m_band.group(1))
    if not band:
        m_b2 = re.search(r"\b(MRCD|MultaRadar|Gatso|Laser|Ka|K|X|POP)\b", combined, re.IGNORECASE)
        if m_b2:
            band = normalize_band(m_b2.group(1))

    m_freq_ghz = re.search(r"\bFreq=([0-9]+(?:\.[0-9]+)?)\s*GHz\b", combined, re.IGNORECASE)
    if m_freq_ghz:
        freq_mhz = round(float(m_freq_ghz.group(1)) * 1000.0, 2)
    else:
        m_freq_mhz = re.search(r"\bFreq(?:uency)?=([0-9]+(?:\.[0-9]+)?)\s*MHz\b", combined, re.IGNORECASE)
        if m_freq_mhz:
            freq_mhz = round(float(m_freq_mhz.group(1)), 2)

    m_bars = re.search(r"\bPeakBars=([0-8])\s*/\s*8\b", combined, re.IGNORECASE)
    if m_bars:
        sig = int(m_bars.group(1))

    m_dir = re.search(r"\bDir=([A-Za-z0-9_>-]+)", combined, re.IGNORECASE)
    if m_dir:
        direction = normalize_direction(m_dir.group(1))

    m_spd = re.search(r"\bSpeed=([0-9]+(?:\.[0-9]+)?)\s*mph\b", combined, re.IGNORECASE)
    if m_spd:
        speed_mph = clamp_float(m_spd.group(1), 0.0, 200.0, 0.0)

    return band, freq_mhz, sig, direction, speed_mph


def parse_gpx(path: Path) -> tuple[list[TrackPoint], list[EncounterEvent]]:
    tree = ET.parse(path)
    root = tree.getroot()
    points: list[TrackPoint] = []
    encounters: list[EncounterEvent] = []

    def local_name(tag: str) -> str:
        return tag.split("}", 1)[-1] if "}" in tag else tag

    for elem in root.iter():
        lname = local_name(elem.tag)
        if lname in {"trkpt", "rtept"}:
            lat_s = elem.attrib.get("lat")
            lon_s = elem.attrib.get("lon")
            if not lat_s or not lon_s:
                continue
            lat, lon = float(lat_s), float(lon_s)
            dt: datetime | None = None
            speed_mph: float | None = None
            for child in elem:
                cl = local_name(child.tag)
                txt = (child.text or "").strip()
                if cl == "time":
                    dt = parse_iso_timestamp(txt)
                elif cl == "speed" and txt:
                    try:
                        speed_mph = round(float(txt) * 2.236936, 1)
                    except ValueError:
                        pass
            if dt:
                points.append(TrackPoint(timestamp=dt, lat=lat, lon=lon, speed_mph=speed_mph))

        elif lname == "wpt":
            lat_s = elem.attrib.get("lat")
            lon_s = elem.attrib.get("lon")
            lat = float(lat_s) if lat_s else None
            lon = float(lon_s) if lon_s else None
            dt = None
            name = ""
            desc = ""
            for child in elem:
                cl = local_name(child.tag)
                txt = (child.text or "").strip()
                if cl == "time":
                    dt = parse_iso_timestamp(txt)
                elif cl == "name":
                    name = txt
                elif cl in {"desc", "cmt"} and txt:
                    desc = f"{desc} {txt}".strip()
            if dt:
                band, freq_mhz, sig, direction, speed_mph = parse_encounter_desc(name, desc)
                road_m = re.search(r"\bRoad=([^;]+)", desc)
                road_suffix = f" ({road_m.group(1).strip()})" if road_m else ""
                label = f"{name or band or 'Encounter'}{road_suffix}"[:64]
                encounters.append(
                    EncounterEvent(
                        timestamp=dt,
                        lat=lat,
                        lon=lon,
                        band=band,
                        frequency_mhz=freq_mhz,
                        signal_strength=sig,
                        direction=direction,
                        speed_mph=speed_mph,
                        label=label,
                        raw_desc=f"{name} {desc}".strip(),
                    )
                )

    points.sort(key=lambda p: p.timestamp)
    encounters.sort(key=lambda e: e.timestamp)
    return points, encounters


def parse_geojson(path: Path) -> tuple[list[TrackPoint], list[EncounterEvent]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    points: list[TrackPoint] = []
    encounters: list[EncounterEvent] = []
    features = data.get("features") if isinstance(data, dict) else []
    if not isinstance(features, list):
        return points, encounters

    for feat in features:
        if not isinstance(feat, dict):
            continue
        props = feat.get("properties") if isinstance(feat.get("properties"), dict) else {}
        geom = feat.get("geometry") if isinstance(feat.get("geometry"), dict) else {}
        gtype = geom.get("type")
        coords = geom.get("coordinates")
        ts = parse_iso_timestamp(str(props.get("timestamp") or props.get("time") or ""))

        if gtype == "LineString" and isinstance(coords, list):
            for pt in coords:
                if isinstance(pt, list) and len(pt) >= 2 and ts:
                    points.append(TrackPoint(timestamp=ts, lat=float(pt[1]), lon=float(pt[0])))
        elif gtype == "Point" and isinstance(coords, list) and len(coords) >= 2 and ts:
            lon, lat = float(coords[0]), float(coords[1])
            label = str(props.get("label") or props.get("name") or "Encounter")
            desc = f"{label} {json.dumps(props, ensure_ascii=False)}"
            band, freq_mhz, sig, direction, speed_mph = parse_encounter_desc(label, desc)
            encounters.append(
                EncounterEvent(
                    timestamp=ts,
                    lat=lat,
                    lon=lon,
                    band=band,
                    frequency_mhz=freq_mhz,
                    signal_strength=sig,
                    direction=direction,
                    speed_mph=speed_mph,
                    label=label[:64],
                    raw_desc=desc,
                )
            )

    points.sort(key=lambda p: p.timestamp)
    encounters.sort(key=lambda e: e.timestamp)
    return points, encounters


def load_export(path: Path) -> tuple[list[TrackPoint], list[EncounterEvent]]:
    head = path.read_text(encoding="utf-8", errors="replace").lstrip()
    if head.startswith("{"):
        return parse_geojson(path)
    if head.startswith("<") or "<?xml" in head[:120] or "<gpx" in head[:400]:
        return parse_gpx(path)
    raise ValueError(f"Unsupported export format in {path} (expected GPX XML or GeoJSON).")


def segment_drives(
    points: list[TrackPoint],
    encounters: list[EncounterEvent],
    gap_minutes: float = 5.0,
) -> list[DriveSegment]:
    gap_sec = gap_minutes * 60.0
    if not points and not encounters:
        return []

    if not points:
        groups: list[list[EncounterEvent]] = [[encounters[0]]]
        for ev in encounters[1:]:
            if (ev.timestamp - groups[-1][-1].timestamp).total_seconds() > gap_sec:
                groups.append([ev])
            else:
                groups[-1].append(ev)
        return [
            DriveSegment(index=i + 1, start=g[0].timestamp, end=g[-1].timestamp, points=[], encounters=g)
            for i, g in enumerate(groups)
        ]

    pt_groups: list[list[TrackPoint]] = [[points[0]]]
    for pt in points[1:]:
        dt = (pt.timestamp - pt_groups[-1][-1].timestamp).total_seconds()
        dist = haversine_meters(pt_groups[-1][-1].lat, pt_groups[-1][-1].lon, pt.lat, pt.lon)
        if dt > gap_sec and (dist > 15.0 or dt > gap_sec * 2):
            pt_groups.append([pt])
        else:
            pt_groups[-1].append(pt)

    segments: list[DriveSegment] = []
    match_pad_sec = 180.0
    for idx, grp in enumerate(pt_groups):
        start = grp[0].timestamp
        end = grp[-1].timestamp
        matched = [
            ev
            for ev in encounters
            if (start.timestamp() - match_pad_sec) <= ev.timestamp.timestamp() <= (end.timestamp() + match_pad_sec)
        ]
        segments.append(
            DriveSegment(
                index=idx + 1,
                start=start,
                end=end,
                points=grp,
                encounters=matched,
            )
        )

    seen_ev: set[int] = set()
    for seg in segments:
        unique_evs: list[EncounterEvent] = []
        for ev in seg.encounters:
            ev_key = id(ev)
            if ev_key not in seen_ev:
                seen_ev.add(ev_key)
                unique_evs.append(ev)
        seg.encounters = unique_evs

    return segments


def find_best_window_start_sec(seg: DriveSegment, window_sec: int) -> float:
    total_sec = max(0.0, (seg.end - seg.start).total_seconds())
    if total_sec <= window_sec or not seg.encounters:
        return 0.0

    offsets = sorted(
        max(0.0, min(total_sec, (ev.timestamp - seg.start).total_seconds()))
        for ev in seg.encounters
    )
    best_start = 0.0
    best_score = -1.0

    candidates: list[float] = [0.0]
    for off in offsets:
        candidates.append(max(0.0, min(total_sec - window_sec, off - 30.0)))
    step_t = 0.0
    while step_t <= max(0.0, total_sec - window_sec):
        candidates.append(step_t)
        step_t += 30.0

    for cand in sorted(set(candidates)):
        win_end = cand + window_sec
        in_win = [off for off in offsets if cand <= off <= win_end]
        center_bonus = 0.25 if in_win and (cand + 20.0 <= in_win[0]) else 0.0
        score = float(len(in_win)) + center_bonus
        if score > best_score:
            best_score = score
            best_start = cand

    return round(best_start, 1)


def build_injected_action(
    spec: InjectedBeatSpec,
    idx: int,
    elapsed_sec: float,
    default_lat: float,
    default_lon: float,
) -> dict[str, Any]:
    kind = spec.kind.strip().lower()
    mm_ss = format_mm_ss(elapsed_sec)

    if kind == "laser":
        gun_id = (spec.laser_gun_id or "DragonEye Compact").strip()[:64]
        state = (spec.laser_jammer_state or "JAMMING").strip().upper()
        if state not in SUPPORTED_JAMMER_STATES:
            state = "JAMMING"
        return {
            "id": f"inj_laser_{idx:02d}",
            "label": f"Injected Laser ({gun_id}) @ {mm_ss}",
            "category": "LaserJammer",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "LASER_JAMMER_SEQUENCE",
            "band": "LASER",
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 8),
            "direction": normalize_direction(spec.direction or "FRONT"),
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "laserJammerConnected": True,
            "laserJammerState": state,
            "laserGunId": gun_id,
            "durationSec": clamp_float(spec.duration_sec, 0.5, 120.0, 6.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Laser jammer sequence",
        }

    if kind in {"bogey", "multi-bogey", "multi_bogey"}:
        band = normalize_band(spec.band) or "KA"
        freq = clamp_float(spec.frequency_mhz, 100.0, 100000.0, 34712.0 if band == "KA" else 24150.0)
        action_type = "MULTI_BOGEY_STACK" if kind != "bogey" else "WAZE_HAZARD"
        category = "Radar" if kind != "bogey" else "Hazard"
        return {
            "id": f"inj_{kind.replace('-', '_')}_{idx:02d}",
            "label": f"Injected {band} {freq:.0f} MHz @ {mm_ss}",
            "category": category,
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": action_type,
            "band": band,
            "frequencyMhz": freq,
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 7),
            "direction": normalize_direction(spec.direction or "FRONT"),
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "durationSec": clamp_float(spec.duration_sec, 0.5, 120.0, 8.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] {action_type}",
        }

    if kind in {"io-ka", "io_ka", "io"}:
        freq = clamp_float(spec.frequency_mhz, 100.0, 100000.0, 34712.0)
        return {
            "id": f"inj_io_ka_{idx:02d}",
            "label": f"Injected IO Ka {freq:.0f} MHz @ {mm_ss}",
            "category": "Radar",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "IO_KA_GHOST_TAIL",
            "band": "KA",
            "frequencyMhz": freq,
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 8),
            "direction": normalize_direction(spec.direction or "FRONT"),
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "durationSec": clamp_float(spec.duration_sec, 0.5, 2.4, 2.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] <2.5s IO Ka burst for ghost tail",
        }

    if kind in {"lockout", "quiet-ride", "quiet_ride"}:
        is_quiet = kind in {"quiet-ride", "quiet_ride"}
        mute_code = 6 if is_quiet else 3
        band = normalize_band(spec.band) or ("K" if not is_quiet else "X")
        if band in {"KA", "LASER", "POP"} and mute_code == 3:
            band = "K"
        return {
            "id": f"inj_{kind.replace('-', '_')}_{idx:02d}",
            "label": f"Injected {band} MuteCode={mute_code} @ {mm_ss}",
            "category": "Radar",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
            "band": band,
            "frequencyMhz": clamp_float(spec.frequency_mhz, 100.0, 100000.0, 24150.0 if band == "K" else 10525.0),
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 4),
            "direction": normalize_direction(spec.direction or "SIDE"),
            "hardwareMuteCode": mute_code,
            "durationSec": clamp_float(spec.duration_sec, 0.5, 120.0, 5.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Lockout/Quiet-Ride check",
        }

    raise ValueError(f"Unsupported injected beat type '{spec.kind}'.")


def build_script_for_window(
    seg: DriveSegment,
    source_path: Path,
    window_start_sec: float,
    window_sec: int,
    profile: str,
    injections: list[InjectedBeatSpec],
) -> tuple[dict[str, Any], list[str]]:
    win_clamped_sec = max(MIN_WINDOW_SEC, min(MAX_WINDOW_SEC, int(window_sec)))
    win_start_dt = datetime.fromtimestamp(seg.start.timestamp() + window_start_sec, tz=timezone.utc)
    win_end_dt = datetime.fromtimestamp(win_start_dt.timestamp() + win_clamped_sec, tz=timezone.utc)

    win_points = [p for p in seg.points if win_start_dt <= p.timestamp <= win_end_dt]
    anchor_pt = win_points[0] if win_points else (seg.points[0] if seg.points else None)
    base_lat = anchor_pt.lat if anchor_pt else 41.0317
    base_lon = anchor_pt.lon if anchor_pt else -73.7663

    speeds = [p.speed_mph for p in win_points if p.speed_mph is not None and p.speed_mph > 1.0]
    enc_speeds = [e.speed_mph for e in seg.encounters if e.speed_mph is not None and e.speed_mph > 1.0]
    all_speeds = speeds + enc_speeds
    cruising_mph = clamp_float(sum(all_speeds) / len(all_speeds), 5.0, 140.0, 32.0) if all_speeds else 32.0

    timeline_rows: list[tuple[float, str, str, dict[str, Any]]] = []

    start_action: dict[str, Any] = {
        "id": f"d{seg.index}_w_start",
        "label": f"Drive #{seg.index} Slice Start ({win_start_dt.strftime('%H:%M:%S')}Z)",
        "category": "Navigation",
        "enabled": True,
        "trigger": {"elapsedSec": 0.0, "segmentSec": 0.0},
        "actionType": "NAV_CORRIDOR_START",
        "speedMph": round(cruising_mph, 1),
        "lat": round(base_lat, 6),
        "lon": round(base_lon, 6),
        "notes": f"[SRC {win_start_dt.strftime('%H:%M:%S')}Z] Window start from {source_path.name}",
    }
    timeline_rows.append((0.0, f"SRC {win_start_dt.strftime('%H:%M:%S')}Z", "NAV_CORRIDOR_START", start_action))

    win_encounters = [
        ev for ev in seg.encounters if win_start_dt <= ev.timestamp <= win_end_dt
    ]
    win_encounters.sort(key=lambda e: e.timestamp)

    for idx, ev in enumerate(win_encounters, start=1):
        rel_sec = round(max(1.0, min(float(win_clamped_sec - 10), (ev.timestamp - win_start_dt).total_seconds())), 1)
        band = ev.band
        action_type = "WAZE_HAZARD"
        category = "Hazard"
        if band == "LASER":
            action_type = "LASER_JAMMER_SEQUENCE"
            category = "LaserJammer"
        elif band in {"KA", "K", "X", "MRCD", "GATSO", "POP"}:
            action_type = "MULTI_BOGEY_STACK"
            category = "Radar"

        beat: dict[str, Any] = {
            "id": f"d{seg.index}_ev_{idx:02d}",
            "label": ev.label,
            "category": category,
            "enabled": True,
            "trigger": {"elapsedSec": rel_sec, "segmentSec": rel_sec},
            "actionType": action_type,
            "durationSec": 6.0,
            "notes": f"[SRC {ev.timestamp.strftime('%H:%M:%S')}Z] {ev.raw_desc[:180]}",
        }
        if band:
            beat["band"] = band
        if ev.frequency_mhz is not None:
            beat["frequencyMhz"] = ev.frequency_mhz
        if ev.signal_strength is not None:
            beat["signalStrength"] = clamp_int(ev.signal_strength, 0, 8, 4)
        if ev.direction and ev.direction != "UNKNOWN":
            beat["direction"] = ev.direction
        if ev.speed_mph is not None:
            beat["speedMph"] = ev.speed_mph
        if ev.lat is not None and ev.lon is not None:
            beat["lat"] = round(ev.lat, 6)
            beat["lon"] = round(ev.lon, 6)

        timeline_rows.append((rel_sec, f"SRC {ev.timestamp.strftime('%H:%M:%S')}Z", action_type, beat))

    used_times = [row[0] for row in timeline_rows]
    auto_cursor = 45.0
    for inj_idx, spec in enumerate(injections, start=1):
        if spec.time_code and spec.time_code.strip().lower() != "auto":
            t_sec = parse_time_code_sec(spec.time_code, win_clamped_sec)
            assert t_sec is not None
        else:
            while any(abs(t - auto_cursor) < 12.0 for t in used_times) and auto_cursor < float(win_clamped_sec - 15):
                auto_cursor += 15.0
            t_sec = round(min(float(win_clamped_sec - 15), auto_cursor), 1)
            auto_cursor += 20.0
        used_times.append(t_sec)
        inj_beat = build_injected_action(spec, inj_idx, t_sec, base_lat, base_lon)
        mm_ss = format_mm_ss(t_sec)
        timeline_rows.append((t_sec, f"INJECTED @{mm_ss}", str(inj_beat["actionType"]), inj_beat))

    free_drive_sec = float(max(2, win_clamped_sec - 8))
    tail_pt = win_points[-1] if win_points else anchor_pt
    free_drive_beat: dict[str, Any] = {
        "id": f"d{seg.index}_free_drive",
        "label": "Moving Free-Drive Tail",
        "category": "FreeDrive",
        "enabled": True,
        "trigger": {"elapsedSec": free_drive_sec, "segmentSec": free_drive_sec},
        "actionType": "MOVING_FREE_DRIVE",
        "speedMph": round(cruising_mph, 1),
        "durationSec": 8.0,
        "notes": f"[SRC {win_end_dt.strftime('%H:%M:%S')}Z] Window end free-drive tail",
    }
    if tail_pt:
        free_drive_beat["lat"] = round(tail_pt.lat, 6)
        free_drive_beat["lon"] = round(tail_pt.lon, 6)
    timeline_rows.append((free_drive_sec, f"SRC {win_end_dt.strftime('%H:%M:%S')}Z", "MOVING_FREE_DRIVE", free_drive_beat))

    timeline_rows.sort(key=lambda r: r[0])
    ordered_actions = [r[3] for r in timeline_rows]

    slug = re.sub(r"[^a-z0-9._-]+", "-", f"d{seg.index}_{int(win_clamped_sec)}s_{source_path.stem.lower()}").strip("-")[:64]
    script: dict[str, Any] = {
        "schemaVersion": 1,
        "scriptId": slug or f"drive_{seg.index}_loop",
        "title": f"Drive #{seg.index} ({format_mm_ss(win_clamped_sec)} Window)",
        "description": f"Sliced {win_clamped_sec}s window ({win_start_dt.strftime('%H:%M:%S')}Z..{win_end_dt.strftime('%H:%M:%S')}Z) from {source_path.name}.",
        "defaultDetectorProfile": profile,
        "loopDurationSec": win_clamped_sec,
        "actions": ordered_actions,
    }

    while len(json.dumps(script, indent=2).encode("utf-8")) > MAX_SCRIPT_BYTES and len(script["actions"]) > 2:
        script["actions"].pop(-2)

    preview_lines = [
        f"  {format_mm_ss(sec)} ({sec:5.1f}s) | {src_tag:18s} | {act_type:26s} | {beat['label']}"
        for sec, src_tag, act_type, beat in timeline_rows
    ]
    return script, preview_lines


def prompt_interactive(
    segments: list[DriveSegment],
    default_profile: str,
    default_window_sec: int,
    initial_injections: list[InjectedBeatSpec],
) -> tuple[DriveSegment, float, int, str, list[InjectedBeatSpec]]:
    print("\nDetected drives:")
    for seg in segments:
        print(
            f"  [{seg.index}] {seg.start.strftime('%Y-%m-%d %H:%M:%S')}Z -> {seg.end.strftime('%H:%M:%S')}Z "
            f"({seg.duration_sec}s, {len(seg.points)} pts, {len(seg.encounters)} encounters)"
        )

    best_seg = max(segments, key=lambda s: len(s.encounters))
    pick_raw = input(f"Select drive [1-{len(segments)}] (suggested #{best_seg.index}): ").strip()
    chosen_seg = best_seg
    if pick_raw:
        chosen_idx = int(pick_raw)
        chosen_seg = next((s for s in segments if s.index == chosen_idx), best_seg)

    win_raw = input(f"Test window duration in seconds [{MIN_WINDOW_SEC}-{MAX_WINDOW_SEC}] (default {default_window_sec}): ").strip()
    window_sec = clamp_int(win_raw, MIN_WINDOW_SEC, MAX_WINDOW_SEC, default_window_sec) if win_raw else default_window_sec

    auto_start = find_best_window_start_sec(chosen_seg, window_sec)
    start_raw = input(
        f"Window start [auto={format_mm_ss(auto_start)}/{auto_start:.0f}s, or enter MM:SS/sec]: "
    ).strip()
    if not start_raw or start_raw.lower() == "auto":
        window_start_sec = auto_start
    else:
        parsed_start = parse_time_code_sec(start_raw, max(0, chosen_seg.duration_sec - window_sec))
        window_start_sec = parsed_start if parsed_start is not None else auto_start

    prof_raw = input(f"Detector profile ({'/'.join(sorted(SUPPORTED_PROFILES))}) [default {default_profile}]: ").strip()
    profile = normalize_profile(prof_raw) if prof_raw else default_profile

    injections = list(initial_injections)
    while True:
        add_more = input("Inject an extra alert/bogey beat? [y/N]: ").strip().lower()
        if add_more not in {"y", "yes"}:
            break
        kind = input("Beat type [laser / multi-bogey / bogey / io-ka / lockout / quiet-ride]: ").strip().lower()
        t_code = input(f"Time code inside 00:00..{format_mm_ss(window_sec)} (MM:SS, sec, or 'auto'): ").strip() or "auto"
        spec = InjectedBeatSpec(kind=kind, time_code=t_code)
        if kind == "laser":
            spec.laser_gun_id = input("Laser Gun ID [default 'DragonEye Compact']: ").strip() or "DragonEye Compact"
            spec.laser_jammer_state = input("Jammer state [JAMMING / DISARMED / RECEIVE_ONLY] (default JAMMING): ").strip() or "JAMMING"
        elif kind in {"bogey", "multi-bogey", "io-ka"}:
            if kind != "io-ka":
                spec.band = input("Band [KA / K / X / MRCD] (default KA): ").strip() or "KA"
            freq_s = input("Frequency MHz (e.g., 34712 or 24150, blank for default): ").strip()
            if freq_s:
                spec.frequency_mhz = float(freq_s)
            sig_s = input("Signal strength [0-8] (blank for default): ").strip()
            if sig_s:
                spec.signal_strength = int(sig_s)
            dir_s = input("Direction [FRONT / SIDE / REAR] (default FRONT): ").strip()
            if dir_s:
                spec.direction = dir_s
        injections.append(spec)
        print(f"Queued {kind} at time code '{t_code}'.")

    return chosen_seg, window_start_sec, window_sec, profile, injections


def main() -> int:
    parser = argparse.ArgumentParser(description="Slice a GPX/GeoJSON drive into a 5-7 min LOOP.md schema v1 script.")
    parser.add_argument("input_file", help="Path to exported .gpx, .txt, or .geojson file")
    parser.add_argument("-o", "--output", help="Output .json path (defaults to ~/storage/downloads/)")
    parser.add_argument("--drive", type=int, help="1-based drive index to convert")
    parser.add_argument("--gap-minutes", type=float, default=5.0, help="Gap in minutes used to split drives (default: 5.0)")
    parser.add_argument("--window-start", default="auto", help="Window start ('auto', MM:SS, or seconds)")
    parser.add_argument("--window-sec", type=int, default=DEFAULT_WINDOW_SEC, help="Window length in seconds (300..420, default: 360)")
    parser.add_argument("--profile", default="R8W", help="Default detector profile (R8W, R4W, R9W, V1_GEN2, STANDALONE_GPS)")
    parser.add_argument("--add-laser", nargs="?", const="auto", metavar="@MM:SS|sec", help="Inject a laser sequence beat")
    parser.add_argument("--gun", help="Laser Gun ID for --add-laser (e.g., 'DragonEye Compact' or '14')")
    parser.add_argument("--jammer-state", help="Laser jammer state (JAMMING, DISARMED, RECEIVE_ONLY, NONE)")
    parser.add_argument("--add-bogey", nargs="?", const="auto", metavar="@MM:SS|sec", help="Inject a multi-bogey radar beat")
    parser.add_argument("--add-io-ka", nargs="?", const="auto", metavar="@MM:SS|sec", help="Inject a <2.5s IO Ka burst beat")
    parser.add_argument("--add-lockout", nargs="?", const="auto", metavar="@MM:SS|sec", help="Inject a returning-lockout check beat")
    parser.add_argument("--add-quiet-ride", nargs="?", const="auto", metavar="@MM:SS|sec", help="Inject a Quiet-Ride mute check beat")
    parser.add_argument("--band", help="Band override for injected radar/lockout beat")
    parser.add_argument("--freq", type=float, help="Frequency in MHz for injected beat")
    parser.add_argument("--sig", type=int, help="Signal strength (0..8) for injected beat")
    parser.add_argument("--dir", dest="direction", help="Direction (FRONT, SIDE, REAR) for injected beat")
    parser.add_argument("-i", "--interactive", action="store_true", help="Interactive prompts for drive, window, and beats")
    args = parser.parse_args()

    in_path = Path(args.input_file).expanduser()
    if not in_path.exists():
        print(f"Error: file not found: {in_path}", file=sys.stderr)
        return 1

    points, encounters = load_export(in_path)
    segments = segment_drives(points, encounters, gap_minutes=args.gap_minutes)
    if not segments:
        print("Error: no drive segments found in export.", file=sys.stderr)
        return 1

    window_sec = max(MIN_WINDOW_SEC, min(MAX_WINDOW_SEC, int(args.window_sec)))
    profile = normalize_profile(args.profile)

    injections: list[InjectedBeatSpec] = []
    if args.add_laser is not None:
        injections.append(
            InjectedBeatSpec(
                kind="laser",
                time_code=args.add_laser,
                signal_strength=args.sig,
                direction=args.direction,
                laser_gun_id=args.gun,
                laser_jammer_state=args.jammer_state,
            )
        )
    if args.add_bogey is not None:
        injections.append(
            InjectedBeatSpec(
                kind="multi-bogey",
                time_code=args.add_bogey,
                band=args.band,
                frequency_mhz=args.freq,
                signal_strength=args.sig,
                direction=args.direction,
            )
        )
    if args.add_io_ka is not None:
        injections.append(
            InjectedBeatSpec(
                kind="io-ka",
                time_code=args.add_io_ka,
                frequency_mhz=args.freq,
                signal_strength=args.sig,
                direction=args.direction,
            )
        )
    if args.add_lockout is not None:
        injections.append(
            InjectedBeatSpec(
                kind="lockout",
                time_code=args.add_lockout,
                band=args.band,
                frequency_mhz=args.freq,
                signal_strength=args.sig,
                direction=args.direction,
            )
        )
    if args.add_quiet_ride is not None:
        injections.append(
            InjectedBeatSpec(
                kind="quiet-ride",
                time_code=args.add_quiet_ride,
                band=args.band,
                frequency_mhz=args.freq,
                signal_strength=args.sig,
                direction=args.direction,
            )
        )

    if args.interactive:
        chosen_seg, window_start_sec, window_sec, profile, injections = prompt_interactive(
            segments, profile, window_sec, injections
        )
    else:
        if args.drive is not None:
            chosen_seg = next((s for s in segments if s.index == args.drive), segments[0])
        else:
            chosen_seg = max(segments, key=lambda s: len(s.encounters))

        if args.window_start.strip().lower() == "auto":
            window_start_sec = find_best_window_start_sec(chosen_seg, window_sec)
        else:
            parsed = parse_time_code_sec(args.window_start, max(0, chosen_seg.duration_sec - window_sec))
            window_start_sec = parsed if parsed is not None else find_best_window_start_sec(chosen_seg, window_sec)

    script, preview_lines = build_script_for_window(
        seg=chosen_seg,
        source_path=in_path,
        window_start_sec=window_start_sec,
        window_sec=window_sec,
        profile=profile,
        injections=injections,
    )

    out_text = json.dumps(script, indent=2)
    out_bytes = len(out_text.encode("utf-8"))
    if out_bytes > MAX_SCRIPT_BYTES:
        print(f"Error: output size {out_bytes} bytes exceeds {MAX_SCRIPT_BYTES} byte limit.", file=sys.stderr)
        return 1

    if args.output:
        out_path = Path(args.output).expanduser()
    else:
        downloads = Path("~/storage/downloads").expanduser()
        out_dir = downloads if downloads.is_dir() else in_path.parent
        out_path = out_dir / f"{script['scriptId']}_loop.json"

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(out_text, encoding="utf-8")

    print(f"\nGenerated {out_path} ({out_bytes} bytes / {MAX_SCRIPT_BYTES} max, {len(script['actions'])} actions)")
    print("Timeline (MM:SS / elapsedSec):")
    for line in preview_lines:
        print(line)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
