#!/usr/bin/env python3
"""
Adaptive block-partitioned binary GIS + Zoom-14 Terrarium DEM builder for Mombasa County, Kenya.

Reads real Mombasa County OpenStreetMap geometry from /tmp/mombasa_osm.db (extracted from
Geofabrik kenya-latest.osm.pbf) + real Mombasa County boundary polygon (/tmp/mombasa_county_poly.json)
+ AWS Terrarium Zoom-14 (~9.5m/px) DEM tiles (cached to /tmp/apex3d_terrarium_cache).

Intelligently partitions Mombasa County along dense urban/port boundaries so EVERY output
block .bin file is strictly < 5.0 MB (target ceiling 4.65 MB / 4,875,000 bytes), named cleanly as:
  mombasa_block_a.bin ("Mombasa A"), mombasa_block_b.bin ("Mombasa B"), ...
plus /native-assets/assets/terrain_grid/mombasa_blocks_manifest.json.

Each block uses the MAGT v3 binary schema:
  - Terrarium Z14 DEM grid (120x200 scaled proportionally to block dimensions -> 1m C++ bicubic)
  - Roads with bridges, roundabouts, one-way, surface, lanes & refs
  - Buildings with full v2 architectural shapes/roofs/walls/windows, compound clustering,
    closed road-clearance-verified perimeter fences + gates, & commercial/industrial classification
  - Coastal/harbor water polygons + v3 OSM waterways (creeks, rivers, streams, canals, drains)
  - Verified commercial, port, ferry, transport & civic POIs
"""

from __future__ import annotations

import datetime
import glob
import json
import math
import os
import sqlite3
import struct
import sys
import time
import urllib.request
from typing import Dict, List, Optional, Tuple

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

import build_binary_gis_packs as base
import enrich_binary_gis_v2 as v2
import upgrade_binary_gis_v3_waterways as v3

ASSETS_DIR = base.ASSETS_DIR
MOMBASA_DB_PATH = "/tmp/mombasa_osm.db"
MOMBASA_POLY_PATH = "/tmp/mombasa_county_poly.json"
MANIFEST_PATH = os.path.join(ASSETS_DIR, "mombasa_blocks_manifest.json")
TERRARIUM_DISK_CACHE = "/tmp/apex3d_terrarium_cache"
os.makedirs(TERRARIUM_DISK_CACHE, exist_ok=True)

# Strict per-block binary cap well below 5 MB (5,242,880 bytes) -> few blocks (max 5)
MAX_BLOCK_BYTES = 4_850_000
TARGET_SPLIT_BYTES = 4_250_000
MIN_SPLIT_SPAN_M = 1200.0

# Mombasa County extent (Relation 3495554)
COUNTY_MIN_LAT = -4.156
COUNTY_MAX_LAT = -3.922
COUNTY_MIN_LON = 39.562
COUNTY_MAX_LON = 39.766


def cached_fetch_terrarium_tile(z: int, tx: int, ty: int) -> Tuple[int, int, int, bytes]:
    key = (z, tx, ty)
    if key in base._TILE_CACHE:
        return base._TILE_CACHE[key]
    cache_png = os.path.join(TERRARIUM_DISK_CACHE, f"{z}_{tx}_{ty}.png")
    if os.path.exists(cache_png) and os.path.getsize(cache_png) > 100:
        with open(cache_png, "rb") as f:
            decoded = base.decode_png_rgb(f.read())
            base._TILE_CACHE[key] = decoded
            return decoded

    url = base.TERRARIUM_URL_FMT.format(z=z, x=tx, y=ty)
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": base.USER_AGENT})
            with urllib.request.urlopen(req, timeout=25) as resp:
                raw_png = resp.read()
            with open(cache_png, "wb") as f:
                f.write(raw_png)
            decoded = base.decode_png_rgb(raw_png)
            base._TILE_CACHE[key] = decoded
            return decoded
        except Exception as e:
            if attempt == 3:
                raise RuntimeError(f"Terrarium tile {z}/{tx}/{ty} failed: {e}") from e
            time.sleep(0.7 * (attempt + 1))
    raise RuntimeError("Unreachable")


def sample_terrarium_fast(z: int, lat: float, lon: float) -> float:
    n = 1 << z
    world_tx = ((lon + 180.0) / 360.0) * n
    rad = math.radians(lat)
    world_ty = ((1.0 - math.log(math.tan(rad) + 1.0 / math.cos(rad)) / math.pi) / 2.0) * n
    tx = int(math.floor(world_tx))
    ty = int(math.floor(world_ty))
    w, h, bpp, raw = cached_fetch_terrarium_tile(z, tx, ty)
    px = max(0, min(w - 1, int((world_tx - tx) * w)))
    py = max(0, min(h - 1, int((world_ty - ty) * h)))
    off = (py * w + px) * bpp
    r = raw[off]
    g = raw[off + 1] if bpp >= 2 else r
    b = raw[off + 2] if bpp >= 3 else 0
    elev = (r * 256.0) + g + (b / 256.0) - 32768.0
    # Clamp slight marine bathy outliers to valid coastal range
    return max(-12.0, min(260.0, elev))


