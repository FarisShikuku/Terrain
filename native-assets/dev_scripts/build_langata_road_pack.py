#!/usr/bin/env python3
"""
Extract real OSM + AWS Terrarium Zoom-14 (~9.5m/px) curvilinear ±1.5km non-box corridor pack for:
  Lang'ata Road, Nairobi (Karen Roundabout -> Bomas/Galleria -> Southern Bypass -> Wilson Airport -> Nyayo/Lusaka Roundabout)

Produces v3 C58B binary format (matching Route C58 pipeline):
  - /native-assets/assets/terrain_grid/langata_road_3km.bin
  - v1 core: Terrarium Z14 curvilinear DEM (41 x 200), OSM roads (bridges/roundabouts/oneway/lanes),
    buildings & commercial landmarks, water polygons (Nairobi Dam), POIs.
  - v2 enrichment: Architectural metadata (shape, roof, walls, windows), <=2.2m compound clustering,
    road-clearance-verified closed perimeter fences + gates, commercial/industrial badges.
  - v3 waterways: Real OSM rivers, streams, canals & drains clipped to +-1500m corridor.
"""

from __future__ import annotations

import datetime
import math
import os
import struct
import sys
from typing import Dict, List, Tuple

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

import build_binary_gis_packs as base
import enrich_binary_gis_v2 as v2
import upgrade_binary_gis_v3_waterways as v3

LANGATA_BIN_PATH = os.path.join(base.ASSETS_DIR, "langata_road_3km.bin")

# Nairobi Zone 37S local reference origin (sub-millimeter float32 precision along Lang'ata Road)
LANGATA_UTM_REF_E = 240000.0
LANGATA_UTM_REF_N = 9845000.0

# Verified OSM West -> East anchors (Karen Roundabout -> Bomas -> Carnivore -> Wilson -> Nyayo Stadium)
LANGATA_ANCHORS = [
    (-1.32273, 36.70758),  # Karen Roundabout
    (-1.33180, 36.71450),  # Karen Plains / Hardy
    (-1.33512, 36.71785),  # Langata South Rd junction
    (-1.33890, 36.73400),  # Banda School / Magadi edge
    (-1.34048, 36.75066),  # Galleria / Kuwinda
    (-1.34255, 36.76649),  # Bomas of Kenya / Magadi Rd (C58 junction)
    (-1.33700, 36.77487),  # KWS Gate / Lang'ata Estate
    (-1.33302, 36.78134),  # St Mary's / Brookside
    (-1.32815, 36.78967),  # Carnivore / Southern Bypass Interchange
    (-1.32544, 36.79468),  # Wilson Airport West
    (-1.31890, 36.80750),  # Wilson Airport Gate / Mbagathi Way / T-Mall
    (-1.31512, 36.81461),  # Nairobi West / Aerodrome Rd
    (-1.31121, 36.81691),  # Madaraka Roundabout / Strathmore
    (-1.30728, 36.81973),  # Kenya Water Institute / Nyayo West
    (-1.30483, 36.82625),  # Nyayo Stadium / Mombasa Rd / Lusaka Roundabout
]


