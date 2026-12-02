#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""The terrain files for Buteo's map server (mobile/docs/DECISIONS.md D41).

The core reads its terrain from one XCSoar map file (.xcm): a zip with
terrain.jp2, a tiled 16 bit JPEG2000 of the heights in metres, and
terrain.j2w, its world file (src/Terrain/Loader.cpp).  This makes such
files from the Copernicus DEM, so that Buteo no longer needs XCSoar's
repository for them.  It needs Pillow (12.3 is the one tried), and
opj_compress and opj_decompress of OpenJPEG (Debian: libopenjp2-tools):
Pillow's own JPEG2000 writer corrupts a 16 bit image as soon as it is
tiled (Pillow 12.3 with OpenJPEG 2.5.4 reads back the tiles after the
first column wrong), and the core needs it tiled.  Each file is decoded
again and compared with the heights it was made from.

Like the vector map's regions (map_regions.py) the files are per country
as Geofabrik groups them, a country's box and a margin; a country too big
for one file at the finest step is cut at a coarser step (6 or 9 arc
seconds, averaged), else into its regions.  The core opens one terrain
file at a time, so a file is the whole of a country, not of a region.

1. The files to make, from the folder `map_regions.py geofabrik` wrote
   (its <region>.geojson, groups.json and countries.json):

     terrain_regions.py plan work > plan.json

2. Each file, from the Copernicus DEM's 90 m tiles (downloaded into
   --cache, 1 degree each, 3-5 MB):

     terrain_regions.py build plan.json terrain-france out --cache dem

3. The index of the folder:

     terrain_regions.py index out --plan plan.json > terrain.json

   Several indexes (one a continent) become one with "merge".

The workflow .github/workflows/terrain-regions.yml does all of it and
publishes the files and terrain.json in the release "maps".