def point_in_ring(lat: float, lon: float, ring: List[List[float]]) -> bool:
    inside = False
    n = len(ring)
    j = n - 1
    for i in range(n):
        xi, yi = ring[i][0], ring[i][1]  # lon, lat
        xj, yj = ring[j][0], ring[j][1]
        if ((yi > lat) != (yj > lat)) and (lon < (xj - xi) * (lat - yi) / ((yj - yi) if abs(yj - yi) > 1e-12 else 1e-12) + xi):
            inside = not inside
        j = i
    return inside


def load_county_polygons() -> List[List[List[float]]]:
    if os.path.exists(MOMBASA_POLY_PATH):
        gj = json.load(open(MOMBASA_POLY_PATH, "r", encoding="utf-8"))
        if gj["type"] == "Polygon":
            return [gj["coordinates"][0]]
        if gj["type"] == "MultiPolygon":
            return [p[0] for p in gj["coordinates"]]
    return [[[COUNTY_MIN_LON, COUNTY_MIN_LAT], [COUNTY_MAX_LON, COUNTY_MIN_LAT], [COUNTY_MAX_LON, COUNTY_MAX_LAT], [COUNTY_MIN_LON, COUNTY_MAX_LAT]]]


class MombasaOsmStore:
    def __init__(self, db_path: str):
        t0 = time.time()
        conn = sqlite3.connect(db_path)
        self.nodes: Dict[int, Tuple[float, float]] = {}
        self.tagged_nodes: List[Tuple[int, float, float, dict]] = []
        for nid, lat, lon, tjson in conn.execute("SELECT id, lat, lon, tags FROM nodes"):
            self.nodes[nid] = (lat, lon)
            if tjson:
                self.tagged_nodes.append((nid, lat, lon, json.loads(tjson)))

        self.roads: List[Tuple[int, dict, List[Tuple[float, float]], Tuple[float, float, float, float]]] = []
        self.buildings: List[Tuple[int, dict, List[Tuple[float, float]], Tuple[float, float, float, float], float, float]] = []
        self.waters: List[Tuple[int, dict, List[Tuple[float, float]], Tuple[float, float, float, float]]] = []
        self.waterways: List[Tuple[int, dict, List[Tuple[float, float]], Tuple[float, float, float, float]]] = []
        self.way_coords: Dict[int, List[Tuple[float, float]]] = {}

        LANDMARK_LANDUSES = {
            "industrial", "commercial", "education", "institutional",
            "retail", "quarry", "military", "religious", "port",
        }

        def is_landmark_area(tags: dict) -> bool:
            if any(k in tags for k in ("amenity", "industrial", "man_made", "office", "craft", "aeroway", "harbour")):
                return True
            if tags.get("tourism") or tags.get("shop"):
                return True
            lu = tags.get("landuse") or ""
            if lu in LANDMARK_LANDUSES and ("name" in tags or "operator" in tags):
                return True
            return False

        for wid, tjson, rjson in conn.execute("SELECT id, tags, refs FROM ways"):
            tags = json.loads(tjson)
            refs = json.loads(rjson)
            pts = [self.nodes[r] for r in refs if r in self.nodes]
            if len(pts) < 2:
                continue
            self.way_coords[wid] = pts
            lats = [p[0] for p in pts]
            lons = [p[1] for p in pts]
            bbox = (min(lats), max(lats), min(lons), max(lons))

            if "waterway" in tags:
                wt = str(tags.get("waterway") or "stream").lower()
                if wt not in ("dam", "weir", "lock_gate"):
                    self.waterways.append((wid, tags, pts, bbox))
            if "highway" in tags:
                self.roads.append((wid, tags, pts, bbox))
            elif "building" in tags and len(pts) >= 3:
                clat = sum(lats) / len(lats)
                clon = sum(lons) / len(lons)
                self.buildings.append((wid, tags, pts, bbox, clat, clon))
            elif (tags.get("natural") in ("water", "wetland", "bay") or tags.get("landuse") in ("salt_pond", "reservoir", "basin")) and len(pts) >= 3:
                self.waters.append((wid, tags, pts, bbox))
            elif is_landmark_area(tags) and len(pts) >= 3:
                clat = sum(lats) / len(lats)
                clon = sum(lons) / len(lons)
                tags_copy = dict(tags)
                tags_copy["_is_compound_only"] = "1"
                self.buildings.append((wid, tags_copy, pts, bbox, clat, clon))

        for rid, tjson, mjson in conn.execute("SELECT id, tags, members FROM relations"):
            tags = json.loads(tjson)
            members = json.loads(mjson)
            is_bldg = "building" in tags or is_landmark_area(tags)
            is_water = tags.get("natural") in ("water", "wetland", "bay") or tags.get("landuse") in ("salt_pond", "reservoir", "basin")
            if is_bldg:
                outer_pts = None
                for mt, mid, role in members:
                    if mt == 1 and role != "inner" and mid in self.way_coords and len(self.way_coords[mid]) >= 3:
                        outer_pts = self.way_coords[mid]
                        break
                if outer_pts:
                    lats = [p[0] for p in outer_pts]
                    lons = [p[1] for p in outer_pts]
                    bbox = (min(lats), max(lats), min(lons), max(lons))
                    clat = sum(lats) / len(lats)
                    clon = sum(lons) / len(lons)
                    tags_copy = dict(tags)
                    if "building" not in tags_copy:
                        tags_copy["_is_compound_only"] = "1"
                    self.buildings.append((rid + 9_000_000_000, tags_copy, outer_pts, bbox, clat, clon))
            elif is_water:
                for idx_m, (mt, mid, role) in enumerate(members):
                    if mt == 1 and role != "inner" and mid in self.way_coords and len(self.way_coords[mid]) >= 3:
                        pts = self.way_coords[mid]
                        lats = [p[0] for p in pts]
                        lons = [p[1] for p in pts]
                        bbox = (min(lats), max(lats), min(lons), max(lons))
                        self.waters.append((rid * 1000 + idx_m, tags, pts, bbox))

        conn.close()
        print(
            f"Loaded Mombasa OSM Store in {time.time()-t0:.2f}s: "
            f"roads={len(self.roads):,}, buildings={len(self.buildings):,}, "
            f"waters={len(self.waters):,}, waterways={len(self.waterways):,}, tagged_nodes={len(self.tagged_nodes):,}",
            flush=True,
        )


