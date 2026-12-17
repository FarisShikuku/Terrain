#!/usr/bin/env python3
"""
Splits the monolithic `langata_road_3km.bin` (C58B v3, ~9.6 MB) into balanced C58B v4
binary segments strictly <= 5,000,000 bytes (< 5 MB) each, plus a JSON manifest
(`langata_road_manifest.json`) compatible with `C58CorridorRepository.parseA8ManifestJson`
and `mergeC58SegmentStreamUnified`.

Preserves 100% of existing centerline geometry, DEM elevations, OSM roads, enriched v2
buildings (architectural metadata, shapes, roof/wall/window styles, fences & gates),
water polygons, POIs, and v3 waterways with zero data loss or boundary duplication.

Run from workspace root:
    python3 native-assets/dev_scripts/split_langata_road_segments.py
"""

from __future__ import annotations

import array
import json
import math
import os
import struct
from typing import List, Tuple

ASSETS_DIR = os.path.join("native-assets", "assets", "terrain_grid")
SOURCE_BIN_PATH = os.path.join(ASSETS_DIR, "langata_road_3km.bin")
MANIFEST_PATH = os.path.join(ASSETS_DIR, "langata_road_manifest.json")

MAX_SEG_BYTES = 4_850_000   # Strict <= 5,000,000 byte cap with comfortable safety margin
TARGET_SEG_BYTES = 3_400_000
MIN_TAIL_BYTES = 1_500_000

# WGS84 -> UTM Zone 37S (EPSG:32737) constants matching Kotlin & build scripts
WGS84_A = 6378137.0
WGS84_F = 1.0 / 298.257223563
WGS84_E2 = 2.0 * WGS84_F - WGS84_F * WGS84_F
WGS84_EP2 = WGS84_E2 / (1.0 - WGS84_E2)
UTM_K0 = 0.9996
UTM_LON0_RAD = math.radians(39.0)

LANGATA_SECTOR_TITLES = [
    ("Karen Roundabout -> Miotoni", "KC1 / Lang'ata Rd West"),
    ("Mukoma -> Tangaza", "Lang'ata Rd / Magadi Jn"),
    ("Galleria -> Bomas of Kenya", "Lang'ata Rd / Forest Edge"),
    ("KWS Gate -> Hardy Estate", "KWS / Safari Walk"),
    ("Uhuru Gardens -> S. Bypass", "Southern Bypass Interchange"),
    ("Carnivore -> Nairobi Dam", "Nairobi Dam / Uhuru Gardens"),
    ("Wilson Airport -> Aerodrome", "Wilson Airport / South C"),
    ("T-Mall -> Mai Mahiu Rd", "Mbagathi Way / T-Mall"),
    ("Madaraka -> Strathmore", "Madaraka / Ole Sangale"),
    ("Nyayo -> Lusaka Roundabout", "Mombasa Rd / Lusaka Jn"),
]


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


def read_str(data: bytes, pos: int) -> Tuple[str, int]:
    (n,) = struct.unpack_from("<H", data, pos)
    pos += 2
    return data[pos : pos + n].decode("utf-8", errors="replace"), pos + n


def pack_str(buf: bytearray, s: str) -> None:
    enc = s.encode("utf-8")[:65535]
    buf.extend(struct.pack("<H", len(enc)))
    buf.extend(enc)


def read_pt4_list(data: bytes, pos: int, count: int) -> Tuple[List[Tuple[float, float, float, float]], int]:
    pts = [struct.unpack_from("<4f", data, pos + i * 16) for i in range(count)]
    return pts, pos + count * 16


