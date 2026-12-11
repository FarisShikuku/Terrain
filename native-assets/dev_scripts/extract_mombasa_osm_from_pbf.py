#!/usr/bin/env python3
"""
Pure-Python streaming OSM PBF extractor for Mombasa County from Geofabrik kenya-latest.osm.pbf.
Filters all nodes within the Mombasa County bounding box (and referenced way/relation nodes),
plus all ways, multipolygon buildings, commercial landmarks, water polygons, waterways, and POIs,
storing them cleanly in /tmp/mombasa_osm.db for instant multi-block .bin generation.
"""

from __future__ import annotations

import json
import os
import sqlite3
import struct
import sys
import time
import zlib
from typing import Dict, List, Set, Tuple

PBF_PATH = sys.argv[1] if len(sys.argv) > 1 else "/tmp/kenya-latest.osm.pbf"
OUT_DB = sys.argv[2] if len(sys.argv) > 2 else "/tmp/mombasa_osm.db"

# Mombasa County bbox (+ small 0.01 deg buffer for boundary ways/buildings)
MIN_LAT, MAX_LAT = -4.165, -3.910
MIN_LON, MAX_LON = 39.555, 39.775


def read_varint(buf: bytes, pos: int) -> Tuple[int, int]:
    b = buf[pos]
    if b < 0x80:
        return b, pos + 1
    res = b & 0x7F
    pos += 1
    shift = 7
    while True:
        b = buf[pos]
        pos += 1
        res |= (b & 0x7F) << shift
        if b < 0x80:
            return res, pos
        shift += 7


def zigzag(n: int) -> int:
    return (n >> 1) ^ -(n & 1)


def decode_packed_varints(buf: bytes) -> List[int]:
    out = []
    pos = 0
    n = len(buf)
    while pos < n:
        b = buf[pos]
        if b < 0x80:
            out.append(b)
            pos += 1
        else:
            v, pos = read_varint(buf, pos)
            out.append(v)
    return out


