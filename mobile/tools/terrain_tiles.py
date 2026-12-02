#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""The terrain tiles for Buteo's map server (mobile/docs/DECISIONS.md D44).

The phone fetches the terrain of a flight as tiles, like the vector map's,
and joins them into the one map file (.xcm) the core reads.  It does not
encode anything: a tile here is a tile part of a JPEG2000 code stream, which
becomes a part of another stream with its number changed.

The grid is the world's: TILE samples of 3 arc seconds a side, counted from
180 W, 90 N.  A block is BLOCK tiles a side, one PMTiles file with each
tile at zoom 11 (the grid's numbers fit in it; they are not map tiles),
gzipped.  A tile that is all sea is not in its block: within a block, no
tile is the sea, at 0 m.  Outside the blocks nothing is known.

1. The blocks of a box, west south east north:

     terrain_tiles.py plan -11 35 20 56

2. Each block, from the Copernicus DEM's 90 m tiles (downloaded into
   --cache, 1 degree each, 3-5 MB):

     terrain_tiles.py build 13-3 out --cache dem

3. The index of the folder:

     terrain_tiles.py index out > terrain-tiles.json

   Several indexes become one with "merge".

It needs Pillow (12.3 is the one tried), and
opj_compress and opj_decompress of OpenJPEG (Debian: libopenjp2-tools):
Pillow's own JPEG2000 writer corrupts a 16 bit image as soon as it is
tiled (Pillow 12.3 with OpenJPEG 2.5.4 reads back the tiles after the
first column wrong), and the core needs it tiled.  Each file is decoded
again and compared with the heights it was made from.

Contains Copernicus data: "Produced using Copernicus WorldDEM-90
(c) DLR e.V. 2010-2014 and (c) Airbus Defence and Space GmbH 2014-2018
provided under COPERNICUS by the European Union and ESA; all rights
reserved" (the licence asks for this notice with data that was adapted,
as it is here; Buteo shows it in its menu, under the map's credit).
"""
import argparse
import concurrent.futures
import gzip
import hashlib
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile

from PIL import Image, ImageMath

import map_regions

Image.MAX_IMAGE_PIXELS = None

# the Copernicus DEM GLO-90 on AWS' open data: 3 arc second tiles of one
# degree, named by their south-west corner
TILE_URL = ('https://copernicus-dem-90m.s3.amazonaws.com/'
            'Copernicus_DSM_COG_30_{ns}{lat:02d}_00_{ew}{lon:03d}_00_DEM/'
            'Copernicus_DSM_COG_30_{ns}{lat:02d}_00_{ew}{lon:03d}_00_DEM.tif')
# samples to a degree at the finest step: 3 arc seconds
FINEST = 1200
# JPEG2000 as XCSoar's own maps: 256 pixel tiles, 6 resolutions (5 levels),
# 64 pixel code blocks, lossless
TILE = 256
LEVELS = 6
CODE_BLOCK = 64
# tiles a side of a block: a file of 100 MB at most
BLOCK = 64
# the grid's columns and rows; its last column goes over 180 E
COLUMNS = math.ceil(360 * FINEST / TILE)
ROWS = math.ceil(180 * FINEST / TILE)
# the zoom the tiles have in the PMTiles file
ZOOM = 11
# the day of this way of making them
DATA_DATE = '2026-12-02'
# tile rows encoded together
STRIP = 8

# what every stream joined from the tiles has, here and in TerrainTiles.kt
COD = bytes.fromhex('ff52000c00000001000504040001')
QCD = bytes.fromhex('ff5c00134080888890888890888890888890888890')
# a tile whose every sample is 32768: "no terrain" for the core
VOID = bytes.fromhex('ff90000a0000000000140001ff93808080808080')
# a tile of 0 m
SEA = bytes.fromhex('ff90000a00000000001c0001ff93dff89028115054a3718080808080')


# --- the Copernicus DEM --------------------------------------------------------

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


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


# --- JPEG2000 ------------------------------------------------------------------

def opj(tool):
    found = os.environ.get(tool.upper()) or shutil.which(tool)
    if found is None:
        sys.exit(f'{tool} not found (apt install libopenjp2-tools, or set {tool.upper()})')
    return found


def parse(jp2):
    """The markers of the main header by their code, the tile parts by tile."""
    i = jp2.index(b'jp2c') + 4
    if jp2[i:i + 2] != b'\xff\x4f':
        raise ValueError('no code stream')
    j, markers, parts = i + 2, {}, []
    while jp2[j:j + 2] != b'\xff\x90':
        n = 2 + struct.unpack('>H', jp2[j + 2:j + 4])[0]
        markers[jp2[j + 1]] = jp2[j:j + n]
        j += n
    while jp2[j:j + 2] == b'\xff\x90':
        number, length, part, count = struct.unpack('>HIBB', jp2[j + 4:j + 12])
        if (number, part, count) != (len(parts), 0, 1):
            raise ValueError(f'tile part {part} of {count} of tile {number}')
        # the number it has alone: 0
        parts.append(jp2[j:j + 4] + b'\0\0' + jp2[j + 6:j + length])
        j += length
    if jp2[j:j + 2] != b'\xff\xd9':
        raise ValueError('no end')
    return markers, parts


def encode(image):
    """The tile parts of an image, row by row, checked by decoding it."""
    with tempfile.TemporaryDirectory() as tmp:
        raw, jp2, back = (os.path.join(tmp, n) for n in ('in.rawl', 'out.jp2', 'back.rawl'))
        heights = image.tobytes()
        with open(raw, 'wb') as f:
            f.write(heights)
        subprocess.run([opj('opj_compress'), '-i', raw, '-F', f'{image.width},{image.height},1,16,u',
                        '-o', jp2, '-t', f'{TILE},{TILE}', '-n', str(LEVELS),
                        '-b', f'{CODE_BLOCK},{CODE_BLOCK}'],
                       check=True, stdout=subprocess.DEVNULL)
        subprocess.run([opj('opj_decompress'), '-i', jp2, '-o', back],
                       check=True, stdout=subprocess.DEVNULL)
        with open(back, 'rb') as f:
            if f.read() != heights:
                sys.exit('the JPEG2000 does not decode to the heights it was made from')
        with open(jp2, 'rb') as f:
            markers, parts = parse(f.read())
    # the phone writes these
    if markers[0x52] != COD or markers[0x5c] != QCD:
        sys.exit('the encoder has other parameters than the phone writes')
    return parts


def join(tiles, width, height):
    """The JP2 file of width x height tiles: tiles[(x, y)], else no terrain.
    TerrainTiles.kt does the same."""
    out = bytearray(b'\xff\x4f')
    w, h = width * TILE, height * TILE
    out += struct.pack('>HHHIIIIIIIIHBBB', 0xff51, 41, 0, w, h, 0, 0, TILE, TILE, 0, 0, 1, 15, 1, 1)
    out += COD + QCD
    for y in range(height):
        for x in range(width):
            part = tiles.get((x, y), VOID)
            out += part[:4] + struct.pack('>H', y * width + x) + part[6:]
    out += b'\xff\xd9'
    header = (struct.pack('>I4sIIHBBBB', 22, b'ihdr', h, w, 1, 15, 7, 0, 0) +
              struct.pack('>I4sBBBI', 15, b'colr', 1, 0, 0, 17))
    return (b'\0\0\0\x0cjP  \r\n\x87\n' + b'\0\0\0\x14ftypjp2 \0\0\0\0jp2 ' +
            struct.pack('>I4s', 8 + len(header), b'jp2h') + header +
            struct.pack('>I4s', 8 + len(out), b'jp2c') + bytes(out))


# --- the blocks -------------------------------------------------------------------

def columns(block):
    """The block's first tile, and its tiles each way."""
    bx, by = block
    x, y = bx * BLOCK, by * BLOCK
    return x, y, min(BLOCK, COLUMNS - x), min(BLOCK, ROWS - y)