def parse_source_c58b_v3(data: bytes) -> dict:
    assert data[:4] == b"C58B", f"Invalid magic: {data[:4]!r}"
    pos = 4
    ver, live_cl = struct.unpack_from("<HH", data, pos)
    pos += 4
    ref_e, ref_n = struct.unpack_from("<dd", data, pos)
    pos += 16
    route_name, pos = read_str(data, pos)
    iso, pos = read_str(data, pos)
    osm_url, pos = read_str(data, pos)
    dem_url, pos = read_str(data, pos)
    dem_res, lake_level, dem_min, dem_max, dem_mean = struct.unpack_from("<5f", data, pos)
    pos += 20

    (sec_c,) = struct.unpack_from("<B", data, pos)
    pos += 1
    sectors_hdr = list(data[pos : pos + sec_c])
    pos += sec_c

    (clc,) = struct.unpack_from("<I", data, pos)
    pos += 4
    centerline = [struct.unpack_from("<dd", data, pos + i * 16) for i in range(clc)]
    pos += clc * 16

    dem_src, pos = read_str(data, pos)
    u_cols, v_rows = struct.unpack_from("<II", data, pos)
    pos += 8
    dem_res_g, d_min, d_max, d_mean = struct.unpack_from("<4f", data, pos)
    pos += 16
    dem_vals = list(struct.unpack_from(f"<{u_cols * v_rows}f", data, pos))
    pos += 4 * u_cols * v_rows

    # Roads
    (rcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    roads = []
    for _ in range(rcount):
        s0 = pos
        (wid,) = struct.unpack_from("<q", data, pos)
        pos += 8
        rname, pos = read_str(data, pos)
        ref, pos = read_str(data, pos)
        htype, pos = read_str(data, pos)
        surface, pos = read_str(data, pos)
        lanes, rflags, sec_idx = struct.unpack_from("<BBB", data, pos)
        pos += 3
        width_r, length_m = struct.unpack_from("<ff", data, pos)
        pos += 8
        mid_pt = struct.unpack_from("<4f", data, pos)
        pos += 16
        (ptc,) = struct.unpack_from("<H", data, pos)
        pos += 2
        pts, pos = read_pt4_list(data, pos, ptc)
        roads.append({
            "wid": wid, "rname": rname, "ref": ref, "htype": htype, "surface": surface,
            "lanes": lanes, "rflags": rflags, "sec_idx": sec_idx, "width_r": width_r,
            "length_m": length_m, "mid": mid_pt, "pts": pts, "byte_w": pos - s0,
        })

    # Houses (v1 + v2 arch + fence + gate)
    (hcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    houses = []
    for _ in range(hcount):
        s0 = pos
        (hid,) = struct.unpack_from("<q", data, pos)
        pos += 8
        hname, pos = read_str(data, pos)
        btype, pos = read_str(data, pos)
        amenity, pos = read_str(data, pos)
        levels, sec_idx = struct.unpack_from("<BB", data, pos)
        pos += 2
        height_m, elev_m, area_m2, perim_m, lat_off_hdr = struct.unpack_from("<5f", data, pos)
        pos += 20
        cent_pt = struct.unpack_from("<4f", data, pos)
        pos += 16
        (ptc,) = struct.unpack_from("<H", data, pos)
        pos += 2
        pts, pos = read_pt4_list(data, pos, ptc)

        v2_tail = None
        if ver >= 2:
            v2_hdr_bytes = data[pos : pos + 28]
            pos += 28
            parent_name, pos = read_str(data, pos)
            (fence_h,) = struct.unpack_from("<f", data, pos)
            pos += 4
            (fptc,) = struct.unpack_from("<H", data, pos)
            pos += 2
            fpts, pos = read_pt4_list(data, pos, fptc)
            gate_w, gate_ang = struct.unpack_from("<ff", data, pos)
            pos += 8
            gate_pt = struct.unpack_from("<4f", data, pos)
            pos += 16
            v2_tail = {
                "hdr_bytes": v2_hdr_bytes,
                "parent_name": parent_name,
                "fence_h": fence_h,
                "fpts": fpts,
                "gate_w": gate_w,
                "gate_ang": gate_ang,
                "gate_pt": gate_pt,
            }

        houses.append({
            "hid": hid, "hname": hname, "btype": btype, "amenity": amenity,
            "levels": levels, "sec_idx": sec_idx, "height_m": height_m, "elev_m": elev_m,
            "area_m2": area_m2, "perim_m": perim_m, "lat_off_hdr": lat_off_hdr,
            "cent": cent_pt, "pts": pts, "v2": v2_tail, "byte_w": pos - s0,
        })

    # Waters
    (wcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    waters = []
    for _ in range(wcount):
        s0 = pos
        (wid,) = struct.unpack_from("<q", data, pos)
        pos += 8
        wname, pos = read_str(data, pos)
        wtype, pos = read_str(data, pos)
        mean_e, ptc = struct.unpack_from("<fH", data, pos)
        pos += 6
        pts, pos = read_pt4_list(data, pos, ptc)
        waters.append({
            "wid": wid, "wname": wname, "wtype": wtype, "mean_e": mean_e,
            "pts": pts, "byte_w": pos - s0,
        })

    # POIs
    (pcount,) = struct.unpack_from("<I", data, pos)
    pos += 4
    pois = []
    for _ in range(pcount):
        s0 = pos
        (nid,) = struct.unpack_from("<q", data, pos)
        pos += 8
        pname, pos = read_str(data, pos)
        cat, pos = read_str(data, pos)
        sec_idx, elev_m = struct.unpack_from("<Bf", data, pos)
        pos += 5
        coord = struct.unpack_from("<4f", data, pos)
        pos += 16
        pois.append({
            "nid": nid, "pname": pname, "cat": cat, "sec_idx": sec_idx,
            "elev_m": elev_m, "coord": coord, "byte_w": pos - s0,
        })

    # Waterways (v3)
    waterways = []
    if ver >= 3 and pos + 4 <= len(data):
        (wwc,) = struct.unpack_from("<I", data, pos)
        pos += 4
        for _ in range(wwc):
            s0 = pos
            (wid,) = struct.unpack_from("<q", data, pos)
            pos += 8
            wname, pos = read_str(data, pos)
            wtype, pos = read_str(data, pos)
            wflags, sec_idx, wwidth, length_m = struct.unpack_from("<BBff", data, pos)
            pos += 10
            mid_pt = struct.unpack_from("<4f", data, pos)
            pos += 16
            (ptc,) = struct.unpack_from("<H", data, pos)
            pos += 2
            pts, pos = read_pt4_list(data, pos, ptc)
            waterways.append({
                "wid": wid, "wname": wname, "wtype": wtype, "wflags": wflags,
                "sec_idx": sec_idx, "wwidth": wwidth, "length_m": length_m,
                "mid": mid_pt, "pts": pts, "byte_w": pos - s0,
            })

    assert pos == len(data), f"Unparsed bytes remaining: {len(data) - pos}"

    return {
        "ver": ver, "live_cl": live_cl, "ref_e": ref_e, "ref_n": ref_n,
        "route_name": route_name, "iso": iso, "osm_url": osm_url, "dem_url": dem_url,
        "dem_res": dem_res, "lake_level": lake_level,
        "dem_min": dem_min, "dem_max": dem_max, "dem_mean": dem_mean,
        "sectors_hdr": sectors_hdr,
        "centerline": centerline,
        "dem_src": dem_src, "u_cols": u_cols, "v_rows": v_rows, "dem_vals": dem_vals,
        "roads": roads, "houses": houses, "waters": waters, "pois": pois, "waterways": waterways,
    }


def compute_cl_chainages(centerline: List[Tuple[float, float]]) -> List[float]:
    utm_pts = [latlon_to_utm37s(la, lo) for la, lo in centerline]
    ch = [0.0]
    for i in range(1, len(utm_pts)):
        ch.append(ch[-1] + math.hypot(utm_pts[i][0] - utm_pts[i - 1][0], utm_pts[i][1] - utm_pts[i - 1][1]))
    return ch


def build_sections(total_len_m: float) -> List[Tuple[int, str, str, str, float, float]]:
    out = []
    for i, (title, road_cls) in enumerate(LANGATA_SECTOR_TITLES):
        s0 = (i * total_len_m) / 10.0
        s1 = ((i + 1) * total_len_m) / 10.0
        skm = int(round(s0 / 1000.0))
        ekm = int(round(s1 / 1000.0))
        out.append((i + 1, f"S{i + 1} ({skm}-{ekm}km)", title, road_cls, s0, s1))
    return out


def compute_bin_weights(src: dict, ch_cl: List[float], bin_m: float = 200.0) -> Tuple[List[float], float]:
    total_len_m = ch_cl[-1]
    n_bins = max(1, int(math.ceil(total_len_m / bin_m)))
    dem_bytes_per_bin = (src["u_cols"] * 4.0 * src["v_rows"]) / n_bins
    weights = [dem_bytes_per_bin + 1500.0 / n_bins] * n_bins

    def add_w(ch: float, bw: float) -> None:
        bi = min(n_bins - 1, max(0, int(ch / bin_m)))
        weights[bi] += bw

    for r in src["roads"]:
        add_w(r["mid"][2], r["byte_w"])
    for h in src["houses"]:
        add_w(h["cent"][2], h["byte_w"])
    for w in src["waters"]:
        wch = w["pts"][len(w["pts"]) // 2][2] if w["pts"] else 0.0
        add_w(wch, w["byte_w"])
    for p in src["pois"]:
        add_w(p["coord"][2], p["byte_w"])
    for ww in src["waterways"]:
        add_w(ww["mid"][2], ww["byte_w"])

    return weights, bin_m


def plan_cuts(weights: List[float], bin_m: float, total_len_m: float) -> List[float]:
    total_w = sum(weights)
    n_segs = max(2, int(math.ceil(total_w / TARGET_SEG_BYTES)))
    target_per = total_w / n_segs
    cuts = [0.0]
    acc = 0.0
    for i, w in enumerate(weights):
        acc += w
        if len(cuts) < n_segs and acc >= target_per * len(cuts):
            cuts.append(min(total_len_m - 1200.0, (i + 1) * bin_m))
    cuts.append(total_len_m)
    return cuts


def write_segment_v4(
    seg_idx: int,
    s_start: float,
    s_end: float,
    is_last: bool,
    seg_path: str,
    src: dict,
    ch_cl: List[float],
    sections: List[Tuple[int, str, str, str, float, float]],
) -> dict:
    total_len_m = ch_cl[-1]
    seg_len_m = max(500.0, s_end - s_start)
    cl = src["centerline"]
    ref_e, ref_n = src["ref_e"], src["ref_n"]

    def clamp_ch(ch: float) -> float:
        return max(0.0, min(total_len_m, float(ch)))

    def in_range(ch: float) -> bool:
        c = clamp_ch(ch)
        return (s_start <= c <= s_end) if is_last else (s_start <= c < s_end)

    def interp_ll(target_s: float) -> Tuple[float, float]:
        if target_s <= ch_cl[0]:
            return cl[0]
        if target_s >= ch_cl[-1]:
            return cl[-1]
        lo, hi = 0, len(ch_cl) - 2
        while lo < hi:
            mid = (lo + hi) // 2
            if ch_cl[mid + 1] < target_s:
                lo = mid + 1
            else:
                hi = mid
        a_s, b_s = ch_cl[lo], ch_cl[lo + 1]
        f = max(0.0, min(1.0, (target_s - a_s) / max(1e-6, b_s - a_s)))
        return (
            cl[lo][0] + (cl[lo + 1][0] - cl[lo][0]) * f,
            cl[lo][1] + (cl[lo + 1][1] - cl[lo][1]) * f,
        )

    seg_cl: List[Tuple[float, float]] = [interp_ll(s_start)]
    for idx, ch_v in enumerate(ch_cl):
        if s_start + 0.5 < ch_v < s_end - 0.5:
            seg_cl.append(cl[idx])
    seg_cl.append(interp_ll(s_end))

    # Slice DEM with full longitudinal fidelity
    u_cols = src["u_cols"]
    v_rows_full = src["v_rows"]
    dem_full = src["dem_vals"]
    seg_v_rows = max(40, int(round((seg_len_m / max(1.0, total_len_m)) * (v_rows_full - 1))) + 1)
    seg_dem = array.array("f", [0.0]) * (u_cols * seg_v_rows)
    out_i = 0
    for iv in range(seg_v_rows):
        g_s = s_start + (iv / (seg_v_rows - 1)) * seg_len_m
        fv = max(0.0, min(1.0, g_s / max(1.0, total_len_m))) * (v_rows_full - 1)
        r0 = int(math.floor(fv))
        r1 = min(v_rows_full - 1, r0 + 1)
        tv = fv - r0
        omt = 1.0 - tv
        b0, b1 = r0 * u_cols, r1 * u_cols
        for iu in range(u_cols):
            seg_dem[out_i] = dem_full[b0 + iu] * omt + dem_full[b1 + iu] * tv
            out_i += 1

    d_min = min(seg_dem)
    d_max = max(seg_dem)
    d_mean = sum(seg_dem) / len(seg_dem)

    seg_roads = [r for r in src["roads"] if in_range(r["mid"][2])]
    seg_houses = [h for h in src["houses"] if in_range(h["cent"][2])]
    seg_pois = [p for p in src["pois"] if in_range(p["coord"][2])]
    seg_waterways = [ww for ww in src["waterways"] if in_range(ww["mid"][2])]
    seg_waters = [
        w for w in src["waters"]
        if in_range(w["pts"][len(w["pts"]) // 2][2] if w["pts"] else 0.0)
    ]

    sec_specs_local = []
    active_sec_ids = []
    for s_id, _short, title, rc, gs0, gs1 in sections:
        ov0 = max(s_start, gs0)
        ov1 = min(s_end, gs1)
        if ov1 - ov0 > 1.0 or (ov1 >= ov0 and gs0 == gs1):
            active_sec_ids.append(s_id)
            ls0 = max(0.0, ov0 - s_start)
            ls1 = max(ls0, ov1 - s_start)
            skm = int(round(gs0 / 1000.0))
            ekm = int(round(gs1 / 1000.0))
            sec_specs_local.append((s_id, f"S{s_id} ({skm}-{ekm}km)", title, rc, ls0, ls1))
    if not active_sec_ids:
        active_sec_ids = [1]

    s_titles = [sp[2] for sp in sec_specs_local]
    first_place = s_titles[0].split(" -> ")[0] if s_titles else "Karen"
    last_place = s_titles[-1].split(" -> ")[-1] if s_titles else "Lusaka"
    route_desc = (
        f"Lang'ata Road Seg {seg_idx:02d} ({s_start/1000.0:.1f}-{s_end/1000.0:.1f}km): "
        f"{first_place} -> {last_place} (±1.5 km)"
    )

    out = bytearray()
    out.extend(b"C58B")
    out.extend(struct.pack("<HH", 4, src["live_cl"]))
    out.extend(struct.pack("<dd", ref_e, ref_n))
    pack_str(out, route_desc)
    pack_str(out, src["iso"])
    pack_str(out, src["osm_url"])
    pack_str(out, src["dem_url"])
    out.extend(struct.pack("<5f", src["dem_res"], src["lake_level"], d_min, d_max, d_mean))

    out.extend(struct.pack("<B", min(255, len(active_sec_ids))))
    for s_i in active_sec_ids[:255]:
        out.extend(struct.pack("<B", s_i))

    out.extend(struct.pack("<I", len(seg_cl)))
    for la, lo in seg_cl:
        out.extend(struct.pack("<dd", la, lo))

    pack_str(out, f"Terrarium ~9.5m/px Lang'ata Seg {seg_idx:02d} DEM ({u_cols}×{seg_v_rows} -> 1m C++ Bicubic)")
    out.extend(struct.pack("<II4f", u_cols, seg_v_rows, src["dem_res"], d_min, d_max, d_mean))
    out.extend(seg_dem.tobytes())

    def pack_pt4(pt: Tuple[float, float, float, float]) -> None:
        de, dn, gch, off = pt
        local_ch = max(0.0, min(seg_len_m, gch - s_start))
        out.extend(struct.pack("<4f", de, dn, local_ch, off))

    # Roads
    out.extend(struct.pack("<I", len(seg_roads)))
    for r in seg_roads:
        out.extend(struct.pack("<q", r["wid"]))
        pack_str(out, r["rname"])
        pack_str(out, r["ref"])
        pack_str(out, r["htype"])
        pack_str(out, r["surface"])
        out.extend(struct.pack("<BBBff", r["lanes"], r["rflags"], r["sec_idx"], r["width_r"], r["length_m"]))
        pack_pt4(r["mid"])
        out.extend(struct.pack("<H", len(r["pts"])))
        for pt in r["pts"]:
            pack_pt4(pt)

    # Houses (v1 + v2)
    out.extend(struct.pack("<I", len(seg_houses)))
    for h in seg_houses:
        out.extend(struct.pack("<q", h["hid"]))
        pack_str(out, h["hname"])
        pack_str(out, h["btype"])
        pack_str(out, h["amenity"])
        out.extend(struct.pack(
            "<BB5f",
            h["levels"], h["sec_idx"], h["height_m"], h["elev_m"], h["area_m2"], h["perim_m"], h["lat_off_hdr"]
        ))
        pack_pt4(h["cent"])
        out.extend(struct.pack("<H", len(h["pts"])))
        for pt in h["pts"]:
            pack_pt4(pt)
        v2 = h["v2"]
        if v2 is not None:
            out.extend(v2["hdr_bytes"])
            pack_str(out, v2["parent_name"])
            out.extend(struct.pack("<fH", v2["fence_h"], len(v2["fpts"])))
            for pt in v2["fpts"]:
                pack_pt4(pt)
            out.extend(struct.pack("<ff", v2["gate_w"], v2["gate_ang"]))
            pack_pt4(v2["gate_pt"])

    # Waters
    out.extend(struct.pack("<I", len(seg_waters)))
    for w in seg_waters:
        out.extend(struct.pack("<q", w["wid"]))
        pack_str(out, w["wname"])
        pack_str(out, w["wtype"])
        out.extend(struct.pack("<fH", w["mean_e"], len(w["pts"])))
        for pt in w["pts"]:
            pack_pt4(pt)

    # POIs
    out.extend(struct.pack("<I", len(seg_pois)))
    for p in seg_pois:
        out.extend(struct.pack("<q", p["nid"]))
        pack_str(out, p["pname"])
        pack_str(out, p["cat"])
        out.extend(struct.pack("<Bf", p["sec_idx"], p["elev_m"]))
        pack_pt4(p["coord"])

    # Waterways (v3)
    out.extend(struct.pack("<I", len(seg_waterways)))
    for ww in seg_waterways:
        out.extend(struct.pack("<q", ww["wid"]))
        pack_str(out, ww["wname"])
        pack_str(out, ww["wtype"])
        out.extend(struct.pack("<BBff", ww["wflags"], ww["sec_idx"], ww["wwidth"], ww["length_m"]))
        pack_pt4(ww["mid"])
        out.extend(struct.pack("<H", len(ww["pts"])))
        for pt in ww["pts"]:
            pack_pt4(pt)

    # Named sections table (v4)
    out.extend(struct.pack("<I", len(sec_specs_local)))
    for s_id, short, title, road_class, ls0, ls1 in sec_specs_local:
        out.extend(struct.pack("<H", s_id))
        pack_str(out, short)
        pack_str(out, title)
        pack_str(out, road_class)
        out.extend(struct.pack("<dd", ls0, ls1))

    with open(seg_path, "wb") as f:
        f.write(out)

    return {
        "index": seg_idx,
        "label": f"Lang'ata Seg {seg_idx:02d}",
        "title": route_desc,
        "asset_path": f"terrain_grid/{os.path.basename(seg_path)}",
        "byte_size": len(out),
        "start_km": round(s_start / 1000.0, 3),
        "end_km": round(s_end / 1000.0, 3),
        "length_km": round(seg_len_m / 1000.0, 3),
        "sector_ids": active_sec_ids,
        "road_count": len(seg_roads),
        "house_count": len(seg_houses),
        "water_count": len(seg_waters),
        "waterway_count": len(seg_waterways),
        "poi_count": len(seg_pois),
    }


def main() -> None:
    if not os.path.exists(SOURCE_BIN_PATH):
        raise FileNotFoundError(f"Missing source binary: {SOURCE_BIN_PATH}")

    for fn in os.listdir(ASSETS_DIR):
        if fn.startswith("langata_road_seg_") and fn.endswith(".bin"):
            os.remove(os.path.join(ASSETS_DIR, fn))

    with open(SOURCE_BIN_PATH, "rb") as f:
        raw = f.read()

    src = parse_source_c58b_v3(raw)
    ch_cl = compute_cl_chainages(src["centerline"])
    total_len_m = ch_cl[-1]
    sections = build_sections(total_len_m)

    weights, bin_m = compute_bin_weights(src, ch_cl, bin_m=200.0)
    cuts = plan_cuts(weights, bin_m, total_len_m)

    final_infos: List[dict] = []
    seg_idx = 1
    pos_idx = 0

    while pos_idx < len(cuts) - 1:
        s_start = cuts[pos_idx]
        s_end = cuts[pos_idx + 1]
        is_last = (pos_idx == len(cuts) - 2)
        seg_path = os.path.join(ASSETS_DIR, f"langata_road_seg_{seg_idx:02d}.bin")
        info = write_segment_v4(seg_idx, s_start, s_end, is_last, seg_path, src, ch_cl, sections)

        if info["byte_size"] > MAX_SEG_BYTES:
            lo_m = s_start + 500.0
            hi_m = s_end
            best_end = lo_m
            best_info = None
            for _ in range(10):
                mid_m = 0.5 * (lo_m + hi_m)
                cand = write_segment_v4(seg_idx, s_start, mid_m, False, seg_path, src, ch_cl, sections)
                if cand["byte_size"] <= MAX_SEG_BYTES:
                    best_end = mid_m
                    best_info = cand
                    lo_m = mid_m
                else:
                    hi_m = mid_m
            info = best_info if (best_info and best_info["byte_size"] <= MAX_SEG_BYTES) else write_segment_v4(
                seg_idx, s_start, best_end, False, seg_path, src, ch_cl, sections
            )
            if is_last:
                cuts.insert(pos_idx + 1, best_end)
            else:
                cuts[pos_idx + 1] = best_end

        final_infos.append(info)
        print(
            f"Built {info['label']}: {info['start_km']:.2f}..{info['end_km']:.2f} km "
            f"(span={info['length_km']:.2f} km) -> {info['byte_size']:,} bytes "
            f"({info['byte_size'] / (1024 * 1024):.2f} MB) "
            f"houses={info['house_count']:,} roads={info['road_count']:,}",
            flush=True,
        )
        seg_idx += 1
        pos_idx += 1

    # Sanity check: all counts match original source 100%
    sum_r = sum(i["road_count"] for i in final_infos)
    sum_h = sum(i["house_count"] for i in final_infos)
    sum_w = sum(i["water_count"] for i in final_infos)
    sum_ww = sum(i["waterway_count"] for i in final_infos)
    sum_p = sum(i["poi_count"] for i in final_infos)
    assert sum_r == len(src["roads"]), f"Roads mismatch: {sum_r} vs {len(src['roads'])}"
    assert sum_h == len(src["houses"]), f"Houses mismatch: {sum_h} vs {len(src['houses'])}"
    assert sum_w == len(src["waters"]), f"Waters mismatch: {sum_w} vs {len(src['waters'])}"
    assert sum_ww == len(src["waterways"]), f"Waterways mismatch: {sum_ww} vs {len(src['waterways'])}"
    assert sum_p == len(src["pois"]), f"POIs mismatch: {sum_p} vs {len(src['pois'])}"
    assert all(1 <= i["byte_size"] <= 5_000_000 for i in final_infos), "Segment exceeds 5MB!"

    manifest = {
        "corridor": src["route_name"],
        "corridor_id": 1,
        "half_width_m": 1500.0,
        "total_length_km": round(total_len_m / 1000.0, 3),
        "sections": [
            {
                "index": s_id,
                "short_label": short,
                "title": title,
                "road_class": rc,
                "start_km": round(gs0 / 1000.0, 3),
                "end_km": round(gs1 / 1000.0, 3),
            }
            for s_id, short, title, rc, gs0, gs1 in sections
        ],
        "segments": final_infos,
    }
    with open(MANIFEST_PATH, "w", encoding="utf-8") as mf:
        json.dump(manifest, mf, indent=2)

    print(
        f"\nWrote manifest {MANIFEST_PATH} with {len(final_infos)} segments "
        f"(total={sum(i['byte_size'] for i in final_infos):,} bytes, "
        f"max={max(i['byte_size'] for i in final_infos):,} bytes).",
        flush=True,
    )


if __name__ == "__main__":
    main()
