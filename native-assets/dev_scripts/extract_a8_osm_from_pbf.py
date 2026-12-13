#!/usr/bin/env python3
"""
Two-stage pure-Python streaming OSM PBF extractor for Kenya Route A8 (Mombasa -> Malaba, ~920 km):
  Stage 1: Extracts real OSM route relations 21105818 ("A8 Highway"), 20683948 ("Nairobi Expressway"),
           11814647 ("Nairobi-Mombasa Road"), 20189519 ("Eldoret Bypass"), stitches the continuous
           Mombasa -> Malaba centerline, and caches /tmp/a8_centerline.json.
  Stage 2: Builds a fast ±2.3 km spatial grid around the A8 centerline and streams
           /tmp/kenya-latest.osm.pbf in ONE pass into /tmp/a8_osm.db.
"""

from __future__ import annotations

import json
import math
import os
import sqlite3
import sys
import time
from typing import Dict, List, Set, Tuple

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

import build_binary_gis_packs as base
import extract_mombasa_osm_from_pbf as pbf

PBF_PATH = sys.argv[1] if len(sys.argv) > 1 else "/tmp/kenya-latest.osm.pbf"
CENTERLINE_JSON = "/tmp/a8_centerline.json"
OUT_DB = sys.argv[2] if len(sys.argv) > 2 else "/tmp/a8_osm.db"

PRIMARY_A8_REL_ID = 21105818
SUBSECTION_REL_IDS = {21105818, 20683948, 11814647, 20189519}


