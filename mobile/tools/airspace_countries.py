#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright The XCSoar Project

"""
Where each country's airspace is, for the app to choose the files of a
flight: the degree cells that the zones of OpenAIP's national files
touch (the boxes in XCSoar's repository are too coarse: the United
States' goes around the world).

  airspace_countries.py FOLDER > app/src/main/assets/airspace-countries.txt

FOLDER holds <cc>_asp_v2.txt of every country, from
https://storage.openaip.net/openaip-system-exports/ .  Output, one line
a country: its code, then runs of cells "south:west..east" (degrees, the
cells' south-west corners, both ends included).
"""

import math
import os
import re
import sys

COORDINATE = re.compile(r'\s*([\d:.]+)\s*([NS])\s*,?\s*([\d:.]+)\s*([EW])')


def coordinate(text):
    m = COORDINATE.match(text)
    if not m:
        raise ValueError(f'not a coordinate: {text}')

    def degrees(t):
        return sum(float(x) / 60 ** i for i, x in enumerate(t.split(':')))

    return (degrees(m[1]) * (1 if m[2] == 'N' else -1),
            degrees(m[3]) * (1 if m[4] == 'E' else -1))


def cell(lat, lon):
    return math.floor(lat), (math.floor(lon) + 180) % 360 - 180


def circle_cells(center, miles):
    """The cells of a circle's box."""
    d = miles / 60
    dl = d / max(0.05, math.cos(math.radians(center[0])))
    return {cell(a, b)
            for a in range(math.floor(center[0] - d), math.floor(center[0] + d) + 1)
            for b in range(math.floor(center[1] - dl), math.floor(center[1] + dl) + 1)}


def polygon_cells(points):
    """The cells a polygon's edges cross and those inside."""
    # no jump at 180 degrees
    ring = [points[0]]
    for lat, lon in points[1:] + points[:1]:
        lon += 360 * round((ring[-1][1] - lon) / 360)
        ring.append((lat, lon))

    result = set()
    for (a, b), (c, d) in zip(ring, ring[1:]):
        n = int(max(abs(a - c), abs(b - d)) * 8) + 1
        for i in range(n + 1):
            result.add(cell(a + (c - a) * i / n, b + (d - b) * i / n))
    latitudes = [p[0] for p in ring]
    for south in range(math.floor(min(latitudes)), math.floor(max(latitudes)) + 1):
        y = south + 0.5
        crossings = sorted(q + (y - p) * (s - q) / (r - p)
                           for (p, q), (r, s) in zip(ring, ring[1:])
                           if (p > y) != (r > y))
        for west, east in zip(crossings[::2], crossings[1::2]):
            for lon in range(math.floor(west), math.floor(east) + 1):
                result.add(cell(south, lon))
    return result


def file_cells(path):
    result = set()
    points = []
    center = None
    with open(path, encoding='utf-8', errors='replace') as f:
        for line in f:
            line = line.strip()
            if line.startswith('AC'):
                if points:
                    result |= polygon_cells(points)
                points = []
            elif re.match(r'V\s+X', line):
                center = coordinate(line.split('=', 1)[1])
            elif line.startswith('DP'):
                points.append(coordinate(line[2:]))
            elif line.startswith('DC'):
                result |= circle_cells(center, float(line[2:].split()[0]))
            elif line.startswith('DA'):
                result |= circle_cells(center, float(line[2:].split(',')[0]))
            elif line.startswith('DB'):
                a, b = map(coordinate, line[2:].split(',')[:2])
                points += [a, b]
                result |= circle_cells(center, 60 * math.hypot(
                    a[0] - center[0],
                    (a[1] - center[1]) * math.cos(math.radians(center[0]))))
    if points:
        result |= polygon_cells(points)
    return result


def runs(cells):
    result = []
    for south, west in sorted(cells):
        if result and result[-1][0] == south and result[-1][2] == west - 1:
            result[-1][2] = west
        else:
            result.append([south, west, west])
    return ' '.join(f'{s}:{w}..{e}' for s, w, e in result)


def main():
    if len(sys.argv) != 2 or sys.argv[1] in ('-h', '--help'):
        print(__doc__.strip())
        return
    print('# made by tools/airspace_countries.py from OpenAIP (CC BY-NC 4.0)')
    for name in sorted(os.listdir(sys.argv[1])):
        m = re.fullmatch(r'([a-z]{2})_asp_v2\.txt', name)
        if not m:
            continue
        cells = file_cells(os.path.join(sys.argv[1], name))
        if not cells:
            sys.exit(f'{name}: no zones')
        print(m[1], runs(cells))


if __name__ == '__main__':
    main()