def clip_polyline_to_box(pts: List[Tuple[float, float]], w_m: float, h_m: float) -> List[List[Tuple[float, float]]]:
    def clip_seg(x0: float, y0: float, x1: float, y1: float):
        dx = x1 - x0
        dy = y1 - y0
        t0, t1 = 0.0, 1.0
        for p, q in ((-dx, x0), (dx, w_m - x0), (-dy, y0), (dy, h_m - y0)):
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

    runs: List[List[Tuple[float, float]]] = []
    cur: List[Tuple[float, float]] = []
    for i in range(len(pts) - 1):
        res = clip_seg(pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1])
        if res is None:
            if len(cur) >= 2:
                runs.append(cur)
            cur = []
        else:
            ca, cb = res
            if not cur or math.hypot(cur[-1][0] - ca[0], cur[-1][1] - ca[1]) > 0.25:
                if len(cur) >= 2:
                    runs.append(cur)
                cur = [ca, cb]
            else:
                cur.append(cb)
    if len(cur) >= 2:
        runs.append(cur)
    return runs


def count_in_bbox(store: MombasaOsmStore, min_lat: float, max_lat: float, min_lon: float, max_lon: float) -> Tuple[int, int]:
    b_cnt = 0
    for _id, _t, _pts, _bb, clat, clon in store.buildings:
        if min_lat <= clat <= max_lat and min_lon <= clon <= max_lon:
            b_cnt += 1
    r_cnt = 0
    for _id, _t, _pts, (bmnla, bmxla, bmnlo, bmxlo) in store.roads:
        if not (bmxla < min_lat or bmnla > max_lat or bmxlo < min_lon or bmnlo > max_lon):
            r_cnt += 1
    return b_cnt, r_cnt


def detect_area_name(store: MombasaOsmStore, min_lat: float, max_lat: float, min_lon: float, max_lon: float, fallback_idx: int) -> str:
    place_hits = []
    road_names: Dict[str, int] = {}
    clat = (min_lat + max_lat) * 0.5
    clon = (min_lon + max_lon) * 0.5

    PLACE_PRIORITY = {"city": 0, "town": 1, "suburb": 2, "quarter": 3, "neighbourhood": 4, "village": 5, "locality": 6}
    for _nid, la, lo, tags in store.tagged_nodes:
        if min_lat <= la <= max_lat and min_lon <= lo <= max_lon:
            pl = tags.get("place") or ""
            nm = (tags.get("name") or "").strip()
            if pl and nm and nm.lower() != "mombasa":
                prio = PLACE_PRIORITY.get(pl, 8)
                dist = math.hypot(la - clat, lo - clon)
                place_hits.append((prio, dist, nm))

    if place_hits:
        place_hits.sort(key=lambda x: (x[0], x[1]))
        chosen = []
        seen = set()
        for _, _, nm in place_hits:
            if nm.lower() not in seen:
                chosen.append(nm)
                seen.add(nm.lower())
            if len(chosen) == 2:
                break
        return " / ".join(chosen)

    for _wid, tags, _pts, (bmnla, bmxla, bmnlo, bmxlo) in store.roads:
        if not (bmxla < min_lat or bmnla > max_lat or bmxlo < min_lon or bmnlo > max_lon):
            nm = (tags.get("name") or "").strip()
            if nm and "#" not in nm:
                road_names[nm] = road_names.get(nm, 0) + 1
    if road_names:
        top_road = max(road_names.items(), key=lambda kv: kv[1])[0]
        return f"Corridor: {top_road}"

    # Fallback by Mombasa County geography
    if clat < -4.075:
        return "Likoni Coast"
    if clon < 39.635 and clat >= -4.05:
        return "Changamwe / Jomvu"
    if clat >= -4.075 and clat <= -4.035 and 39.64 <= clon <= 39.685:
        return "Mvita / Mombasa Island"
    if clon > 39.685 and clat < -3.99:
        return "Nyali / Kisauni"
    return f"Sector {fallback_idx + 1}"


