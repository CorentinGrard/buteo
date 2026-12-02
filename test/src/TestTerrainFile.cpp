// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

/**
 * The terrain files Buteo makes from the Copernicus DEM
 * (mobile/tools/terrain_regions.py): the core opens one like XCSoar's
 * own maps and finds every height where the file's world file says.
 *
 * test/data/terrain-gradient.xcm is a degree of terrain (6..7 E,
 * 46..47 N) whose height in metres is
 * 1000 + 800 * (longitude - 6) + 400 * (latitude - 46), made by
 * `terrain_regions.py fixture test/data/terrain-gradient.xcm`.
 */

#include "Terrain/RasterTerrain.hpp"
#include "Operation/Operation.hpp"
#include "Geo/GeoPoint.hpp"
#include "system/Path.hpp"

#include "TestUtil.hpp"

#include <cmath>

static double
Expected(double longitude, double latitude)
{
  return 1000 + 800 * (longitude - 6) + 400 * (latitude - 46);
}

/**
 * Whether the terrain has the height of the file at the point, to
 * within a sample: it steps the height by 2 m east and 1 m north.
 */
static bool
HeightIs(const RasterTerrain &terrain, double longitude, double latitude)
{
  const auto height =
    terrain.GetTerrainHeight(GeoPoint(Angle::Degrees(longitude),
                                      Angle::Degrees(latitude)));
  return !height.IsSpecial() &&
    std::abs(height.GetValue() - Expected(longitude, latitude)) <= 4;
}

int main()
{
  plan_tests(9);

  NullOperationEnvironment operation;
  const auto terrain =
    RasterTerrain::OpenTerrain(nullptr, Path("test/data/terrain-gradient.xcm"),
                               operation);
  ok1(terrain != nullptr);
  if (terrain == nullptr)
    return exit_status();

  /* the world file puts the file's north-west corner at 6 E, 47 N */
  const GeoPoint center = terrain->GetTerrainCenter();
  ok1(equals(center.longitude.Degrees(), 6.5, 0.01));
  ok1(equals(center.latitude.Degrees(), 46.5, 0.01));

  for (unsigned i = 0; i < 20 && terrain->UpdateTiles(center, 100000); ++i) {}

  /* each corner differs, so that a mirrored or shifted file shows */
  ok1(HeightIs(*terrain, 6.1, 46.1));
  ok1(HeightIs(*terrain, 6.9, 46.1));
  ok1(HeightIs(*terrain, 6.1, 46.9));
  ok1(HeightIs(*terrain, 6.9, 46.9));
  ok1(HeightIs(*terrain, 6.5, 46.5));

  /* none outside the file */
  ok1(terrain->GetTerrainHeight(GeoPoint(Angle::Degrees(7.5),
                                         Angle::Degrees(46.5))).IsSpecial());

  return exit_status();
}