Contains Copernicus data: "Produced using Copernicus WorldDEM-90
(c) DLR e.V. 2010-2014 and (c) Airbus Defence and Space GmbH 2014-2018
provided under COPERNICUS by the European Union and ESA; all rights
reserved" (the licence asks for this notice with data that was adapted,
as it is here; Buteo shows it in its menu, under the map's credit).
"""
import argparse
import concurrent.futures
import hashlib
import json
import math
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile

from PIL import Image, ImageMath

Image.MAX_IMAGE_PIXELS = None

# the Copernicus DEM GLO-90 on AWS' open data: 3 arc second tiles of one
# degree, named by their south-west corner
TILE_URL = ('https://copernicus-dem-90m.s3.amazonaws.com/'
            'Copernicus_DSM_COG_30_{ns}{lat:02d}_00_{ew}{lon:03d}_00_DEM/'
            'Copernicus_DSM_COG_30_{ns}{lat:02d}_00_{ew}{lon:03d}_00_DEM.tif')
# samples to a degree at the finest step: 3 arc seconds
FINEST = 1200
# the coarsest steps: 3, 6, then 9 arc seconds
STEPS = (1, 2, 3)
# metres around a country the file goes on (a task at its border), then
# widened to whole degrees, the tiles'
MARGIN = 0.5
# samples in a file at most: the phone decodes its overview when it opens it
MAX_SAMPLES = 150_000_000
# degree tiles of the DEM a file is made from, 3-5 MB each: the disk of a
# GitHub runner (14 GB) holds them
MAX_TILES = 1500
# the day of the data and of this way of making it: it changes the files, so
# the phones download them again
DATA_DATE = '2026-12-02'
# JPEG2000 as XCSoar's own maps: 256 pixel tiles, 6 resolutions (5 levels),
# 64 pixel code blocks, lossless
TILE = 256
LEVELS = 6
CODE_BLOCK = 64


# --- the plan -------------------------------------------------------------

def outline_bbox(path):
    """West, south, east, north of a GeoJSON geometry."""
    with open(path) as f:
        geometry = json.load(f)
    points = []

    def walk(c):
        if c and isinstance(c[0], (int, float)):
            points.append(c)
        else:
            for x in c:
                walk(x)

    walk(geometry['coordinates'])
    lons = [p[0] for p in points]
    lats = [p[1] for p in points]
    return [min(lons), min(lats), max(lons), max(lats)]


def whole_degrees(bbox, margin=MARGIN):
    """[west, south, east, north] widened by [margin] and out to degrees."""
    w, s, e, n = bbox
    return [max(-180, math.floor(w - margin)), max(-85, math.floor(s - margin)),
            min(180, math.ceil(e + margin)), min(85, math.ceil(n + margin))]


def samples(bbox, step):
    w, s, e, n = bbox
    per_degree = FINEST // step
    return (e - w) * per_degree * (n - s) * per_degree


def finest_step(bbox):
    """The finest step at which [bbox] fits in a file, None if none does."""
    if (bbox[2] - bbox[0]) * (bbox[3] - bbox[1]) > MAX_TILES:
        return None
    return next((x for x in STEPS if samples(bbox, x) <= MAX_SAMPLES), None)


def plan(work):
    """The files for the regions in [work]: one a country if it fits."""
    with open(os.path.join(work, 'groups.json')) as f:
        groups = json.load(f)
    with open(os.path.join(work, 'countries.json')) as f:
        countries = json.load(f)
    with open(os.path.join(work, 'titles.json')) as f:
        titles = json.load(f)
    boxes = {r: outline_bbox(os.path.join(work, r + '.geojson')) for r in groups}
    by_group = {}
    for region, g in groups.items():
        by_group.setdefault(g['group'], {'title': g['title'], 'regions': []})['regions'].append(region)

    def union(regions):
        b = [boxes[r] for r in regions]
        return [min(x[0] for x in b), min(x[1] for x in b),
                max(x[2] for x in b), max(x[3] for x in b)]

    def area(name, title, regions, main=False):
        box = whole_degrees(union(regions))
        step = finest_step(box)
        if step is None:
            return None
        # Geofabrik breaks some names over two lines ("Nord-Norge<br />(Northern Norway)")
        title = re.sub(r'\s*<br\s*/?>\s*', ' ', title)
        return {'name': name, 'title': title, 'bbox': box, 'step': step,
                'regions': sorted(regions), 'main': main,
                'countries': sorted({c for r in regions for c in countries.get(r, [])})}

    def clusters(regions):
        """The regions that touch (within 1 degree), as lists, the biggest
        first: France's, then Reunion, Guyane..."""
        parent = {r: r for r in regions}

        def root(r):
            while parent[r] != r:
                parent[r] = parent[parent[r]]
                r = parent[r]
            return r

        def near(a, b):
            return not (a[0] > b[2] + 1 or b[0] > a[2] + 1 or a[1] > b[3] + 1 or b[1] > a[3] + 1)

        for i, a in enumerate(regions):
            for b in regions[i + 1:]:
                if near(boxes[a], boxes[b]):
                    parent[root(a)] = root(b)
        found = {}
        for r in regions:
            found.setdefault(root(r), []).append(r)
        return sorted(found.values(), key=lambda c: (-len(c), sorted(c)[0]))

    areas, skipped = [], []
    for group, g in sorted(by_group.items()):
        for k, cluster in enumerate(clusters(sorted(g['regions']))):
            main = k == 0
            name = 'terrain-' + (group if main else sorted(cluster)[0])
            title = g['title'] if main else titles.get(sorted(cluster)[0], sorted(cluster)[0])
            whole = area(name, title, cluster, main)
            if whole:
                areas.append(whole)
                continue
            # too big for one file (the United States, Russia): its
            # regions each, none the country's own file: where the phone
            # is decides
            for region in sorted(cluster):
                part = area('terrain-' + region, titles.get(region, region), [region])
                (areas if part else skipped).append(part or region)
    return {'areas': areas, 'skipped': skipped}


# --- the files ---------------------------------------------------------------

def tile_path(cache, lat, lon):
    ns, ew = ('N' if lat >= 0 else 'S'), ('E' if lon >= 0 else 'W')
    return os.path.join(cache, f'{ns}{abs(lat):02d}{ew}{abs(lon):03d}.tif')


