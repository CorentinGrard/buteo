#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright The XCSoar Project
"""The world's runways with their surface, for the map (D49).

Protomaps' basemap has the runways without their surface and, of those
mapped as areas, only the outline's line.  OpenStreetMap has both:

     runways.py fetch folder        (from Overpass)
     runways.py build folder runways-20261203.pmtiles

The build downloads the file from the release "maps".  It holds vector tiles of one layer, "runways": lines and areas
with "surface" "grass" (or other bare ground) or "paved", none where
OpenStreetMap does not say.  © OpenStreetMap contributors, ODbL.
"""

import argparse
import collections
import gzip
import json
import math
import os
import sys
import time
import types
import urllib.parse
import urllib.request

from map_regions import tile_id, tile_x, tile_y, write_pmtiles, write_varint

OVERPASS = ('https://overpass-api.de/api/interpreter',
            'https://overpass.private.coffee/api/interpreter')
# the zooms of the tiles: from where the map draws runways to as near as
# MapLibre's 8192 steps a tile are about 2 m
MIN_ZOOM = 9
MAX_ZOOM = 11
EXTENT = 8192
# how far a tile draws over its edge, for the width of a line
BUFFER = 128
# a point nearer than this to the line of its neighbours goes (steps)
TOLERANCE = 1.0

PAVED = ('asphalt', 'asfalt', 'concrete', 'paved', 'beton', 'bitumen', 'tarmac',
         'paving_stones', 'metal', 'sett', 'chipseal')
GRASS = ('grass', 'grass_paver', 'unpaved', 'ground', 'dirt', 'earth', 'gravel', 'fine_gravel',
         'compacted', 'sand', 'soil', 'turf', 'clay', 'mud', 'coral', 'pebblestone')


def surface_of(value):
    """"paved", "grass" or None; of several, the first one known."""
    for v in (value or '').lower().replace(',', ';').split(';'):
        v = v.strip()
        kind = v.split(':')[0].split('/')[0]
        if kind in PAVED:
            return 'paved'
        if kind in GRASS:
            return 'grass'
    return None


def fetch(folder):
    """All in one query: Overpass finds them by tag, boxes only slow it down."""
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, 'world.json')
    query = '[out:json][timeout:900];way["aeroway"="runway"];out tags geom;'
    for attempt in range(9):
        server = OVERPASS[attempt % len(OVERPASS)]
        try:
            request = urllib.request.Request(
                server, urllib.parse.urlencode({'data': query}).encode(),
                {'User-Agent': 'runways.py'})
            with urllib.request.urlopen(request, timeout=930) as r:
                data = r.read()
            answer = json.loads(data)
            # Overpass answers 200 with a remark when it gave up
            if 'remark' in answer:
                raise OSError(answer['remark'])
            break
        except (OSError, ValueError) as e:
            print(f'{server}: {e}', file=sys.stderr, flush=True)
            time.sleep(20)
    else:
        raise SystemExit('no answer')
    with open(path + '.part', 'wb') as f:
        f.write(data)
    os.replace(path + '.part', path)
    print(path, len(answer['elements']))


def read(folder):
    """[(surface, closed, [(lon, lat), ...]), ...], each way once."""
    ways = {}
    for name in sorted(os.listdir(folder)):
        if not name.endswith('.json'):
            continue
        with open(os.path.join(folder, name), encoding='utf-8') as f:
            for e in json.load(f)['elements']:
                tags = e['tags']
                points = [(p['lon'], p['lat']) for p in e.get('geometry', ()) if p]
                # model fields and what is closed for good
                if len(points) < 2 or tags.get('model_aerodrome') == 'yes' or \
                        tags.get('abandoned') == 'yes' or tags.get('disused') == 'yes':
                    continue
                closed = len(points) > 3 and points[0] == points[-1]
                ways[e['id']] = (surface_of(tags.get('surface')), closed, points)
    return without_doubles(list(ways.values()))


def inside(point, ring):
    x, y = point
    found = False
    for (ax, ay), (bx, by) in zip(ring, ring[1:]):
        if (ay > y) != (by > y) and x < (bx - ax) * (y - ay) / (by - ay) + ax:
            found = not found
    return found


def without_doubles(ways):
    """Many runways are mapped as an area and as the line in its middle:
    the area, which has the line's surface if none of its own."""
    areas = collections.defaultdict(list)  # by 0.1 degree of the first point
    for i, (_, closed, points) in enumerate(ways):
        if closed:
            areas[(int(points[0][0] * 10), int(points[0][1] * 10))].append(i)
    result = list(ways)
    for i, (surface, closed, points) in enumerate(ways):
        if closed:
            continue
        # a quarter and three quarters along: not where another one crosses
        (ax, ay), (bx, by) = points[0], points[-1]
        at = [(ax + (bx - ax) * f, ay + (by - ay) * f) for f in (0.25, 0.75)]
        cx, cy = int(ax * 10), int(ay * 10)
        for k in (k for dx in (-1, 0, 1) for dy in (-1, 0, 1)
                  for k in areas.get((cx + dx, cy + dy), ())):
            own, _, ring = result[k]
            if (own == surface or own is None or surface is None) and \
                    all(inside(p, ring) for p in at):
                result[k] = (own or surface, True, ring)
                result[i] = None
                break
    return [w for w in result if w is not None]