def extract_a8_centerline_and_sections() -> dict:
    if os.path.exists(CENTERLINE_JSON) and os.path.getsize(CENTERLINE_JSON) > 10_000:
        with open(CENTERLINE_JSON, "r", encoding="utf-8") as f:
            return json.load(f)

    t0 = time.time()
    print("Stage 1: Extracting real Route A8 + Nairobi Expressway + Eldoret Bypass relations...", flush=True)
    rels: Dict[int, Tuple[dict, List[Tuple[int, int, str]]]] = {}
    way_refs: Dict[int, Tuple[dict, List[int]]] = {}
    needed_ways: Set[int] = set()
    needed_nodes: Set[int] = set()

    # Relations appear at end of PBF, ways in middle, nodes first -> 3 quick selective scans
    for btype, bbytes in pbf.iter_osm_blobs(PBF_PATH):
        if btype != "OSMData":
            continue
        raw = pbf.parse_blob(bbytes)
        st, groups, _gran, _loff, _lonoff = pbf.parse_primitive_block(raw)
        for g in groups:
            pos = 0
            gn = len(g)
            while pos < gn:
                tag, pos = pbf.read_varint(g, pos)
                fn, wt = tag >> 3, tag & 7
                if wt == 2:
                    ln, pos = pbf.read_varint(g, pos)
                    chunk = g[pos : pos + ln]
                    pos += ln
                    if fn == 4:
                        rid, tags, members = pbf.parse_relation(chunk, st)
                        if rid in SUBSECTION_REL_IDS:
                            mems = [(mt, mid, role) for mt, mid, role in members if mt == 1]
                            rels[rid] = (tags, mems)
                            for _mt, mid, _role in mems:
                                needed_ways.add(mid)
                elif wt == 0:
                    _, pos = pbf.read_varint(g, pos)

    for btype, bbytes in pbf.iter_osm_blobs(PBF_PATH):
        if btype != "OSMData":
            continue
        raw = pbf.parse_blob(bbytes)
        st, groups, _gran, _loff, _lonoff = pbf.parse_primitive_block(raw)
        for g in groups:
            pos = 0
            gn = len(g)
            while pos < gn:
                tag, pos = pbf.read_varint(g, pos)
                fn, wt = tag >> 3, tag & 7
                if wt == 2:
                    ln, pos = pbf.read_varint(g, pos)
                    chunk = g[pos : pos + ln]
                    pos += ln
                    if fn == 3:
                        wid, tags, refs = pbf.parse_way(chunk, st)
                        if wid in needed_ways:
                            way_refs[wid] = (tags, refs)
                            for r in refs:
                                needed_nodes.add(r)
                elif wt == 0:
                    _, pos = pbf.read_varint(g, pos)

    node_ll: Dict[int, Tuple[float, float]] = {}
    for btype, bbytes in pbf.iter_osm_blobs(PBF_PATH):
        if btype != "OSMData":
            continue
        raw = pbf.parse_blob(bbytes)
        st, groups, gran, loff, lonoff = pbf.parse_primitive_block(raw)
        for g in groups:
            pos = 0
            gn = len(g)
            while pos < gn:
                tag, pos = pbf.read_varint(g, pos)
                fn, wt = tag >> 3, tag & 7
                if wt == 2:
                    ln, pos = pbf.read_varint(g, pos)
                    chunk = g[pos : pos + ln]
                    pos += ln
                    if fn == 2:
                        pos_d = 0
                        nd = len(chunk)
                        ids_b = lat_b = lon_b = b""
                        while pos_d < nd:
                            t2, pos_d = pbf.read_varint(chunk, pos_d)
                            f2, w2 = t2 >> 3, t2 & 7
                            if w2 == 2:
                                l2, pos_d = pbf.read_varint(chunk, pos_d)
                                c2 = chunk[pos_d : pos_d + l2]
                                pos_d += l2
                                if f2 == 1:
                                    ids_b = c2
                                elif f2 == 8:
                                    lat_b = c2
                                elif f2 == 9:
                                    lon_b = c2
                            elif w2 == 0:
                                _, pos_d = pbf.read_varint(chunk, pos_d)
                        ivs = pbf.decode_packed_varints(ids_b)
                        lavs = pbf.decode_packed_varints(lat_b)
                        lovs = pbf.decode_packed_varints(lon_b)
                        cid = cla = clo = 0
                        for i in range(len(ivs)):
                            cid += (ivs[i] >> 1) ^ -(ivs[i] & 1)
                            cla += (lavs[i] >> 1) ^ -(lavs[i] & 1)
                            clo += (lovs[i] >> 1) ^ -(lovs[i] & 1)
                            if cid in needed_nodes:
                                node_ll[cid] = (1e-9 * (loff + gran * cla), 1e-9 * (lonoff + gran * clo))
                elif wt == 0:
                    _, pos = pbf.read_varint(g, pos)

    # Stitch PRIMARY_A8_REL_ID member ways starting at Mombasa (max lon ~39.673) -> Malaba (min lon ~34.271)
    main_mems = rels[PRIMARY_A8_REL_ID][1]
    raw_segs: List[Tuple[int, dict, List[Tuple[float, float]]]] = []
    for _mt, wid, _role in main_mems:
        w = way_refs.get(wid)
        if not w:
            continue
        tags, refs = w
        pts = [node_ll[r] for r in refs if r in node_ll]
        if len(pts) >= 2:
            raw_segs.append((wid, tags, pts))

    # Deduplicate parallel carriageways by greedily chaining from Mombasa terminus (-4.05, 39.67) to Malaba (+0.637, 34.27)
    pool = list(raw_segs)
    start_idx = max(range(len(pool)), key=lambda i: pool[i][2][0][1] - pool[i][2][0][0])
    _, _t0, first_pts = pool.pop(start_idx)
    if first_pts[0][1] < first_pts[-1][1]:
        first_pts = list(reversed(first_pts))

    stitched: List[Tuple[float, float]] = list(first_pts)
    way_samples: List[Tuple[float, float, str, str, str]] = []
    while pool:
        tail = stitched[-1]
        best_i = -1
        best_score = 1e9
        best_d = 1e9
        rev = False
        for i, (_wid, _tags, pts) in enumerate(pool):
            d0 = math.hypot(tail[0] - pts[0][0], tail[1] - pts[0][1])
            # Encourage forward progress toward NW (increasing lat - lon*0.9) or nearest chain endpoint
            s0 = d0
            if s0 < best_score:
                best_score, best_d, best_i, rev = s0, d0, i, False
            d1 = math.hypot(tail[0] - pts[-1][0], tail[1] - pts[-1][1])
            if d1 < best_score:
                best_score, best_d, best_i, rev = d1, d1, i, True
        if best_i < 0:
            break
        wid, tags, chosen = pool.pop(best_i)
        if rev:
            chosen = list(reversed(chosen))
        # Skip opposite carriageway / parallel loopbacks that stay within 250m of already visited path
        if best_d > 0.25:
            continue
        # Only append if it extends chain rather than backtracking onto same carriageway
        back_dist = math.hypot(chosen[-1][0] - stitched[max(0, len(stitched) - 12)][0],
                               chosen[-1][1] - stitched[max(0, len(stitched) - 12)][1])
        cur_span = math.hypot(tail[0] - stitched[max(0, len(stitched) - 12)][0],
                              tail[1] - stitched[max(0, len(stitched) - 12)][1])
        if len(stitched) > 12 and back_dist < cur_span * 0.65 and best_d > 0.002:
            continue
        for pt in chosen:
            if math.hypot(pt[0] - stitched[-1][0], pt[1] - stitched[-1][1]) > 0.00025:
                stitched.append(pt)
        mid_pt = chosen[len(chosen) // 2]
        way_samples.append((mid_pt[0], mid_pt[1], tags.get("name", ""), tags.get("ref", ""), tags.get("highway", "")))

    # Resample stitched centerline uniformly to ~1,100 vertices (~850m spacing) for fast crisp ribbon math
    utm_raw = [base.latlon_to_utm37s(la, lo) for la, lo in stitched]
    cum = [0.0]
    for i in range(1, len(utm_raw)):
        cum.append(cum[-1] + math.hypot(utm_raw[i][0] - utm_raw[i - 1][0], utm_raw[i][1] - utm_raw[i - 1][1]))
    total_m = cum[-1]
    target_n = 1100
    resampled: List[List[float]] = []
    si = 0
    for k in range(target_n):
        td = (k / (target_n - 1)) * total_m
        while si < len(cum) - 2 and cum[si + 1] < td:
            si += 1
        span = max(1e-6, cum[si + 1] - cum[si])
        f = max(0.0, min(1.0, (td - cum[si]) / span))
        la = stitched[si][0] + (stitched[si + 1][0] - stitched[si][0]) * f
        lo = stitched[si][1] + (stitched[si + 1][1] - stitched[si][1]) * f
        resampled.append([round(la, 6), round(lo, 6)])

    exp_pts = []
    for _mt, wid, _role in rels.get(20683948, ({}, []))[1]:
        w = way_refs.get(wid)
        if w:
            for r in w[1]:
                if r in node_ll:
                    exp_pts.append(node_ll[r])

    payload = {
        "total_length_km": round(total_m / 1000.0, 2),
        "raw_vertices": len(stitched),
        "centerline": resampled,
        "expressway_bbox": [
            min(p[0] for p in exp_pts),
            max(p[0] for p in exp_pts),
            min(p[1] for p in exp_pts),
            max(p[1] for p in exp_pts),
        ] if exp_pts else [],
        "way_samples": way_samples[:200],
    }
    with open(CENTERLINE_JSON, "w", encoding="utf-8") as f:
        json.dump(payload, f)
    print(
        f"Stage 1 done in {time.time()-t0:.1f}s: length={payload['total_length_km']:.2f} km, "
        f"start={resampled[0]}, end={resampled[-1]}, exp_bbox={payload['expressway_bbox']}",
        flush=True,
    )
    return payload


def extract_a8_corridor_db(centerline: List[List[float]]) -> None:
    t0 = time.time()
    print("Stage 2: Building ±2.3 km spatial grid around Route A8 and streaming PBF -> SQLite...", flush=True)
    CELL_DEG = 0.025  # ~2.78 km
    # Populate dense 1-cell neighborhood around interpolated centerline steps (~500m)
    a8_cells: Set[Tuple[int, int]] = set()
    for i in range(len(centerline) - 1):
        la0, lo0 = centerline[i]
        la1, lo1 = centerline[i + 1]
        steps = max(1, int(math.ceil(math.hypot(la1 - la0, lo1 - lo0) / 0.004)))
        for s in range(steps + 1):
            t = s / steps
            la = la0 + (la1 - la0) * t
            lo = lo0 + (lo1 - lo0) * t
            gx = int(math.floor(la / CELL_DEG))
            gy = int(math.floor(lo / CELL_DEG))
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    a8_cells.add((gx + dx, gy + dy))

    min_lat = min(p[0] for p in centerline) - 0.035
    max_lat = max(p[0] for p in centerline) + 0.035
    min_lon = min(p[1] for p in centerline) - 0.035
    max_lon = max(p[1] for p in centerline) + 0.035
    print(f"Spatial mask ready: {len(a8_cells):,} grid cells (~2.78km), bbox=({min_lat:.3f}..{max_lat:.3f}, {min_lon:.3f}..{max_lon:.3f})", flush=True)

    if os.path.exists(OUT_DB):
        os.remove(OUT_DB)
    conn = sqlite3.connect(OUT_DB)
    conn.execute("PRAGMA journal_mode=OFF")
    conn.execute("PRAGMA synchronous=OFF")
    conn.execute("CREATE TABLE nodes (id INTEGER PRIMARY KEY, lat REAL, lon REAL, tags TEXT)")
    conn.execute("CREATE TABLE ways (id INTEGER PRIMARY KEY, tags TEXT, refs TEXT)")
    conn.execute("CREATE TABLE relations (id INTEGER PRIMARY KEY, tags TEXT, members TEXT)")

    a8_node_ids: Set[int] = set()
    a8_way_ids: Set[int] = set()
    node_batch = []
    way_batch = []
    rel_batch = []
    blob_idx = 0

    for btype, bdata in pbf.iter_osm_blobs(PBF_PATH):
        if btype != "OSMData":
            continue
        blob_idx += 1
        raw = pbf.parse_blob(bdata)
        st, groups, gran, lat_off, lon_off = pbf.parse_primitive_block(raw)
        for g in groups:
            pos = 0
            gn = len(g)
            while pos < gn:
                tag, pos = pbf.read_varint(g, pos)
                fn, wt = tag >> 3, tag & 7
                if wt != 2:
                    if wt == 0:
                        _, pos = pbf.read_varint(g, pos)
                    continue
                ln, pos = pbf.read_varint(g, pos)
                chunk = g[pos : pos + ln]
                pos += ln
                if fn == 2:
                    # Decode dense node coords fast, check bounding box + spatial cell grid
                    pos_d = 0
                    nd = len(chunk)
                    ids_b = lat_b = lon_b = kv_b = b""
                    while pos_d < nd:
                        t2, pos_d = pbf.read_varint(chunk, pos_d)
                        f2, w2 = t2 >> 3, t2 & 7
                        if w2 == 2:
                            l2, pos_d = pbf.read_varint(chunk, pos_d)
                            c2 = chunk[pos_d : pos_d + l2]
                            pos_d += l2
                            if f2 == 1:
                                ids_b = c2
                            elif f2 == 8:
                                lat_b = c2
                            elif f2 == 9:
                                lon_b = c2
                            elif f2 == 10:
                                kv_b = c2
                        elif w2 == 0:
                            _, pos_d = pbf.read_varint(chunk, pos_d)

                    lat_vals = pbf.decode_packed_varints(lat_b)
                    lon_vals = pbf.decode_packed_varints(lon_b)
                    id_vals = pbf.decode_packed_varints(ids_b)

                    cur_id = cur_la = cur_lo = 0
                    hits = []
                    for idx in range(len(id_vals)):
                        d_id = id_vals[idx]
                        cur_id += (d_id >> 1) ^ -(d_id & 1)
                        d_la = lat_vals[idx]
                        cur_la += (d_la >> 1) ^ -(d_la & 1)
                        d_lo = lon_vals[idx]
                        cur_lo += (d_lo >> 1) ^ -(d_lo & 1)
                        lat = 1e-9 * (lat_off + gran * cur_la)
                        lon = 1e-9 * (lon_off + gran * cur_lo)
                        if min_lat <= lat <= max_lat and min_lon <= lon <= max_lon:
                            cell = (int(math.floor(lat / CELL_DEG)), int(math.floor(lon / CELL_DEG)))
                            if cell in a8_cells:
                                hits.append((idx, cur_id, lat, lon))

                    if hits:
                        tags_map: Dict[int, dict] = {}
                        if kv_b:
                            hit_indices = {h[0] for h in hits}
                            max_hit = max(hit_indices)
                            kvs = pbf.decode_packed_varints(kv_b)
                            node_idx = 0
                            k_pos = 0
                            k_len = len(kvs)
                            while k_pos < k_len and node_idx <= max_hit:
                                if kvs[k_pos] == 0:
                                    k_pos += 1
                                    node_idx += 1
                                else:
                                    if node_idx in hit_indices:
                                        d = tags_map.get(node_idx)
                                        if d is None:
                                            d = {}
                                            tags_map[node_idx] = d
                                        k_idx = kvs[k_pos]
                                        v_idx = kvs[k_pos + 1] if k_pos + 1 < k_len else 0
                                        if k_idx < len(st) and v_idx < len(st):
                                            d[st[k_idx]] = st[v_idx]
                                    k_pos += 2

                        for idx, nid, lat, lon in hits:
                            t = tags_map.get(idx)
                            a8_node_ids.add(nid)
                            node_batch.append((nid, lat, lon, json.dumps(t, separators=(",", ":")) if t else ""))
                        if len(node_batch) >= 30000:
                            conn.executemany("INSERT OR REPLACE INTO nodes VALUES (?,?,?,?)", node_batch)
                            node_batch.clear()

                elif fn == 3:
                    wid, tags, refs = pbf.parse_way(chunk, st)
                    if not tags:
                        continue
                    if any(r in a8_node_ids for r in refs):
                        a8_way_ids.add(wid)
                        way_batch.append((
                            wid,
                            json.dumps(tags, separators=(",", ":")),
                            json.dumps(refs, separators=(",", ":")),
                        ))
                        if len(way_batch) >= 15000:
                            conn.executemany("INSERT OR REPLACE INTO ways VALUES (?,?,?)", way_batch)
                            way_batch.clear()

                elif fn == 4:
                    rid, tags, members = pbf.parse_relation(chunk, st)
                    if not tags or not members:
                        continue
                    if any((mt == 1 and mid in a8_way_ids) or (mt == 0 and mid in a8_node_ids) for mt, mid, _ in members):
                        rel_batch.append((
                            rid,
                            json.dumps(tags, separators=(",", ":")),
                            json.dumps(members, separators=(",", ":")),
                        ))
                        if len(rel_batch) >= 2000:
                            conn.executemany("INSERT OR REPLACE INTO relations VALUES (?,?,?)", rel_batch)
                            rel_batch.clear()

        if blob_idx % 1200 == 0:
            print(
                f"  Blob {blob_idx}: nodes={len(a8_node_ids):,} ways={len(a8_way_ids):,} elapsed={time.time()-t0:.1f}s",
                flush=True,
            )

    if node_batch:
        conn.executemany("INSERT OR REPLACE INTO nodes VALUES (?,?,?,?)", node_batch)
    if way_batch:
        conn.executemany("INSERT OR REPLACE INTO ways VALUES (?,?,?)", way_batch)
    if rel_batch:
        conn.executemany("INSERT OR REPLACE INTO relations VALUES (?,?,?)", rel_batch)
    conn.commit()
    n_rels = conn.execute("SELECT COUNT(*) FROM relations").fetchone()[0]
    print(
        f"Stage 2 complete in {time.time()-t0:.1f}s -> {OUT_DB}: "
        f"nodes={len(a8_node_ids):,}, ways={len(a8_way_ids):,}, relations={n_rels:,}",
        flush=True,
    )
    conn.close()


if __name__ == "__main__":
    cl_info = extract_a8_centerline_and_sections()
    extract_a8_corridor_db(cl_info["centerline"])