def bounds(x, y, width, height):
    """West, south, east, north of tiles."""
    degrees = TILE / FINEST
    return [x * degrees - 180, 90 - (y + height) * degrees,
            (x + width) * degrees - 180, 90 - y * degrees]


def plan(west, south, east, north):
    step = BLOCK * TILE / FINEST
    return [f'{bx}-{by}'
            for by in range(int((90 - north) / step), math.ceil((90 - south) / step))
            for bx in range(int((west + 180) / step), math.ceil((east + 180) / step))]


def strip_heights(x, y, width, height, paths):
    """The heights of tiles, from the DEM's degrees in paths[(lat, lon)]."""
    left, top = x * TILE, y * TILE
    image = Image.new('I;16', (width * TILE, height * TILE))
    for lat, lon in degrees_of(x, y, width, height):
        path = paths.get((lat, lon))
        if path is not None:
            image.paste(tile_heights(path, FINEST),
                        ((lon + 180) * FINEST - left, (89 - lat) * FINEST - top))
    return image


def degrees_of(x, y, width, height):
    west, south, east, north = bounds(x, y, width, height)
    return [(lat, lon) for lat in range(math.floor(south), math.ceil(north))
            for lon in range(math.floor(west), math.ceil(min(east, 180)))]


class Header:
    """What map_regions.write_pmtiles reads of the file a region is cut from."""
    min_zoom = ZOOM
    # gzip tiles, of a type of their own; the centre's zoom
    header = {15: 2, 16: 0, 23: ZOOM}