def resolve_mombasa_poi_cat(tags: dict) -> str:
    name_l = (tags.get("name") or "").lower()
    mm = tags.get("man_made") or ""
    ind = tags.get("industrial") or ""
    lu = tags.get("landuse") or ""
    if mm in ("works", "factory", "plant") or "factory" in name_l or "mill" in name_l or (ind and lu == "industrial"):
        return "factory"
    if ind or lu in ("industrial", "port"):
        return f"industrial:{ind}" if ind else (lu or "industrial")
    return (
        tags.get("barrier")
        or tags.get("highway")
        or tags.get("place")
        or tags.get("amenity")
        or tags.get("shop")
        or tags.get("office")
        or tags.get("craft")
        or mm
        or tags.get("aeroway")
        or tags.get("tourism")
        or tags.get("harbour")
        or lu
        or "landmark"
    )


def resolve_mombasa_landmark_props(tags: dict) -> Tuple[str, str]:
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
    elif ind or lu in ("industrial", "port"):
        b_type = "industrial"
    elif am:
        b_type = am
    elif shop in ("supermarket", "mall", "department_store", "wholesale"):
        b_type = shop
    elif shop:
        b_type = "retail"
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
    elif lu:
        b_type = lu
    else:
        b_type = raw_bldg or "yes"

    base_am = am or shop or (f"industrial:{ind}" if ind else "") or mm or lu or off or craft or tour or aero
    extra_bits = []
    if base_am and b_type == "factory" and "factory" not in base_am:
        extra_bits.append("factory")
    for tk in ("product", "healthcare", "cargo"):
        tv = (tags.get(tk) or "").strip()
        if tv and tv not in base_am:
            extra_bits.append(tv)
    amenity_val = " • ".join([p for p in ([base_am] + extra_bits) if p])
    return b_type, amenity_val


