#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Lists XCSoar's commits since the fork (D51) that touch the code Buteo
# shares with it, to pick fixes from before a release.
#
# Usage:  mobile/tools/upstream-watch.sh [--all]
#
# Leaves out what was already taken (`git cherry-pick -x` writes
# "cherry picked from commit <sha>") and what is in
# mobile/tools/upstream-skipped.txt ("<sha> <reason>", one a line).
# --all lists those too, marked.
#
# Take a fix:  git cherry-pick -x <sha>
# Pass on it:  echo "<sha> <why>" >> mobile/tools/upstream-skipped.txt

set -eu

# The last upstream commit merged into Buteo (2026-11-30, merged
# 2026-12-05).
FORK_POINT=8f2d6ac0e3

top=$(git rev-parse --show-toplevel)
skipped="$top/mobile/tools/upstream-skipped.txt"
all=0
[ "${1:-}" = "--all" ] && all=1

git fetch -q upstream master

taken=$(git log --format=%b HEAD |
        sed -n 's/.*cherry picked from commit \([0-9a-f]*\).*/\1/p')

# Buteo's own screens replace these, and packaging, docs and upstream's
# translations are XCSoar's own.
git log --no-merges --reverse --format='%H %ad %s' --date=short \
    "$FORK_POINT..upstream/master" -- \
    src lib build/python android/src \
    ':!src/Dialogs' ':!src/MapWindow' ':!src/Renderer' ':!src/ui' \
    ':!src/Menu' ':!src/Form' ':!src/Widget' ':!src/InfoBoxes' \
    ':!src/Look' ':!src/Gauge' ':!src/PageActions*' ':!src/Pages*' \
    ':!src/Input' ':!src/CrossSection' ':!src/FlightStatistics*' \
    ':!src/Kobo' |
while read -r sha date subject; do
  short=$(echo "$sha" | cut -c1-10)
  mark=""
  if echo "$taken" | grep -q "^$sha"; then
    mark="[taken] "
  elif [ -f "$skipped" ] && grep -q "^$short" "$skipped"; then
    mark="[skipped] "
  fi
  if [ -z "$mark" ] || [ "$all" = 1 ]; then
    echo "$short $date $mark$subject"
  fi
done