def build(name, out, cache, jobs=8):
    block = tuple(int(n) for n in name.split('-'))
    x, y, width, height = columns(block)
    os.makedirs(cache, exist_ok=True)
    os.makedirs(out, exist_ok=True)
    cells = degrees_of(x, y, width, height)
    with concurrent.futures.ThreadPoolExecutor(jobs) as pool:
        paths = dict(zip(cells, pool.map(lambda c: fetch_tile(cache, *c), cells)))
    tiles = []
    for row in range(0, height, STRIP):
        rows = min(STRIP, height - row)
        if not any(paths[c] for c in degrees_of(x, y + row, width, rows)):
            continue
        parts = encode(strip_heights(x, y + row, width, rows, paths))
        for i, part in enumerate(parts):
            if part != SEA:
                tiles.append((map_regions.tile_id(ZOOM, x + i % width, y + row + i // width),
                              gzip.compress(part, compresslevel=1, mtime=0)))
    tiles.sort()
    path = os.path.join(out, f'terrain-tiles-{name}.pmtiles')
    # the key of the day, as the vector map's regions have it
    _, size = map_regions.write_pmtiles(
        path, Header, tiles, bounds(x, y, width, height), ZOOM,
        {'name': 'Buteo terrain', 'planetiler:osm:osmosisreplicationtime': DATA_DATE + 'T00:00:00Z'})
    print(f'{path}: {len(tiles)} of {width * height} tiles, {size} bytes', file=sys.stderr)


def index(folder):
    blocks = []
    for file in sorted(os.listdir(folder)):
        if not (file.startswith('terrain-tiles-') and file.endswith('.pmtiles')):
            continue
        name = file[:-len('.pmtiles')]
        x, y, width, height = columns(tuple(int(n) for n in name.split('-')[2:]))
        path = os.path.join(folder, file)
        blocks.append({'name': name, 'url': file, 'size': os.path.getsize(path),
                       'sha256': sha256(path), 'date': DATA_DATE,
                       'x': x, 'y': y, 'width': width, 'height': height})
    return {'blocks': blocks}


# --- the tests' file -----------------------------------------------------------------

# where the fixture is: the tile of 6 E, 47 N and its neighbours
FIXTURE = (872, 201)


def fixture(path):
    """Six tiles by five with no terrain in the corners, whose height in metres
    is 1000 + 800 * (longitude - 6) + 400 * (latitude - 46) (and one of sea):
    test/src/TestTerrainFile.cpp and TerrainTilesTest.kt; the parts beside it."""
    x0, y0 = FIXTURE
    width, height = 6, 5
    west, _, _, north = bounds(x0, y0, width, height)
    image = Image.new('I;16', (width * TILE, height * TILE))
    pixels = image.load()
    for y in range(image.height):
        lat = north - (y + 0.5) / FINEST
        for x in range(image.width):
            pixels[x, y] = round(1000 + 800 * (west + (x + 0.5) / FINEST - 6) + 400 * (lat - 46))
    parts = encode(image)
    tiles = {(i % width, i // width): p for i, p in enumerate(parts)}
    for corner in ((0, 0), (5, 0), (0, 4), (5, 4)):
        del tiles[corner]
    tiles[(3, 4)] = SEA
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_STORED) as z:
        def put(name, data):
            # the same file at each run
            z.writestr(zipfile.ZipInfo(name), data)
        put('terrain.jp2', join(tiles, width, height))
        put('terrain.j2w', world_file([west, 0, 0, north], FINEST))
        for (x, y), part in sorted(tiles.items()):
            put(f'part/{x0 + x}-{y0 + y}', part)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('plan', help='the blocks of a box')
    p.add_argument('box', nargs=4, type=float, metavar=('WEST', 'SOUTH', 'EAST', 'NORTH'))
    p = sub.add_parser('build', help='one block')
    p.add_argument('name', help='as plan lists it, e.g. 13-3')
    p.add_argument('out')
    p.add_argument('--cache', default='dem')
    p.add_argument('--jobs', type=int, default=8)
    p = sub.add_parser('index', help='write terrain-tiles.json for a folder of blocks')
    p.add_argument('folder')
    p = sub.add_parser('merge', help='several terrain-tiles.json as one')
    p.add_argument('indexes', nargs='+')
    p.add_argument('--previous', help='the published index: its blocks the new ones lack stay')
    p = sub.add_parser('fixture', help="the synthetic file of the tests")
    p.add_argument('output')
    args = parser.parse_args()

    if args.command == 'plan':
        result = plan(*args.box)
    elif args.command == 'build':
        build(args.name, args.out, args.cache, args.jobs)
        return
    elif args.command == 'fixture':
        fixture(args.output)
        return
    elif args.command == 'index':
        result = index(args.folder)
    else:
        blocks = {}
        for path in ([args.previous] if args.previous and os.path.exists(args.previous) else []) + args.indexes:
            with open(path) as f:
                blocks.update((b['name'], b) for b in json.load(f)['blocks'])
        result = {'blocks': sorted(blocks.values(), key=lambda b: b['name'])}
    json.dump(result, sys.stdout, separators=(',', ':'))
    sys.stdout.write('\n')


if __name__ == '__main__':
    main()