def build_block_binary(
    store: MombasaOsmStore,
    out_path: str,
    block_label: str,
    area_name: str,
    min_lat: float,
    max_lat: float,
    min_lon: float,
    max_lon: float,
) -> dict:
    center_lat = (min_lat + max_lat) * 0.5
    center_lon = (min_lon + max_lon) * 0.5
    m_per_lat = 110574.0
    m_per_lon = 111320.0 * math.cos(math.radians(center_lat))
    block_width_m = (max_lon - min_lon) * m_per_lon
    block_height_m = (max_lat - min_lat) * m_per_lat
    origin_utm_e, origin_utm_n = base.latlon_to_utm37s(min_lat, min_lon)

    def to_xy(lat: float, lon: float) -> Tuple[float, float]:
        return (lon - min_lon) * m_per_lon, (lat - min_lat) * m_per_lat

    # Terrarium Zoom-14 (~9.5m/px) DEM grid proportional to block size (up to 160x180)
    dem_cols = max(80, min(160, int(round(block_width_m / 80.0))))
    dem_rows = max(80, min(180, int(round(block_height_m / 80.0))))
    dem_vals: List[float] = []
    for r in range(dem_rows):
        lat = min_lat + (r / (dem_rows - 1)) * (max_lat - min_lat)
        for c in range(dem_cols):
            lon = min_lon + (c / (dem_cols - 1)) * (max_lon - min_lon)
            dem_vals.append(sample_terrarium_fast(14, lat, lon))

    dem_min = min(dem_vals)
    dem_max = max(dem_vals)
    dem_mean = sum(dem_vals) / len(dem_vals)
    sea_level = 0.2

    def sample_dem_xy(x_m: float, y_m: float) -> float:
        fx = max(0.0, min(1.0, x_m / block_width_m)) * (dem_cols - 1)
        fy = max(0.0, min(1.0, y_m / block_height_m)) * (dem_rows - 1)
        c0 = int(math.floor(fx))
        r0 = int(math.floor(fy))
        c1 = min(dem_cols - 1, c0 + 1)
        r1 = min(dem_rows - 1, r0 + 1)
        tx = fx - c0
        ty = fy - r0
        v00 = dem_vals[r0 * dem_cols + c0]
        v10 = dem_vals[r0 * dem_cols + c1]
        v01 = dem_vals[r1 * dem_cols + c0]
        v11 = dem_vals[r1 * dem_cols + c1]
        return (v00 * (1 - tx) + v10 * tx) * (1 - ty) + (v01 * (1 - tx) + v11 * tx) * ty

    # POIs inside block
    pois = []
    poi_ids = set()
    POI_KEYS = ("place", "amenity", "man_made", "industrial", "office", "craft", "aeroway", "tourism", "shop", "harbour", "barrier")
    for nid, la, lo, tags in store.tagged_nodes:
        if not (min_lat <= la <= max_lat and min_lon <= lo <= max_lon):
            continue
        if any(k in tags for k in POI_KEYS) or tags.get("highway") in ("crossing", "bus_stop", "turning_circle", "mini_roundabout", "traffic_signals"):
            x_m, y_m = to_xy(la, lo)
            cat = resolve_mombasa_poi_cat(tags)
            name = tags.get("name") or cat.replace("_", " ").replace(":", " ").title()
            elev = sample_dem_xy(x_m, y_m)
            pois.append((nid, name, cat, x_m, y_m, elev))
            poi_ids.add(nid)

    # Roads clipped to block
    roads = []
    for wid, tags, latlons, (bmnla, bmxla, bmnlo, bmxlo) in store.roads:
        if bmxla < min_lat or bmnla > max_lat or bmxlo < min_lon or bmnlo > max_lon:
            continue
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        runs = clip_polyline_to_box(pts_xy, block_width_m, block_height_m)
        if not runs:
            continue
        htype = tags.get("highway") or "unclassified"
        ref = tags.get("ref") or ""
        rname = tags.get("name") or ref or f"Mombasa {htype.replace('_', ' ').title()} #{wid}"
        surface = tags.get("surface") or (
            "asphalt" if htype in ("motorway", "trunk", "primary", "secondary", "tertiary")
            else ("compacted / paved" if htype in ("residential", "service") else "unpaved / coral")
        )
        try:
            lanes = max(1, int(tags.get("lanes", "2" if htype in ("trunk", "primary", "secondary") else "1")))
        except ValueError:
            lanes = 1
        one_way = tags.get("oneway") == "yes"
        is_bridge = tags.get("bridge") in ("yes", "viaduct", "boardwalk")
        is_roundabout = tags.get("junction") in ("roundabout", "circular")
        width_r = (
            9.0 if htype in ("motorway", "trunk", "primary")
            else (7.0 if htype in ("secondary", "tertiary") else (5.5 if htype in ("residential", "unclassified") else 3.5))
        )
        flags = (1 if one_way else 0) | (2 if is_bridge else 0) | (4 if is_roundabout else 0)
        for r_i, run in enumerate(runs):
            length_m = sum(math.hypot(run[k + 1][0] - run[k][0], run[k + 1][1] - run[k][1]) for k in range(len(run) - 1))
            if length_m < 1.5:
                continue
            sub_id = wid if len(runs) == 1 else (wid * 100 + r_i)
            roads.append((sub_id, rname, ref, htype, surface, lanes, flags, width_r, length_m, run))

    # Neighboring cross-seam road segments (within ~165m outside block box) used strictly for fence clearance
    seam_margin_deg = 0.0015
    extra_road_segs: List[Tuple[float, float, float, float, float]] = []
    for _wid, tags, latlons, (bmnla, bmxla, bmnlo, bmxlo) in store.roads:
        if (bmxla < min_lat - seam_margin_deg or bmnla > max_lat + seam_margin_deg or
                bmxlo < min_lon - seam_margin_deg or bmnlo > max_lon + seam_margin_deg):
            continue
        htype = tags.get("highway") or "unclassified"
        width_r = (
            9.0 if htype in ("motorway", "trunk", "primary")
            else (7.0 if htype in ("secondary", "tertiary") else (5.5 if htype in ("residential", "unclassified") else 3.5))
        )
        hw = max(width_r * 0.5, 2.0)
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        for k in range(len(pts_xy) - 1):
            ax, ay = pts_xy[k]
            bx, by = pts_xy[k + 1]
            if (max(ax, bx) < -180.0 or min(ax, bx) > block_width_m + 180.0 or
                    max(ay, by) < -180.0 or min(ay, by) > block_height_m + 180.0):
                continue
            extra_road_segs.append((ax, ay, bx, by, hw))

    # Buildings whose centroid lies inside block
    buildings = []
    seen_bids = set()
    for bid, tags, latlons, _bb, clat, clon in store.buildings:
        if not (min_lat <= clat <= max_lat and min_lon <= clon <= max_lon):
            continue
        if bid in seen_bids:
            continue
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        poly = pts_xy[:-1] if (len(pts_xy) > 3 and math.hypot(pts_xy[0][0] - pts_xy[-1][0], pts_xy[0][1] - pts_xy[-1][1]) < 0.05) else pts_xy
        if len(poly) < 3:
            continue
        area_sum = 0.0
        cx_acc = cy_acc = perim = 0.0
        for k in range(len(poly)):
            x0, y0 = poly[k]
            x1, y1 = poly[(k + 1) % len(poly)]
            cross = x0 * y1 - x1 * y0
            area_sum += cross
            cx_acc += (x0 + x1) * cross
            cy_acc += (y0 + y1) * cross
            perim += math.hypot(x1 - x0, y1 - y0)
        area_m2 = max(4.0, abs(area_sum * 0.5))
        is_compound_only = tags.get("_is_compound_only") == "1"
        if is_compound_only and area_m2 > 3_500_000.0:
            continue
        seen_bids.add(bid)
        if abs(area_sum) > 1e-3:
            mx = cx_acc / (3.0 * area_sum)
            my = cy_acc / (3.0 * area_sum)
        else:
            mx = sum(p[0] for p in poly) / len(poly)
            my = sum(p[1] for p in poly) / len(poly)

        b_type, amenity = resolve_mombasa_landmark_props(tags)
        b_name = tags.get("name") or (
            amenity.split(" • ")[0].replace("_", " ").replace(":", " ").title()
            if amenity
            else (f"{b_type.replace('_', ' ').title()} #{bid}" if b_type != "yes" else f"Building #{bid}")
        )
        try:
            levels = max(1, int(tags.get("building:levels", "1")))
        except ValueError:
            levels = 1
        try:
            h_raw = tags.get("height", "").replace("m", "").strip()
            bldg_height_m = float(h_raw) if h_raw else (levels * 3.4 if not is_compound_only else 6.0)
        except ValueError:
            bldg_height_m = levels * 3.4

        elev_m = sample_dem_xy(mx, my)
        buildings.append((bid, b_name, b_type, amenity, levels, bldg_height_m, elev_m, area_m2, perim, (mx, my), poly))

        if (is_compound_only or any(k in tags for k in ("amenity", "shop", "industrial", "man_made", "harbour"))) and tags.get("name"):
            synth_id = 100_000_000_000 + abs(bid)
            if synth_id not in poi_ids:
                cat = resolve_mombasa_poi_cat(tags)
                pois.append((synth_id, b_name, cat, mx, my, elev_m))
                poi_ids.add(synth_id)

    # Water polygons intersecting block (preserve true coords in block frame for clean cross-block merge)
    waters = []
    for wid, tags, latlons, (bmnla, bmxla, bmnlo, bmxlo) in store.waters:
        if bmxla < min_lat or bmnla > max_lat or bmxlo < min_lon or bmnlo > max_lon:
            continue
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        if len(pts_xy) < 3:
            continue
        wtype = tags.get("water") or tags.get("landuse") or tags.get("natural") or "water"
        wname = tags.get("name") or f"Mombasa Creek / Basin #{wid}"
        mean_e = sum(sample_dem_xy(p[0], p[1]) for p in pts_xy) / len(pts_xy)
        waters.append((wid, wname, wtype, mean_e, pts_xy))

    # Waterways clipped inside block
    waterways = []
    for wid, tags, latlons, (bmnla, bmxla, bmnlo, bmxlo) in store.waterways:
        if bmxla < min_lat or bmnla > max_lat or bmxlo < min_lon or bmnlo > max_lon:
            continue
        pts_xy = [to_xy(la, lo) for la, lo in latlons]
        runs = clip_polyline_to_box(pts_xy, block_width_m, block_height_m)
        wtype = str(tags.get("waterway") or "stream").lower()
        wflags = v3.waterway_flags(tags, wtype)
        wwidth = v3.parse_width_m(tags, wtype)
        for r_i, run in enumerate(runs):
            length_m = sum(math.hypot(run[k + 1][0] - run[k][0], run[k + 1][1] - run[k][1]) for k in range(len(run) - 1))
            if length_m < 2.0:
                continue
            sub_id = wid if len(runs) == 1 else (wid * 100 + r_i)
            wname = tags.get("name") or f"Mombasa {wtype.replace('_', ' ').title()} #{wid}"
            waterways.append((sub_id, wname, wtype, wflags, wwidth, length_m, run))

    roads.sort(key=lambda r: r[8], reverse=True)
    buildings.sort(key=lambda b: b[7], reverse=True)

    iso_now = datetime.datetime.utcnow().strftime("%Y-%m-%dT%H:%M:%SZ")
    place_title = f"{block_label} — {area_name}, Mombasa County"

    out = bytearray()
    out.extend(b"MAGT")
    out.extend(struct.pack("<HH", 1, 0))
    out.extend(
        struct.pack(
            "<dddddddddd",
            center_lat, center_lon, block_width_m, block_height_m,
            min_lat, max_lat, min_lon, max_lon,
            origin_utm_e, origin_utm_n,
        )
    )
    v3.pack_str(out, place_title)
    v3.pack_str(out, iso_now)
    v3.pack_str(out, "Geofabrik Kenya OSM Extract (Mombasa County)")
    v3.pack_str(out, base.TERRARIUM_URL_FMT)
    out.extend(struct.pack("<fffff", 9.5, sea_level, dem_min, dem_max, dem_mean))

    v3.pack_str(out, f"Terrarium ~9.5m/px DEM ({dem_cols}x{dem_rows} -> 1m C++ Bicubic)")
    out.extend(struct.pack("<IIffff", dem_cols, dem_rows, 9.5, dem_min, dem_max, dem_mean))
    out.extend(struct.pack(f"<{len(dem_vals)}f", *dem_vals))

    out.extend(struct.pack("<I", len(roads)))
    for wid, rname, ref, htype, surface, lanes, flags, width_r, length_m, pts in roads:
        out.extend(struct.pack("<q", wid))
        v3.pack_str(out, rname); v3.pack_str(out, ref); v3.pack_str(out, htype); v3.pack_str(out, surface)
        out.extend(struct.pack("<BBffI", min(255, lanes), flags, width_r, length_m, len(pts)))
        for x_m, y_m in pts:
            out.extend(struct.pack("<ff", x_m, y_m))

    out.extend(struct.pack("<I", len(buildings)))
    for bid, bname, btype, amenity, levels, bldg_height_m, elev_m, area_m2, perim_m, cent, pts in buildings:
        out.extend(struct.pack("<q", bid))
        v3.pack_str(out, bname); v3.pack_str(out, btype); v3.pack_str(out, amenity)
        out.extend(struct.pack("<BffffffI", min(255, levels), bldg_height_m, elev_m, area_m2, perim_m, cent[0], cent[1], len(pts)))
        for x_m, y_m in pts:
            out.extend(struct.pack("<ff", x_m, y_m))

    out.extend(struct.pack("<I", len(waters)))
    for wid, wname, wtype, mean_e, pts in waters:
        out.extend(struct.pack("<q", wid))
        v3.pack_str(out, wname); v3.pack_str(out, wtype)
        out.extend(struct.pack("<fI", mean_e, len(pts)))
        for x_m, y_m in pts:
            out.extend(struct.pack("<ff", x_m, y_m))

    out.extend(struct.pack("<I", len(pois)))
    for nid, pname, cat, x_m, y_m, elev in pois:
        out.extend(struct.pack("<q", nid))
        v3.pack_str(out, pname); v3.pack_str(out, cat)
        out.extend(struct.pack("<fff", x_m, y_m, elev))

    with open(out_path, "wb") as f:
        f.write(out)

    # Enrich v1 -> v2 (compounds, shapes, roofs, closed road-free perimeter fences + gates)
    v2.upgrade_magt_to_v2(out_path, extra_road_segs=extra_road_segs)

    # Append v3 waterways table directly
    raw_v2 = bytearray(open(out_path, "rb").read())
    struct.pack_into("<H", raw_v2, 4, 3)  # version = 3
    raw_v2.extend(struct.pack("<I", len(waterways)))
    for wid, wname, wtype, wflags, wwidth, length_m, pts in waterways:
        raw_v2.extend(struct.pack("<q", wid))
        v3.pack_str(raw_v2, wname)
        v3.pack_str(raw_v2, wtype)
        raw_v2.extend(struct.pack("<BffI", wflags, wwidth, length_m, len(pts)))
        for x_m, y_m in pts:
            raw_v2.extend(struct.pack("<ff", x_m, y_m))

    with open(out_path, "wb") as f:
        f.write(raw_v2)

    file_size = len(raw_v2)
    return {
        "file_size_bytes": file_size,
        "file_size_mb": round(file_size / (1024.0 * 1024.0), 3),
        "center_lat": center_lat,
        "center_lon": center_lon,
        "min_lat": min_lat,
        "max_lat": max_lat,
        "min_lon": min_lon,
        "max_lon": max_lon,
        "width_m": round(block_width_m, 1),
        "height_m": round(block_height_m, 1),
        "road_count": len(roads),
        "building_count": len(buildings),
        "water_count": len(waters),
        "waterway_count": len(waterways),
        "poi_count": len(pois),
        "elev_min_m": round(dem_min, 2),
        "elev_max_m": round(dem_max, 2),
        "elev_mean_m": round(dem_mean, 2),
        "sea_level_m": sea_level,
    }