def fetch_tile(cache, lat, lon):
    """The tile of [lat], [lon] (its south-west corner) in [cache]; None
    where the DEM has none (open sea)."""
    path = tile_path(cache, lat, lon)
    if os.path.exists(path):
        return path
    url = TILE_URL.format(ns='N' if lat >= 0 else 'S', lat=abs(lat),
                          ew='E' if lon >= 0 else 'W', lon=abs(lon))
    for attempt in range(5):
        try:
            with urllib.request.urlopen(url, timeout=120) as r:
                data = r.read()
            with open(path + '.part', 'wb') as f:
                f.write(data)
            os.replace(path + '.part', path)
            return path
        except urllib.error.HTTPError as e:
            if e.code in (403, 404):
                return None
            err = e
        except OSError as e:
            err = e
        time.sleep(5 * (attempt + 1))
    raise RuntimeError(f'{url}: {err}')


def tile_heights(path, size):
    """The tile as unsigned 16 bit metres (below sea level is 0, as XCSoar's
    maps), [size] samples a side, averaged from the DEM's."""
    tile = Image.open(path)
    tile.load()
    if tile.size != (size, size):
        # also the DEM's tiles north of 50 degrees, which have fewer columns
        tile = tile.resize((size, size), Image.BILINEAR)
    metres = ImageMath.lambda_eval(
        lambda a: a['convert'](a['max'](a['tile'], 0.0) + 0.5, 'I'), tile=tile)
    return metres.convert('I;16')


def world_file(box, per_degree):
    """XCSoar's world file: the size of a pixel, the north-west corner."""
    scale = f'{1 / per_degree:.12f}'
    return '\n'.join([scale, '0', '0', '-' + scale, f'{box[0]:.12f}', f'{box[3]:.12f}']) + '\n'


def write_xcm(canvas, box, per_degree, path):
    """The map file: terrain.jp2 stored as it is (the core reads it by
    offsets) and its world file."""
    opj = {}
    for tool in ('opj_compress', 'opj_decompress'):
        opj[tool] = os.environ.get(tool.upper()) or shutil.which(tool)
        if opj[tool] is None:
            sys.exit(f'{tool} not found (apt install libopenjp2-tools, or set {tool.upper()})')
    # the 16 bit PNG is the one input of opj_compress that keeps all of them
    with tempfile.TemporaryDirectory(dir=os.path.dirname(os.path.abspath(path))) as tmp:
        png, jp2 = os.path.join(tmp, 'terrain.png'), os.path.join(tmp, 'terrain.jp2')
        canvas.save(png, compress_level=1)
        subprocess.run([opj['opj_compress'], '-i', png, '-o', jp2, '-t', f'{TILE},{TILE}',
                        '-n', str(LEVELS), '-b', f'{CODE_BLOCK},{CODE_BLOCK}'],
                       check=True, stdout=subprocess.DEVNULL)
        # lossless: what comes back is what went in (an encoder once wrote the
        # tiles after the first column wrong, with no error)
        back = os.path.join(tmp, 'back.png')
        subprocess.run([opj['opj_decompress'], '-i', jp2, '-o', back],
                       check=True, stdout=subprocess.DEVNULL)
        with Image.open(back) as decoded:
            decoded.load()
            if decoded.mode != canvas.mode or decoded.tobytes() != canvas.tobytes():
                sys.exit(f'{path}: the JPEG2000 does not decode to the heights it was made from')
        os.remove(back)
        os.remove(png)
        with zipfile.ZipFile(path + '.part', 'w', zipfile.ZIP_STORED) as z:
            z.write(jp2, 'terrain.jp2')
            z.writestr('terrain.j2w', world_file(box, per_degree))
    os.replace(path + '.part', path)


def fixture(path):
    """A degree of terrain, 6-7 E and 46-47 N at 9 arc seconds, whose height
    in metres is 1000 + 800 * (longitude - 6) + 400 * (latitude - 46): the
    file of test/src/TestTerrainFile.cpp, which the core must read as this."""
    per_degree = FINEST // 3
    canvas = Image.new('I;16', (per_degree, per_degree))
    pixels = canvas.load()
    for y in range(per_degree):
        for x in range(per_degree):
            lon = 6 + (x + 0.5) / per_degree
            lat = 47 - (y + 0.5) / per_degree
            pixels[x, y] = round(1000 + 800 * (lon - 6) + 400 * (lat - 46))
    write_xcm(canvas, [6, 46, 7, 47], per_degree, path)


