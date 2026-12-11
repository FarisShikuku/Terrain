#!/usr/bin/env python3
"""
Upgrades MAGT and C58B offline binary GIS packs from v2 -> v3 cleanly,
preserving 100% of existing DEM, roads, v2 buildings/fences/gates/compounds,
water polygons, and POIs, and appending real OSM rivers, streams, seasonal
channels/wadis, canals, and drains fetched from Overpass.

Idempotent: safe to re-run on v2 or v3 packs.
Run from workspace root:
    python3 native-assets/dev_scripts/upgrade_binary_gis_v3_waterways.py
"""

from __future__ import annotations

import json
import math
import os
import struct
import time
import urllib.parse
import urllib.request
from typing import Dict, List, Tuple

MAGADI_BIN_PATH = os.path.join("native-assets", "assets", "terrain_grid", "magadi_town_3x5km.bin")
C58_BIN_PATH = os.path.join("native-assets", "assets", "terrain_grid", "c58_corridor_3km.bin")

OVERPASS_ENDPOINTS = [
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    "https://overpass-api.de/api/interpreter",
]

# WGS84 -> UTM Zone 37S (EPSG:32737) constants matching Kotlin & build_binary_gis_packs.py
WGS84_A = 6378137.0
WGS84_F = 1.0 / 298.257223563
WGS84_E2 = 2 * WGS84_F - WGS84_F * WGS84_F
WGS84_EP2 = WGS84_E2 / (1.0 - WGS84_E2)
UTM_K0 = 0.9996
UTM_LON0_RAD = math.radians(39.0)


def latlon_to_utm37s(lat_deg: float, lon_deg: float) -> Tuple[float, float]:
    lat = math.radians(lat_deg)
    lon = math.radians(lon_deg)
    sin_lat = math.sin(lat)
    cos_lat = math.cos(lat)
    tan_lat = math.tan(lat)
    n = WGS84_A / math.sqrt(1.0 - WGS84_E2 * sin_lat * sin_lat)
    t = tan_lat * tan_lat
    c = WGS84_EP2 * cos_lat * cos_lat
    a_val = cos_lat * (lon - UTM_LON0_RAD)
    e2 = WGS84_E2
    e4 = e2 * e2
    e6 = e4 * e2
    m = WGS84_A * (
        (1.0 - e2 / 4.0 - 3.0 * e4 / 64.0 - 5.0 * e6 / 256.0) * lat
        - (3.0 * e2 / 8.0 + 3.0 * e4 / 32.0 + 45.0 * e6 / 1024.0) * math.sin(2.0 * lat)
        + (15.0 * e4 / 256.0 + 45.0 * e6 / 1024.0) * math.sin(4.0 * lat)
        - (35.0 * e6 / 3072.0) * math.sin(6.0 * lat)
    )
    easting = 500000.0 + UTM_K0 * n * (
        a_val
        + (1.0 - t + c) * (a_val ** 3) / 6.0
        + (5.0 - 18.0 * t + t * t + 72.0 * c - 58.0 * WGS84_EP2) * (a_val ** 5) / 120.0
    )
    northing = 10000000.0 + UTM_K0 * (
        m
        + n
        * tan_lat
        * (
            (a_val ** 2) / 2.0
            + (5.0 - t + 9.0 * c + 4.0 * c * c) * (a_val ** 4) / 24.0
            + (61.0 - 58.0 * t + t * t + 600.0 * c - 330.0 * WGS84_EP2) * (a_val ** 6) / 720.0
        )
    )
    return easting, northing


def pack_str(buf: bytearray, s: str) -> None:
    enc = s.encode("utf-8")[:65535]
    buf.extend(struct.pack("<H", len(enc)))
    buf.extend(enc)


def read_str(data: bytes, pos: int) -> Tuple[str, int]:
    (n,) = struct.unpack_from("<H", data, pos)
    pos += 2
    s = data[pos : pos + n].decode("utf-8", errors="replace")
    return s, pos + n


