#!/usr/bin/env python3
"""Convert RadarHUD GPX/GeoJSON session exports into LOOP.md schemaVersion=1 JSON scripts."""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

SCHEMA_VERSION = 1
MAX_SCRIPT_BYTES = 256 * 1024  # 262,144 UTF-8 bytes
MIN_LOOP_SEC = 30
MAX_LOOP_SEC = 3600
MIN_WINDOW_SEC = 300   # 5 minutes
MAX_WINDOW_SEC = 420   # 7 minutes
DEFAULT_WINDOW_SEC = 360  # 6 minutes
DEFAULT_FREE_DRIVE_SEC = 45
DEFAULT_ARRIVAL_HOLD_SEC = 20.0

SUPPORTED_BANDS = {"KA", "K", "X", "LASER", "MRCD", "GATSO", "POP"}
LOCKOUT_PROTECTED_BANDS = {"KA", "LASER", "POP"}
SUPPORTED_DIRECTIONS = {"FRONT", "SIDE", "REAR", "UNKNOWN"}
SUPPORTED_PROFILES = {"R8W", "R4W", "R9W", "V1_GEN2", "STANDALONE_GPS"}
SUPPORTED_JAMMER_STATES = {"NONE", "JAMMING", "DISARMED", "RECEIVE_ONLY"}
SUPPORTED_ACTION_TYPES = {
    "NAV_CORRIDOR_START",
    "WAZE_HAZARD",
    "OVERSPEED_RISK_SPIKE",
    "ROAD_CONTROL_CAMERA",
    "MULTI_BOGEY_STACK",
    "IO_KA_GHOST_TAIL",
    "LASER_JAMMER_SEQUENCE",
    "LASER_JAMMER_HARDWARE_REARM_RX",
    "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
    "ROUTE_OFF_COURSE_REROUTE",
    "GPS_LOSS_RECOVERY",
    "GATED_ARRIVAL_DEBRIEF",
    "MOVING_FREE_DRIVE",
}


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
    direction: str = "UNKNOWN"
    speed_mph: float | None = None
    road: str = ""
    event_type: str = ""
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
        return max(MIN_LOOP_SEC, int(round((self.end - self.start).total_seconds())))

    def band_summary(self) -> str:
        if not self.encounters:
            return "none"
        counts = Counter(e.band or ("WAZE" if is_waze_event(e) else "OTHER") for e in self.encounters)
        return ", ".join(f"{b}x{n}" for b, n in counts.most_common(4))

    def road_summary(self, limit: int = 3) -> str:
        roads: list[str] = []
        for e in self.encounters:
            if e.road and e.road not in roads:
                roads.append(e.road)
        return " -> ".join(roads[:limit]) if roads else "n/a"


@dataclass
class InjectedBeatSpec:
    kind: str
    time_code: str = "auto"
    band: str | None = None
    frequency_mhz: float | None = None
    signal_strength: int | None = None
    direction: str | None = None
    speed_mph: float | None = None
    laser_gun_id: str | None = None
    laser_jammer_state: str | None = None
    duration_sec: float | None = None


def parse_iso_timestamp(raw: str | None) -> datetime | None:
    if not raw:
        return None
    text = raw.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
        return dt.replace(tzinfo=timezone.utc) if dt.tzinfo is None else dt.astimezone(timezone.utc)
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
        total = int(parts[0]) * 60.0 + float(parts[1])
    else:
        total = float(val)
    total = max(0.0, min(float(max(0, max_sec)), total))
    return round(total, 1)


def format_mm_ss(sec: float) -> str:
    total = max(0, int(round(sec)))
    mins, rem = divmod(total, 60)
    return f"{mins:02d}:{rem:02d}"


def clamp_int(val: Any, lo: int, hi: int, default: int) -> int:
    try:
        return max(lo, min(hi, int(round(float(val)))))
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
    return aliases.get(raw.strip().upper(), "R8W")


def normalize_band(raw: str | None) -> str | None:
    if not raw:
        return None
    mapping = {
        "KA": "KA",
        "K": "K",
        "X": "X",
        "LASER": "LASER",
        "LIDAR": "LASER",
        "MRCD": "MRCD",
        "MRCT": "MRCD",
        "MULTARADAR": "MRCD",
        "GATSO": "GATSO",
        "POP": "POP",
    }
    return mapping.get(raw.strip().upper())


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


def is_waze_event(ev: EncounterEvent) -> bool:
    blob = f"{ev.event_type} {ev.label} {ev.raw_desc}".lower()
    return any(tok in blob for tok in ("waze", "wzsabre", "sabre", "police", "hazard"))