def build(entry, out, cache, jobs=8):
    box, step = entry['bbox'], entry['step']
    per_degree = FINEST // step
    width, height = round((box[2] - box[0]) * per_degree), round((box[3] - box[1]) * per_degree)
    os.makedirs(cache, exist_ok=True)
    os.makedirs(out, exist_ok=True)
    cells = [(lat, lon) for lat in range(box[1], box[3]) for lon in range(box[0], box[2])]
    # the sea (no tile) stays 0
    canvas = Image.new('I;16', (width, height))
    start, found = time.time(), 0
    with concurrent.futures.ThreadPoolExecutor(jobs) as pool:
        for (lat, lon), path in zip(cells, pool.map(lambda c: fetch_tile(cache, *c), cells)):
            if path is None:
                continue
            found += 1
            canvas.paste(tile_heights(path, per_degree),
                         ((lon - box[0]) * per_degree, (box[3] - lat - 1) * per_degree))
    print(f"{entry['name']}: {found} of {len(cells)} tiles, {width}x{height} samples, "
          f'{time.time() - start:.0f} s', file=sys.stderr)
    target = os.path.join(out, entry['name'] + '.xcm')
    write_xcm(canvas, box, per_degree, target)
    print(f"{target}: {os.path.getsize(target)} bytes, {time.time() - start:.0f} s",
          file=sys.stderr)
    return target


# --- the index -----------------------------------------------------------------

def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def index(folder, plan_areas):
    areas = {a['name']: a for a in plan_areas}
    files = []
    for name in sorted(os.listdir(folder)):
        if not name.endswith('.xcm') or name[:-4] not in areas:
            continue
        a = areas[name[:-4]]
        path = os.path.join(folder, name)
        files.append({
            'name': a['name'], 'title': a['title'], 'url': name,
            'size': os.path.getsize(path), 'sha256': sha256(path),
            'date': DATA_DATE, 'bbox': a['bbox'],
            # the arc seconds between two samples
            'resolution': 3 * a['step'],
            'countries': a['countries'],
            # the country's own file, for the phone's country (not Reunion's)
            'main': a['main'],
        })
    return {'terrain': files}


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('plan', help="the files to make, from map_regions.py geofabrik's folder")
    p.add_argument('work')
    p = sub.add_parser('build', help='one file of the plan')
    p.add_argument('plan')
    p.add_argument('name', help="the file's name in the plan, e.g. terrain-france")
    p.add_argument('out')
    p.add_argument('--cache', default='dem')
    p.add_argument('--jobs', type=int, default=8)
    p = sub.add_parser('fixture', help="the synthetic file of the core's test")
    p.add_argument('output')
    p = sub.add_parser('index', help='write terrain.json for a folder of files')
    p.add_argument('folder')
    p.add_argument('--plan', required=True)
    p = sub.add_parser('merge', help='several terrain.json as one')
    p.add_argument('indexes', nargs='+')
    p.add_argument('--previous', help='the published index: its files the new ones lack stay')
    args = parser.parse_args()

    if args.command == 'plan':
        result = plan(args.work)
        print(f"{len(result['areas'])} files, {len(result['skipped'])} regions too big",
              file=sys.stderr)
    elif args.command == 'build':
        with open(args.plan) as f:
            entry = next((a for a in json.load(f)['areas'] if a['name'] == args.name), None)
        if entry is None:
            sys.exit(f'{args.name}: not in the plan')
        build(entry, args.out, args.cache, args.jobs)
        return
    elif args.command == 'fixture':
        fixture(args.output)
        return
    elif args.command == 'index':
        with open(args.plan) as f:
            result = index(args.folder, json.load(f)['areas'])
    else:
        files = []
        for path in args.indexes:
            with open(path) as f:
                files += json.load(f)['terrain']
        if args.previous and os.path.exists(args.previous):
            names = {x['name'] for x in files}
            with open(args.previous) as f:
                files += [x for x in json.load(f)['terrain'] if x['name'] not in names]
        result = {'terrain': sorted(files, key=lambda x: x['name'])}
    json.dump(result, sys.stdout, ensure_ascii=False, separators=(',', ':'))
    sys.stdout.write('\n')


if __name__ == '__main__':
    main()