def query_overpass(query: str, timeout_s: int = 35) -> dict:
    import hashlib
    cache_dir = "/tmp/apex3d_overpass_cache"
    os.makedirs(cache_dir, exist_ok=True)
    key = hashlib.md5(query.encode("utf-8")).hexdigest()
    cache_path = os.path.join(cache_dir, f"ww_{key}.json")
    if os.path.exists(cache_path):
        try:
            with open(cache_path, "r", encoding="utf-8") as cf:
                return json.load(cf)
        except Exception:
            pass

    last_err = None
    for attempt in range(4):
        for ep in OVERPASS_ENDPOINTS:
            try:
                req = urllib.request.Request(
                    ep,
                    data=("data=" + urllib.parse.quote(query)).encode("utf-8"),
                    headers={"User-Agent": "Apex3DGIS/3.0"},
                )
                with urllib.request.urlopen(req, timeout=timeout_s) as resp:
                    parsed = json.loads(resp.read().decode("utf-8", errors="replace"))
                with open(cache_path, "w", encoding="utf-8") as cf:
                    json.dump(parsed, cf)
                time.sleep(0.4)
                return parsed
            except Exception as ex:
                last_err = ex
                time.sleep(1.5 * (attempt + 1))
    raise RuntimeError(f"Overpass query failed: {last_err}")


def parse_width_m(tags: dict, wtype: str) -> float:
    raw = str(tags.get("width", "")).strip().lower().replace("m", "").strip()
    try:
        v = float(raw)
        if 0.4 <= v <= 120.0:
            return v
    except ValueError:
        pass
    if wtype == "river":
        return 12.0
    if wtype in ("canal", "spillway"):
        return 5.5
    if wtype in ("stream", "brook"):
        return 3.5
    if wtype in ("wadi", "drystream"):
        return 6.0
    if wtype in ("drain", "ditch"):
        return 2.4
    return 4.0


def waterway_flags(tags: dict, wtype: str) -> int:
    intermittent = (
        tags.get("intermittent") == "yes"
        or tags.get("seasonal") == "yes"
        or wtype in ("wadi", "drystream")
    )
    tunnel = tags.get("tunnel") in ("yes", "culvert", "building_passage")
    return (1 if intermittent else 0) | (2 if tunnel else 0)


def extract_elements_to_polylines(elements: List[dict]) -> List[Tuple[int, dict, List[Tuple[float, float]]]]:
    out: List[Tuple[int, dict, List[Tuple[float, float]]]] = []
    seen_ids = set()
    for el in elements:
        etype = el.get("type")
        eid = el.get("id", 0)
        tags = el.get("tags") or {}
        if "waterway" not in tags:
            continue
        if etype == "way":
            geom = el.get("geometry") or []
            pts = [(g["lat"], g["lon"]) for g in geom if "lat" in g and "lon" in g]
            if len(pts) >= 2 and eid not in seen_ids:
                seen_ids.add(eid)
                out.append((eid, tags, pts))
        elif etype == "relation":
            for idx_m, m in enumerate(el.get("members") or []):
                if m.get("type") != "way":
                    continue
                geom = m.get("geometry") or []
                pts = [(g["lat"], g["lon"]) for g in geom if "lat" in g and "lon" in g]
                sub_id = eid * 1000 + idx_m
                if len(pts) >= 2 and sub_id not in seen_ids:
                    seen_ids.add(sub_id)
                    out.append((sub_id, tags, pts))
    return out