def parse_blob(blob_bytes: bytes) -> bytes:
    pos = 0
    n = len(blob_bytes)
    raw = None
    zdata = None
    while pos < n:
        tag, pos = read_varint(blob_bytes, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 0:
            _, pos = read_varint(blob_bytes, pos)
        elif wt == 2:
            ln, pos = read_varint(blob_bytes, pos)
            if fn == 1:
                raw = blob_bytes[pos : pos + ln]
            elif fn == 3:
                zdata = blob_bytes[pos : pos + ln]
            pos += ln
        else:
            break
    if zdata is not None:
        return zlib.decompress(zdata)
    return raw or b""


def iter_osm_blobs(pbf_path: str):
    with open(pbf_path, "rb") as f:
        while True:
            hdr_len_bytes = f.read(4)
            if not hdr_len_bytes:
                break
            hdr_len = struct.unpack(">I", hdr_len_bytes)[0]
            hdr = f.read(hdr_len)
            btype = ""
            dsize = 0
            p = 0
            while p < len(hdr):
                tag, p = read_varint(hdr, p)
                fn, wt = tag >> 3, tag & 7
                if wt == 2:
                    ln, p = read_varint(hdr, p)
                    if fn == 1:
                        btype = hdr[p : p + ln].decode("utf-8", errors="replace")
                    p += ln
                elif wt == 0:
                    v, p = read_varint(hdr, p)
                    if fn == 3:
                        dsize = v
            blob_bytes = f.read(dsize)
            yield btype, blob_bytes


def parse_stringtable(st_bytes: bytes) -> List[str]:
    res = []
    pos = 0
    n = len(st_bytes)
    while pos < n:
        tag, pos = read_varint(st_bytes, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 2:
            ln, pos = read_varint(st_bytes, pos)
            if fn == 1:
                res.append(st_bytes[pos : pos + ln].decode("utf-8", errors="replace"))
            pos += ln
        elif wt == 0:
            _, pos = read_varint(st_bytes, pos)
    return res


def parse_primitive_block(raw: bytes):
    pos = 0
    n = len(raw)
    st: List[str] = []
    groups: List[bytes] = []
    gran = 100
    lat_off = 0
    lon_off = 0
    while pos < n:
        tag, pos = read_varint(raw, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 2:
            ln, pos = read_varint(raw, pos)
            chunk = raw[pos : pos + ln]
            pos += ln
            if fn == 1:
                st = parse_stringtable(chunk)
            elif fn == 2:
                groups.append(chunk)
        elif wt == 0:
            v, pos = read_varint(raw, pos)
            if fn == 17:
                gran = v
            elif fn == 19:
                lat_off = v
            elif fn == 20:
                lon_off = v
    return st, groups, gran, lat_off, lon_off


def parse_dense_in_bbox(
    dense_bytes: bytes,
    st: List[str],
    gran: int,
    lat_off: int,
    lon_off: int,
) -> List[Tuple[int, float, float, dict]]:
    pos = 0
    n = len(dense_bytes)
    ids_b = lat_b = lon_b = kv_b = b""
    while pos < n:
        tag, pos = read_varint(dense_bytes, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 2:
            ln, pos = read_varint(dense_bytes, pos)
            chunk = dense_bytes[pos : pos + ln]
            pos += ln
            if fn == 1:
                ids_b = chunk
            elif fn == 8:
                lat_b = chunk
            elif fn == 9:
                lon_b = chunk
            elif fn == 10:
                kv_b = chunk
        elif wt == 0:
            _, pos = read_varint(dense_bytes, pos)

    # Fast delta pass over lat/lon/id
    lat_vals = decode_packed_varints(lat_b)
    lon_vals = decode_packed_varints(lon_b)
    id_vals = decode_packed_varints(ids_b)

    min_lat_i = int(round((MIN_LAT * 1e9 - lat_off) / gran))
    max_lat_i = int(round((MAX_LAT * 1e9 - lat_off) / gran))
    min_lon_i = int(round((MIN_LON * 1e9 - lon_off) / gran))
    max_lon_i = int(round((MAX_LON * 1e9 - lon_off) / gran))

    cur_id = 0
    cur_la = 0
    cur_lo = 0
    hits: List[Tuple[int, int, float, float]] = []
    cnt = len(id_vals)
    has_kv = bool(kv_b)
    for idx in range(cnt):
        d_id = id_vals[idx]
        cur_id += (d_id >> 1) ^ -(d_id & 1)
        d_la = lat_vals[idx]
        cur_la += (d_la >> 1) ^ -(d_la & 1)
        d_lo = lon_vals[idx]
        cur_lo += (d_lo >> 1) ^ -(d_lo & 1)
        if min_lat_i <= cur_la <= max_lat_i and min_lon_i <= cur_lo <= max_lon_i:
            lat = 1e-9 * (lat_off + gran * cur_la)
            lon = 1e-9 * (lon_off + gran * cur_lo)
            hits.append((idx, cur_id, lat, lon))

    if not hits:
        return []

    tags_map: Dict[int, dict] = {}
    if has_kv:
        hit_indices = {h[0] for h in hits}
        max_hit = max(hit_indices)
        kvs = decode_packed_varints(kv_b)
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

    out = []
    for idx, nid, lat, lon in hits:
        out.append((nid, lat, lon, tags_map.get(idx, {})))
    return out


def parse_way(way_bytes: bytes, st: List[str]) -> Tuple[int, dict, List[int]]:
    pos = 0
    n = len(way_bytes)
    wid = 0
    keys = []
    vals = []
    refs_b = b""
    while pos < n:
        tag, pos = read_varint(way_bytes, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 0:
            v, pos = read_varint(way_bytes, pos)
            if fn == 1:
                wid = v
        elif wt == 2:
            ln, pos = read_varint(way_bytes, pos)
            chunk = way_bytes[pos : pos + ln]
            pos += ln
            if fn == 2:
                keys = decode_packed_varints(chunk)
            elif fn == 3:
                vals = decode_packed_varints(chunk)
            elif fn == 8:
                refs_b = chunk
    tags = {st[k]: st[v] for k, v in zip(keys, vals) if k < len(st) and v < len(st)}
    refs_raw = decode_packed_varints(refs_b)
    refs = []
    cur = 0
    for r in refs_raw:
        cur += (r >> 1) ^ -(r & 1)
        refs.append(cur)
    return wid, tags, refs


def parse_relation(rel_bytes: bytes, st: List[str]):
    pos = 0
    n = len(rel_bytes)
    rid = 0
    keys = []
    vals = []
    roles = []
    memids_b = b""
    types_raw = []
    while pos < n:
        tag, pos = read_varint(rel_bytes, pos)
        fn, wt = tag >> 3, tag & 7
        if wt == 0:
            v, pos = read_varint(rel_bytes, pos)
            if fn == 1:
                rid = v
        elif wt == 2:
            ln, pos = read_varint(rel_bytes, pos)
            chunk = rel_bytes[pos : pos + ln]
            pos += ln
            if fn == 2:
                keys = decode_packed_varints(chunk)
            elif fn == 3:
                vals = decode_packed_varints(chunk)
            elif fn == 8:
                roles = decode_packed_varints(chunk)
            elif fn == 9:
                memids_b = chunk
            elif fn == 10:
                types_raw = decode_packed_varints(chunk)
    tags = {st[k]: st[v] for k, v in zip(keys, vals) if k < len(st) and v < len(st)}
    mems_raw = decode_packed_varints(memids_b)
    members = []
    cur = 0
    for idx, m in enumerate(mems_raw):
        cur += (m >> 1) ^ -(m & 1)
        mtype = types_raw[idx] if idx < len(types_raw) else 0
        role = st[roles[idx]] if (idx < len(roles) and roles[idx] < len(st)) else ""
        members.append((mtype, cur, role))  # mtype: 0=node, 1=way, 2=rel
    return rid, tags, members


def main():
    t0 = time.time()
    if os.path.exists(OUT_DB):
        os.remove(OUT_DB)
    conn = sqlite3.connect(OUT_DB)
    conn.execute("PRAGMA journal_mode=OFF")
    conn.execute("PRAGMA synchronous=OFF")
    conn.execute("CREATE TABLE nodes (id INTEGER PRIMARY KEY, lat REAL, lon REAL, tags TEXT)")
    conn.execute("CREATE TABLE ways (id INTEGER PRIMARY KEY, tags TEXT, refs TEXT)")
    conn.execute("CREATE TABLE relations (id INTEGER PRIMARY KEY, tags TEXT, members TEXT)")

    mombasa_node_ids: Set[int] = set()
    mombasa_way_ids: Set[int] = set()
    node_batch = []
    way_batch = []
    rel_batch = []

    blob_idx = 0
    for btype, bdata in iter_osm_blobs(PBF_PATH):
        if btype != "OSMData":
            continue
        blob_idx += 1
        raw = parse_blob(bdata)
        st, groups, gran, lat_off, lon_off = parse_primitive_block(raw)
        for g in groups:
            pos = 0
            gn = len(g)
            while pos < gn:
                tag, pos = read_varint(g, pos)
                fn, wt = tag >> 3, tag & 7
                if wt != 2:
                    if wt == 0:
                        _, pos = read_varint(g, pos)
                    continue
                ln, pos = read_varint(g, pos)
                chunk = g[pos : pos + ln]
                pos += ln
                if fn == 2:  # DenseNodes
                    hits = parse_dense_in_bbox(chunk, st, gran, lat_off, lon_off)
                    for nid, lat, lon, tags in hits:
                        mombasa_node_ids.add(nid)
                        node_batch.append((nid, lat, lon, json.dumps(tags, separators=(",", ":")) if tags else ""))
                    if len(node_batch) >= 20000:
                        conn.executemany("INSERT OR REPLACE INTO nodes VALUES (?,?,?,?)", node_batch)
                        node_batch.clear()
                elif fn == 3:  # Way
                    wid, tags, refs = parse_way(chunk, st)
                    if not tags:
                        continue
                    # Keep way if any ref is inside Mombasa bbox
                    if any(r in mombasa_node_ids for r in refs):
                        mombasa_way_ids.add(wid)
                        way_batch.append((
                            wid,
                            json.dumps(tags, separators=(",", ":")),
                            json.dumps(refs, separators=(",", ":")),
                        ))
                        if len(way_batch) >= 10000:
                            conn.executemany("INSERT OR REPLACE INTO ways VALUES (?,?,?)", way_batch)
                            way_batch.clear()
                elif fn == 4:  # Relation
                    rid, tags, members = parse_relation(chunk, st)
                    if not tags or not members:
                        continue
                    if any((mt == 1 and mid in mombasa_way_ids) or (mt == 0 and mid in mombasa_node_ids) for mt, mid, _ in members):
                        rel_batch.append((
                            rid,
                            json.dumps(tags, separators=(",", ":")),
                            json.dumps(members, separators=(",", ":")),
                        ))
                        if len(rel_batch) >= 2000:
                            conn.executemany("INSERT OR REPLACE INTO relations VALUES (?,?,?)", rel_batch)
                            rel_batch.clear()

        if blob_idx % 1000 == 0:
            print(
                f"  Blob {blob_idx}: nodes={len(mombasa_node_ids):,} ways={len(mombasa_way_ids):,} elapsed={time.time()-t0:.1f}s",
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
        f"Extraction complete in {time.time()-t0:.1f}s -> {OUT_DB}: "
        f"nodes={len(mombasa_node_ids):,}, ways={len(mombasa_way_ids):,}, relations={n_rels:,}",
        flush=True,
    )
    conn.close()


if __name__ == "__main__":
    main()
