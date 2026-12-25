#!/usr/bin/env python3
"""Companion's offline map file: a cut of OpenFreeMap's planet, thinned to what the app draws.

    pmtiles extract https://btrfs.openfreemap.com/areas/planet/<version>/tiles.pmtiles cut.pmtiles --region=region.geojson
    python tools/map_pack.py cut.pmtiles megaopen-map-mazowieckie.pmtiles

The cut is go-pmtiles' (https://github.com/protomaps/go-pmtiles); the region is Geofabrik's outline
(https://download.geofabrik.de/europe/poland/mazowieckie.poly) as GeoJSON. Thrown away here: house
numbers, peaks, fields and meadows (the map's ground colour), names in other languages, names and
places' numbers nobody reads. Nothing is moved or redrawn. The result stays an OpenStreetMap derived
database (ODbL) in the OpenMapTiles schema (CC-BY): the metadata keeps the attribution.

Needs: pip install pmtiles
"""
import gzip
import json
import sys

# park: protected areas as wide as a county; a town's parks are in landcover
DROP_LAYERS = {"housenumber", "mountain_peak", "aerodrome_label", "park"}
# layer -> the classes (or subclasses) that stay
KEEP_CLASS = {
    "landcover": {"wood", "sand", "park", "garden", "golf_course", "village_green", "recreation_ground"},
    "poi": {"fuel", "hospital", "railway", "police"},
}
KEEP_KEYS = {
    "transportation": {"class", "subclass", "brunnel", "ramp", "oneway", "layer", "surface"},
    "transportation_name": {"name", "ref", "class", "network"},
    "building": {"render_height", "render_min_height", "hide_3d"},
    "poi": {"class", "subclass", "name", "rank"},
    "place": {"name", "class", "rank", "capital"},
    "water_name": {"name", "class"},
    "waterway": {"name", "class", "brunnel"},
    "water": {"class", "brunnel"},
    "landcover": {"class", "subclass"},
    "landuse": {"class"},
}


def varint(b, i):
    r = s = 0
    while True:
        c = b[i]
        i += 1
        r |= (c & 127) << s
        s += 7
        if c < 128:
            return r, i


def enc(n):
    out = bytearray()
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)
    return bytes(out)


def fields(b):
    i = 0
    while i < len(b):
        k, i = varint(b, i)
        kind = k & 7
        if kind == 2:
            n, i = varint(b, i)
            yield k >> 3, kind, b[i:i + n]
            i += n
        elif kind == 0:
            v, i = varint(b, i)
            yield k >> 3, kind, v
        elif kind == 5:
            yield k >> 3, kind, b[i:i + 4]
            i += 4
        elif kind == 1:
            yield k >> 3, kind, b[i:i + 8]
            i += 8
        else:
            raise ValueError(kind)


def field(num, kind, v):
    if kind == 2:
        return enc(num << 3 | 2) + enc(len(v)) + v
    return enc(num << 3 | kind) + (enc(v) if kind == 0 else v)


def layer(b):
    """One layer thinned, None when nothing of it stays."""
    name, feats, keys, values, rest = "", [], [], [], b""
    for num, kind, v in fields(b):
        if num == 1:
            name = v.decode()
        elif num == 2:
            feats.append(v)
        elif num == 3:
            keys.append(v.decode())
        elif num == 4:
            values.append(v)
        else:
            rest += field(num, kind, v)
    if name in DROP_LAYERS:
        return None
    classes, wanted = KEEP_CLASS.get(name), KEEP_KEYS.get(name)
    new_keys, new_values, out = {}, {}, []
    for f in feats:
        cls, tags, other = set(), [], b""
        for num, kind, v in fields(f):
            if num == 2:
                i, pair = 0, []
                while i < len(v):
                    n, i = varint(v, i)
                    pair.append(n)
                for k, val in zip(pair[::2], pair[1::2]):
                    key = keys[k]
                    if key in ("class", "subclass"):
                        cls.add(values[val][2:].decode())
                    if key.startswith("name:") or key.startswith("name_") or (wanted is not None and key not in wanted):
                        continue
                    tags.append((key, values[val]))
            elif num != 1:   # the id: nothing asks for it
                other += field(num, kind, v)
        if classes is not None and not cls & classes:
            continue
        packed = b"".join(enc(new_keys.setdefault(k, len(new_keys))) + enc(new_values.setdefault(v, len(new_values))) for k, v in tags)
        out.append((field(2, 2, packed) if packed else b"") + other)
    if not out:
        return None
    return (field(1, 2, name.encode()) + b"".join(field(2, 2, f) for f in out) + b"".join(field(3, 2, k.encode()) for k in new_keys)
            + b"".join(field(4, 2, v) for v in new_values) + rest)


def tile(raw):
    return b"".join(field(3, 2, t) for t in (layer(v) for num, _, v in fields(raw) if num == 3) if t)


def main():
    from pmtiles.reader import MmapSource, Reader, all_tiles
    from pmtiles.tile import zxy_to_tileid
    from pmtiles.writer import Writer
    src, dst = sys.argv[1:3]
    with open(src, "rb") as f, open(dst, "wb") as g:
        get = MmapSource(f)
        r = Reader(get)
        head, meta = r.header(), r.metadata()
        w = Writer(g)
        n = 0
        for (z, x, y), t in all_tiles(get):
            w.write_tile(zxy_to_tileid(z, x, y), gzip.compress(tile(gzip.decompress(t)), 9, mtime=0))
            n += 1
        meta["name"] = "MegaOpen map (OpenFreeMap, thinned)"
        w.finalize({k: head[k] for k in ("tile_type", "tile_compression", "min_lon_e7", "min_lat_e7", "max_lon_e7", "max_lat_e7",
                                         "center_zoom", "center_lon_e7", "center_lat_e7")}, meta)
    print(json.dumps({"tiles": n, "attribution": meta.get("attribution")}, ensure_ascii=False))


if __name__ == "__main__":
    main()