def simplify(points):
    """Douglas-Peucker."""
    if len(points) < 3:
        return points
    (ax, ay), (bx, by) = points[0], points[-1]
    dx, dy = bx - ax, by - ay
    length = math.hypot(dx, dy)
    far, at = -1.0, 0
    for i in range(1, len(points) - 1):
        px, py = points[i][0] - ax, points[i][1] - ay
        d = abs(px * dy - py * dx) / length if length else math.hypot(px, py)
        if d > far:
            far, at = d, i
    if far <= TOLERANCE:
        return [points[0], points[-1]]
    return simplify(points[:at + 1])[:-1] + simplify(points[at:])


def zigzag(v):
    return (v << 1) ^ (v >> 31)


def encode_geometry(points, closed):
    """The commands of a line or of a ring (clockwise on the screen), or None."""
    if closed:
        half = len(points) // 2
        points = simplify(points[:half + 1])[:-1] + simplify(points[half:])
    else:
        points = simplify(points)
    whole = []
    for x, y in points:
        p = (round(x), round(y))
        if not whole or whole[-1] != p:
            whole.append(p)
    if closed:
        if whole and whole[0] == whole[-1]:
            whole.pop()
        area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(whole, whole[1:] + whole[:1]))
        if len(whole) < 3 or area == 0:
            return None
        if area < 0:
            whole.reverse()
    elif len(whole) < 2:
        return None
    out = [9]
    x, y = 0, 0
    for i, (px, py) in enumerate(whole):
        if i == 1:
            out.append(((len(whole) - 1) << 3) | 2)
        out += [zigzag(px - x), zigzag(py - y)]
        x, y = px, py
    if closed:
        out.append(15)
    return out


def field(out, number, data):
    write_varint(out, number << 3 | 2)
    write_varint(out, len(data))
    out += data


def packed(values):
    out = bytearray()
    for v in values:
        write_varint(out, v)
    return out


def encode_tile(features):
    """A gzipped vector tile of [(surface, closed, commands), ...]."""
    values = ['grass', 'paved']
    layer = bytearray()
    write_varint(layer, 15 << 3)
    write_varint(layer, 2)
    field(layer, 1, b'runways')
    for surface, closed, commands in features:
        feature = bytearray()
        if surface is not None:
            field(feature, 2, packed([0, values.index(surface)]))
        write_varint(feature, 3 << 3)
        write_varint(feature, 3 if closed else 2)
        field(feature, 4, packed(commands))
        field(layer, 2, feature)
    field(layer, 3, b'surface')
    for v in values:
        value = bytearray()
        field(value, 1, v.encode())
        field(layer, 4, value)
    write_varint(layer, 5 << 3)
    write_varint(layer, EXTENT)
    tile = bytearray()
    field(tile, 3, layer)
    return gzip.compress(bytes(tile), 9, mtime=0)


def build(folder, out_path):
    ways = read(folder)
    print(len(ways), 'runways', collections.Counter(w[0] for w in ways))
    tiles = {}
    for z in range(MIN_ZOOM, MAX_ZOOM + 1):
        found = collections.defaultdict(list)
        for surface, closed, points in ways:
            at = [(tile_x(lon, z), tile_y(lat, z)) for lon, lat in points]
            margin = BUFFER / EXTENT
            xs, ys = [p[0] for p in at], [p[1] for p in at]
            if max(xs) - min(xs) > 4:  # across 180 E
                continue
            for tx in range(int(min(xs) - margin), int(max(xs) + margin) + 1):
                for ty in range(int(min(ys) - margin), int(max(ys) + margin) + 1):
                    if not (0 <= tx < 1 << z and 0 <= ty < 1 << z):
                        continue
                    # whole, not clipped: a runway is little longer than a tile
                    commands = encode_geometry(
                        [((x - tx) * EXTENT, (y - ty) * EXTENT) for x, y in at], closed)
                    if commands is not None:
                        found[(tx, ty)].append((surface, closed, commands))
        for (tx, ty), features in found.items():
            # areas first: a line over the area it runs along
            features.sort(key=lambda f: not f[1])
            tiles[tile_id(z, tx, ty)] = encode_tile(features)
        print('zoom', z, len(found), 'tiles')
    # what write_pmtiles takes from a file it cuts: gzipped vector tiles
    header = [0] * 24
    header[15], header[16], header[23] = 2, 1, MIN_ZOOM
    write_pmtiles(out_path, types.SimpleNamespace(header=header, min_zoom=MIN_ZOOM),
                  sorted(tiles.items()), (-180, -85, 180, 85), MAX_ZOOM,
                  {'name': 'runways', 'attribution': '© OpenStreetMap',
                   'vector_layers': [{'id': 'runways', 'fields': {'surface': 'String'}}]})
    print(out_path, os.path.getsize(out_path), 'bytes')


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('fetch', help="OpenStreetMap's runways from Overpass")
    p.add_argument('folder')
    p = sub.add_parser('build', help='the tiles out of them')
    p.add_argument('folder')
    p.add_argument('output')
    args = parser.parse_args()
    if args.command == 'fetch':
        fetch(args.folder)
    else:
        build(args.folder, args.output)


if __name__ == '__main__':
    main()