def block_code(idx: int) -> str:
    # A, B, C, ..., Z, AA, AB...
    if idx < 26:
        return chr(ord("A") + idx)
    return chr(ord("A") + (idx // 26) - 1) + chr(ord("A") + (idx % 26))


def main() -> None:
    if not os.path.exists(MOMBASA_DB_PATH):
        raise SystemExit(f"Missing {MOMBASA_DB_PATH}; run extract_mombasa_osm_from_pbf.py first")

    for old in glob.glob(os.path.join(ASSETS_DIR, "mombasa_block_*.bin")):
        os.remove(old)

    county_polys = load_county_polygons()
    store = MombasaOsmStore(MOMBASA_DB_PATH)

    def in_mombasa_county(lat: float, lon: float) -> bool:
        return any(point_in_ring(lat, lon, ring) for ring in county_polys)

    # Partition ENTIRE Mombasa County rectangle using feature-mass median BSP -> few balanced blocks (<= 5, each < 5 MB)
    m_per_lat = 110574.0
    m_per_lon = 111320.0 * math.cos(math.radians(-4.04))

    def median_split_coord(la0: float, la1: float, lo0: float, lo1: float, split_lon: bool) -> float:
        vals = []
        for _id, _t, _pts, _bb, clat, clon in store.buildings:
            if la0 <= clat <= la1 and lo0 <= clon <= lo1:
                vals.append(clon if split_lon else clat)
        for _id, _t, _pts, (bmnla, bmxla, bmnlo, bmxlo) in store.roads:
            clat = (bmnla + bmxla) * 0.5
            clon = (bmnlo + bmxlo) * 0.5
            if la0 <= clat <= la1 and lo0 <= clon <= lo1:
                vals.append(clon if split_lon else clat)
        if len(vals) < 10:
            return (lo0 + lo1) * 0.5 if split_lon else (la0 + la1) * 0.5
        vals.sort()
        med = vals[len(vals) // 2]
        if split_lon:
            lo_min = lo0 + (lo1 - lo0) * 0.18
            lo_max = lo1 - (lo1 - lo0) * 0.18
            return max(lo_min, min(lo_max, med))
        else:
            la_min = la0 + (la1 - la0) * 0.18
            la_max = la1 - (la1 - la0) * 0.18
            return max(la_min, min(la_max, med))

    # Start with balanced 2x2 weighted split (~3.5 - 4.4 MB per quarter = 4 blocks total!)
    mid_la0 = median_split_coord(COUNTY_MIN_LAT, COUNTY_MAX_LAT, COUNTY_MIN_LON, COUNTY_MAX_LON, split_lon=False)
    south_mid_lo = median_split_coord(COUNTY_MIN_LAT, mid_la0, COUNTY_MIN_LON, COUNTY_MAX_LON, split_lon=True)
    north_mid_lo = median_split_coord(mid_la0, COUNTY_MAX_LAT, COUNTY_MIN_LON, COUNTY_MAX_LON, split_lon=True)

    pending: List[Tuple[float, float, float, float]] = [
        (COUNTY_MIN_LAT, mid_la0, COUNTY_MIN_LON, south_mid_lo),
        (COUNTY_MIN_LAT, mid_la0, south_mid_lo, COUNTY_MAX_LON),
        (mid_la0, COUNTY_MAX_LAT, COUNTY_MIN_LON, north_mid_lo),
        (mid_la0, COUNTY_MAX_LAT, north_mid_lo, COUNTY_MAX_LON),
    ]

    print(f"Building balanced Mombasa County blocks (initial={len(pending)}, max <= {MAX_BLOCK_BYTES:,} bytes each)...", flush=True)

    final_entries = []
    block_idx = 0
    while pending:
        la0, la1, lo0, lo1 = pending.pop(0)
        code = block_code(block_idx)
        label = f"Mombasa {code}"
        area_name = detect_area_name(store, la0, la1, lo0, lo1, block_idx)
        fname = f"mombasa_block_{code.lower()}.bin"
        fpath = os.path.join(ASSETS_DIR, fname)

        info = build_block_binary(store, fpath, label, area_name, la0, la1, lo0, lo1)
        if info["file_size_bytes"] > MAX_BLOCK_BYTES:
            os.remove(fpath)
            w_m = (lo1 - lo0) * m_per_lon
            h_m = (la1 - la0) * m_per_lat
            print(
                f"  ! Block {code} ({info['file_size_mb']} MB) exceeded budget; splitting at median...",
                flush=True,
            )
            split_lon = (w_m >= h_m)
            mid = median_split_coord(la0, la1, lo0, lo1, split_lon=split_lon)
            if split_lon:
                pending.insert(0, (la0, la1, mid, lo1))
                pending.insert(0, (la0, la1, lo0, mid))
            else:
                pending.insert(0, (mid, la1, lo0, lo1))
                pending.insert(0, (la0, mid, lo0, lo1))
            continue

        assert info["file_size_bytes"] <= 5_242_880, f"Exceeded 5 MB cap: {info['file_size_bytes']}"
        block_idx += 1
        entry = {
            "id": f"mombasa_block_{code.lower()}",
            "code": code,
            "label": label,
            "area_name": area_name,
            "asset_path": f"terrain_grid/{fname}",
            "file_name": fname,
            **info,
        }
        final_entries.append(entry)
        print(
            f"  [OK] {label} ({area_name}) -> {fname}: {info['file_size_mb']} MB "
            f"(B:{info['building_count']:,}, R:{info['road_count']:,}, WW:{info['waterway_count']}, POIs:{info['poi_count']})",
            flush=True,
        )

    assert len(final_entries) <= 5, f"Expected <= 5 Mombasa blocks, got {len(final_entries)}"

    manifest = {
        "county": "Mombasa County, Kenya",
        "county_min_lat": COUNTY_MIN_LAT,
        "county_max_lat": COUNTY_MAX_LAT,
        "county_min_lon": COUNTY_MIN_LON,
        "county_max_lon": COUNTY_MAX_LON,
        "max_block_size_bytes": MAX_BLOCK_BYTES,
        "block_count": len(final_entries),
        "total_buildings": sum(e["building_count"] for e in final_entries),
        "total_roads": sum(e["road_count"] for e in final_entries),
        "total_size_mb": round(sum(e["file_size_bytes"] for e in final_entries) / (1024.0 * 1024.0), 2),
        "blocks": final_entries,
    }
    with open(MANIFEST_PATH, "w", encoding="utf-8") as mf:
        json.dump(manifest, mf, indent=2)

    print(
        f"\nCOMPLETE: {manifest['block_count']} Mombasa blocks written to {ASSETS_DIR} "
        f"(total={manifest['total_size_mb']} MB, total_buildings={manifest['total_buildings']:,}, "
        f"max_block={max(e['file_size_mb'] for e in final_entries)} MB < 5.0 MB).",
        flush=True,
    )


if __name__ == "__main__":
    main()