def stitch_langata_centerline() -> Tuple[List[Tuple[float, float]], bool, str]:
    q = """
    [out:json][timeout:35];
    (
      way["name"="Langata Road"]["highway"~"trunk|primary|secondary|tertiary"](-1.355,36.705,-1.300,36.830);
      way["name"="Lang'ata Road"]["highway"~"trunk|primary|secondary|tertiary"](-1.355,36.705,-1.300,36.830);
      way["ref"~"UCB2|C63|C 63"]["highway"~"trunk|primary|secondary|tertiary"](-1.355,36.705,-1.300,36.830);
    );
    out geom;
    """.strip()
    way_segments: Dict[int, List[Tuple[float, float]]] = {}
    used_ep = "Anchor fallback"
    try:
        obj, ep = base.query_overpass(q, timeout_s=40)
        used_ep = ep
        for el in obj.get("elements", []):
            if el.get("type") != "way" or el.get("id") in way_segments:
                continue
            tags = el.get("tags") or {}
            if "highway" not in tags:
                continue
            if tags.get("junction") in ("roundabout", "circular"):
                continue
            pts = [(g["lat"], g["lon"]) for g in (el.get("geometry") or []) if "lat" in g and "lon" in g]
            if len(pts) < 2:
                continue
            # Keep strictly within Lang'ata Road corridor (Karen Roundabout .. Nyayo/Lusaka Roundabout)
            mid_lon = pts[len(pts) // 2][1]
            mid_lat = pts[len(pts) // 2][0]
            if not (36.7073 <= mid_lon <= 36.8266 and -1.3460 <= mid_lat <= -1.3040):
                continue
            # Orient West -> East
            if pts[-1][1] < pts[0][1]:
                pts = list(reversed(pts))
            way_segments[el["id"]] = pts
    except Exception as e:
        print(f"Lang'ata centerline query warning: {e}", flush=True)

    ways = list(way_segments.values())
    if len(ways) >= 6:
        ways.sort(key=lambda w: w[0][1])
        stitched = list(ways.pop(0))
        while ways:
            tail = stitched[-1]
            best_i = -1
            best_score = 1e9
            best_d = 1e9
            rev = False
            for i, w in enumerate(ways):
                d0 = math.hypot(tail[0] - w[0][0], tail[1] - w[0][1])
                lon_gain0 = w[-1][1] - tail[1]
                score0 = d0 + (0.04 if lon_gain0 < -0.001 else 0.0)
                if score0 < best_score:
                    best_score, best_d, best_i, rev = score0, d0, i, False

                d1 = math.hypot(tail[0] - w[-1][0], tail[1] - w[-1][1])
                lon_gain1 = w[0][1] - tail[1]
                score1 = d1 + (0.04 if lon_gain1 < -0.001 else 0.0)
                if score1 < best_score:
                    best_score, best_d, best_i, rev = score1, d1, i, True

            if best_i < 0:
                break
            chosen = ways.pop(best_i)
            if rev:
                chosen = list(reversed(chosen))
            if chosen[-1][1] <= stitched[-1][1] - 0.0005:
                continue
            if best_d < 0.035:
                for pt in chosen:
                    if pt[1] >= stitched[-1][1] - 0.0008 and math.hypot(stitched[-1][0] - pt[0], stitched[-1][1] - pt[1]) > 0.00014:
                        stitched.append(pt)

        # Ensure exact Karen Roundabout start & Nyayo/Lusaka Roundabout end
        if stitched[0][1] > 36.7090:
            stitched.insert(0, LANGATA_ANCHORS[0])
        if stitched[-1][1] < 36.8240:
            stitched.append(LANGATA_ANCHORS[-1])

        if len(stitched) >= 24 and stitched[0][1] < 36.715 and stitched[-1][1] > 36.820:
            # Uniformly resample to ~155 vertices along geodesic length for clean ribbon projection
            cum = [0.0]
            for k in range(1, len(stitched)):
                d = math.hypot(stitched[k][0] - stitched[k - 1][0], stitched[k][1] - stitched[k - 1][1])
                cum.append(cum[-1] + d)
            total = max(1e-9, cum[-1])
            target_n = 155
            resampled: List[Tuple[float, float]] = []
            seg_i = 0
            for t_i in range(target_n):
                target_d = (t_i / (target_n - 1)) * total
                while seg_i < len(cum) - 2 and cum[seg_i + 1] < target_d:
                    seg_i += 1
                span = max(1e-9, cum[seg_i + 1] - cum[seg_i])
                f = max(0.0, min(1.0, (target_d - cum[seg_i]) / span))
                la = stitched[seg_i][0] + (stitched[seg_i + 1][0] - stitched[seg_i][0]) * f
                lo = stitched[seg_i][1] + (stitched[seg_i + 1][1] - stitched[seg_i][1]) * f
                resampled.append((la, lo))
            return resampled, True, used_ep

    # Smooth fallback anchors
    out = []
    for i in range(len(LANGATA_ANCHORS) - 1):
        a = LANGATA_ANCHORS[i]
        b = LANGATA_ANCHORS[i + 1]
        for s in range(6):
            t = s / 6.0
            out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
    out.append(LANGATA_ANCHORS[-1])
    return out, False, used_ep


def build_langata_road_bin() -> None:
    print("\n=== Building Lang'ata Road +-1.5km Non-Box Corridor Binary Pack ===", flush=True)
    centerline, is_live_cl, cl_ep = stitch_langata_centerline()
    print(
        f"Centerline ready: {len(centerline)} vertices (liveOsm={is_live_cl}, src={cl_ep}, "
        f"W={centerline[0]}, E={centerline[-1]})",
        flush=True,
    )

    utm_cl = [base.latlon_to_utm37s(lat, lon) for lat, lon in centerline]
    ribbon = []  # (ce, cn, le, ln, re, rn, cumS)
    cum_s = 0.0
    for i in range(len(utm_cl)):
        if i > 0:
            cum_s += math.hypot(utm_cl[i][0] - utm_cl[i - 1][0], utm_cl[i][1] - utm_cl[i - 1][1])
        prev_pt = utm_cl[max(0, i - 1)]
        next_pt = utm_cl[min(len(utm_cl) - 1, i + 1)]
        te = next_pt[0] - prev_pt[0]
        tn = next_pt[1] - prev_pt[1]
        tl = max(1e-6, math.hypot(te, tn))
        te /= tl
        tn /= tl
        re, rn = tn, -te
        ce, cn = utm_cl[i]
        le, ln = ce - re * 1500.0, cn - rn * 1500.0
        rre, rrn = ce + re * 1500.0, cn + rn * 1500.0
        ribbon.append((ce, cn, le, ln, rre, rrn, cum_s))

    total_len_m = cum_s
    print(f"Total Lang'ata Road corridor length: {total_len_m / 1000.0:.2f} km", flush=True)

    seg_data = []
    for i in range(len(ribbon) - 1):
        a = ribbon[i]
        b = ribbon[i + 1]
        dx = b[0] - a[0]
        dy = b[1] - a[1]
        seg_lsq = dx * dx + dy * dy
        seg_len = math.sqrt(seg_lsq)
        if seg_len < 1e-6:
            continue
        seg_data.append(
            (i, a[0], a[1], dx, dy, seg_lsq, seg_len, a[6], min(a[0], b[0]), max(a[0], b[0]), min(a[1], b[1]), max(a[1], b[1]))
        )
    last_seg_i = len(ribbon) - 2

    def project_utm(utm_e: float, utm_n: float) -> Tuple[float, float, bool]:
        best_dsq = 1e30
        best_chain = 0.0
        best_off = 9999.0
        inside_ends = False
        for i, ae, an, dx, dy, seg_lsq, seg_len, a_ch, min_e, max_e, min_n, max_n in seg_data:
            de_box = (min_e - utm_e) if utm_e < min_e else ((utm_e - max_e) if utm_e > max_e else 0.0)
            dn_box = (min_n - utm_n) if utm_n < min_n else ((utm_n - max_n) if utm_n > max_n else 0.0)
            if de_box * de_box + dn_box * dn_box >= best_dsq:
                continue
            t_raw = ((utm_e - ae) * dx + (utm_n - an) * dy) / seg_lsq
            t_c = 0.0 if t_raw < 0.0 else (1.0 if t_raw > 1.0 else t_raw)
            ee = utm_e - (ae + t_c * dx)
            en = utm_n - (an + t_c * dy)
            dsq = ee * ee + en * en
            if dsq < best_dsq:
                best_dsq = dsq
                best_chain = a_ch + t_c * seg_len
                r_e = dy / seg_len
                r_n = -dx / seg_len
                sign = 1.0 if (ee * r_e + en * r_n >= 0.0) else -1.0
                best_off = sign * math.sqrt(dsq)
                before_start = (i == 0 and t_raw < -1500.0 / seg_len)
                after_end = (i == last_seg_i and t_raw > 1.0 + 1500.0 / seg_len)
                inside_ends = not (before_start or after_end)
        inside = inside_ends and abs(best_off) <= 1500.0
        return best_chain, best_off, inside

    def interp_ribbon(s_m: float):
        if s_m <= ribbon[0][6]:
            v = ribbon[0]
            return v[0], v[1], v[2], v[3], v[4], v[5]
        for i in range(len(ribbon) - 1):
            a = ribbon[i]
            b = ribbon[i + 1]
            if s_m <= b[6] or i == len(ribbon) - 2:
                span = max(1e-3, b[6] - a[6])
                t = max(0.0, min(1.0, (s_m - a[6]) / span))
                return (
                    a[0] + (b[0] - a[0]) * t,
                    a[1] + (b[1] - a[1]) * t,
                    a[2] + (b[2] - a[2]) * t,
                    a[3] + (b[3] - a[3]) * t,
                    a[4] + (b[4] - a[4]) * t,
                    a[5] + (b[5] - a[5]) * t,
                )
        v = ribbon[-1]
        return v[0], v[1], v[2], v[3], v[4], v[5]

    def sector_from_chainage(ch_m: float) -> int:
        frac = max(0.0, min(0.999999, ch_m / max(1.0, total_len_m)))
        return min(10, max(1, int(frac * 10.0) + 1))

    # Curvilinear Terrarium Zoom-14 (~9.5m/px) covering the ±1.5 km swath (41 x 200)
    print("Fetching Terrarium Zoom-14 (~9.5m/px) curvilinear DEM along Lang'ata Road ribbon (41x200)...", flush=True)
    u_cols = 41
    v_rows = 200
    dem_vals: List[float] = []
    for iv in range(v_rows):
        s_m = (iv / (v_rows - 1)) * total_len_m
        _ce, _cn, le, ln, re, rn = interp_ribbon(s_m)
        for iu in range(u_cols):
            u_frac = iu / (u_cols - 1)
            ue = le + (re - le) * u_frac
            un = ln + (rn - ln) * u_frac
            lat, lon = base.utm37s_to_latlon(ue, un)
            dem_vals.append(base.sample_terrarium_elev(14, lat, lon))

    dem_min = min(dem_vals)
    dem_max = max(dem_vals)
    dem_mean = sum(dem_vals) / len(dem_vals)
    print(f"Terrarium Z14 Lang'ata DEM: min={dem_min:.2f}m max={dem_max:.2f}m mean={dem_mean:.2f}m", flush=True)

    def sample_dem_at_chain(ch_m: float, lat_off_m: float) -> float:
        fv = max(0.0, min(1.0, ch_m / max(1.0, total_len_m))) * (v_rows - 1)
        fu = max(0.0, min(1.0, (lat_off_m + 1500.0) / 3000.0)) * (u_cols - 1)
        r0 = int(math.floor(fv))
        c0 = int(math.floor(fu))
        r1 = min(v_rows - 1, r0 + 1)
        c1 = min(u_cols - 1, c0 + 1)
        tv = fv - r0
        tu = fu - c0
        v00 = dem_vals[r0 * u_cols + c0]
        v10 = dem_vals[r0 * u_cols + c1]
        v01 = dem_vals[r1 * u_cols + c0]
        v11 = dem_vals[r1 * u_cols + c1]
        return (v00 * (1 - tu) + v10 * tu) * (1 - tv) + (v01 * (1 - tu) + v11 * tu) * tv

    road_map = {}
    house_map = {}
    poi_map = {}
    water_map = {}
    last_ep = cl_ep

    LANDMARK_LANDUSES = {
        "industrial", "commercial", "education", "institutional",
        "retail", "quarry", "military", "religious",
    }

    def resolve_poi_cat(tags: dict) -> str:
        name_l = (tags.get("name") or "").lower()
        mm = tags.get("man_made") or ""
        ind = tags.get("industrial") or ""
        lu = tags.get("landuse") or ""
        if mm in ("works", "factory", "plant") or "factory" in name_l or (ind and lu == "industrial"):
            return "factory"
        if ind or lu == "industrial":
            return f"industrial:{ind}" if ind else "industrial"
        return (
            tags.get("barrier")
            or tags.get("highway")
            or tags.get("place")
            or tags.get("amenity")
            or tags.get("office")
            or tags.get("craft")
            or mm
            or tags.get("aeroway")
            or tags.get("tourism")
            or tags.get("shop")
            or lu
            or "landmark"
        )

    def resolve_house_props(tags: dict) -> Tuple[str, str]:
        raw_bldg = tags.get("building") or ""
        ind = tags.get("industrial") or ""
        mm = tags.get("man_made") or ""
        lu = tags.get("landuse") or ""
        am = tags.get("amenity") or ""
        off = tags.get("office") or ""
        craft = tags.get("craft") or ""
        shop = tags.get("shop") or ""
        tour = tags.get("tourism") or ""
        aero = tags.get("aeroway") or ""
        name_l = (tags.get("name") or "").lower()

        if raw_bldg and raw_bldg != "yes":
            b_type = raw_bldg
        elif mm in ("works", "factory", "plant") or "factory" in name_l:
            b_type = "factory"
        elif ind or lu == "industrial":
            b_type = "industrial"
        elif am:
            b_type = am
        elif mm:
            b_type = mm
        elif off:
            b_type = f"office:{off}" if off != "yes" else "office"
        elif craft:
            b_type = f"craft:{craft}" if craft != "yes" else "craft"
        elif tour:
            b_type = tour
        elif aero:
            b_type = aero
        elif shop:
            b_type = shop if shop in ("supermarket", "mall", "department_store") else "retail"
        elif lu:
            b_type = lu
        else:
            b_type = raw_bldg or "house"

        base_am = am or (f"industrial:{ind}" if ind else "") or mm or lu or off or craft or shop or tour or aero
        extra_bits = []
        if base_am and b_type == "factory" and "factory" not in base_am:
            extra_bits.append("factory")
        for tk in ("resource", "product", "healthcare"):
            tv = (tags.get(tk) or "").strip()
            if tv and tv not in base_am:
                extra_bits.append(tv)
        amenity_val = " • ".join([p for p in ([base_am] + extra_bits) if p])
        return b_type, amenity_val

    def is_landmark_area(tags: dict) -> bool:
        if any(k in tags for k in ("amenity", "industrial", "man_made", "office", "craft", "aeroway")):
            return True
        if tags.get("tourism") or tags.get("shop"):
            return True
        lu = tags.get("landuse") or ""
        if lu in LANDMARK_LANDUSES and ("name" in tags or "resource" in tags or "operator" in tags):
            return True
        return False

    def has_nearby_poi(name: str, ue: float, un: float, radius_m: float = 200.0) -> bool:
        nl = name.strip().lower()
        for existing in poi_map.values():
            if existing[1].strip().lower() == nl and math.hypot(existing[5] - ue, existing[6] - un) <= radius_m:
                return True
        return False

    def add_house(hid: int, coords_raw, tags: dict, is_compound_only: bool = False) -> None:
        if hid in house_map or len(coords_raw) < 3:
            return
        poly = coords_raw[:-1] if (
            len(coords_raw) > 3
            and abs(coords_raw[0][2] - coords_raw[-1][2]) < 0.01
            and abs(coords_raw[0][3] - coords_raw[-1][3]) < 0.01
        ) else coords_raw
        ref_e, ref_n = poly[0][2], poly[0][3]
        area_sum = ce_sum = cn_sum = perim = 0.0
        for k in range(len(poly)):
            p0 = poly[k]
            p1 = poly[(k + 1) % len(poly)]
            x0, y0 = p0[2] - ref_e, p0[3] - ref_n
            x1, y1 = p1[2] - ref_e, p1[3] - ref_n
            cross = x0 * y1 - x1 * y0
            area_sum += cross
            ce_sum += (x0 + x1) * cross
            cn_sum += (y0 + y1) * cross
            perim += math.hypot(x1 - x0, y1 - y0)
        area = max(4.0, abs(area_sum * 0.5))
        if is_compound_only and area > 2_500_000.0:
            return
        if abs(area_sum) > 1e-3:
            cent_e = ref_e + ce_sum / (3.0 * area_sum)
            cent_n = ref_n + cn_sum / (3.0 * area_sum)
        else:
            cent_e = sum(p[2] for p in poly) / len(poly)
            cent_n = sum(p[3] for p in poly) / len(poly)
        cent_ch, cent_off, cent_in = project_utm(cent_e, cent_n)
        if not cent_in or abs(cent_off) > 1500.0:
            return
        cent_lat, cent_lon = base.utm37s_to_latlon(cent_e, cent_n)
        b_type, amenity = resolve_house_props(tags)
        h_name = tags.get("name") or (
            amenity.split(" • ")[0].replace("_", " ").replace(":", " ").title()
            if amenity
            else (f"{b_type.replace('_', ' ').title()} #{hid}" if b_type != "yes" else f"House #{hid}")
        )
        try:
            levels = max(1, int(tags.get("building:levels", "1")))
        except ValueError:
            levels = 1
        try:
            hr = tags.get("height", "").replace("m", "").strip()
            height_m = float(hr) if hr else (levels * 3.2 if not is_compound_only else 5.5)
        except ValueError:
            height_m = levels * 3.2
        elev = sample_dem_at_chain(cent_ch, cent_off)
        sec_i = sector_from_chainage(cent_ch)
        house_map[hid] = (
            hid,
            h_name,
            b_type,
            amenity,
            levels,
            height_m,
            elev,
            area,
            perim,
            sec_i,
            (cent_lat, cent_lon, cent_e, cent_n, cent_ch, cent_off),
            coords_raw,
        )
        if (is_compound_only or is_landmark_area(tags)) and tags.get("name"):
            synth_id = 100_000_000_000 + abs(hid)
            if synth_id not in poi_map and not has_nearby_poi(h_name, cent_e, cent_n):
                cat = resolve_poi_cat(tags)
                poi_map[synth_id] = (synth_id, h_name, cat, cent_lat, cent_lon, cent_e, cent_n, cent_ch, cent_off, elev, sec_i)

    # Split 15.5 km urban Nairobi corridor into 12 overlapping ~1.5 km bbox slices for fast reliable Overpass extraction
    n_slices = 12
    bbox_jobs = []
    for s_idx in range(n_slices):
        f_a = max(0.0, (s_idx / n_slices) - 0.015)
        f_b = min(1.0, ((s_idx + 1) / n_slices) + 0.015)
        s_a = f_a * total_len_m
        s_b = f_b * total_len_m
        lats, lons = [], []
        for k in range(10):
            sm = s_a + (k / 9.0) * (s_b - s_a)
            ce, cn, le, ln, re, rn = interp_ribbon(sm)
            for ue, un in ((ce, cn), (le, ln), (re, rn)):
                la, lo = base.utm37s_to_latlon(ue, un)
                lats.append(la)
                lons.append(lo)
        bbox_jobs.append((f"Slice {s_idx + 1}/{n_slices}", (min(lats) - 0.0022, min(lons) - 0.0022, max(lats) + 0.0022, max(lons) + 0.0022)))

    def fetch_slice_elements(job_label: str, bbox_tuple: Tuple[float, float, float, float], depth: int = 0) -> List[dict]:
        nonlocal last_ep
        min_la, min_lo, max_la, max_lo = bbox_tuple
        bbox_s = f"{min_la:.5f},{min_lo:.5f},{max_la:.5f},{max_lo:.5f}"
        print(f"Querying Overpass {job_label} ({bbox_s})...", flush=True)
        q_tout = 40 if depth == 0 else 30
        q = f"""
        [out:json][timeout:{q_tout}][maxsize:134217728];
        (
          way["highway"]({bbox_s});
          way["building"]({bbox_s});
          relation["building"]({bbox_s});
          way["amenity"]({bbox_s});
          relation["amenity"]({bbox_s});
          way["man_made"]({bbox_s});
          relation["man_made"]({bbox_s});
          way["industrial"]({bbox_s});
          relation["industrial"]({bbox_s});
          way["landuse"~"industrial|commercial|education|institutional|retail|quarry|military|religious"]({bbox_s});
          relation["landuse"~"industrial|commercial|education|institutional|retail|quarry|military|religious"]({bbox_s});
          way["office"]({bbox_s});
          way["tourism"]({bbox_s});
          way["shop"]({bbox_s});
          way["aeroway"]({bbox_s});
          way["natural"~"water|wetland|mud"]({bbox_s});
          relation["natural"~"water|wetland"]({bbox_s});
          way["landuse"~"salt_pond|reservoir|basin"]({bbox_s});
          node["place"]({bbox_s});
          node["amenity"]({bbox_s});
          node["man_made"]({bbox_s});
          node["industrial"]({bbox_s});
          node["office"]({bbox_s});
          node["craft"]({bbox_s});
          node["tourism"]({bbox_s});
          node["shop"]({bbox_s});
          node["aeroway"]({bbox_s});
          node["barrier"]({bbox_s});
          node["highway"~"crossing|bus_stop|turning_circle|mini_roundabout|traffic_signals"]({bbox_s});
        );
        out geom;
        """.strip()
        try:
            obj, ep = base.query_overpass(q, timeout_s=45 if depth == 0 else 35)
            els = obj.get("elements", [])
            last_ep = ep
            print(f"  Fetched {len(els)} elements from {ep}", flush=True)
            return els
        except Exception as exc:
            if depth < 2:
                print(f"  Bbox split ({job_label} d={depth}) after error: {exc}", flush=True)
                mid_lo = 0.5 * (min_lo + max_lo)
                left = fetch_slice_elements(f"{job_label}.W", (min_la, min_lo, max_la, mid_lo + 0.0005), depth + 1)
                right = fetch_slice_elements(f"{job_label}.E", (min_la, mid_lo - 0.0005, max_la, max_lo), depth + 1)
                return left + right
            print(f"  Bbox warning for {job_label} (continuing): {exc}", flush=True)
            return []

    for job_label, bbox_tuple in bbox_jobs:
        els = fetch_slice_elements(job_label, bbox_tuple)

        for el in els:
            etype = el.get("type")
            if etype == "node":
                nid = el["id"]
                lat = el.get("lat")
                lon = el.get("lon")
                if lat is None or lon is None:
                    continue
                tags = el.get("tags") or {}
                if (
                    any(k in tags for k in ("place", "amenity", "man_made", "industrial", "office", "craft", "aeroway", "tourism", "shop", "name", "barrier"))
                    or tags.get("highway") in ("crossing", "bus_stop", "turning_circle", "mini_roundabout", "traffic_signals")
                ):
                    ue, un = base.latlon_to_utm37s(lat, lon)
                    ch, off, inside = project_utm(ue, un)
                    if inside and abs(off) <= 1500.0:
                        cat = resolve_poi_cat(tags)
                        pname = tags.get("name") or cat.replace("_", " ").replace(":", " ").title()
                        elev = sample_dem_at_chain(ch, off)
                        poi_map[nid] = (nid, pname, cat, lat, lon, ue, un, ch, off, elev, sector_from_chainage(ch))
            elif etype == "way":
                wid = el["id"]
                geom = el.get("geometry") or []
                pts = []
                for g in geom:
                    lat = g.get("lat")
                    lon = g.get("lon")
                    if lat is None or lon is None:
                        continue
                    ue, un = base.latlon_to_utm37s(lat, lon)
                    ch, off, inside = project_utm(ue, un)
                    pts.append((lat, lon, ue, un, ch, off, inside))
                if len(pts) < 2:
                    continue
                tags = el.get("tags") or {}
                if "highway" in tags:
                    in_pts = [p for p in pts if p[6] and abs(p[5]) <= 1500.0]
                    if len(in_pts) < 2:
                        continue
                    htype = tags.get("highway") or "unclassified"
                    ref = tags.get("ref") or ""
                    rname = tags.get("name") or ref or f"Unnamed {htype.replace('_', ' ').title()} #{wid}"
                    surface = tags.get("surface") or (
                        "asphalt"
                        if htype in ("motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "tertiary")
                        else ("compacted / paved" if htype in ("residential", "service") else "unpaved / murram")
                    )
                    try:
                        lanes = max(1, int(tags.get("lanes", "2" if htype in ("trunk", "primary", "secondary") else "1")))
                    except ValueError:
                        lanes = 1
                    one_way = tags.get("oneway") == "yes"
                    is_bridge = tags.get("bridge") in ("yes", "viaduct", "boardwalk")
                    is_roundabout = tags.get("junction") in ("roundabout", "circular")
                    flags = (1 if one_way else 0) | (2 if is_bridge else 0) | (4 if is_roundabout else 0)
                    width_r = (
                        9.0
                        if htype in ("motorway", "trunk", "primary")
                        else (7.0 if htype in ("secondary", "tertiary", "trunk_link", "primary_link") else (5.5 if htype in ("residential", "unclassified") else 3.5))
                    )
                    length_m = sum(math.hypot(in_pts[k + 1][2] - in_pts[k][2], in_pts[k + 1][3] - in_pts[k][3]) for k in range(len(in_pts) - 1))
                    mid = in_pts[len(in_pts) // 2]
                    sec_i = sector_from_chainage(mid[4])
                    road_map[wid] = (wid, rname, ref, htype, surface, lanes, flags, width_r, length_m, sec_i, mid, in_pts)
                elif "building" in tags and len(pts) >= 3:
                    add_house(wid, pts, tags, is_compound_only=False)
                elif (tags.get("natural") in ("water", "wetland", "mud") or tags.get("landuse") in ("salt_pond", "reservoir", "basin")) and len(pts) >= 3:
                    if wid not in water_map and any(p[6] and abs(p[5]) <= 1500.0 for p in pts):
                        wtype = tags.get("water") or tags.get("landuse") or tags.get("natural") or "water"
                        wname = tags.get("name") or f"Water #{wid}"
                        mean_e = sum(sample_dem_at_chain(p[4], p[5]) for p in pts) / len(pts)
                        water_map[wid] = (wid, wname, wtype, mean_e, pts)
                elif is_landmark_area(tags) and len(pts) >= 3:
                    add_house(wid, pts, tags, is_compound_only=True)
            elif etype == "relation":
                rid = el["id"]
                tags = el.get("tags") or {}
                if tags.get("natural") in ("water", "wetland"):
                    for idx_m, m in enumerate(el.get("members") or []):
                        if m.get("type") == "way" and m.get("role") in ("outer", ""):
                            geom = m.get("geometry") or []
                            pts = []
                            for g in geom:
                                lat = g.get("lat")
                                lon = g.get("lon")
                                if lat is None or lon is None:
                                    continue
                                ue, un = base.latlon_to_utm37s(lat, lon)
                                ch, off, inside = project_utm(ue, un)
                                pts.append((lat, lon, ue, un, ch, off, inside))
                            if len(pts) >= 3 and any(p[6] and abs(p[5]) <= 1500.0 for p in pts):
                                wid_rel = rid + 8_000_000_000 + idx_m
                                wtype = tags.get("water") or tags.get("natural") or "water"
                                wname = tags.get("name") or f"Water #{rid}"
                                mean_e = sum(sample_dem_at_chain(p[4], p[5]) for p in pts) / len(pts)
                                water_map[wid_rel] = (wid_rel, wname, wtype, mean_e, pts)
                elif "building" in tags or is_landmark_area(tags):
                    for idx_m, m in enumerate(el.get("members") or []):
                        if m.get("type") == "way" and m.get("role") != "inner":
                            geom = m.get("geometry") or []
                            pts = []
                            for g in geom:
                                lat = g.get("lat")
                                lon = g.get("lon")
                                if lat is None or lon is None:
                                    continue
                                ue, un = base.latlon_to_utm37s(lat, lon)
                                ch, off, inside = project_utm(ue, un)
                                pts.append((lat, lon, ue, un, ch, off, inside))
                            if len(pts) >= 3:
                                add_house(rid + 9_000_000_000 + idx_m, pts, tags, is_compound_only=("building" not in tags))
                                break

    all_roads = sorted(road_map.values(), key=lambda r: r[10][4])
    all_houses = sorted(house_map.values(), key=lambda h: h[10][4])
    all_pois = sorted(poi_map.values(), key=lambda p: p[7])
    all_waters = list(water_map.values())

    sec_h_counts = {s: 0 for s in range(1, 11)}
    for h in all_houses:
        sec_h_counts[h[9]] += 1
    print(f"Lang'ata houses per sector S1..S10: {sec_h_counts}", flush=True)

    # Highland water datum: minimum reservoir/dam elevation (never clamp to Magadi 594..620m!)
    if all_waters:
        lake_level = min(w[3] for w in all_waters)
    else:
        lake_level = dem_min - 5.0

    iso_now = datetime.datetime.utcnow().strftime("%Y-%m-%dT%H:%M:%SZ")

    out = bytearray()
    out.extend(b"C58B")
    out.extend(struct.pack("<HH", 1, 1 if is_live_cl else 0))
    out.extend(struct.pack("<dd", LANGATA_UTM_REF_E, LANGATA_UTM_REF_N))
    base.pack_str(out, "Lang'ata Road (Nairobi • ±1.5 km Non-Box Corridor)")
    base.pack_str(out, iso_now)
    base.pack_str(out, last_ep)
    base.pack_str(out, "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/14/{x}/{y}.png")
    out.extend(struct.pack("<fffff", 9.5, lake_level, dem_min, dem_max, dem_mean))

    out.extend(struct.pack("<B", 10))
    for s_i in range(1, 11):
        out.extend(struct.pack("<B", s_i))

    out.extend(struct.pack("<I", len(centerline)))
    for lat, lon in centerline:
        out.extend(struct.pack("<dd", lat, lon))

    base.pack_str(out, "Terrarium ~9.5m/px Corridor DEM (41×200 Binary -> 1m C++ Bicubic)")
    out.extend(struct.pack("<IIffff", u_cols, v_rows, 9.5, dem_min, dem_max, dem_mean))
    out.extend(struct.pack(f"<{len(dem_vals)}f", *dem_vals))

    def pack_pt(ue: float, un: float, ch: float, off: float) -> None:
        out.extend(struct.pack("<ffff", ue - LANGATA_UTM_REF_E, un - LANGATA_UTM_REF_N, ch, off))

    out.extend(struct.pack("<I", len(all_roads)))
    for wid, rname, ref, htype, surface, lanes, flags, width_r, length_m, sec_i, mid, pts in all_roads:
        out.extend(struct.pack("<q", wid))
        base.pack_str(out, rname)
        base.pack_str(out, ref)
        base.pack_str(out, htype)
        base.pack_str(out, surface)
        out.extend(struct.pack("<BBBff", min(255, lanes), flags, sec_i, width_r, length_m))
        pack_pt(mid[2], mid[3], mid[4], mid[5])
        out.extend(struct.pack("<H", min(65535, len(pts))))
        for pt in pts[:65535]:
            pack_pt(pt[2], pt[3], pt[4], pt[5])

    out.extend(struct.pack("<I", len(all_houses)))
    for hid, hname, btype, amenity, levels, height_m, elev_m, area_m2, perim_m, sec_i, cent, pts in all_houses:
        out.extend(struct.pack("<q", hid))
        base.pack_str(out, hname)
        base.pack_str(out, btype)
        base.pack_str(out, amenity)
        out.extend(struct.pack("<BBfffff", min(255, levels), sec_i, height_m, elev_m, area_m2, perim_m, cent[5]))
        pack_pt(cent[2], cent[3], cent[4], cent[5])
        out.extend(struct.pack("<H", min(65535, len(pts))))
        for pt in pts[:65535]:
            pack_pt(pt[2], pt[3], pt[4], pt[5])

    out.extend(struct.pack("<I", len(all_waters)))
    for wid, wname, wtype, mean_e, pts in all_waters:
        out.extend(struct.pack("<q", wid))
        base.pack_str(out, wname)
        base.pack_str(out, wtype)
        out.extend(struct.pack("<fH", mean_e, min(65535, len(pts))))
        for pt in pts[:65535]:
            pack_pt(pt[2], pt[3], pt[4], pt[5])

    out.extend(struct.pack("<I", len(all_pois)))
    for nid, name, cat, _lat, _lon, ue, un, ch, off, elev, sec_i in all_pois:
        out.extend(struct.pack("<q", nid))
        base.pack_str(out, name)
        base.pack_str(out, cat)
        out.extend(struct.pack("<Bf", sec_i, elev))
        pack_pt(ue, un, ch, off)

    with open(LANGATA_BIN_PATH, "wb") as f:
        f.write(out)

    print(
        f"Wrote v1 {LANGATA_BIN_PATH} ({len(out):,} bytes): "
        f"roads={len(all_roads)}, houses={len(all_houses)}, water={len(all_waters)}, pois={len(all_pois)}",
        flush=True,
    )


if __name__ == "__main__":
    build_langata_road_bin()
    v2.upgrade_c58_to_v2(LANGATA_BIN_PATH)
    v3.upgrade_c58b_v3(LANGATA_BIN_PATH, n_boxes=6)
    print("\nLang'ata Road v3 binary GIS pack complete.", flush=True)