def find_magt_poi_end_offset(data: bytes) -> Tuple[int, dict]:
    pos = 4
    ver, _flags = struct.unpack_from("<HH", data, pos)
    pos += 4
    _, _, width_m, height_m, min_lat, max_lat, min_lon, max_lon, _, _ = struct.unpack_from("<10d", data, pos)
    pos += 80
    for _ in range(4):
        _, pos = read_str(data, pos)
    pos += 20
    _, pos = read_str(data, pos)
    dcols, drows = struct.unpack_from("<ii", data, pos)
    pos += 8 + 16 + 4 * dcols * drows

    (rcount,) = struct.unpack_from("<i", data, pos)
    pos += 4
    for _ in range(rcount):
        pos += 8
        for _ in range(4):
            _, pos = read_str(data, pos)
        pos += 10
        (ptc,) = struct.unpack_from("<i", data, pos)
        pos += 4 + 8 * ptc

    (bcount,) = struct.unpack_from("<i", data, pos)
    pos += 4
    for _ in range(bcount):
        pos += 8
        for _ in range(3):
            _, pos = read_str(data, pos)
        pos += 25
        (ptc,) = struct.unpack_from("<i", data, pos)
        pos += 4 + 8 * ptc
        if ver >= 2:
            pos += 20
            pos += 8
            _, pos = read_str(data, pos)
            pos += 4
            (fptc,) = struct.unpack_from("<H", data, pos)
            pos += 2 + 8 * fptc + 16

    (wcount,) = struct.unpack_from("<i", data, pos)
    pos += 4
    for _ in range(wcount):
        pos += 8
        _, pos = read_str(data, pos)
        _, pos = read_str(data, pos)
        pos += 4
        (ptc,) = struct.unpack_from("<i", data, pos)
        pos += 4 + 8 * ptc

    (pcount,) = struct.unpack_from("<i", data, pos)
    pos += 4
    for _ in range(pcount):
        pos += 8
        _, pos = read_str(data, pos)
        _, pos = read_str(data, pos)
        pos += 12

    info = {
        "ver": ver,
        "width_m": width_m,
        "height_m": height_m,
        "min_lat": min_lat,
        "max_lat": max_lat,
        "min_lon": min_lon,
        "max_lon": max_lon,
    }
    return pos, info