def parse_encounter_desc(
    name: str, desc: str
) -> tuple[str | None, float | None, int | None, str, float | None, str]:
    combined = f"{name} {desc}".strip()
    band: str | None = None
    freq_mhz: float | None = None
    sig: int | None = None
    direction = "UNKNOWN"
    speed_mph: float | None = None
    road = ""

    m_band = re.search(r"\bBand=([A-Za-z0-9_]+)", combined, re.IGNORECASE)
    if m_band:
        band = normalize_band(m_band.group(1))
    if not band:
        m_b2 = re.search(r"\b(MRCD|MRCT|MultaRadar|Gatso|Laser|Lidar|Ka|K|X|POP)\b", combined, re.IGNORECASE)
        if m_b2:
            band = normalize_band(m_b2.group(1))

    m_freq_ghz = re.search(r"(?:Freq=|\b)([0-9]+(?:\.[0-9]+)?)\s*GHz\b", combined, re.IGNORECASE)
    if m_freq_ghz:
        freq_mhz = round(float(m_freq_ghz.group(1)) * 1000.0, 2)
    else:
        m_freq_mhz = re.search(r"(?:Freq(?:uency)?=|\b)([0-9]{4,5}(?:\.[0-9]+)?)\s*MHz\b", combined, re.IGNORECASE)
        if m_freq_mhz:
            freq_mhz = round(float(m_freq_mhz.group(1)), 2)

    m_bars = re.search(r"\bPeakBars=([0-8])\s*/\s*8\b", combined, re.IGNORECASE)
    if m_bars:
        sig = int(m_bars.group(1))
    else:
        m_sig = re.search(r"\b([0-8])\s*/\s*8\b", combined)
        if m_sig:
            sig = int(m_sig.group(1))

    m_dir = re.search(r"\bDir=([A-Za-z0-9_>-]+)", combined, re.IGNORECASE)
    if m_dir:
        direction = normalize_direction(m_dir.group(1))

    m_spd = re.search(r"\bSpeed=([0-9]+(?:\.[0-9]+)?)\s*mph\b", combined, re.IGNORECASE)
    if m_spd:
        speed_mph = clamp_float(m_spd.group(1), 0.0, 200.0, 0.0)

    m_road = re.search(r"\bRoad=([^;]+)", desc)
    if m_road:
        road = m_road.group(1).strip()
        if "•" in road:
            road = road.split("•")[-1].strip()

    return band, freq_mhz, sig, direction, speed_mph, road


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
            wtype = ""
            for child in elem:
                cl = local_name(child.tag)
                txt = (child.text or "").strip()
                if cl == "time":
                    dt = parse_iso_timestamp(txt)
                elif cl == "name":
                    name = txt
                elif cl in {"desc", "cmt"} and txt:
                    desc = f"{desc} {txt}".strip()
                elif cl == "type" and txt:
                    wtype = txt
            if dt:
                band, freq_mhz, sig, direction, speed_mph, road = parse_encounter_desc(name, desc)
                road_suffix = f" ({road})" if road else ""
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
                        road=road,
                        event_type=wtype,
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
        base_ts = parse_iso_timestamp(str(props.get("timestamp") or props.get("time") or props.get("startTime") or ""))

        if gtype == "LineString" and isinstance(coords, list):
            ts_list = props.get("timestamps") if isinstance(props.get("timestamps"), list) else []
            for idx, pt in enumerate(coords):
                if isinstance(pt, list) and len(pt) >= 2:
                    pt_ts = parse_iso_timestamp(str(ts_list[idx])) if idx < len(ts_list) else base_ts
                    if pt_ts:
                        points.append(TrackPoint(timestamp=pt_ts, lat=float(pt[1]), lon=float(pt[0])))
        elif gtype == "Point" and isinstance(coords, list) and len(coords) >= 2 and base_ts:
            lon, lat = float(coords[0]), float(coords[1])
            kind = str(props.get("kind") or props.get("type") or props.get("category") or "").lower()
            if kind in {"breadcrumb", "gps", "track"} and not props.get("band"):
                spd = props.get("speedMph") or props.get("speed_mph")
                points.append(
                    TrackPoint(
                        timestamp=base_ts,
                        lat=lat,
                        lon=lon,
                        speed_mph=clamp_float(spd, 0.0, 200.0, 0.0) if spd is not None else None,
                    )
                )
            else:
                label = str(props.get("label") or props.get("name") or props.get("title") or "Encounter")
                desc = f"{label} {json.dumps(props, ensure_ascii=False)}"
                band, freq_mhz, sig, direction, speed_mph, road = parse_encounter_desc(label, desc)
                encounters.append(
                    EncounterEvent(
                        timestamp=base_ts,
                        lat=lat,
                        lon=lon,
                        band=band or normalize_band(str(props.get("band") or "")),
                        frequency_mhz=freq_mhz,
                        signal_strength=sig,
                        direction=direction,
                        speed_mph=speed_mph,
                        road=road or str(props.get("road") or ""),
                        event_type=kind,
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
    if head.startswith("<") or "<?xml" in head[:160] or "<gpx" in head[:400]:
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
    seen_ev: set[int] = set()
    for idx, grp in enumerate(pt_groups):
        raw_start = grp[0].timestamp
        raw_end = grp[-1].timestamp
        matched: list[EncounterEvent] = []
        for ev in encounters:
            if id(ev) in seen_ev:
                continue
            if (raw_start.timestamp() - match_pad_sec) <= ev.timestamp.timestamp() <= (raw_end.timestamp() + match_pad_sec):
                seen_ev.add(id(ev))
                matched.append(ev)
        eff_start = min([raw_start] + [ev.timestamp for ev in matched])
        eff_end = max([raw_end] + [ev.timestamp for ev in matched])
        segments.append(
            DriveSegment(index=idx + 1, start=eff_start, end=eff_end, points=grp, encounters=matched)
        )

    return segments


def estimate_cruising_mph(seg: DriveSegment, win_points: list[TrackPoint], win_encounters: list[EncounterEvent]) -> float:
    explicit = [e.speed_mph for e in win_encounters if e.speed_mph is not None and e.speed_mph >= 5.0]
    if not explicit:
        explicit = [p.speed_mph for p in win_points if p.speed_mph is not None and p.speed_mph >= 5.0]
    if explicit:
        explicit.sort()
        return round(clamp_float(explicit[len(explicit) // 2], 10.0, 120.0, 32.0), 1)

    derived: list[float] = []
    for a, b in zip(win_points, win_points[1:]):
        dt = (b.timestamp - a.timestamp).total_seconds()
        if 1.0 <= dt <= 15.0:
            meters = haversine_meters(a.lat, a.lon, b.lat, b.lon)
            mph = (meters / dt) * 2.236936
            if 5.0 <= mph <= 110.0:
                derived.append(mph)
    if derived:
        derived.sort()
        return round(clamp_float(derived[len(derived) // 2], 10.0, 120.0, 32.0), 1)
    return 32.0


def find_best_window(seg: DriveSegment, cap_sec: int) -> tuple[float, int, int]:
    """Return (best_start_sec, effective_window_sec, encounter_count_in_window)."""
    total_sec = max(0.0, (seg.end - seg.start).total_seconds())
    eff_win = int(min(cap_sec, max(MIN_LOOP_SEC, round(total_sec))))
    if total_sec <= eff_win or not seg.encounters:
        return 0.0, eff_win, len(seg.encounters)

    offsets = sorted(
        max(0.0, min(total_sec, (ev.timestamp - seg.start).total_seconds()))
        for ev in seg.encounters
    )
    candidates: list[float] = [0.0]
    for off in offsets:
        candidates.append(max(0.0, min(total_sec - eff_win, off - 25.0)))
    t = 0.0
    while t <= max(0.0, total_sec - eff_win):
        candidates.append(t)
        t += 30.0

    best_start = 0.0
    best_score = -1.0
    best_count = 0
    for cand in sorted(set(candidates)):
        win_end = cand + eff_win
        in_win = [
            ev for ev in seg.encounters
            if cand <= (ev.timestamp - seg.start).total_seconds() <= win_end
        ]
        distinct_bands = len({e.band for e in in_win if e.band})
        score = float(len(in_win)) + 0.35 * distinct_bands
        if score > best_score:
            best_score = score
            best_start = cand
            best_count = len(in_win)

    return round(best_start, 1), eff_win, best_count


def parse_inject_arg(raw: str) -> InjectedBeatSpec:
    """Parse syntax like 'laser@02:15:gun=DragonEye Compact,state=JAMMING' or 'io-ka@auto'."""
    head, *kv_rest = raw.split(":", 1)
    # Handle MM:SS before optional :key=val
    if "@" in raw:
        kind_part, rest = raw.split("@", 1)
        # If rest starts with MM:SS, keep the first colon as part of the time code
        m_mmss = re.match(r"^(\d{1,2}:\d{2}(?:\.\d+)?)(?::(.*))?$", rest)
        if m_mmss:
            t_code = m_mmss.group(1)
            kv_str = m_mmss.group(2) or ""
        else:
            t_parts = rest.split(":", 1)
            t_code = t_parts[0] or "auto"
            kv_str = t_parts[1] if len(t_parts) > 1 else ""
    else:
        kind_part = head
        t_code = "auto"
        kv_str = kv_rest[0] if kv_rest else ""

    spec = InjectedBeatSpec(kind=kind_part.strip().lower(), time_code=t_code.strip() or "auto")
    if kv_str:
        for pair in kv_str.split(","):
            if "=" not in pair:
                continue
            k, v = pair.split("=", 1)
            k = k.strip().lower()
            v = v.strip()
            if k == "band":
                spec.band = v
            elif k in {"freq", "frequencymhz"}:
                spec.frequency_mhz = float(v)
            elif k in {"sig", "signal", "signalstrength"}:
                spec.signal_strength = int(v)
            elif k in {"dir", "direction"}:
                spec.direction = v
            elif k in {"speed", "speedmph"}:
                spec.speed_mph = float(v)
            elif k in {"gun", "lasergunid"}:
                spec.laser_gun_id = v
            elif k in {"state", "jammerstate"}:
                spec.laser_jammer_state = v
            elif k in {"dur", "duration", "durationsec"}:
                spec.duration_sec = float(v)
    return spec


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
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Laser jammer sequence"[:256],
        }

    if kind in {"bogey", "multi-bogey", "multi_bogey"}:
        band = normalize_band(spec.band) or "KA"
        default_freq = 34712.0 if band == "KA" else (24150.0 if band in {"K", "MRCD"} else 10525.0)
        freq = clamp_float(spec.frequency_mhz, 100.0, 100000.0, default_freq)
        return {
            "id": f"inj_bogey_{idx:02d}",
            "label": f"Injected {band} {freq:.0f} MHz @ {mm_ss}",
            "category": "Radar",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "MULTI_BOGEY_STACK",
            "band": band,
            "frequencyMhz": freq,
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 7),
            "direction": normalize_direction(spec.direction or "FRONT"),
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "durationSec": clamp_float(spec.duration_sec, 0.5, 120.0, 8.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Multi-bogey radar beat"[:256],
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
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] <2.5s IO Ka burst for ghost tail"[:256],
        }

    if kind in {"lockout", "quiet-ride", "quiet_ride"}:
        is_quiet = kind in {"quiet-ride", "quiet_ride"}
        mute_code = 6 if is_quiet else 3
        band = normalize_band(spec.band) or "K"
        if mute_code == 3 and band in LOCKOUT_PROTECTED_BANDS:
            band = "K"
        freq = clamp_float(spec.frequency_mhz, 100.0, 100000.0, 24150.0 if band == "K" else 10525.0)
        return {
            "id": f"inj_{kind.replace('-', '_')}_{idx:02d}",
            "label": f"Injected {band} MuteCode={mute_code} @ {mm_ss}",
            "category": "Radar",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
            "band": band,
            "frequencyMhz": freq,
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 4),
            "direction": normalize_direction(spec.direction or "SIDE"),
            "hardwareMuteCode": mute_code,
            "durationSec": clamp_float(spec.duration_sec, 0.5, 120.0, 5.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Lockout / Quiet-Ride check"[:256],
        }

    if kind in {"waze", "hazard"}:
        return {
            "id": f"inj_waze_{idx:02d}",
            "label": f"Injected Waze Hazard @ {mm_ss}",
            "category": "Hazard",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "WAZE_HAZARD",
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "durationSec": clamp_float(spec.duration_sec, 1.0, 120.0, 12.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Waze police/hazard beat"[:256],
        }

    if kind in {"camera", "road-control", "road_control"}:
        band = normalize_band(spec.band) or "MRCD"
        return {
            "id": f"inj_camera_{idx:02d}",
            "label": f"Injected Road Control / {band} @ {mm_ss}",
            "category": "RoadControls",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "ROAD_CONTROL_CAMERA",
            "band": band,
            "frequencyMhz": clamp_float(spec.frequency_mhz, 100.0, 100000.0, 24119.0),
            "signalStrength": clamp_int(spec.signal_strength, 0, 8, 6),
            "direction": normalize_direction(spec.direction or "FRONT"),
            "lat": round(default_lat, 6),
            "lon": round(default_lon, 6),
            "durationSec": clamp_float(spec.duration_sec, 1.0, 120.0, 8.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Road control & camera beat"[:256],
        }

    if kind in {"overspeed", "risk"}:
        return {
            "id": f"inj_risk_{idx:02d}",
            "label": f"Injected Overspeed Risk Spike @ {mm_ss}",
            "category": "Risk",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "OVERSPEED_RISK_SPIKE",
            "speedMph": clamp_float(spec.speed_mph, 10.0, 200.0, 74.0),
            "durationSec": clamp_float(spec.duration_sec, 1.0, 60.0, 8.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Overspeed risk spike"[:256],
        }

    if kind == "reroute":
        return {
            "id": f"inj_reroute_{idx:02d}",
            "label": f"Injected Off-Course Reroute @ {mm_ss}",
            "category": "Navigation",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "ROUTE_OFF_COURSE_REROUTE",
            "durationSec": clamp_float(spec.duration_sec, 1.0, 30.0, 5.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] Off-course recalculation"[:256],
        }

    if kind in {"gps-loss", "gps_loss", "gnss"}:
        return {
            "id": f"inj_gps_loss_{idx:02d}",
            "label": f"Injected GPS Loss Recovery @ {mm_ss}",
            "category": "GNSS",
            "enabled": True,
            "trigger": {"elapsedSec": elapsed_sec, "segmentSec": elapsed_sec},
            "actionType": "GPS_LOSS_RECOVERY",
            "durationSec": clamp_float(spec.duration_sec, 1.0, 30.0, 6.0),
            "notes": f"[INJECTED @ {mm_ss} / {elapsed_sec:.1f}s] GNSS loss & lock recovery"[:256],
        }

    raise ValueError(f"Unsupported beat type '{spec.kind}'.")


def validate_loop_script(script: dict[str, Any]) -> list[str]:
    """Mirror LoopScriptCodec validation rules and return a list of errors (empty if valid)."""
    errors: list[str] = []
    if script.get("schemaVersion") != SCHEMA_VERSION:
        errors.append("schemaVersion must equal 1.")
    dur = script.get("loopDurationSec")
    if not isinstance(dur, int) or not (MIN_LOOP_SEC <= dur <= MAX_LOOP_SEC):
        errors.append(f"loopDurationSec must be an int in {MIN_LOOP_SEC}..{MAX_LOOP_SEC}.")
    actions = script.get("actions")
    if not isinstance(actions, list) or not actions:
        errors.append("actions must be a non-empty list.")
        return errors

    seen_ids: set[str] = set()
    for i, act in enumerate(actions):
        if not isinstance(act, dict):
            errors.append(f"actions[{i}] is not an object.")
            continue
        aid = str(act.get("id") or "")
        if not aid or aid in seen_ids:
            errors.append(f"actions[{i}] has missing or duplicate id '{aid}'.")
        seen_ids.add(aid)

        atype = act.get("actionType")
        if atype not in SUPPORTED_ACTION_TYPES:
            errors.append(f"actions[{i}] has unsupported actionType '{atype}'.")

        trig = act.get("trigger")
        if not isinstance(trig, dict):
            errors.append(f"actions[{i}] missing trigger object.")
        else:
            has_time = trig.get("elapsedSec") is not None or trig.get("segmentSec") is not None
            has_loc = trig.get("lat") is not None and trig.get("lon") is not None
            if not (has_time or has_loc):
                errors.append(f"actions[{i}] trigger needs time or lat/lon.")

        band = act.get("band")
        if band is not None and band not in SUPPORTED_BANDS:
            errors.append(f"actions[{i}] unsupported band '{band}'.")

        mute = act.get("hardwareMuteCode")
        if mute == 3 and band in LOCKOUT_PROTECTED_BANDS:
            errors.append(f"actions[{i}] violates Ka/Laser/POP lockout guard (hardwareMuteCode=3).")

        notes = act.get("notes")
        if isinstance(notes, str) and len(notes) > 256:
            errors.append(f"actions[{i}] notes exceed 256 chars.")

        gun = act.get("laserGunId")
        if isinstance(gun, str) and len(gun) > 64:
            errors.append(f"actions[{i}] laserGunId exceeds 64 chars.")

    raw_bytes = len(json.dumps(script, indent=2).encode("utf-8"))
    if raw_bytes > MAX_SCRIPT_BYTES:
        errors.append(f"Serialized JSON is {raw_bytes} bytes (> {MAX_SCRIPT_BYTES} max).")
    return errors


def build_script_for_window(
    seg: DriveSegment,
    source_path: Path,
    window_start_sec: float,
    window_cap_sec: int,
    profile: str,
    injections: list[InjectedBeatSpec],
    extra_actions: list[dict[str, Any]],
    include_arrival: bool = True,
    auto_rearm_rx: bool = True,
) -> tuple[dict[str, Any], list[str]]:
    total_drive_sec = max(float(MIN_LOOP_SEC), (seg.end - seg.start).total_seconds())
    eff_loop_sec = int(min(window_cap_sec, max(MIN_LOOP_SEC, round(total_drive_sec))))

    free_drive_sec = min(DEFAULT_FREE_DRIVE_SEC, max(10, eff_loop_sec // 5))
    nav_duration_sec = max(20, eff_loop_sec - free_drive_sec)

    win_start_dt = datetime.fromtimestamp(seg.start.timestamp() + window_start_sec, tz=timezone.utc)
    win_end_dt = datetime.fromtimestamp(win_start_dt.timestamp() + eff_loop_sec, tz=timezone.utc)

    win_points = [p for p in seg.points if win_start_dt <= p.timestamp <= win_end_dt]
    win_encounters = [ev for ev in seg.encounters if win_start_dt <= ev.timestamp <= win_end_dt]
    win_encounters.sort(key=lambda e: e.timestamp)

    anchor_pt = win_points[0] if win_points else (seg.points[0] if seg.points else None)
    base_lat = anchor_pt.lat if anchor_pt else (win_encounters[0].lat if win_encounters and win_encounters[0].lat else 41.0317)
    base_lon = anchor_pt.lon if anchor_pt else (win_encounters[0].lon if win_encounters and win_encounters[0].lon else -73.7663)
    cruising_mph = estimate_cruising_mph(seg, win_points, win_encounters)

    timeline_rows: list[tuple[float, int, str, str, dict[str, Any]]] = []

    start_action: dict[str, Any] = {
        "id": f"d{seg.index}_nav_start",
        "label": f"Drive #{seg.index} Start ({win_start_dt.strftime('%H:%M:%S')}Z)",
        "category": "Navigation",
        "enabled": True,
        "trigger": {"elapsedSec": 0.0, "segmentSec": 0.0},
        "actionType": "NAV_CORRIDOR_START",
        "speedMph": cruising_mph,
        "lat": round(base_lat, 6),
        "lon": round(base_lon, 6),
        "durationSec": float(nav_duration_sec),
        "notes": f"[SRC {win_start_dt.strftime('%H:%M:%S')}Z] Window start from {source_path.name}"[:256],
    }
    timeline_rows.append((0.0, 0, f"SRC {win_start_dt.strftime('%H:%M:%S')}Z", "NAV_CORRIDOR_START", start_action))

    # Map real drive encounters into Segment 1 (and Free-Drive if they occur late in the slice)
    for idx, ev in enumerate(win_encounters, start=1):
        rel_sec = round(max(1.0, min(float(eff_loop_sec - 4), (ev.timestamp - win_start_dt).total_seconds())), 1)
        seg_sec = round(rel_sec - nav_duration_sec, 1) if rel_sec >= nav_duration_sec else rel_sec

        has_neighbor = any(
            ev is not other and abs((ev.timestamp - other.timestamp).total_seconds()) <= 15.0
            for other in win_encounters
        )
        band = ev.band
        if band == "LASER":
            action_type, category = "LASER_JAMMER_SEQUENCE", "LaserJammer"
        elif is_waze_event(ev) and not band:
            action_type, category = "WAZE_HAZARD", "Hazard"
        elif band in {"MRCD", "GATSO"} and not has_neighbor:
            action_type, category = "ROAD_CONTROL_CAMERA", "RoadControls"
        elif band in SUPPORTED_BANDS:
            action_type, category = "MULTI_BOGEY_STACK", "Radar"
        else:
            action_type, category = "WAZE_HAZARD", "Hazard"

        beat: dict[str, Any] = {
            "id": f"d{seg.index}_ev_{idx:02d}",
            "label": ev.label,
            "category": category,
            "enabled": True,
            "trigger": {"elapsedSec": rel_sec, "segmentSec": seg_sec},
            "actionType": action_type,
            "durationSec": 6.0,
            "notes": f"[SRC {ev.timestamp.strftime('%H:%M:%S')}Z] {ev.raw_desc}"[:256],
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
        if action_type == "LASER_JAMMER_SEQUENCE":
            beat["laserJammerConnected"] = True
            beat["laserJammerState"] = "JAMMING"

        timeline_rows.append((rel_sec, 1, f"SRC {ev.timestamp.strftime('%H:%M:%S')}Z", action_type, beat))

    # Place CLI / interactive injected beats inside Segment 1 (or explicit time)
    used_times = [row[0] for row in timeline_rows]
    auto_cursor = min(35.0, max(10.0, nav_duration_sec * 0.2))
    for inj_idx, spec in enumerate(injections, start=1):
        parsed_t = parse_time_code_sec(spec.time_code, max(5, nav_duration_sec - 8))
        if parsed_t is not None:
            t_sec = parsed_t
        else:
            while any(abs(t - auto_cursor) < 12.0 for t in used_times) and auto_cursor < float(nav_duration_sec - 12):
                auto_cursor += 15.0
            t_sec = round(min(float(max(5, nav_duration_sec - 10)), auto_cursor), 1)
            auto_cursor += 20.0
        used_times.append(t_sec)
        inj_beat = build_injected_action(spec, inj_idx, t_sec, base_lat, base_lon)
        mm_ss = format_mm_ss(t_sec)
        timeline_rows.append((t_sec, 2, f"INJECTED @{mm_ss}", str(inj_beat["actionType"]), inj_beat))

    # Merge optional reusable extra JSON beats
    for extra_idx, raw_act in enumerate(extra_actions, start=1):
        act = dict(raw_act)
        act.setdefault("id", f"extra_{extra_idx:02d}")
        act.setdefault("enabled", True)
        trig = act.get("trigger") if isinstance(act.get("trigger"), dict) else {"elapsedSec": 30.0}
        t_sec = float(trig.get("elapsedSec") if trig.get("elapsedSec") is not None else trig.get("segmentSec", 30.0))
        t_sec = round(max(1.0, min(float(eff_loop_sec - 4), t_sec)), 1)
        act["trigger"] = {**trig, "elapsedSec": t_sec}
        timeline_rows.append((t_sec, 2, f"EXTRA @{format_mm_ss(t_sec)}", str(act.get("actionType", "WAZE_HAZARD")), act))

    # Auto-insert simulated hardware 3=1 RX re-arm before cycle reset if any laser beat exists
    has_laser = any(row[4].get("actionType") == "LASER_JAMMER_SEQUENCE" for row in timeline_rows)
    has_rearm = any(row[4].get("actionType") == "LASER_JAMMER_HARDWARE_REARM_RX" for row in timeline_rows)
    if auto_rearm_rx and has_laser and not has_rearm:
        rearm_sec = round(float(max(5, nav_duration_sec - 5)), 1)
        rearm_beat = {
            "id": f"d{seg.index}_hw_rearm_rx",
            "label": "Simulated Hardware 3=1 RX Re-Arm",
            "category": "LaserJammer",
            "enabled": True,
            "trigger": {"elapsedSec": rearm_sec, "segmentSec": rearm_sec},
            "actionType": "LASER_JAMMER_HARDWARE_REARM_RX",
            "band": "LASER",
            "laserJammerConnected": True,
            "laserJammerState": "NONE",
            "durationSec": 2.0,
            "notes": "[AUTO RX] Simulated physical detector 3=1 RX re-arm prior to cycle reset",
        }
        timeline_rows.append((rearm_sec, 3, f"AUTO RX @{format_mm_ss(rearm_sec)}", "LASER_JAMMER_HARDWARE_REARM_RX", rearm_beat))

    # Segment 2: Gated Arrival Debrief (up to 20s hold)
    tail_pt = win_points[-1] if win_points else anchor_pt
    end_lat = round(tail_pt.lat, 6) if tail_pt else round(base_lat, 6)
    end_lon = round(tail_pt.lon, 6) if tail_pt else round(base_lon, 6)

    if include_arrival:
        arrival_beat: dict[str, Any] = {
            "id": f"d{seg.index}_arrival_debrief",
            "label": "Gated Arrival Debrief",
            "category": "Navigation",
            "enabled": True,
            "trigger": {"elapsedSec": float(nav_duration_sec), "segmentSec": float(nav_duration_sec)},
            "actionType": "GATED_ARRIVAL_DEBRIEF",
            "lat": end_lat,
            "lon": end_lon,
            "speedMph": 0.0,
            "durationSec": DEFAULT_ARRIVAL_HOLD_SEC,
            "notes": f"[SEGMENT 2] Gated arrival hold (up to {int(DEFAULT_ARRIVAL_HOLD_SEC)}s)",
        }
        timeline_rows.append((float(nav_duration_sec), 4, "SEGMENT 2 HOLD", "GATED_ARRIVAL_DEBRIEF", arrival_beat))

    # Segment 3: Moving Free-Drive (segmentSec resets to 0.0 per LOOP.md)
    free_drive_beat: dict[str, Any] = {
        "id": f"d{seg.index}_free_drive",
        "label": f"Moving Free-Drive ({free_drive_sec}s)",
        "category": "FreeDrive",
        "enabled": True,
        "trigger": {"elapsedSec": float(nav_duration_sec), "segmentSec": 0.0},
        "actionType": "MOVING_FREE_DRIVE",
        "speedMph": cruising_mph,
        "lat": end_lat,
        "lon": end_lon,
        "durationSec": float(free_drive_sec),
        "notes": f"[SEGMENT 3] Free-drive tail ({free_drive_sec}s) prior to cycle reset",
    }
    timeline_rows.append((float(nav_duration_sec), 5, "SEGMENT 3 FREE", "MOVING_FREE_DRIVE", free_drive_beat))

    timeline_rows.sort(key=lambda r: (r[0], r[1]))

    # Ensure strictly unique IDs
    seen_ids: set[str] = set()
    ordered_actions: list[dict[str, Any]] = []
    for _, _, _, _, act in timeline_rows:
        base_id = str(act.get("id") or "action")
        cand_id = base_id
        suffix = 2
        while cand_id in seen_ids:
            cand_id = f"{base_id}_{suffix}"
            suffix += 1
        act["id"] = cand_id
        seen_ids.add(cand_id)
        ordered_actions.append(act)

    slug = re.sub(r"[^a-z0-9._-]+", "-", f"d{seg.index}_{eff_loop_sec}s_{source_path.stem.lower()}").strip("-")[:64]
    script: dict[str, Any] = {
        "schemaVersion": SCHEMA_VERSION,
        "scriptId": slug or f"drive_{seg.index}_loop",
        "title": f"Drive #{seg.index} ({format_mm_ss(eff_loop_sec)} Window)",
        "description": (
            f"Sliced {eff_loop_sec}s window ({win_start_dt.strftime('%H:%M:%S')}Z..{win_end_dt.strftime('%H:%M:%S')}Z, "
            f"{len(win_encounters)} recorded + {len(injections)} injected beats) from {source_path.name}."
        ),
        "defaultDetectorProfile": profile,
        "loopDurationSec": eff_loop_sec,
        "actions": ordered_actions,
    }

    # Trim non-injected source beats only if JSON exceeds 256 KB
    while len(json.dumps(script, indent=2).encode("utf-8")) > MAX_SCRIPT_BYTES:
        removable = [
            i for i, a in enumerate(script["actions"])
            if str(a.get("id", "")).startswith(f"d{seg.index}_ev_")
        ]
        if not removable:
            break
        script["actions"].pop(removable[-1])

    preview_lines = [
        f"  {format_mm_ss(sec)} ({sec:5.1f}s) | {tag:18s} | {atype:32s} | {act['label']}"
        for sec, _, tag, atype, act in timeline_rows
    ]
    return script, preview_lines


def print_drive_table(segments: list[DriveSegment], window_cap_sec: int) -> DriveSegment:
    print(f"\nDetected {len(segments)} drive segment(s):")
    best_seg = segments[0]
    best_score = -1.0
    for seg in segments:
        best_start, eff_win, win_hits = find_best_window(seg, window_cap_sec)
        score = win_hits + 0.25 * len({e.band for e in seg.encounters if e.band})
        if score > best_score:
            best_score = score
            best_seg = seg
        print(
            f"  [{seg.index}] {seg.start.strftime('%Y-%m-%d %H:%M:%S')}Z -> {seg.end.strftime('%H:%M:%S')}Z "
            f"| dur={format_mm_ss(seg.duration_sec)} ({len(seg.points)} pts) "
            f"| hits={len(seg.encounters)} ({seg.band_summary()})"
        )
        print(
            f"       roads: {seg.road_summary()} | suggested {format_mm_ss(eff_win)} slice: "
            f"{win_hits} hit(s) starting +{format_mm_ss(best_start)}"
        )
    return best_seg


def prompt_int(prompt: str, lo: int, hi: int, default: int) -> int:
    while True:
        raw = input(prompt).strip()
        if not raw:
            return default
        try:
            val = int(raw)
            if lo <= val <= hi:
                return val
        except ValueError:
            pass
        print(f"  Please enter a number between {lo} and {hi}.")


def prompt_interactive(
    segments: list[DriveSegment],
    default_profile: str,
    default_window_sec: int,
    initial_injections: list[InjectedBeatSpec],
) -> tuple[DriveSegment, float, int, str, list[InjectedBeatSpec]]:
    best_seg = print_drive_table(segments, default_window_sec)
    pick_idx = prompt_int(
        f"\nSelect drive [1-{len(segments)}] (suggested #{best_seg.index}): ",
        1,
        len(segments),
        best_seg.index,
    )
    chosen_seg = next(s for s in segments if s.index == pick_idx)

    window_cap = prompt_int(
        f"Max test window in seconds [{MIN_WINDOW_SEC}-{MAX_WINDOW_SEC}] (default {default_window_sec}): ",
        MIN_WINDOW_SEC,
        MAX_WINDOW_SEC,
        default_window_sec,
    )
    auto_start, eff_win, win_hits = find_best_window(chosen_seg, window_cap)
    print(f"  Suggested slice: +{format_mm_ss(auto_start)} for {format_mm_ss(eff_win)} ({win_hits} recorded hit(s)).")

    while True:
        start_raw = input(f"Window start [Enter='auto' (+{format_mm_ss(auto_start)}), or MM:SS/sec]: ").strip()
        if not start_raw or start_raw.lower() == "auto":
            window_start_sec = auto_start
            break
        try:
            parsed = parse_time_code_sec(start_raw, max(0, chosen_seg.duration_sec - eff_win))
            window_start_sec = parsed if parsed is not None else auto_start
            break
        except ValueError as exc:
            print(f"  {exc}")

    prof_raw = input(f"Detector profile ({'/'.join(sorted(SUPPORTED_PROFILES))}) [default {default_profile}]: ").strip()
    profile = normalize_profile(prof_raw) if prof_raw else default_profile

    injections = list(initial_injections)
    valid_kinds = {"laser", "bogey", "multi-bogey", "io-ka", "lockout", "quiet-ride", "waze", "camera", "overspeed", "reroute", "gps-loss"}
    while True:
        add_more = input("Inject an extra alert/bogey beat? [y/N]: ").strip().lower()
        if add_more not in {"y", "yes"}:
            break
        kind = input(
            "  Beat type [laser / bogey / io-ka / lockout / quiet-ride / waze / camera / overspeed / reroute / gps-loss]: "
        ).strip().lower()
        if kind not in valid_kinds:
            print(f"  Unknown type '{kind}'.")
            continue
        t_code = input(f"  Time code inside 00:00..{format_mm_ss(eff_win)} (MM:SS, sec, or 'auto'): ").strip() or "auto"
        spec = InjectedBeatSpec(kind=kind, time_code=t_code)
        if kind == "laser":
            spec.laser_gun_id = input("  Laser Gun ID [default 'DragonEye Compact']: ").strip() or "DragonEye Compact"
            spec.laser_jammer_state = input("  Jammer state [JAMMING/DISARMED/RECEIVE_ONLY] (default JAMMING): ").strip() or "JAMMING"
        elif kind in {"bogey", "multi-bogey", "io-ka", "camera"}:
            if kind != "io-ka":
                spec.band = input("  Band [KA/K/X/MRCD/GATSO] (blank for default): ").strip() or None
            freq_s = input("  Frequency MHz (e.g., 34712 or 24150, blank for default): ").strip()
            if freq_s:
                try:
                    spec.frequency_mhz = float(freq_s)
                except ValueError:
                    print("  Invalid frequency; using default.")
            sig_s = input("  Signal strength [0-8] (blank for default): ").strip()
            if sig_s:
                spec.signal_strength = clamp_int(sig_s, 0, 8, 7)
            dir_s = input("  Direction [FRONT/SIDE/REAR] (default FRONT): ").strip()
            if dir_s:
                spec.direction = dir_s
        injections.append(spec)
        print(f"  Queued '{kind}' at '{t_code}'.")

    return chosen_seg, window_start_sec, window_cap, profile, injections


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Slice a GPX/GeoJSON drive export into a 5-7 min LOOP.md schema v1 script."
    )
    parser.add_argument("input_file", help="Path to exported .gpx, .txt, or .geojson file")
    parser.add_argument("-o", "--output", help="Output .json path (defaults to ~/storage/downloads/)")
    parser.add_argument("--list", action="store_true", help="List detected drives and busiest windows without writing a file")
    parser.add_argument("--drive", type=int, help="1-based drive index to convert")
    parser.add_argument("--gap-minutes", type=float, default=5.0, help="Gap in minutes used to split drives (default: 5.0)")
    parser.add_argument("--window-start", default="auto", help="Window start ('auto', MM:SS, or seconds)")
    parser.add_argument("--window-sec", type=int, default=DEFAULT_WINDOW_SEC, help="Max test window in seconds (default: 360)")
    parser.add_argument("--profile", default="R8W", help="Default detector profile (R8W, R4W, R9W, V1_GEN2, STANDALONE_GPS)")
    parser.add_argument(
        "--inject",
        action="append",
        default=[],
        metavar="SPEC",
        help="Repeatable beat injection: e.g. 'laser@02:15:gun=DragonEye Compact' or 'bogey@03:30:band=KA,freq=34712,sig=7,dir=FRONT'",
    )
    parser.add_argument("--add-laser", action="append", default=[], metavar="@MM:SS|auto", help="Quick-inject a laser sequence")
    parser.add_argument("--gun", help="Default Laser Gun ID for --add-laser (default: 'DragonEye Compact')")
    parser.add_argument("--jammer-state", help="Default jammer state for --add-laser (default: JAMMING)")
    parser.add_argument("--add-bogey", action="append", default=[], metavar="@MM:SS|auto", help="Quick-inject a multi-bogey radar beat")
    parser.add_argument("--add-io-ka", action="append", default=[], metavar="@MM:SS|auto", help="Quick-inject a <2.5s IO Ka ghost-tail beat")
    parser.add_argument("--add-lockout", action="append", default=[], metavar="@MM:SS|auto", help="Quick-inject a K-band returning-lockout check")
    parser.add_argument("--add-quiet-ride", action="append", default=[], metavar="@MM:SS|auto", help="Quick-inject a Quiet-Ride mute guard check")
    parser.add_argument("--extra-beats", help="Optional path to a JSON file containing an array of extra LOOP.md actions to merge")
    parser.add_argument("--no-arrival", action="store_true", help="Omit Segment 2 GATED_ARRIVAL_DEBRIEF hold")
    parser.add_argument("--no-auto-rearm-rx", action="store_true", help="Do not auto-append simulated 3=1 RX re-arm when laser beats exist")
    parser.add_argument("-i", "--interactive", action="store_true", help="Interactive prompts for drive, window, and injected beats")
    args = parser.parse_args()

    in_path = Path(args.input_file).expanduser()
    if not in_path.exists():
        print(f"Error: file not found: {in_path}", file=sys.stderr)
        return 1

    points, encounters = load_export(in_path)
    segments = segment_drives(points, encounters, gap_minutes=args.gap_minutes)
    if not segments:
        print("Error: no drive segments or encounters found in export.", file=sys.stderr)
        return 1

    window_cap_sec = max(MIN_LOOP_SEC, min(MAX_WINDOW_SEC, int(args.window_sec)))
    if args.list:
        best = print_drive_table(segments, window_cap_sec)
        print(f"\nTip: run with --drive {best.index} or -i to build a script from the suggested drive.")
        return 0

    profile = normalize_profile(args.profile)
    injections: list[InjectedBeatSpec] = [parse_inject_arg(raw) for raw in args.inject]
    for tc in args.add_laser:
        injections.append(
            InjectedBeatSpec(kind="laser", time_code=tc, laser_gun_id=args.gun, laser_jammer_state=args.jammer_state)
        )
    for tc in args.add_bogey:
        injections.append(InjectedBeatSpec(kind="multi-bogey", time_code=tc))
    for tc in args.add_io_ka:
        injections.append(InjectedBeatSpec(kind="io-ka", time_code=tc))
    for tc in args.add_lockout:
        injections.append(InjectedBeatSpec(kind="lockout", time_code=tc))
    for tc in args.add_quiet_ride:
        injections.append(InjectedBeatSpec(kind="quiet-ride", time_code=tc))

    extra_actions: list[dict[str, Any]] = []
    if args.extra_beats:
        extra_path = Path(args.extra_beats).expanduser()
        raw_extra = json.loads(extra_path.read_text(encoding="utf-8"))
        if isinstance(raw_extra, list):
            extra_actions = [x for x in raw_extra if isinstance(x, dict)]
        elif isinstance(raw_extra, dict) and isinstance(raw_extra.get("actions"), list):
            extra_actions = [x for x in raw_extra["actions"] if isinstance(x, dict)]

    if args.interactive:
        chosen_seg, window_start_sec, window_cap_sec, profile, injections = prompt_interactive(
            segments, profile, window_cap_sec, injections
        )
    else:
        best_seg = print_drive_table(segments, window_cap_sec)
        chosen_seg = next((s for s in segments if s.index == args.drive), best_seg) if args.drive else best_seg
        auto_start, eff_win, _ = find_best_window(chosen_seg, window_cap_sec)
        if args.window_start.strip().lower() == "auto":
            window_start_sec = auto_start
        else:
            parsed = parse_time_code_sec(args.window_start, max(0, chosen_seg.duration_sec - eff_win))
            window_start_sec = parsed if parsed is not None else auto_start

    script, preview_lines = build_script_for_window(
        seg=chosen_seg,
        source_path=in_path,
        window_start_sec=window_start_sec,
        window_cap_sec=window_cap_sec,
        profile=profile,
        injections=injections,
        extra_actions=extra_actions,
        include_arrival=not args.no_arrival,
        auto_rearm_rx=not args.no_auto_rearm_rx,
    )

    validation_errors = validate_loop_script(script)
    if validation_errors:
        print("Error: generated script failed LOOP.md self-validation:", file=sys.stderr)
        for err in validation_errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    out_text = json.dumps(script, indent=2) + "\n"
    out_bytes = len(out_text.encode("utf-8"))

    if args.output:
        out_path = Path(args.output).expanduser()
    else:
        downloads = Path("~/storage/downloads").expanduser()
        out_dir = downloads if downloads.is_dir() else in_path.parent
        out_path = out_dir / f"{script['scriptId']}_loop.json"

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(out_text, encoding="utf-8")

    print(f"\nWrote {out_path} ({out_bytes} bytes / {MAX_SCRIPT_BYTES} max, {len(script['actions'])} actions, profile={profile})")
    print("Timeline (MM:SS / elapsedSec):")
    for line in preview_lines:
        print(line)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
