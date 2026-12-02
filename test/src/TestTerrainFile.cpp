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

/**
 * test/data/terrain-tiles.xcm: tiles of the world's grid joined into
 * one file, without terrain in its corners
 * (`terrain_tiles.py fixture test/data/terrain-tiles.xcm`; Buteo's
 * TerrainTilesTest joins the same bytes).
 */
static void
TestTiles()
{
  NullOperationEnvironment operation;
  const auto terrain =
    RasterTerrain::OpenTerrain(nullptr, Path("test/data/terrain-tiles.xcm"),
                               operation);
  ok1(terrain != nullptr);
  if (terrain == nullptr) {
    skip(11, 0, "no terrain");
    return;
  }

  /* 6 by 5 tiles of 256 samples at 3 arc seconds */
  constexpr double tile = 256. / 1200, west = 872 * tile - 180,
    north = 90 - 201 * tile;
  const auto height = [&](double x, double y) {
    return terrain->GetTerrainHeight(GeoPoint(Angle::Degrees(west + x * tile),
                                              Angle::Degrees(north - y * tile)));
  };
  const auto has_gradient = [&](double x, double y) {
    return HeightIs(*terrain, west + x * tile, north - y * tile);
  };

  /* also from the overview, before the tiles load */
  ok1(height(0.5, 0.5).IsInvalid());

  for (unsigned i = 0; i < 20 &&
         terrain->UpdateTiles(terrain->GetTerrainCenter(), 100000); ++i) {}

  ok1(has_gradient(1.5, 0.5));
  ok1(has_gradient(2.5, 2.5));
  ok1(has_gradient(5.5, 3.2));
  ok1(has_gradient(0.2, 2.9));

  /* the sea is there; no terrain is not the sea */
  ok1(!height(3.5, 4.5).IsSpecial() && height(3.5, 4.5).GetValue() == 0);
  ok1(height(0.5, 0.5).IsInvalid());
  ok1(height(5.5, 0.5).IsInvalid());
  ok1(height(0.5, 4.5).IsInvalid());

  /* a glider over no terrain within the file is not blocked by it, as
     it is not beyond the file's edge; over terrain, the rise east is
     in the way */
  const auto place = [&](double x, double y) {
    return GeoPoint(Angle::Degrees(west + x * tile),
                    Angle::Degrees(north - y * tile));
  };
  const RasterTerrain::Lease map{*terrain};
  ok1(!map->FirstIntersection(place(0.5, 0.5), 1500, place(0.5, 1.5), 500,
                              1000, 10000, 100).location.IsValid());
  ok1(map->FirstIntersection(place(1.5, 2.5), 1000, place(4.5, 2.5), 500,
                             500, 10000, 100).location.IsValid());
}

int main()
{
  plan_tests(21);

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

  TestTiles();

  return exit_status();
}