def find_c58b_poi_end_offset(data: bytes) -> Tuple[int, dict]:
    pos = 4
    ver, _live = struct.unpack_from("<HH", data, pos)
    pos += 4
    ref_e, ref_n = struct.unpack_from("<dd", data, pos)
    pos += 16
    for _ in range(4):
        _, pos = read_str(data, pos)
    pos += 20
    (sec_c,) = struct.unpack_from("<B", data, pos)
    pos += 1 + sec_c
    (clc,) = struct.unpack_from("<I", data, pos)
    pos += 4
    centerline = [struct.unpack_from("<dd", data, pos + i * 16) for i in range(clc)]
    pos += clc * 16

    _, pos = read_str(data, pos)
    uc, vr = struct.unpack_from("<II", data, pos)
    pos += 8 + 16 + 4 * uc * vr

    (rcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    for _ in range(rcount):
        pos += 8
        for _ in range(4):
            _, pos = read_str(data, pos)
        pos += 3 + 8 + 16
        (ptc,) = struct.unpack_from("<H", data, pos)
        pos += 2 + 16 * ptc

    (hcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    for _ in range(hcount):
        pos += 8
        for _ in range(3):
            _, pos = read_str(data, pos)
        pos += 2 + 20 + 16
        (ptc,) = struct.unpack_from("<H", data, pos)
        pos += 2 + 16 * ptc
        if ver >= 2:
            pos += 20 + 8
            _, pos = read_str(data, pos)
            pos += 4
            (fptc,) = struct.unpack_from("<H", data, pos)
            pos += 2 + 16 * fptc + 24

    (wcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    for _ in range(wcount):
        pos += 8
        _, pos = read_str(data, pos)
        _, pos = read_str(data, pos)
        pos += 4
        (ptc,) = struct.unpack_from("<H", data, pos)
        pos += 2 + 16 * ptc

    (pcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    for _ in range(pcount):
        pos += 8
        _, pos = read_str(data, pos)
        _, pos = read_str(data, pos)
        pos += 5 + 16

    return pos, {"ver": ver, "ref_e": ref_e, "ref_n": ref_n, "centerline": centerline}


def upgrade_magt_v3() -> None:
    print(f"\n=== Upgrading MAGT -> v3 (Rivers & Streams): {MAGADI_BIN_PATH} ===", flush=True)
    raw = open(MAGADI_BIN_PATH, "rb").read()
    assert raw[:4] == b"MAGT"
    poi_end, info = find_magt_poi_end_offset(raw)
    min_lat, max_lat = info["min_lat"], info["max_lat"]
    min_lon, max_lon = info["min_lon"], info["max_lon"]
    width_m, height_m = info["width_m"], info["height_m"]
    lat_span = max_lat - min_lat
    lon_span = max_lon - min_lon

    def to_xy(lat: float, lon: float) -> Tuple[float, float]:
        x = ((lon - min_lon) / lon_span) * width_m
        y = ((lat - min_lat) / lat_span) * height_m
        return x, y

    bbox = f"{min_lat - 0.005:.6f},{min_lon - 0.005:.6f},{max_lat + 0.005:.6f},{max_lon + 0.005:.6f}"
    q = f"""
    [out:json][timeout:30];
    (
      way["waterway"]({bbox});
      relation["waterway"]({bbox});
    );
    out geom;
    """.strip()
    data = query_overpass(q)
    ways = extract_elements_to_polylines(data.get("elements", []))

    def clip_seg_box(x0: float, y0: float, x1: float, y1: float):
        dx = x1 - x0
        dy = y1 - y0
        t0, t1 = 0.0, 1.0
        for p, q in ((-dx, x0), (dx, width_m - x0), (-dy, y0), (dy, height_m - y0)):
            if abs(p) < 1e-12:
                if q < 0.0:
                    return None
            else:
                r = q / p
                if p < 0.0:
                    if r > t1:
                        return None
                    if r > t0:
                        t0 = r
                else:
                    if r < t0:
                        return None
                    if r < t1:
                        t1 = r
        return (x0 + t0 * dx, y0 + t0 * dy), (x0 + t1 * dx, y0 + t1 * dy)

    packed_ways = []
    for wid, tags, latlons in ways:
        wtype = str(tags.get("waterway") or "stream").lower()
        if wtype in ("dam", "weir", "lock_gate"):
            continue
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        runs: List[List[Tuple[float, float]]] = []
        cur: List[Tuple[float, float]] = []
        for k in range(len(pts_xy) - 1):
            clipped = clip_seg_box(pts_xy[k][0], pts_xy[k][1], pts_xy[k + 1][0], pts_xy[k + 1][1])
            if clipped is None:
                if len(cur) >= 2:
                    runs.append(cur)
                cur = []
            else:
                ca, cb = clipped
                if not cur or math.hypot(cur[-1][0] - ca[0], cur[-1][1] - ca[1]) > 0.05:
                    if cur and math.hypot(cur[-1][0] - ca[0], cur[-1][1] - ca[1]) > 0.5:
                        if len(cur) >= 2:
                            runs.append(cur)
                        cur = [ca, cb]
                    else:
                        if not cur:
                            cur.append(ca)
                        cur.append(cb)
                else:
                    cur.append(cb)
        if len(cur) >= 2:
            runs.append(cur)

        for r_i, in_pts in enumerate(runs):
            sub_wid = wid if len(runs) == 1 else (wid * 100 + r_i)
            length_m = sum(math.hypot(in_pts[k + 1][0] - in_pts[k][0], in_pts[k + 1][1] - in_pts[k][1]) for k in range(len(in_pts) - 1))
            if length_m < 2.0:
                continue
            wname = str(tags.get("name") or f"Magadi {wtype.replace('_', ' ').title()} #{wid}")
            wflags = waterway_flags(tags, wtype)
            wwidth = parse_width_m(tags, wtype)
            packed_ways.append((sub_wid, wname, wtype, wflags, wwidth, length_m, in_pts))
        continue

    out = bytearray(raw[:poi_end])
    struct.pack_into("<H", out, 4, 3)  # version = 3
    out.extend(struct.pack("<I", len(packed_ways)))
    for wid, wname, wtype, wflags, wwidth, length_m, pts in packed_ways:
        out.extend(struct.pack("<q", wid))
        pack_str(out, wname)
        pack_str(out, wtype)
        out.extend(struct.pack("<BffI", wflags, wwidth, length_m, len(pts)))
        for x, y in pts:
            out.extend(struct.pack("<ff", x, y))

    with open(MAGADI_BIN_PATH, "wb") as f:
        f.write(out)
    print(f"MAGT v3 written: {len(packed_ways)} waterways appended ({len(out)/1024.0:.1f} KB total)", flush=True)


def upgrade_c58b_v3(bin_path: str = C58_BIN_PATH, n_boxes: int = 20) -> None:
    print(f"\n=== Upgrading C58B -> v3 (Rivers & Streams): {bin_path} ===", flush=True)
    raw = open(bin_path, "rb").read()
    assert raw[:4] == b"C58B"
    poi_end, info = find_c58b_poi_end_offset(raw)
    ref_e, ref_n = info["ref_e"], info["ref_n"]
    centerline = info["centerline"]
    utm_cl = [latlon_to_utm37s(la, lo) for la, lo in centerline]

    ribbon = []
    cum_s = 0.0
    for i in range(len(utm_cl)):
        if i > 0:
            cum_s += math.hypot(utm_cl[i][0] - utm_cl[i - 1][0], utm_cl[i][1] - utm_cl[i - 1][1])
        ribbon.append((utm_cl[i][0], utm_cl[i][1], cum_s))
    total_len_m = max(1.0, cum_s)

    seg_data = []
    for i in range(len(ribbon) - 1):
        a = ribbon[i]
        b = ribbon[i + 1]
        dx = b[0] - a[0]
        dy = b[1] - a[1]
        lsq = dx * dx + dy * dy
        slen = math.sqrt(lsq)
        if slen < 1e-6:
            continue
        seg_data.append((i, a[0], a[1], dx, dy, lsq, slen, a[2], min(a[0], b[0]), max(a[0], b[0]), min(a[1], b[1]), max(a[1], b[1])))
    last_seg_i = len(ribbon) - 2

    def project_utm(ue: float, un: float) -> Tuple[float, float, bool]:
        best_dsq = 1e30
        best_chain = 0.0
        best_off = 9999.0
        inside_ends = False
        for i, ae, an, dx, dy, lsq, slen, ach, mne, mxe, mnn, mxn in seg_data:
            deb = (mne - ue) if ue < mne else ((ue - mxe) if ue > mxe else 0.0)
            dnb = (mnn - un) if un < mnn else ((un - mxn) if un > mxn else 0.0)
            if deb * deb + dnb * dnb >= best_dsq:
                continue
            t_raw = ((ue - ae) * dx + (un - an) * dy) / lsq
            t_c = 0.0 if t_raw < 0.0 else (1.0 if t_raw > 1.0 else t_raw)
            ee = ue - (ae + t_c * dx)
            en = un - (an + t_c * dy)
            dsq = ee * ee + en * en
            if dsq < best_dsq:
                best_dsq = dsq
                best_chain = ach + t_c * slen
                re = dy / slen
                rn = -dx / slen
                sign = 1.0 if (ee * re + en * rn >= 0.0) else -1.0
                best_off = sign * math.sqrt(dsq)
                before_start = (i == 0 and t_raw < -1500.0 / slen)
                after_end = (i == last_seg_i and t_raw > 1.0 + 1500.0 / slen)
                inside_ends = not (before_start or after_end)
        return best_chain, best_off, (inside_ends and abs(best_off) <= 1500.0)

    def sector_from_ch(ch: float) -> int:
        idx = int(math.floor((ch / total_len_m) * 10.0)) + 1
        return max(1, min(10, idx))

    # Build small slice bounding boxes along corridor centerline so Overpass is super fast
    step = max(1, len(centerline) // max(1, n_boxes))
    way_map: Dict[int, tuple] = {}
    for b_idx in range(n_boxes):
        i0 = b_idx * step
        i1 = len(centerline) - 1 if b_idx == n_boxes - 1 else min(len(centerline) - 1, (b_idx + 1) * step)
        seg_pts = centerline[i0 : i1 + 1]
        min_la = min(p[0] for p in seg_pts) - 0.018
        max_la = max(p[0] for p in seg_pts) + 0.018
        min_lo = min(p[1] for p in seg_pts) - 0.018
        max_lo = max(p[1] for p in seg_pts) + 0.018
        bbox_s = f"{min_la:.5f},{min_lo:.5f},{max_la:.5f},{max_lo:.5f}"
        print(f"  Querying Overpass waterways slice {b_idx + 1}/{n_boxes} ({bbox_s})...", flush=True)
        q = f"""
        [out:json][timeout:18];
        way["waterway"]({bbox_s});
        out geom;
        """.strip()
        data = query_overpass(q)
        ways = extract_elements_to_polylines(data.get("elements", []))
        for wid, tags, latlons in ways:
            wtype = str(tags.get("waterway") or "stream").lower()
            if wtype in ("dam", "weir", "lock_gate"):
                continue
            projected = []
            for la, lo in latlons:
                ue, un = latlon_to_utm37s(la, lo)
                ch, off, inside = project_utm(ue, un)
                projected.append((ue, un, ch, off, inside))
            # Split into contiguous runs inside ±1500m corridor so waterways never draw chords outside
            runs: List[List[Tuple[float, float, float, float, bool]]] = []
            cur_run: List[Tuple[float, float, float, float, bool]] = []
            for p in projected:
                if p[4] and abs(p[3]) <= 1500.0:
                    cur_run.append(p)
                else:
                    if len(cur_run) >= 2:
                        runs.append(cur_run)
                    cur_run = []
            if len(cur_run) >= 2:
                runs.append(cur_run)

            for r_i, run in enumerate(runs):
                sub_wid = wid if len(runs) == 1 else (wid * 100 + r_i)
                if sub_wid in way_map:
                    continue
                length_m = sum(math.hypot(run[k + 1][0] - run[k][0], run[k + 1][1] - run[k][1]) for k in range(len(run) - 1))
                if length_m < 3.0:
                    continue
                mid = run[len(run) // 2]
                sec_i = sector_from_ch(mid[2])
                wname = str(tags.get("name") or f"{wtype.replace('_', ' ').title()} #{wid}")
                wflags = waterway_flags(tags, wtype)
                wwidth = parse_width_m(tags, wtype)
                way_map[sub_wid] = (sub_wid, wname, wtype, wflags, sec_i, wwidth, length_m, mid, run)

    packed_ways = sorted(way_map.values(), key=lambda w: w[7][2])
    out = bytearray(raw[:poi_end])
    struct.pack_into("<H", out, 4, 3)  # version = 3
    out.extend(struct.pack("<I", len(packed_ways)))

    def append_pt4(buf: bytearray, p) -> None:
        buf.extend(struct.pack("<ffff", p[0] - ref_e, p[1] - ref_n, p[2], p[3]))

    for wid, wname, wtype, wflags, sec_i, wwidth, length_m, mid, pts in packed_ways:
        out.extend(struct.pack("<q", wid))
        pack_str(out, wname)
        pack_str(out, wtype)
        out.extend(struct.pack("<BBff", wflags, sec_i, wwidth, length_m))
        append_pt4(out, mid)
        out.extend(struct.pack("<H", min(65535, len(pts))))
        for p in pts[:65535]:
            append_pt4(out, p)

    with open(bin_path, "wb") as f:
        f.write(out)

    type_hist: Dict[str, int] = {}
    named_count = 0
    for w in packed_ways:
        type_hist[w[2]] = type_hist.get(w[2], 0) + 1
        if "#" not in w[1]:
            named_count += 1
    print(
        f"C58B v3 written ({bin_path}): {len(packed_ways)} waterways ({named_count} named, types={type_hist}) ({len(out)/(1024*1024):.2f} MB total)",
        flush=True,
    )


if __name__ == "__main__":
    import sys
    if len(sys.argv) > 1:
        for arg in sys.argv[1:]:
            upgrade_c58b_v3(arg)
    else:
        upgrade_magt_v3()
        upgrade_c58b_v3(C58_BIN_PATH)
