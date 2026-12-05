// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

/*
 * Contract tests (L1) for the C API in core/api/xcsoar_core.h.  Uses
 * only the public API, like the Kotlin binding does.
 *
 * Run from the source root (it reads test/data).
 */

#include "xcsoar_core.h"
#include "InfoBoxes/Content/Type.hpp"
#include "TestUtil.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <limits>
#include <mutex>
#include <set>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include <fmt/format.h>

static constexpr const char *DATA_PATH = "output/test/TestCoreApi";
static constexpr const char *FLIGHT = "test/data/01lz1hq1.igc";
static constexpr const char *AIRSPACE = "test/data/AirspaceAus-DAA.txt";
static constexpr const char *MAP = "test/data/benalla9.xcm";

struct Recorder {
  std::mutex mutex;
  std::vector<xcs_flight_snapshot> snapshots;
  std::vector<uint32_t> gce;
  std::set<std::thread::id> callback_threads;
  unsigned replay_finished = 0;

  /* the replayed flight's analysis, with XCS_EVENT_REPLAY_FINISHED */
  std::string replay_analysis;

  void Clear() {
    const std::lock_guard lock{mutex};
    snapshots.clear();
    gce.clear();
    replay_finished = 0;
    replay_analysis.clear();
  }

  bool HasEvent(uint32_t code) {
    const std::lock_guard lock{mutex};
    for (auto c : gce)
      if (c == code)
        return true;
    return false;
  }
};

static void
OnSnapshot(void *ctx, const xcs_flight_snapshot *snapshot)
{
  auto &r = *static_cast<Recorder *>(ctx);
  const std::lock_guard lock{r.mutex};
  r.snapshots.push_back(*snapshot);
  r.callback_threads.insert(std::this_thread::get_id());
}

static void
OnEvent(void *ctx, const xcs_event *event)
{
  auto &r = *static_cast<Recorder *>(ctx);
  const std::lock_guard lock{r.mutex};
  r.callback_threads.insert(std::this_thread::get_id());
  if (event->type == XCS_EVENT_GLIDE_COMPUTER)
    r.gce.push_back(event->code);
  else if (event->type == XCS_EVENT_REPLAY_FINISHED) {
    ++r.replay_finished;
    if (event->detail != nullptr)
      r.replay_analysis = event->detail;
  }
}

static xcs_config
MakeConfig(Recorder &recorder) noexcept
{
  xcs_config config{};
  config.struct_size = sizeof(config);
  config.api_version = XCS_API_VERSION;
  config.data_path = DATA_PATH;
  config.on_snapshot = OnSnapshot;
  config.on_event = OnEvent;
  config.callback_ctx = &recorder;
  config.flags = XCS_CONFIG_NO_DEVICES;
  return config;
}

static void
TestCreateArguments(Recorder &recorder)
{
  xcs_core *core = nullptr;
  auto config = MakeConfig(recorder);

  ok1(xcs_api_version() == XCS_API_VERSION);
  ok1(xcs_create(nullptr, &core) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_create(&config, nullptr) == XCS_ERROR_INVALID_ARGUMENT);

  config.api_version = XCS_API_VERSION + 1;
  ok1(xcs_create(&config, &core) == XCS_ERROR_INVALID_ARGUMENT);
  config.api_version = XCS_API_VERSION;

  config.struct_size = 4;
  ok1(xcs_create(&config, &core) == XCS_ERROR_INVALID_ARGUMENT);
  config.struct_size = sizeof(config);

  config.data_path = "";
  ok1(xcs_create(&config, &core) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(core == nullptr);

  /* NULL arguments of the other functions */
  ok1(xcs_start(nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_stop(nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  xcs_destroy(nullptr);
}

static void
TestNotStarted(xcs_core *core)
{
  xcs_flight_snapshot s{};
  s.struct_size = sizeof(s);

  ok1(xcs_stop(core) == XCS_ERROR_STATE);
  ok1(xcs_set_mac_cready(core, 1) == XCS_ERROR_STATE);
  ok1(xcs_set_ballast(core, 0) == XCS_ERROR_STATE);
  ok1(xcs_set_bugs(core, 1) == XCS_ERROR_STATE);
  ok1(xcs_set_qnh(core, 1013) == XCS_ERROR_STATE);
  {
    char buffer[64];
    size_t length;
    ok1(xcs_planes_list(core, buffer, sizeof(buffer), &length) == XCS_ERROR_STATE);
    ok1(xcs_weglide_upload(core, FLIGHT, buffer, sizeof(buffer), &length) == XCS_ERROR_STATE);
  }
  {
    char buffer[16];
    size_t length;
    ok1(xcs_get_analysis(core, buffer, sizeof(buffer), &length) == XCS_ERROR_STATE);
  }
  ok1(xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0) == XCS_ERROR_STATE);
  ok1(xcs_units_set(core, 2, 10) == XCS_ERROR_STATE);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO, 1) == XCS_ERROR_STATE);
  ok1(xcs_get_snapshot(core, &s) == XCS_ERROR_STATE);
  ok1(xcs_replay_run(core, FLIGHT, 60, nullptr) == XCS_ERROR_STATE);
  ok1(xcs_replay_set_time_scale(core, 0) == XCS_ERROR_STATE);
  ok1(xcs_replay_fast_forward(core, 600) == XCS_ERROR_STATE);
  ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, AIRSPACE) == XCS_ERROR_STATE);

  char buffer[64];
  size_t length;
  ok1(xcs_get_data_status(core, buffer, sizeof(buffer), &length)
      == XCS_ERROR_STATE);
}

static std::string
DataStatus(xcs_core *core)
{
  char buffer[8192];
  size_t length = 0;
  if (xcs_get_data_status(core, buffer, sizeof(buffer), &length) != XCS_OK ||
      length != std::strlen(buffer))
    return {};
  return buffer;
}

/** The number after "count": in the section of @p section. */
static long
DataCount(const std::string &status, const char *section)
{
  const auto start = status.find(std::string{"\""} + section + "\":");
  if (start == std::string::npos)
    return -1;
  const auto count = status.find("\"count\":", start);
  if (count == std::string::npos)
    return -1;
  return std::strtol(status.c_str() + count + 8, nullptr, 10);
}

/** xcs_data_coverage(), or "" on error. */
static std::string
Coverage(xcs_core *core, const char *lines, double margin)
{
  char buffer[1024];
  size_t length = 0;
  if (xcs_data_coverage(core, lines, margin, buffer, sizeof(buffer),
                        &length) != XCS_OK || length != std::strlen(buffer))
    return {};
  return buffer;
}

/** The number after "key": in @p json, or -1. */
static long
JsonNumber(const std::string &json, const char *key)
{
  const std::string k = std::string{"\""} + key + "\":";
  const auto i = json.find(k);
  return i == std::string::npos ? -1
    : std::strtol(json.c_str() + i + k.size(), nullptr, 10);
}

/** xcs_map_features(), or "" on error. */
static std::string
Features(xcs_core *core, uint32_t which)
{
  std::string buffer(4096, '\0');
  size_t length = 0;
  auto status = xcs_map_features(core, which, buffer.data(), buffer.size(),
                                 &length);
  if (status == XCS_ERROR_INVALID_ARGUMENT && length >= buffer.size()) {
    buffer.resize(length + 1);
    status = xcs_map_features(core, which, buffer.data(), buffer.size(),
                              &length);
  }
  if (status != XCS_OK)
    return {};
  buffer.resize(length);
  return buffer;
}

static void
TestDataFiles(xcs_core *core)
{
  const auto airspace = std::filesystem::absolute(AIRSPACE).string();
  const auto map = std::filesystem::absolute(MAP).string();

  ok1(xcs_set_data_file(core, 0, airspace.c_str()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_data_file(core, 5, airspace.c_str()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, "\xff") == XCS_ERROR_INVALID_ARGUMENT);

  /* too small: nothing written, the needed length reported */
  char small[8] = "x";
  size_t length = 0;
  ok1(xcs_get_data_status(core, small, sizeof(small), &length)
      == XCS_ERROR_INVALID_ARGUMENT);
  ok1(length >= sizeof(small) && small[0] == 'x');

  ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, airspace.c_str()) == XCS_OK);
  auto status = DataStatus(core);
  ok1(status.find(airspace) != std::string::npos);
  ok1(DataCount(status, "airspace") > 0);

  ok1(xcs_set_data_file(core, XCS_DATA_MAP, map.c_str()) == XCS_OK);
  status = DataStatus(core);
  ok1(status.find("\"terrain\":true") != std::string::npos);
  ok1(DataCount(status, "waypoints") > 0);

  /* the same data as GeoJSON, for a map the app draws itself */
  const auto airspaces = Features(core, XCS_FEATURES_AIRSPACE);
  ok1(airspaces.starts_with("{\"type\":\"FeatureCollection\"") &&
      airspaces.find("\"type\":\"Polygon\"") != std::string::npos &&
      airspaces.find("\"base_m\":") != std::string::npos);
  const auto waypoints = Features(core, XCS_FEATURES_WAYPOINTS);
  ok1(waypoints.find("\"type\":\"Point\"") != std::string::npos &&
      waypoints.find("\"landable\":true") != std::string::npos);
  /* no fix now: no warning, no task; the trail is the earlier
     replay's */
  ok1(Features(core, XCS_FEATURES_AIRSPACE_STATE) == "[]");
  ok1(Features(core, XCS_FEATURES_TASK).find("\"features\":[]") !=
      std::string::npos);
  const auto trail = Features(core, XCS_FEATURES_TRAIL);
  ok1(trail.starts_with("{\"type\":\"FeatureCollection\""));
  /* its last two minutes: a part of it, ending where it ends */
  const auto recent = Features(core, XCS_FEATURES_TRAIL_RECENT);
  ok1(recent.starts_with("{\"type\":\"FeatureCollection\"") &&
      recent.size() <= trail.size() &&
      (recent.size() < 100 ||
       trail.ends_with(recent.substr(recent.size() - 60))));
  {
    char small[8];
    size_t length = 0;
    ok1(xcs_map_features(core, XCS_FEATURES_AIRSPACE, small, sizeof(small),
                         &length) == XCS_ERROR_INVALID_ARGUMENT &&
        length == airspaces.size());
    ok1(xcs_map_features(core, 99, small, sizeof(small), &length) ==
        XCS_ERROR_INVALID_ARGUMENT);
  }

  /* an airspace across 180 E goes on beyond it, not around the world */
  {
    const auto path =
      std::filesystem::absolute(DATA_PATH) / "across-180.txt";
    std::ofstream{path} << "AC R\nAN Across\nAL SFC\nAH FL200\n"
      "DP 16:00:00 S 179:30:00 E\nDP 16:00:00 S 179:30:00 W\n"
      "DP 17:00:00 S 179:30:00 W\nDP 17:00:00 S 179:30:00 E\n";
    ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, path.c_str()) == XCS_OK);
    const auto across = Features(core, XCS_FEATURES_AIRSPACE);
    ok1((across.find("[179.5") != std::string::npos) &&
        (across.find("[180.5") != std::string::npos) &&
        (across.find("[-179.5") == std::string::npos));
    /* with the map's own Auckland oceanic FIR */
    ok1(JsonNumber(Coverage(core, "[[[179.9,-16.5],[-179.9,-16.5]]]", 1000),
                   "airspace") == 2);
    ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, airspace.c_str()) ==
        XCS_OK);
  }

  /* the terrain's heights for the map's relief: the tile of zoom 10
     around Benalla (-36.55, 146.0), from about 150 m in the plain to
     the hills; the whole terrain at zoom 5; none in the Atlantic */
  {
    std::vector<int16_t> heights(64 * 64);
    ok1(xcs_terrain_tile(core, 21, 0, 0, 64, heights.data()) ==
        XCS_ERROR_INVALID_ARGUMENT &&
        xcs_terrain_tile(core, 10, 1024, 0, 64, heights.data()) ==
        XCS_ERROR_INVALID_ARGUMENT &&
        xcs_terrain_tile(core, 10, 927, 623, 0, heights.data()) ==
        XCS_ERROR_INVALID_ARGUMENT &&
        xcs_terrain_tile(core, 10, 927, 623, 513, heights.data()) ==
        XCS_ERROR_INVALID_ARGUMENT &&
        xcs_terrain_tile(core, 10, 927, 623, 64, nullptr) ==
        XCS_ERROR_INVALID_ARGUMENT);
    ok1(xcs_terrain_tile(core, 10, 927, 623, 64, heights.data()) == XCS_OK);
    const auto [low, high] = std::minmax_element(heights.begin(), heights.end());
    ok1(*low > 100 && *high < 2000 && *high - *low > 50);
    ok1(xcs_terrain_tile(core, 5, 28, 19, 64, heights.data()) == XCS_OK);
    ok1(xcs_terrain_tile(core, 10, 0, 0, 64, heights.data()) ==
        XCS_ERROR_FAILED);
  }

  /* the data along a flight, for the check before it: Benalla to the
     north-east within the terrain (143.8..147.7 E, 37.3..33.7 S), then
     out to sea, where it ends 10 km before its southern edge */
  {
    const char *const inside = "[[[146.0,-36.55],[146.3,-36.4]]]";
    const auto a = Coverage(core, inside, 10000);
    ok1(a.find("\"bounds\":[") != std::string::npos &&
        a.find("\"gap\"") == std::string::npos);
    ok1(JsonNumber(a, "airspace") > 0);
    ok1(JsonNumber(a, "landables") >= 1 &&
        JsonNumber(a, "waypoints") > JsonNumber(a, "landables"));
    ok1(JsonNumber(Coverage(core, inside, 30000), "waypoints") >
        JsonNumber(a, "waypoints"));

    const auto b = Coverage(core, "[[[146.0,-36.55],[150.0,-40.0]]]", 10000);
    ok1(b.find("\"gap\":[1.468") != std::string::npos &&
        b.find(",-3.727") != std::string::npos);
    /* a point alone */
    ok1(JsonNumber(Coverage(core, "[[[146.0,-36.55]]]", 10000), "waypoints") > 0);

    char buffer[256];
    size_t length = 99;
    bool refused = true;
    for (const char *lines : {"{}", "[[[146.0]]]", "[[[200,-36]]]", "[[\"x\"]]",
                              "[[[146,-36],[146,", "\xff"})
      refused = refused &&
        xcs_data_coverage(core, lines, 10000, buffer, sizeof(buffer),
                          &length) == XCS_ERROR_INVALID_ARGUMENT &&
        length == 0;
    ok1(refused &&
        xcs_data_coverage(core, inside, -1, buffer, sizeof(buffer),
                          &length) == XCS_ERROR_INVALID_ARGUMENT &&
        xcs_data_coverage(core, inside, 2e6, buffer, sizeof(buffer),
                          &length) == XCS_ERROR_INVALID_ARGUMENT &&
        xcs_data_coverage(core, nullptr, 10000, buffer, sizeof(buffer),
                          &length) == XCS_ERROR_INVALID_ARGUMENT);
  }

  {
    /* several files: all loaded */
    const auto count = DataCount(DataStatus(core), "airspace");
    const auto dir =
      std::filesystem::temp_directory_path() / "xcs-test-airspace";
    std::filesystem::create_directories(dir);
    std::string list;
    for (unsigned i = 0; i < 12; ++i) {
      const auto copy = dir / (std::to_string(i) + ".txt");
      std::filesystem::copy_file(
        airspace, copy, std::filesystem::copy_options::overwrite_existing);
      list += copy.string() + "|";
    }

    ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, list.c_str()) == XCS_OK);
    const auto many = DataStatus(core);
    ok1(many.find("11.txt") != std::string::npos &&
        /* the map's own airspaces are counted once */
        DataCount(many, "airspace") > 10 * count &&
        (DataCount(many, "airspace") - count) % 11 == 0);

    /* too long for the profile: refused, the files in use stay */
    std::string too_long;
    for (unsigned i = 0; i < 400; ++i)
      too_long += list;
    ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, too_long.c_str())
        == XCS_ERROR_INVALID_ARGUMENT);
    ok1(DataStatus(core) == many);
    std::filesystem::remove_all(dir);
  }

  /* removing the files unloads their data */
  ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, nullptr) == XCS_OK);
  ok1(xcs_set_data_file(core, XCS_DATA_MAP, "") == XCS_OK);
  status = DataStatus(core);
  ok1(status.find("\"terrain\":false") != std::string::npos);
  ok1(DataCount(status, "airspace") == 0);
  {
    int16_t height;
    ok1(xcs_terrain_tile(core, 0, 0, 0, 1, &height) == XCS_ERROR_FAILED);
  }
  ok1(Coverage(core, "[[[146.0,-36.55]]]", 10000) ==
      "{\"terrain\":null,\"airspace\":0,\"waypoints\":0,\"landables\":0,\"airports\":[]}");
}

static std::string
TaskJson(xcs_core *core, uint32_t which)
{
  static char buffer[16384];
  size_t length = 0;
  if (xcs_task_get(core, which, buffer, sizeof(buffer), &length) != XCS_OK)
    return {};
  return buffer;
}

/** How often @p needle occurs in @p haystack. */
static unsigned
Count(const std::string &haystack, const char *needle)
{
  unsigned n = 0;
  for (auto i = haystack.find(needle); i != std::string::npos;
       i = haystack.find(needle, i + 1))
    ++n;
  return n;
}

/** The first @p n waypoint ids of xcs_waypoints_search(). */
static std::vector<unsigned>
WaypointIds(xcs_core *core, unsigned n, uint32_t filter = XCS_WAYPOINTS_ALL)
{
  char buffer[16384];
  size_t length = 0;
  std::vector<unsigned> ids;
  if (xcs_waypoints_search(core, nullptr, filter, n,
                           buffer, sizeof(buffer), &length) != XCS_OK)
    return ids;

  const std::string json{buffer};
  for (auto i = json.find("\"id\":"); i != std::string::npos;
       i = json.find("\"id\":", i + 1))
    ids.push_back(std::strtoul(json.c_str() + i + 5, nullptr, 10));
  return ids;
}

static bool
Has(const std::string &json, const char *part)
{
  return json.find(part) != std::string::npos;
}

static void
TestTask(xcs_core *core)
{
  const auto map = std::filesystem::absolute(MAP).string();
  ok1(xcs_set_data_file(core, XCS_DATA_MAP, map.c_str()) == XCS_OK);
  const auto ids = WaypointIds(core, 3);
  ok1(ids.size() == 3);
  if (ids.size() != 3) {
    skip(36 + 24 + 5 + 3, 0, "no waypoints");
    return;
  }

  /* one waypoint's details; an unknown id is refused */
  {
    char buffer[8192];
    size_t length;
    ok1(xcs_waypoint_get(core, ids[0], buffer, sizeof(buffer), &length) ==
        XCS_OK && Has(buffer, "\"name\":") && Has(buffer, "\"latitude\":"));
    ok1(Has(buffer, fmt::format("\"id\":{}", ids[0]).c_str()));
    ok1(xcs_waypoint_get(core, 9999999, buffer, sizeof(buffer), &length) ==
        XCS_ERROR_INVALID_ARGUMENT);
  }

  /* Go to: the target is there at once, by name, also without a GPS
     fix (no distance then) */
  ok1(xcs_goto_waypoint(core, ids[1]) == XCS_OK);
  {
    bool named = false;
    xcs_flight_snapshot s{};
    for (unsigned i = 0; i < 30 && !named; ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
      s.struct_size = sizeof(s);
      named = xcs_get_snapshot(core, &s) == XCS_OK &&
        (s.valid & XCS_VALID_NEXT_NAME) != 0 && s.next_name[0] != '\0';
    }
    ok1(named && (s.valid & (XCS_VALID_NEXT_WAYPOINT | XCS_VALID_NEXT_ARRIVAL)) == 0);
  }
  /* the task says it is not flown meanwhile, and to where; without a
     task there is nothing to resume */
  {
    const auto active = TaskJson(core, XCS_TASK_ACTIVE);
    ok1(Has(active, "\"mode\":\"goto\"") &&
        Has(active, "\"goto\":{\"id\":"));
  }
  ok1(xcs_task_edit(core, XCS_TASK_RESUME, 0, 0) == XCS_ERROR_INVALID_ARGUMENT);

  /* editing needs XCS_TASK_BEGIN */
  ok1(TaskJson(core, XCS_TASK_EDITED).empty());
  ok1(Features(core, XCS_FEATURES_TASK_EDITED).find("\"features\":[]") != std::string::npos);
  ok1(xcs_task_edit(core, XCS_TASK_APPEND, 0, ids[0]) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, 99, 0, 0) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0) == XCS_OK);
  ok1(xcs_task_edit(core, XCS_TASK_CLEAR, 0, 0) == XCS_OK);
  for (const unsigned id : ids)
    xcs_task_edit(core, XCS_TASK_APPEND, 0, id);
  ok1(xcs_task_edit(core, XCS_TASK_APPEND, 0, 1e9) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_APPEND, 0, 0.5) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SWAP, 2, 0) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SWAP, 0, 0) == XCS_OK);

  auto edited = TaskJson(core, XCS_TASK_EDITED);
  ok1(Count(edited, "\"waypoint_id\"") == 3);
  ok1(edited.find("\"editing\":true") != std::string::npos);

  /* the edited task for a map the app draws: its points and zones,
     none active or done; the active task has none yet */
  {
    const auto features = Features(core, XCS_FEATURES_TASK_EDITED);
    ok1(Count(features, "\"layer\":\"point\"") == 3 &&
        Count(features, "\"layer\":\"leg\"") == 2 &&
        features.find("\"layer\":\"zone\"") != std::string::npos);
    ok1(features.find("\"active\":true") == std::string::npos &&
        features.find("\"done\":true") == std::string::npos);
    ok1(Count(Features(core, XCS_FEATURES_TASK), "\"layer\":\"point\"") == 0);
  }

  /* the active task is untouched until the commit, which adds the
     finish */
  ok1(Count(TaskJson(core, XCS_TASK_ACTIVE), "\"waypoint_id\"") == 0);
  ok1(xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0) == XCS_OK);
  auto active = TaskJson(core, XCS_TASK_ACTIVE);
  ok1(Count(active, "\"waypoint_id\"") == 3);
  /* the new task is flown, not the "Go to" before it; another "Go to"
     pauses it, XCS_TASK_RESUME flies it again */
  ok1(Has(active, "\"mode\":\"ordered\""));
  ok1(xcs_goto_waypoint(core, ids[2]) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"mode\":\"goto\"") &&
      xcs_task_edit(core, XCS_TASK_RESUME, 0, 0) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"mode\":\"ordered\""));
  ok1(active.find("\"kind\":\"finish\"") != std::string::npos);
  ok1(active.find("\"active\":0") != std::string::npos);
  ok1(TaskJson(core, XCS_TASK_EDITED).empty());
  ok1(Features(core, XCS_FEATURES_TASK_EDITED).find("\"features\":[]") != std::string::npos);
  {
    /* the analysis task page draws each point's zone */
    std::string analysis(1 << 20, '\0');
    size_t analysis_length = 0;
    bool zones = false;
    for (unsigned i = 0; i < 30 && !zones; ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
      zones = xcs_get_analysis(core, analysis.data(), analysis.size(),
                               &analysis_length) == XCS_OK &&
        Count(std::string{analysis.data(), analysis_length}, "\"zone\":[[") == 3;
    }
    ok1(zones);
  }
  {
    /* a task without a GPS fix: the next point by name, no distance
       (the app showed "0.00 m", bearing 000°) */
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    ok1(xcs_get_snapshot(core, &s) == XCS_OK &&
        (s.valid & XCS_VALID_TASK) != 0 &&
        (s.valid & (XCS_VALID_NEXT_WAYPOINT | XCS_VALID_NEXT_ARRIVAL)) == 0);
  }

  /* zones and task type */
  ok1(xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0) == XCS_OK);
  ok1(xcs_task_edit(core, XCS_TASK_SET_RADIUS, 1, 2345) == XCS_OK);
  ok1(xcs_task_edit(core, XCS_TASK_SET_RADIUS, 1, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_TYPE, 0, 5 /* AAT */) == XCS_OK);
  edited = TaskJson(core, XCS_TASK_EDITED);
  ok1(edited.rfind("{\"type\":5,", 0) == 0);
  ok1(edited.find("\"aat_min_time\"") != std::string::npos);

  /* zone shapes: what upstream's zone editors change */
  ok1(xcs_task_edit(core, XCS_TASK_SET_POINT_TYPE, 1, 11 /* AAT_SEGMENT */) == XCS_OK);
  ok1(xcs_task_edit(core, XCS_TASK_SET_START_RADIAL, 1, 45) == XCS_OK &&
      xcs_task_edit(core, XCS_TASK_SET_END_RADIAL, 1, 135) == XCS_OK);
  edited = TaskJson(core, XCS_TASK_EDITED);
  ok1(Has(edited, "\"shape\":\"sector\"") && Has(edited, "\"start_radial\":4.5E1") &&
      Has(edited, "\"end_radial\":1.35E2"));
  ok1(xcs_task_edit(core, XCS_TASK_SET_SECTOR_ANGLE, 1, 90) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_INNER_RADIUS, 1, 500) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_POINT_TYPE, 1, 16 /* AAT_ANNULAR_SECTOR */) == XCS_OK &&
      xcs_task_edit(core, XCS_TASK_SET_INNER_RADIUS, 1, 500) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_EDITED), "\"inner_radius\":5E2"));

  /* the task's rules (TaskPropertiesPanel) */
  ok1(xcs_task_edit(core, XCS_TASK_SET_RULE, XCS_TASK_RULE_START_OPEN, 750) == XCS_OK);
  ok1(xcs_task_edit(core, XCS_TASK_SET_RULE, XCS_TASK_RULE_START_OPEN, 1440) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_RULE, XCS_TASK_RULE_START_MAX_HEIGHT, 1500) == XCS_OK &&
      xcs_task_edit(core, XCS_TASK_SET_RULE, XCS_TASK_RULE_START_HEIGHT_REF, 1) == XCS_OK);
  /* an area task has no FAI start and finish rules */
  ok1(xcs_task_edit(core, XCS_TASK_SET_RULE, XCS_TASK_RULE_FAI_START_FINISH, 1) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_RULE, 99, 0) == XCS_ERROR_INVALID_ARGUMENT);
  edited = TaskJson(core, XCS_TASK_EDITED);
  ok1(Has(edited, "\"start_open\":750,\"start_close\":-1,") &&
      Has(edited, "\"start_max_height\":1500,\"start_height_ref\":\"msl\"") &&
      Has(edited, "\"fai_allowed\":false"));

  /* another start (OptionalStartsDialog) */
  ok1(xcs_task_edit(core, XCS_TASK_ADD_OPTIONAL_START, 0, ids[2]) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_EDITED), "\"optional_starts\":[{\"waypoint_id\":"));
  ok1(xcs_task_edit(core, XCS_TASK_REMOVE_OPTIONAL_START, 1, 0) ==
      XCS_ERROR_INVALID_ARGUMENT);

  /* save, find and load it again */
  ok1(xcs_task_save(core, "../escape") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_save(core, "core-api-test") == XCS_OK);
  char buffer[16384];
  size_t length = 0;
  ok1(xcs_task_list_files(core, buffer, sizeof(buffer), &length) == XCS_OK &&
      std::strstr(buffer, "core-api-test.tsk") != nullptr);
  const auto saved = std::filesystem::absolute(
    std::filesystem::path{DATA_PATH} / "tasks" / "core-api-test.tsk").string();
  ok1(xcs_task_edit(core, XCS_TASK_CANCEL, 0, 0) == XCS_OK);
  ok1(xcs_task_load(core, saved.c_str(), 0) == XCS_OK &&
      TaskJson(core, XCS_TASK_EDITED).rfind("{\"type\":5,", 0) == 0);
  /* the rules and the other start are in the file; the route has its
     name */
  edited = TaskJson(core, XCS_TASK_EDITED);
  ok1(Has(edited, "\"name\":\"core-api-test\""));
  ok1(Has(edited, "\"start_open\":750,") &&
      Has(edited, "\"optional_starts\":[{\"waypoint_id\":"));
  ok1(xcs_task_edit(core, XCS_TASK_CANCEL, 0, 0) == XCS_OK);
  std::filesystem::remove(saved);

  /* fly it */
  ok1(xcs_task_edit(core, XCS_TASK_ADVANCE, 0, 2) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_ADVANCE, 0, 1) == XCS_OK &&
      TaskJson(core, XCS_TASK_ACTIVE).find("\"active\":1") != std::string::npos);
  ok1(xcs_task_edit(core, XCS_TASK_RESTART, 0, 0) == XCS_OK);

  /* the targets of an active area task (TargetDialog): the turn point
     has one, the start and finish not */
  xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0);
  xcs_task_edit(core, XCS_TASK_SET_TYPE, 0, 5 /* AAT */);
  ok1(xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0) == XCS_OK);
  active = TaskJson(core, XCS_TASK_ACTIVE);
  ok1(Count(active, "\"target\":{") == 1);
  ok1(xcs_task_edit(core, XCS_TASK_SET_TARGET_RANGE, 0, 0.5) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_task_edit(core, XCS_TASK_SET_TARGET_RANGE, 1, 1.5) == XCS_ERROR_INVALID_ARGUMENT);
  /* moved by the pilot: locked, so the optimiser leaves it */
  ok1(xcs_task_edit(core, XCS_TASK_SET_TARGET_RANGE, 1, 0.5) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"range\":5E-1,") &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"locked\":true"));
  ok1(xcs_task_edit(core, XCS_TASK_LOCK_TARGET, 1, 0) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"locked\":false"));
  /* only inside the area */
  ok1(xcs_task_set_target_location(core, 1, 0, 0) == XCS_ERROR_INVALID_ARGUMENT);
  {
    active = TaskJson(core, XCS_TASK_ACTIVE);
    const auto target = active.find("\"target\":{");
    const auto lat = active.find("\"latitude\":", target);
    const auto lon = active.find("\"longitude\":", target);
    ok1(target != std::string::npos && lat != std::string::npos &&
        lon != std::string::npos &&
        xcs_task_set_target_location(core, 1,
                                     std::strtod(active.c_str() + lat + 11, nullptr),
                                     std::strtod(active.c_str() + lon + 12, nullptr))
        == XCS_OK &&
        Has(TaskJson(core, XCS_TASK_ACTIVE), "\"locked\":true"));
  }

  /* built on the map: an area task first, then the points, back to
     the start; "Done" makes the last one the finish */
  xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0);
  xcs_task_edit(core, XCS_TASK_CLEAR, 0, 0);
  xcs_task_edit(core, XCS_TASK_SET_TYPE, 0, 5 /* AAT */);
  for (const unsigned id : {ids[0], ids[1], ids[2], ids[0]})
    xcs_task_edit(core, XCS_TASK_APPEND, 0, id);
  xcs_task_edit(core, XCS_TASK_SET_RADIUS, 1, 3500);
  xcs_task_edit(core, XCS_TASK_SET_RADIUS, 2, 3500);
  ok1(xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0) == XCS_OK &&
      Has(TaskJson(core, XCS_TASK_ACTIVE), "\"kind\":\"finish\""));

  /* an empty task is no task */
  xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0);
  xcs_task_edit(core, XCS_TASK_CLEAR, 0, 0);
  ok1(xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0) == XCS_OK &&
      Count(TaskJson(core, XCS_TASK_ACTIVE), "\"waypoint_id\"") == 0);

  xcs_set_data_file(core, XCS_DATA_MAP, nullptr);
}

/** The local field: XCSoar's home, named on every snapshot. */
static void
TestHome(xcs_core *core)
{
  ok1(xcs_home_set(nullptr, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_home_set(core, 9999999) == XCS_ERROR_INVALID_ARGUMENT);

  const auto map = std::filesystem::absolute(MAP).string();
  xcs_set_data_file(core, XCS_DATA_MAP, map.c_str());
  const auto landables = WaypointIds(core, 1, XCS_WAYPOINTS_LANDABLE);
  if (landables.empty()) {
    skip(2, 0, "no landable waypoint");
  } else {
    ok1(xcs_home_set(core, landables[0]) == XCS_OK);

    bool named = false;
    xcs_flight_snapshot s{};
    for (unsigned i = 0; i < 30 && !named; ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
      s.struct_size = sizeof(s);
      named = xcs_get_snapshot(core, &s) == XCS_OK &&
        s.home_id == landables[0] && s.home_name[0] != '\0';
    }
    ok1(named);
  }
  xcs_set_data_file(core, XCS_DATA_MAP, nullptr);
}

static std::string
UnitsJson(xcs_core *core)
{
  char buffer[8192];
  size_t length = 0;
  if (xcs_units_get(core, buffer, sizeof(buffer), &length) != XCS_OK)
    return {};
  return buffer;
}

/** A JSON getter's answer, or "" if it failed. */
template<typename F>
static std::string
GetJson(F &&get)
{
  static char buffer[65536];
  size_t length = 0;
  if (get(buffer, sizeof(buffer), &length) != XCS_OK)
    return {};
  return buffer;
}

static bool
Contains(const std::string &json, const std::string &part)
{
  return json.find(part) != std::string::npos;
}

static void
TestPlanesAndCrew(xcs_core *core)
{
  auto planes = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_planes_list(core, b, s, l);
    });
  };

  ok1(Contains(planes(), "\"planes\":["));
  ok1(GetJson([core](char *b, size_t s, size_t *l){
    return xcs_polars_list(core, b, s, l);
  }).starts_with("[\""));

  char path[1024];
  size_t length;
  /* a new plane needs a polar */
  ok1(xcs_plane_save(core, "", "D-TEST", "TT", "LS 4", -1, nullptr, nullptr,
                     0, 0, path, sizeof(path), &length) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_plane_save(core, "", "", "TT", "LS 4", 0, nullptr, nullptr, 0, 0,
                     path, sizeof(path), &length) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_plane_save(core, "", "D-TEST", "TT", "LS 4", 0, nullptr, nullptr,
                     160, 0, path, sizeof(path), &length) == XCS_OK &&
      Contains(path, "planes/D-TEST"));
  ok1(Contains(planes(), "\"registration\":\"D-TEST\",\"competition_id\":\"TT\""));

  ok1(xcs_plane_activate(core, "does/not/exist.xcp") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_plane_activate(core, path) == XCS_OK);
  ok1(Contains(planes(), std::string{"\"active\":\""} + path + "\""));

  /* a polar now, also in the snapshot */
  bool have_polar = false;
  for (unsigned i = 0; i < 50 && !have_polar; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot snapshot{};
    snapshot.struct_size = sizeof(snapshot);
    have_polar = xcs_get_snapshot(core, &snapshot) == XCS_OK &&
      (snapshot.flags & XCS_FLAG_NO_POLAR) == 0;
  }
  ok1(have_polar);

  /* the plane's polar, in upstream's analysis pages */
  const auto analysis = GetJson([core](char *b, size_t s, size_t *l){
    return xcs_get_analysis(core, b, s, l);
  });
  ok1(Contains(analysis, "\"polar\":{\"mac_cready\":") &&
      Contains(analysis, "\"dolphin\":[[") &&
      Contains(analysis, "\"best_ld\":"));
  ok1(Contains(analysis, "\"mac_cready\":{\"mac_cready\":") &&
      Contains(analysis, "\"speeds\":[[0"));

  /* edit: two seats; the active plane keeps flying */
  char saved[1024];
  ok1(xcs_plane_save(core, path, "D-TEST", "TT", "Duo", -1, nullptr, nullptr,
                     160, 1, saved, sizeof(saved), &length) == XCS_OK &&
      std::string{saved} == path);
  ok1(Contains(planes(), "\"type\":\"Duo\"") &&
      Contains(planes(), "\"double_seater\":true"));
  /* the active plane's details, and the polar values they start from */
  ok1(GetJson([core](char *b, size_t s, size_t *l){
    return xcs_polar_get(core, 0, b, s, l);
  }).find("\"reference_mass\":") != std::string::npos);
  {
    char buffer[64];
    ok1(xcs_polar_get(core, 9999, buffer, sizeof(buffer), &length) == XCS_ERROR_INVALID_ARGUMENT);
  }
  xcs_plane_details details{};
  details.struct_size = sizeof(details);
  details.empty_mass = 230;
  details.reference_mass = 350;
  details.max_ballast = 100;
  details.dump_time = 9;
  details.handicap = 107;
  ok1(xcs_plane_set_details(core, path, &details) == XCS_ERROR_INVALID_ARGUMENT);
  details.dump_time = 120;
  ok1(xcs_plane_set_details(core, path, &details) == XCS_OK);
  ok1(Contains(planes(), "\"empty_mass\":2.3E2,\"reference_mass\":3.5E2,"
                         "\"points\":[[") &&
      Contains(planes(), "\"max_ballast\":1E2,\"dump_time\":120"));

  /* the maximum take-off mass, and the snapshot says when the plane is
     above it */
  const auto over_mtow = [core](bool expected){
    for (unsigned i = 0; i < 50; ++i) {
      xcs_flight_snapshot snapshot{};
      snapshot.struct_size = sizeof(snapshot);
      if (xcs_get_snapshot(core, &snapshot) == XCS_OK &&
          ((snapshot.flags & XCS_FLAG_OVER_MTOW) != 0) == expected)
        return true;
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    return false;
  };
  ok1(over_mtow(false));
  details.max_takeoff_mass = 1001;
  ok1(xcs_plane_set_details(core, path, &details) == XCS_ERROR_INVALID_ARGUMENT);
  /* less than the empty glider alone */
  details.max_takeoff_mass = 200;
  ok1(xcs_plane_set_details(core, path, &details) == XCS_OK);
  ok1(Contains(planes(), "\"max_takeoff_mass\":2E2"));
  ok1(over_mtow(true));
  /* a caller of the struct without it keeps it */
  details.struct_size = offsetof(xcs_plane_details, max_takeoff_mass);
  details.max_takeoff_mass = 0;
  ok1(xcs_plane_set_details(core, path, &details) == XCS_OK &&
      Contains(planes(), "\"max_takeoff_mass\":2E2"));
  details.struct_size = sizeof(details);
  ok1(xcs_plane_set_details(core, path, &details) == XCS_OK);
  ok1(over_mtow(false));

  /* a polar of the pilot's: three points; the reference mass stays */
  const xcs_polar_shape shape{{100 / 3.6, 120 / 3.6, 150 / 3.6},
                              {-0.69, -0.87, -1.44}, 0};
  ok1(xcs_plane_save(core, path, "D-TEST", "TT", "Duo", -1, &shape, "Mine",
                     160, 1, saved, sizeof(saved), &length) == XCS_OK);
  ok1(Contains(planes(), "\"polar_name\":\"Mine\"") &&
      Contains(planes(), "\"reference_mass\":3.5E2"));
  /* sinking most at the middle speed: no polar */
  const xcs_polar_shape no_polar{{100 / 3.6, 120 / 3.6, 150 / 3.6},
                                 {-0.69, -1.44, -0.87}, 0};
  ok1(xcs_plane_save(core, path, "D-TEST", "TT", "Duo", -1, &no_polar, "Bad",
                     160, 1, saved, sizeof(saved), &length) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_plane_save(core, path, "D-TEST", "TT", "Duo", -1, &shape, nullptr,
                     160, 1, saved, sizeof(saved), &length) ==
      XCS_ERROR_INVALID_ARGUMENT);
  /* a new plane needs no built-in polar then */
  char other[1024];
  ok1(xcs_plane_save(core, "", "D-MINE", "", "Mine", -1, &shape, "Mine", 0, 0,
                     other, sizeof(other), &length) == XCS_OK &&
      xcs_plane_delete(core, other) == XCS_OK);

  /* a WinPilot polar file */
  ok1(Contains(GetJson([core](char *b, size_t s, size_t *l){
    return xcs_polar_parse(core, "*LS-3 WinPilot POLAR file\n"
                           "403, 101, 115.03, -0.86, 174.04, -1.76, 212.72, -3.4\n",
                           b, s, l);
  }), "\"reference_mass\":4.03E2,\"max_ballast\":1.01E2"));
  {
    char buffer[256];
    ok1(xcs_polar_parse(core, "* only a comment\n", buffer, sizeof(buffer),
                        &length) == XCS_ERROR_INVALID_ARGUMENT);
  }

  double crew_mass = -1;
  ok1(xcs_set_crew_mass(core, 301) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_crew_mass(core, 85) == XCS_OK);
  ok1(xcs_get_crew_mass(core, &crew_mass) == XCS_OK && crew_mass == 85);
  ok1(xcs_set_crew_mass(core, 90) == XCS_OK);

  ok1(xcs_plane_delete(core, path) == XCS_ERROR_INVALID_ARGUMENT);

  auto crew = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_crew_get(core, b, s, l);
    });
  };
  ok1(xcs_crew_set(core, "Jane Doe", "John Roe") == XCS_OK);
  ok1(xcs_crew_set(core, nullptr, "Ann|Smith") == XCS_OK);
  ok1(Contains(crew(), "\"pilot\":\"Jane Doe\",\"copilot\":\"Ann Smith\"") &&
      Contains(crew(), "\"copilots\":[\"Ann Smith\",\"John Roe\""));
  /* solo: no co-pilot, the recent ones stay */
  ok1(xcs_crew_set(core, nullptr, "") == XCS_OK);
  ok1(Contains(crew(), "\"copilot\":\"\"") &&
      Contains(crew(), "\"copilots\":[\"Ann Smith\""));

  auto weglide = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_weglide_get(core, b, s, l);
    });
  };
  ok1(xcs_weglide_set(core, 1, 1234, "1980-02-30") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_weglide_set(core, 1, 1234, "1980-05-31") == XCS_OK);
  ok1(Contains(weglide(), "\"enabled\":true,\"pilot_id\":1234,\"birthdate\":\"1980-05-31\""));
  ok1(Contains(weglide(), "\"signed_in\":false,\"user_id\":0"));
  /* no sign-in in progress: nothing asked from WeGlide */
  {
    char poll[128];
    ok1(xcs_weglide_signin_cancel(core) == XCS_OK &&
        xcs_weglide_signin_poll(core, poll, sizeof(poll), &length) == XCS_OK &&
        Contains(poll, "\"state\":\"none\""));
  }
  /* signing out without a sign-in keeps the pilot ID */
  ok1(xcs_weglide_signout(core) == XCS_OK &&
      Contains(weglide(), "\"pilot_id\":1234,") &&
      Contains(weglide(), "\"signed_in\":false"));
  ok1(!GetJson([core](char *b, size_t s, size_t *l){
    return xcs_weglide_aircraft_search(core, "ls", 5, b, s, l);
  }).empty());

  /* not set up: fails before using the network */
  ok1(xcs_weglide_set(core, 0, 1234, "1980-05-31") == XCS_OK);
  char answer[512];
  ok1(xcs_weglide_upload(core, FLIGHT, answer, sizeof(answer), &length) == XCS_ERROR_FAILED &&
      Contains(answer, "\"error\":"));

  /* task lists: an unknown one, and the pilot's own without an ID */
  ok1(xcs_weglide_tasks(core, 4, answer, sizeof(answer), &length) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_weglide_set(core, 0, 0, "") == XCS_OK &&
      xcs_weglide_tasks(core, XCS_WEGLIDE_TASKS_MINE, answer, sizeof(answer),
                        &length) == XCS_ERROR_FAILED &&
      Contains(answer, "Sign in to WeGlide"));
}

static void
TestProfiles(xcs_core *core)
{
  const auto profiles = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_profiles_list(core, b, s, l);
    });
  };
  const std::string dir =
    (std::filesystem::path{DATA_PATH} / "profiles").string();
  const std::string current = dir + "/default.prf";
  const std::string club = dir + "/Club.prf";
  const std::string copy = dir + "/Copy.prf";
  std::filesystem::remove(club);
  std::filesystem::remove(copy);

  ok1(Contains(profiles(), "{\"name\":\"default\",\"path\":\"" + current +
               "\",\"current\":true,\"password\":false}"));

  char path[512];
  size_t length = 0;
  ok1(xcs_profile_create(core, "Club", nullptr, nullptr, path, sizeof(path),
                         &length) == XCS_OK && club == path);
  /* taken, or not a file name */
  ok1(xcs_profile_create(core, "Club", nullptr, nullptr, path, sizeof(path),
                         &length) == XCS_ERROR_FAILED);
  ok1(xcs_profile_create(core, "../Club", nullptr, nullptr, path,
                         sizeof(path), &length) == XCS_ERROR_FAILED);

  /* a copy of the current profile has its settings, saved first */
  ok1(xcs_profile_create(core, "Copy", current.c_str(), nullptr, path,
                         sizeof(path), &length) == XCS_OK && copy == path);
  ok1(std::filesystem::file_size(copy) > 0);

  /* XCSoar's profile password */
  if (FILE *f = fopen(club.c_str(), "w")) {
    fputs("Password=\"Secret\"\n", f);
    fclose(f);
  }
  ok1(Contains(profiles(), "\"name\":\"Club\",\"path\":\"" + club +
               "\",\"current\":false,\"password\":true}"));
  ok1(xcs_profile_check_password(core, club.c_str(), "secret") == XCS_OK);
  ok1(xcs_profile_check_password(core, club.c_str(), "wrong")
      == XCS_ERROR_FAILED);
  ok1(xcs_profile_check_password(core, copy.c_str(), "") == XCS_OK);
  ok1(xcs_profile_create(core, "Copy2", club.c_str(), "wrong", path,
                         sizeof(path), &length) == XCS_ERROR_FAILED);

  ok1(xcs_profile_delete(core, current.c_str(), nullptr) == XCS_ERROR_FAILED);
  ok1(xcs_profile_delete(core, club.c_str(), "wrong") == XCS_ERROR_FAILED);
  ok1(xcs_profile_delete(core, club.c_str(), "SECRET") == XCS_OK);
  ok1(xcs_profile_delete(core, copy.c_str(), nullptr) == XCS_OK);
  ok1(!Contains(profiles(), "Club") && !Contains(profiles(), "Copy"));
}

/* nothing is switched on: the test must not send positions */
static void
TestTracking(xcs_core *core)
{
  auto tracking = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tracking_get(core, b, s, l);
    });
  };
  /* the profile is kept between runs: check the shape, not defaults */
  ok1(Contains(tracking(), "{\"skylines\":{\"enabled\":") &&
      Contains(tracking(), "\"livetrack24\":{\"enabled\":") &&
      Contains(tracking(), "\"cloud\":{\"enabled\":"));

  ok1(xcs_tracking_set(core, "{\"skylines\":") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tracking_set(core, "{\"skylines\":{\"interval\":7}}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tracking_set(core, "{\"skylines\":{\"enabled\":1}}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tracking_set(core, "{\"skylines\":{\"key\":\"XYZ\"}}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tracking_set(core, "{\"livetrack24\":{\"vehicle_type\":6}}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tracking_set(core, ("{\"livetrack24\":{\"username\":\"" +
                              std::string(64, 'a') + "\"}}").c_str()) ==
      XCS_ERROR_INVALID_ARGUMENT);

  /* all or nothing: the valid section is not applied either */
  ok1(xcs_tracking_set(core, "{\"skylines\":{\"interval\":5}}") == XCS_OK);
  ok1(xcs_tracking_set(core, "{\"skylines\":{\"interval\":10},"
                       "\"cloud\":{\"roaming\":\"no\"}}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(Contains(tracking(), "\"interval\":5,"));

  ok1(xcs_tracking_set(core, "{\"skylines\":{\"interval\":10,"
                       "\"key\":\"abcdef0123\"},"
                       "\"livetrack24\":{\"username\":\"pilot\","
                       "\"vehicle_type\":1}}") == XCS_OK);
  ok1(Contains(tracking(), "\"interval\":10,") &&
      Contains(tracking(), "\"key\":\"ABCDEF0123\"") &&
      Contains(tracking(), "\"username\":\"pilot\"") &&
      Contains(tracking(), "\"vehicle_type\":1"));

  /* one value: the others stay */
  ok1(xcs_tracking_set(core, "{\"cloud\":{\"enabled\":false}}") == XCS_OK);
  ok1(Contains(tracking(), "\"cloud\":{\"enabled\":false") &&
      Contains(tracking(), "\"interval\":10,"));
}

/* the station list only: no download, the test must not use the network */
static void
TestWeather(xcs_core *core)
{
  auto stations = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_weather_list(core, b, s, l);
    });
  };

  /* the profile is kept between runs */
  xcs_weather_remove(core, "LFMT");

  ok1(xcs_weather_add(core, "lfmt") == XCS_OK);
  ok1(xcs_weather_add(core, "LFMT") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_weather_add(core, "LFM") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_weather_add(core, "LF-T") == XCS_ERROR_INVALID_ARGUMENT);
  /* one station without adding it: an invalid code needs no network */
  {
    char buffer[64];
    size_t length;
    ok1(xcs_weather_station(core, "LF-T", buffer, sizeof(buffer), &length) ==
        XCS_ERROR_INVALID_ARGUMENT);
  }
  /* nothing downloaded yet: the code alone */
  ok1(Contains(stations(), "{\"code\":\"LFMT\"}"));
  ok1(xcs_weather_remove(core, "lfmt") == XCS_OK);
  ok1(xcs_weather_remove(core, "LFMT") == XCS_ERROR_INVALID_ARGUMENT);

  /* at most 20 (what the profile value holds) */
  std::vector<std::string> codes;
  for (unsigned i = 0; i < 21; ++i)
    codes.push_back(fmt::format("X{:03}", i));
  bool all_added = true;
  for (unsigned i = 0; i < 20; ++i)
    all_added = xcs_weather_add(core, codes[i].c_str()) == XCS_OK && all_added;
  ok1(all_added);
  ok1(xcs_weather_add(core, codes[20].c_str()) == XCS_ERROR_INVALID_ARGUMENT);
  bool all_removed = true;
  for (unsigned i = 0; i < 20; ++i)
    all_removed = xcs_weather_remove(core, codes[i].c_str()) == XCS_OK && all_removed;
  ok1(all_removed && stations() == "[]");
}

/* without a RASP file: there is no small sample to test with */
static void
TestRasp(xcs_core *core)
{
  auto rasp = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_rasp_get(core, b, s, l);
    });
  };
  auto status = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_get_data_status(core, b, s, l);
    });
  };

  ok1(xcs_set_data_file(core, XCS_DATA_RASP, "does/not/exist-rasp.dat") == XCS_OK);
  ok1(Contains(status(), "\"rasp\":{\"files\":[\"") &&
      Contains(status(), "exist-rasp.dat\"],\"count\":0}"));
  /* the file is missing: out of date, download it */
  ok1(rasp() == "{\"fields\":[],\"field\":-1,\"time\":null,"
                "\"out_of_date\":true}");
  ok1(xcs_rasp_set(core, 0, nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_rasp_set(core, -1, nullptr) == XCS_OK);
  ok1(xcs_set_data_file(core, XCS_DATA_RASP, nullptr) == XCS_OK);
  ok1(Contains(status(), "\"rasp\":{\"files\":[],\"count\":0}"));
}

/* NOTAMs stay off: the test must not use the network */
static void
TestNotam(xcs_core *core)
{
  auto settings = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_notam_settings_get(core, b, s, l);
    });
  };

  ok1(xcs_notam_settings_set(core, "{\"enabled\":false}") == XCS_OK);
  ok1(xcs_notam_settings_set(core, "{\"radius_km\":0}") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_notam_settings_set(core, "{\"radius_km\":186}") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_notam_settings_set(core, "{\"refresh_interval_min\":241}") ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_notam_settings_set(core, ("{\"hidden_qcodes\":\"" + std::string(256, 'Q') +
                                    "\"}").c_str()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_notam_settings_set(core, "{\"enabled\":\"yes\"}") == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_notam_settings_set(core, "{\"radius_km\":100,\"show_ifr\":true,"
                             "\"hidden_qcodes\":\"QA QK\"}") == XCS_OK);
  ok1(Contains(settings(), "\"enabled\":false,\"radius_km\":100,") &&
      Contains(settings(), "\"show_ifr\":true,") &&
      Contains(settings(), "\"hidden_qcodes\":\"QA QK\"}"));

  ok1(Contains(GetJson([core](char *b, size_t s, size_t *l){
    return xcs_notam_list(core, b, s, l);
  }), "\"notams\":[]"));
  /* switched off: nothing to download */
  ok1(xcs_notam_refresh(core) == XCS_ERROR_STATE);
}

static void
TestStatusPages(xcs_core *core)
{
  char buffer[16];
  size_t length;
  ok1(xcs_get_status_pages(nullptr, buffer, sizeof(buffer), &length) ==
      XCS_ERROR_INVALID_ARGUMENT);

  const auto json = GetJson([core](char *b, size_t s, size_t *l){
    return xcs_get_status_pages(core, b, s, l);
  });
  for (const char *page : {"flight", "system", "task", "rules", "times"})
    ok1(Contains(json, std::string{"\"name\":\""} + page + "\""));
  ok1(Contains(json, "{\"label\":\"GPS lock\",\"value\":"));
  /* upstream's Times page says whether XCSoar thinks it is flying */
  ok1(Contains(json, "{\"label\":\"Flight state\",\"value\":\"On ground\"}"));
}

static void
TestTiles(xcs_core *core)
{
  using namespace InfoBoxFactory;

  const auto types = GetJson([core](char *b, size_t s, size_t *l){
    return xcs_tiles_types(core, b, s, l);
  });
  ok1(Contains(types, "{\"id\":" + std::to_string(e_Speed_GPS) + ",\"name\":"));
  /* by upstream's topics, in the order of its content picker */
  ok1(types.find("\"group\":\"Altitude\"") <
      types.find("\"group\":\"Vario and thermal\"") &&
      types.find("\"group\":\"Vario and thermal\"") != std::string::npos);
  /* graphics the app does not draw yet: not offered; the barogram is */
  ok1(!Contains(types, "{\"id\":" + std::to_string(e_Horizon) + ",") &&
      Contains(types, "{\"id\":" + std::to_string(THERMAL_ASSISTANT) + ",") &&
      Contains(types, "{\"id\":" + std::to_string(e_Barogram) + ",") &&
      Contains(types, "{\"id\":" + std::to_string(e_TaskProgress) + ",") &&
      Contains(types, "{\"id\":" + std::to_string(e_Climb_Perc_Chart) + ",") &&
      Contains(types, "{\"id\":" + std::to_string(e_ThermalBand) + ","));

  auto layouts = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_layouts(core, b, s, l);
    });
  };
  /* the profile outlives a test run: start from the design's tiles */
  xcs_tiles_set(core, XCS_TILES_CRUISE, 0, NavAltitude);
  ok1(Contains(layouts(), "{\"layouts\":[[" + std::to_string(NavAltitude) + "," +
                          std::to_string(e_HeightAGL) + ","));

  ok1(xcs_tiles_set(core, 2, 0, e_Speed_GPS) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tiles_set(core, XCS_TILES_CRUISE, 12, e_Speed_GPS) == XCS_ERROR_INVALID_ARGUMENT);
  /* four rows of three */
  ok1(xcs_tiles_set(core, XCS_TILES_CRUISE, 11, e_Battery) == XCS_OK);
  ok1(xcs_tiles_set(core, XCS_TILES_CRUISE, 0, e_Horizon) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_tiles_set(core, XCS_TILES_CRUISE, 0, e_Speed_GPS) == XCS_OK);
  ok1(Contains(layouts(), "{\"layouts\":[[" + std::to_string(e_Speed_GPS) + "," +
                          std::to_string(e_HeightAGL) + ","));

  char buffer[64];
  size_t length;
  ok1(xcs_tiles_update(core, 2, buffer, sizeof(buffer), &length) == XCS_ERROR_INVALID_ARGUMENT);

  /* after the replay: upstream's InfoBoxes, with their captions */
  const auto tiles = GetJson([core](char *b, size_t s, size_t *l){
    return xcs_tiles_update(core, XCS_TILES_CRUISE, b, s, l);
  });
  ok1(Contains(tiles, "{\"type\":" + std::to_string(e_Speed_GPS) + ",\"title\":\"V GND\""));
  /* MacCready is a tile, plain "MC" when manual: its comment, the
     speed to fly, needs the room */
  ok1(Contains(tiles, "{\"type\":" + std::to_string(e_MacCready) + ",\"title\":\"MC\""));
  ok1(Contains(tiles, "\"graphic\":null"));

  /* a graphical InfoBox: what it draws, as data */
  const auto graphic = [core](Type type){
    xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, type);
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_update(core, XCS_TILES_CIRCLING, b, s, l);
    });
  };
  /* a value with its unit, also without GPS */
  ok1(Contains(graphic(e_MacCready), "\"unit\":\"m/s\""));
  ok1(Contains(graphic(e_Vario_spark),
               "\"graphic\":{\"kind\":\"spark\",\"values\":["));
  /* the replay's wind went with its flight (ResetFlight() at its end):
     a manual wind, in use from the next calculation, which without GPS
     only a setting such as the MacCready starts */
  ok1(xcs_wind_set_manual(core, 5, 270) == XCS_OK);
  xcs_flight_snapshot snapshot{};
  snapshot.struct_size = sizeof(snapshot);
  ok1(xcs_get_snapshot(core, &snapshot) == XCS_OK);
  bool wind_arrow = false;
  for (unsigned i = 0; i < 50 && !wind_arrow; ++i) {
    xcs_set_mac_cready(core, snapshot.mac_cready);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    wind_arrow = Contains(graphic(WIND_ARROW),
                          "\"graphic\":{\"kind\":\"wind_arrow\",\"angle\":");
  }
  ok1(wind_arrow);
  ok1(xcs_wind_clear_manual(core) == XCS_OK);
  /* nothing to draw without GPS, as upstream */
  ok1(Contains(graphic(e_Barogram), "\"title\":\"Barogram\",\"value\":\"\"") &&
      Contains(graphic(e_Barogram), "\"graphic\":null}]"));

  /* a tap: what upstream's InfoBox opens, as a page for the app */
  const auto click = [core](Type type){
    xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, type);
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_click(core, XCS_TILES_CIRCLING, 5, b, s, l);
    });
  };
  ok1(xcs_tiles_click(core, XCS_TILES_CRUISE, 12, buffer, sizeof(buffer),
                      &length) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(click(e_OC_Distance) == "{\"action\":\"analysis\",\"page\":\"contest\"}");
  ok1(click(e_Temperature) == "{\"action\":\"analysis\",\"page\":\"temptrace\"}");
  ok1(click(e_WindSpeed_Est) == "{\"action\":\"wind\"}");
  ok1(click(e_TimeLocal) == "{\"action\":\"status\",\"page\":\"times\"}");
  ok1(click(e_MacCready) == "{\"action\":\"maccready\"}");
  ok1(click(NavAltitude) == "{\"action\":\"altitude\"}");
  /* its panel is for the simulator only */
  ok1(click(e_Speed_GPS) == "{\"action\":\"none\"}");
  /* a wind InfoBox too */
  ok1(click(e_HeadWind) == "{\"action\":\"wind\"}");
  xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, e_WindSpeed_Est);
}

/* a recorded flight's analysis from its file, as AnalyseFlight finds it */
/** The app's language changed: the core reads its catalogue again and
    the tiles come back with their titles. */
static void
TestLanguage(xcs_core *core)
{
  ok1(xcs_reload_language(nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_reload_language(core) == XCS_OK &&
      Contains(GetJson([core](char *b, size_t s, size_t *l){
        return xcs_tiles_update(core, XCS_TILES_CRUISE, b, s, l);
      }), "\"title\":\""));
}

static void
TestFlightFile(xcs_core *core)
{
  const auto json = GetJson([core](char *b, size_t s, size_t *l){
    return xcs_analyse_flight_file(core, FLIGHT, b, s, l);
  });
  /* the take-off at 00:40 UTC and 5:14 in the air (local times
     follow the machine's time zone) */
  ok1(Contains(json, "{\"date\":\"2010-01-21\","
                     "\"flight\":{\"takeoff\":2.429E3,"));
  ok1(Contains(json, "\"duration\":1.8844E4}"));
  /* climbs, and the contest chosen in the settings (WeGlide Free): 518 km */
  ok1(Contains(json, "\"climb\":{\"thermals\":[["));
  ok1(Contains(json, "\"results\":[{\"label\":\"\",\"distance\":5.18"));

  char buffer[64];
  size_t length;
  ok1(xcs_analyse_flight_file(core, "test/data/does-not-exist.igc", buffer,
                              sizeof(buffer), &length) == XCS_ERROR_FAILED);
}

/* the pages of the team code, radio, ATC and nearest airspace tiles */
static void
TestTilePages(xcs_core *core)
{
  using namespace InfoBoxFactory;

  const auto click = [core](Type type){
    xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, type);
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_click(core, XCS_TILES_CIRCLING, 5, b, s, l);
    });
  };
  ok1(click(e_Team_Code) == "{\"action\":\"team_code\"}");
  ok1(click(e_Team_Range) == "{\"action\":\"team_code\"}");
  ok1(click(e_ActiveRadio) == "{\"action\":\"radio\"}");
  ok1(click(ATC_RADIAL) == "{\"action\":\"atc\"}");

  /* waypoints from the map, the airspace around them */
  const auto map = std::filesystem::absolute(MAP).string();
  const auto airspace = std::filesystem::absolute(AIRSPACE).string();
  xcs_set_data_file(core, XCS_DATA_MAP, map.c_str());
  xcs_set_data_file(core, XCS_DATA_AIRSPACE, airspace.c_str());
  const auto ids = WaypointIds(core, 1);
  const int id = ids.empty() ? 0 : int(ids.front());

  /* team code */
  const auto team = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_team_code_get(core, b, s, l);
    });
  };
  ok1(xcs_team_code_set_mate(core, "ab12 ") == XCS_OK);
  ok1(Contains(team(), "\"mate\":\"AB12\""));
  ok1(xcs_team_code_set_mate(core, "AB 12") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_team_code_set_mate(core, "ABCDEFGH") == XCS_ERROR_INVALID_ARGUMENT);
  /* as XCSoar's dialog: three to five */
  ok1(xcs_team_code_set_mate(core, "AB") == XCS_ERROR_INVALID_ARGUMENT &&
      xcs_team_code_set_mate(core, "ABCDEF") == XCS_ERROR_INVALID_ARGUMENT);
  ok1(Contains(team(), "\"mate\":\"AB12\""));
  ok1(xcs_team_code_set_mate(core, "") == XCS_OK);
  ok1(Contains(team(), "\"mate\":\"\""));
  ok1(xcs_team_code_set_reference(core, -5) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_team_code_set_reference(core, id) == XCS_OK);
  ok1(Contains(team(), "\"reference\":{\"id\":" + std::to_string(id) + ","));
  ok1(xcs_team_code_set_reference(core, -1) == XCS_OK);
  ok1(!Contains(team(), "\"reference\""));

  /* radio */
  const auto radio = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_radio_get(core, b, s, l);
    });
  };
  ok1(xcs_radio_set(core, XCS_RADIO_ACTIVE, "122.5", "Tower") == XCS_OK);
  ok1(Contains(radio(), "\"active\":{\"frequency\":\"122.500\",\"name\":\"Tower\"}"));
  ok1(xcs_radio_offset(core, XCS_RADIO_ACTIVE, 5) == XCS_OK);
  ok1(xcs_radio_offset(core, XCS_RADIO_ACTIVE, 1000) == XCS_OK);
  ok1(Contains(radio(), "\"frequency\":\"123.505\""));
  /* an 8.33 kHz step that is no channel is skipped */
  ok1(xcs_radio_set(core, XCS_RADIO_STANDBY, "118.015", nullptr) == XCS_OK);
  ok1(xcs_radio_offset(core, XCS_RADIO_STANDBY, 5) == XCS_OK);
  ok1(Contains(radio(), "\"standby\":{\"frequency\":\"118.025\",\"name\":\"\"}"));
  ok1(xcs_radio_set(core, XCS_RADIO_ACTIVE, "118.020", nullptr) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_radio_set(core, XCS_RADIO_ACTIVE, "145.0", nullptr) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_radio_set(core, 2, "122.5", nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  /* no device is a radio */
  ok1(Contains(radio(), "\"connected\":false"));

  /* ATC reference */
  const auto atc = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_atc_get(core, b, s, l);
    });
  };
  ok1(xcs_atc_set_declination(core, 31) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_atc_set_declination(core, std::numeric_limits<double>::quiet_NaN()) ==
      XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_atc_set_declination(core, -2.4) == XCS_OK);
  ok1(Contains(atc(), "\"declination\":-2"));
  ok1(xcs_atc_set_reference(core, id) == XCS_OK);
  /* the waypoint itself is within 100 m */
  ok1(Contains(atc(), "\"location\":") && !Contains(atc(), "\"waypoint\":\"\""));
  ok1(xcs_atc_set_reference(core, -1) == XCS_OK);
  ok1(!Contains(atc(), "\"location\":"));
  ok1(xcs_atc_set_declination(core, 0) == XCS_OK);

  /* nearest airspace: its details and "Ack Day" */
  ok1(xcs_airspace_details_acknowledge(core, 2) == XCS_ERROR_INVALID_ARGUMENT);
  const auto details = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_airspace_details(core, b, s, l);
    });
  };
  /* none yet: the replay ends 30 km from the nearest airspace, the
     limit of upstream's search (checked on a phone instead) */
  ok1(details() == "{}");
  ok1(xcs_airspace_details_acknowledge(core, 1) == XCS_ERROR_STATE);

  xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, e_WindSpeed_Est);
  xcs_set_data_file(core, XCS_DATA_AIRSPACE, nullptr);
  xcs_set_data_file(core, XCS_DATA_MAP, nullptr);
}

static void
TestUnits(xcs_core *core)
{
  auto json = UnitsJson(core);
  ok1(json.find("{\"unit\":10,\"name\":\"ft\"") != std::string::npos);
  ok1(json.find("\"presets\":[{\"name\":") != std::string::npos);
  /* each preset says what it sets: altitude (2) in m (9) for the
     European one, in ft (10) for the American one */
  {
    const auto european = json.find("{\"name\":\"European\",\"units\":[");
    const auto american = json.find("{\"name\":\"American\",\"units\":[");
    ok1(european != std::string::npos && american != std::string::npos &&
        json.find("{\"group\":2,\"unit\":9}", european) <
        json.find("\"name\":\"British\"") &&
        json.find("{\"group\":2,\"unit\":10}", american) <
        json.find("\"name\":\"Australian\""));
  }

  /* altitude (2) in feet (10), not in km (1) */
  ok1(xcs_units_set(core, 2, 10) == XCS_OK);
  ok1(UnitsJson(core).find("{\"group\":2,\"unit\":10,") != std::string::npos);
  ok1(xcs_units_set(core, 2, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_units_set(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);

  /* aircraft speed (4) in knots (5): wind speed (6) follows */
  ok1(xcs_units_set(core, 4, 5) == XCS_OK);
  ok1(UnitsJson(core).find("{\"group\":6,\"unit\":5}") != std::string::npos);

  ok1(xcs_units_preset(core, 99) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_units_preset(core, 0) == XCS_OK);
  json = UnitsJson(core);
  ok1(json.find("\"preset\":0") != std::string::npos &&
      json.find("{\"group\":2,\"unit\":9,") != std::string::npos);
}

static void
TestAirspaceOptions(xcs_core *core)
{
  int32_t value = -1;
  ok1(xcs_airspace_set_option(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNINGS, 2) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_AUTO_HIDE, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_AUTO_HIDE, 601) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_get_option(core, XCS_AIRSPACE_WARNINGS, nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_get_option(core, 99, &value) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNINGS, 0) == XCS_OK);
  ok1(xcs_airspace_get_option(core, XCS_AIRSPACE_WARNINGS, &value) == XCS_OK && value == 0);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_AUTO_HIDE, 10) == XCS_OK);
  ok1(xcs_airspace_get_option(core, XCS_AIRSPACE_AUTO_HIDE, &value) == XCS_OK && value == 10);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_ALERT_VIBRATION, 0) == XCS_OK);
  ok1(xcs_airspace_get_option(core, XCS_AIRSPACE_ALERT_VIBRATION, &value) == XCS_OK && value == 0);

  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNING_TIME, 9) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNING_TIME, 60) == XCS_OK);
  ok1(xcs_airspace_get_option(core, XCS_AIRSPACE_WARNING_TIME, &value) == XCS_OK && value == 60);

  /* class 3 is XCSoar's DANGER */
  ok1(xcs_airspace_set_class(core, 999, 1, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_airspace_set_class(core, 3, 1, 0) == XCS_OK);
  {
    char buffer[16384];
    size_t length = 0;
    ok1(xcs_airspace_classes(core, buffer, sizeof(buffer), &length) == XCS_OK &&
        std::string_view{buffer}.find("{\"class\":3,\"name\":\"Danger Area\","
                                      "\"display\":true,\"warning\":false")
        != std::string_view::npos);
  }

  /* back to the defaults */
  ok1(xcs_airspace_set_class(core, 3, 1, 1) == XCS_OK);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNING_TIME, 30) == XCS_OK);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_WARNINGS, 1) == XCS_OK);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_AUTO_HIDE, 0) == XCS_OK);
  ok1(xcs_airspace_set_option(core, XCS_AIRSPACE_ALERT_VIBRATION, 1) == XCS_OK);
}

static void
TestSafety(xcs_core *core)
{
  double arrival = -1, mc = -1, alternates = -1, value = -1;
  ok1(xcs_safety_get_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, &arrival) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_MC, &mc) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_ALTERNATES, &alternates) == XCS_OK);

  ok1(xcs_safety_set_option(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, 2001) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ARRIVAL_HEIGHT,
                            std::numeric_limits<double>::quiet_NaN()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ALTERNATES, 3) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_safety_set_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, 250) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, &value) == XCS_OK && value == 250);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_MC, 1.5) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_MC, &value) == XCS_OK && value == 1.5);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ALTERNATES, 2) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_ALTERNATES, &value) == XCS_OK && value == 2);

  ok1(xcs_safety_set_option(core, XCS_SAFETY_ARRIVAL_HEIGHT, arrival) == XCS_OK);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_MC, mc) == XCS_OK);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_ALTERNATES, alternates) == XCS_OK);

  /* the MacCready at start, which sets the one now too, as upstream's
     "Startup Task MC" */
  xcs_flight_snapshot snapshot{};
  snapshot.struct_size = sizeof(snapshot);
  ok1(xcs_get_snapshot(core, &snapshot) == XCS_OK);
  const double mc_now = snapshot.mac_cready;
  double startup = -1;
  ok1(xcs_safety_get_option(core, XCS_SAFETY_STARTUP_MC, &startup) == XCS_OK &&
      startup >= 0 && startup <= 5);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_STARTUP_MC, 5.1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_STARTUP_MC, 1.2) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_STARTUP_MC, &value) == XCS_OK &&
      std::fabs(value - 1.2) < 0.01);
  bool mc_set = false;
  for (unsigned i = 0; i < 50 && !mc_set; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    mc_set = xcs_get_snapshot(core, &snapshot) == XCS_OK &&
      std::fabs(snapshot.mac_cready - 1.2) < 0.01;
  }
  ok1(mc_set);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_STARTUP_MC, startup) == XCS_OK);

  /* the safety glide cone: off, or a whole ratio */
  ok1(xcs_safety_get_option(core, XCS_SAFETY_GLIDE_RATIO, &value) == XCS_OK &&
      value == 0);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, 3) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, 61) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, 20.4) == XCS_OK);
  ok1(xcs_safety_get_option(core, XCS_SAFETY_GLIDE_RATIO, &value) == XCS_OK &&
      value == 20);
  ok1(xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, 0) == XCS_OK);
  ok1(xcs_set_mac_cready(core, mc_now) == XCS_OK);
}

static void
TestWind(xcs_core *core)
{
  int32_t circling = -1, drift = -1, value = -1;
  ok1(xcs_wind_get_option(core, XCS_WIND_CIRCLING, &circling) == XCS_OK);
  ok1(xcs_wind_get_option(core, XCS_WIND_TRAIL_DRIFT, &drift) == XCS_OK);
  ok1(xcs_wind_get_option(core, 99, &value) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_wind_set_option(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_wind_set_option(core, XCS_WIND_CIRCLING, 2) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_wind_set_option(core, XCS_WIND_CIRCLING, !circling) == XCS_OK);
  ok1(xcs_wind_get_option(core, XCS_WIND_CIRCLING, &value) == XCS_OK &&
      value == !circling);
  ok1(xcs_wind_set_option(core, XCS_WIND_TRAIL_DRIFT, !drift) == XCS_OK);
  ok1(xcs_wind_get_option(core, XCS_WIND_TRAIL_DRIFT, &value) == XCS_OK &&
      value == !drift);
  ok1(xcs_wind_set_option(core, XCS_WIND_CIRCLING, circling) == XCS_OK);
  ok1(xcs_wind_set_option(core, XCS_WIND_TRAIL_DRIFT, drift) == XCS_OK);

  xcs_wind wind{};
  ok1(xcs_wind_get(core, &wind) == XCS_ERROR_INVALID_ARGUMENT);
  wind.struct_size = sizeof(wind);

  ok1(xcs_wind_set_manual(core, -1, 0) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_wind_set_manual(core, 60, 0) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_wind_set_manual(core, 5, 361) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_wind_set_manual(core, std::numeric_limits<double>::quiet_NaN(), 0) ==
      XCS_ERROR_INVALID_ARGUMENT);

  /* in use at once, also before the next calculation */
  ok1(xcs_wind_set_manual(core, 5, 270) == XCS_OK);
  ok1(xcs_wind_get(core, &wind) == XCS_OK);
  ok1(wind.manual == 1 && wind.source == XCS_WIND_SOURCE_MANUAL);
  ok1(std::fabs(wind.speed - 5) < 0.01 && std::fabs(wind.bearing - 270) < 0.01);

  ok1(xcs_wind_clear_manual(core) == XCS_OK);
  ok1(xcs_wind_get(core, &wind) == XCS_OK && wind.manual == 0);
}

static void
TestAutoMacCready(xcs_core *core)
{
  int32_t auto_mc = -1, mode = -1, value = -1;
  ok1(xcs_mac_cready_get_option(core, XCS_MC_AUTO, &auto_mc) == XCS_OK);
  ok1(xcs_mac_cready_get_option(core, XCS_MC_AUTO_MODE, &mode) == XCS_OK);

  ok1(xcs_mac_cready_set_option(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO, 2) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO_MODE, 3) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO_MODE, -1) == XCS_ERROR_INVALID_ARGUMENT);

  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO, 1) == XCS_OK);
  ok1(xcs_mac_cready_get_option(core, XCS_MC_AUTO, &value) == XCS_OK && value == 1);
  /* the pilot's MacCready turns it off, as in XCSoar */
  ok1(xcs_set_mac_cready(core, 1.0) == XCS_OK);
  ok1(xcs_mac_cready_get_option(core, XCS_MC_AUTO, &value) == XCS_OK && value == 0);
  /* and saved at once: the app may be ended without xcs_stop() */
  {
    std::ifstream file{std::filesystem::path{DATA_PATH} / "profiles" / "default.prf"};
    const std::string profile{std::istreambuf_iterator<char>{file}, {}};
    ok1(Contains(profile, "AutoMc=\"0\""));
  }

  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO_MODE, 2) == XCS_OK);
  ok1(xcs_mac_cready_get_option(core, XCS_MC_AUTO_MODE, &value) == XCS_OK && value == 2);

  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO_MODE, mode) == XCS_OK);
  ok1(xcs_mac_cready_set_option(core, XCS_MC_AUTO, auto_mc) == XCS_OK);
}

static void
TestReplayControls(xcs_core *core)
{
  ok1(xcs_replay_set_time_scale(nullptr, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_replay_set_time_scale(core, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_replay_fast_forward(core, 0) == XCS_ERROR_INVALID_ARGUMENT);
  /* nothing to skip without a replay */
  ok1(xcs_replay_fast_forward(core, 600) == XCS_ERROR_FAILED);

  /* a replay is no flight to take up again after a restart: it leaves
     the session file alone */
  const auto session_path =
    std::filesystem::path{DATA_PATH} / "xcsoar-session.txt";
  const auto session_written = std::filesystem::last_write_time(session_path);

  ok1(xcs_replay_start(core, FLIGHT, 1) == XCS_OK);
  ok1(xcs_replay_fast_forward(core, 600) == XCS_OK);

  /* in flight: the barogram tile has the flight's altitude to draw */
  xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, InfoBoxFactory::e_Barogram);
  bool barogram = false;
  for (unsigned i = 0; i < 50 && !barogram; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    barogram = Contains(GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_update(core, XCS_TILES_CIRCLING, b, s, l);
    }), "\"graphic\":{\"kind\":\"barogram\",\"points\":[[");
  }
  ok1(barogram);
  xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, InfoBoxFactory::e_WindSpeed_Est);

  /* past the take-off (about 16 minutes into the file); once flying,
     the timer would note it within a second */
  ok1(xcs_replay_fast_forward(core, 900) == XCS_OK);
  bool flying = false;
  for (unsigned i = 0; i < 200 && !flying; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot snapshot{};
    snapshot.struct_size = sizeof(snapshot);
    flying = xcs_get_snapshot(core, &snapshot) == XCS_OK &&
      (snapshot.flags & XCS_FLAG_FLYING) != 0;
  }
  ok1(flying);
  std::this_thread::sleep_for(std::chrono::milliseconds(1500));
  ok1(std::filesystem::last_write_time(session_path) == session_written);

  /* the flight's take-off, for its summary; no landing yet */
  {
    const auto analysis = GetJson([core](char *b, size_t s, size_t *l){
      return xcs_get_analysis(core, b, s, l);
    });
    ok1(Contains(analysis, "\"flight\":{\"takeoff\":") &&
        !Contains(analysis, "\"landing\":"));
  }

  /* in flight, the graphical tiles of the climb and the task */
  const auto graphic = [core](InfoBoxFactory::Type type){
    xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, type);
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_update(core, XCS_TILES_CIRCLING, b, s, l);
    });
  };
  ok1(Contains(graphic(InfoBoxFactory::e_Climb_Perc_Chart),
               "\"graphic\":{\"kind\":\"climb_percent\",\"values\":["));
  ok1(Contains(graphic(InfoBoxFactory::e_TaskProgress),
               "\"graphic\":{\"kind\":\"task_progress\",\"points\":["));
  ok1(Contains(graphic(InfoBoxFactory::e_ThermalBand),
               "\"graphic\":{\"kind\":\"thermal_band\",\"band\":{"));

  /* in a climb: the thermal assistant's lift around the circle, for
     its tile and the map */
  const auto assistant = [core]{
    return GetJson([core](char *b, size_t s, size_t *l){
      return xcs_thermal_assistant_get(core, b, s, l);
    });
  };
  bool circling = false;
  for (unsigned i = 0; i < 400 && !circling; ++i) {
    if (i % 20 == 19)
      xcs_replay_fast_forward(core, 60);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    circling = Contains(assistant(), "\"circling\":true");
  }
  ok1(circling);
  {
    const auto json = assistant();
    const auto lift = json.find("\"lift\":[");
    const auto end = json.find(']', lift);
    ok1(lift != std::string::npos && end != std::string::npos &&
        std::count(json.begin() + lift, json.begin() + end, ',') == 35);
  }
  /* the climb's samples, for the map's lift */
  ok1(Contains(Features(core, XCS_FEATURES_LIFT),
               "\"type\":\"Point\""));
  ok1(Contains(Features(core, XCS_FEATURES_LIFT), "\"climb\":"));
  /* no terrain here: no glide range, an empty collection */
  ok1(Contains(Features(core, XCS_FEATURES_REACH),
               "\"type\":\"FeatureCollection\""));
  ok1(Contains(graphic(InfoBoxFactory::THERMAL_ASSISTANT),
               "\"graphic\":{\"kind\":\"thermal_assistant\",\"circling\":true,"));
  xcs_tiles_set(core, XCS_TILES_CIRCLING, 5, InfoBoxFactory::e_WindSpeed_Est);

  /* circling: where the thermal locator puts the lift; with the trail
     drift option and a wind, the trail drifts, all of it with each fix */
  int32_t drift = 0;
  xcs_wind_get_option(core, XCS_WIND_TRAIL_DRIFT, &drift);
  xcs_wind_set_option(core, XCS_WIND_TRAIL_DRIFT, 1);
  bool located = false, drifting = false;
  for (unsigned i = 0; i < 300 && !(located && drifting); ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    if (xcs_get_snapshot(core, &s) != XCS_OK || !(s.flags & XCS_FLAG_CIRCLING))
      continue;
    located = located || ((s.valid & XCS_VALID_THERMAL) &&
                          std::fabs(s.thermal_latitude - s.latitude) < 0.02 &&
                          std::fabs(s.thermal_longitude - s.longitude) < 0.02);
    if (s.valid & XCS_VALID_WIND)
      drifting = drifting ||
        (!Contains(Features(core, XCS_FEATURES_TRAIL), "LineString") &&
         Contains(Features(core, XCS_FEATURES_TRAIL_RECENT), "LineString"));
  }
  ok1(located);
  ok1(drifting);
  xcs_wind_set_option(core, XCS_WIND_TRAIL_DRIFT, drift);

  /* the earlier climbs' sources: XCSoar keeps one only where the
     terrain gives its ground (this flight leaves benalla9's terrain) */
  ok1(Features(core, XCS_FEATURES_THERMALS).starts_with(
        "{\"type\":\"FeatureCollection\""));

  /* a replay warns of no airspace, not even inside a restricted area
     all around the flight: no banner, sound or colour on the map */
  {
    const auto path = std::filesystem::absolute(
      std::filesystem::path{DATA_PATH} / "around-the-replay.txt").string();
    std::ofstream{path} << "AC R\nAN Around the replay\nAL SFC\nAH FL200\n"
      "DP 30:00:00 S 143:00:00 E\nDP 30:00:00 S 150:00:00 E\n"
      "DP 38:00:00 S 150:00:00 E\nDP 38:00:00 S 143:00:00 E\n";
    ok1(xcs_set_data_file(core, XCS_DATA_AIRSPACE, path.c_str()) == XCS_OK);
    xcs_replay_fast_forward(core, 120);
    bool quiet = true;
    for (unsigned i = 0; i < 20; ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
      quiet = quiet && Features(core, XCS_FEATURES_AIRSPACE_STATE) == "[]" &&
        GetJson([core](char *b, size_t s, size_t *l){
          return xcs_get_airspace_warnings(core, b, s, l);
        }) == "[]";
    }
    ok1(quiet);
    xcs_set_data_file(core, XCS_DATA_AIRSPACE, nullptr);
  }

  /* the local field's margin follows the safety glide ratio (D36):
     the height the glider still needs to get there grows by about
     the distance times the difference of 1/ratio */
  {
    const auto map = std::filesystem::absolute(MAP).string();
    xcs_set_data_file(core, XCS_DATA_MAP, map.c_str());

    double ratio_before = 0;
    xcs_safety_get_option(core, XCS_SAFETY_GLIDE_RATIO, &ratio_before);

    /* the field's distance, and the height the glider needs above it:
       its own less the margin; -1 without a margin yet */
    using Home = std::pair<double, double>;
    const auto read_home = [core]() -> Home {
      xcs_flight_snapshot s{};
      s.struct_size = sizeof(s);
      if (xcs_get_snapshot(core, &s) != XCS_OK ||
          !(s.valid & XCS_VALID_HOME) || !(s.valid & XCS_VALID_NAV_ALTITUDE))
        return {-1, 0};
      return {s.home_distance, s.nav_altitude - s.home_altitude_difference};
    };

    /* the safety polar and the route planner's reach follow the setting
       within a few passes of the calculations: wait for [done] */
    const auto set_ratio = [core, read_home](double ratio, auto done) {
      xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, ratio);
      Home home{-1, 0};
      for (unsigned i = 0; i < 60; ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(500));
        home = read_home();
        if (done(home))
          break;
      }
      return home;
    };

    /* a field some way off, or the shift is too small to tell */
    Home at_30{-1, 0};
    for (const auto id : WaypointIds(core, 5, XCS_WAYPOINTS_LANDABLE)) {
      xcs_home_set(core, id);
      std::this_thread::sleep_for(std::chrono::milliseconds(1000));
      at_30 = set_ratio(30, [](Home h){ return h.first > 0; });
      if (at_30.first > 5000 && at_30.first < 150000)
        break;
      at_30.first = -1;
    }

    ok1(at_30.first > 0);
    if (at_30.first > 0) {
      const double expected = at_30.first * (1. / 10 - 1. / 30);
      const auto at_10 = set_ratio(10, [&](Home h){
        return h.first > 0 && h.second - at_30.second > 0.25 * expected;
      });
      diag("home %.0f m away: needs %.0f m at 30, %.0f m at 10 (%.0f m "
           "more expected)", at_30.first, at_30.second, at_10.second,
           expected);
      ok1(at_10.first > 0);
      ok1(at_10.second - at_30.second > 0.25 * expected &&
          at_10.second - at_30.second < 2 * expected);
    } else {
      skip(2, 0, "no landable waypoint 5 to 150 km from the replay");
    }

    xcs_safety_set_option(core, XCS_SAFETY_GLIDE_RATIO, ratio_before);
    xcs_set_data_file(core, XCS_DATA_MAP, nullptr);
  }

  /* 0 pauses */
  ok1(xcs_replay_set_time_scale(core, 0) == XCS_OK);
  ok1(xcs_replay_set_time_scale(core, 20) == XCS_OK);
  ok1(xcs_replay_stop(core) == XCS_OK);
  ok1(xcs_replay_fast_forward(core, 600) == XCS_ERROR_FAILED);
  ok1(xcs_replay_set_time_scale(core, 1) == XCS_OK);

  /* stopped in flight, and forgotten: no wind, thermal or circling of
     the replayed flight stays on the screen, also without a GPS fix
     to recalculate */
  bool forgotten = false;
  for (unsigned i = 0; i < 50 && !forgotten; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    forgotten = xcs_get_snapshot(core, &s) == XCS_OK &&
      (s.valid & (XCS_VALID_WIND | XCS_VALID_CURRENT_THERMAL |
                  XCS_VALID_LAST_THERMAL)) == 0 &&
      (s.flags & (XCS_FLAG_CIRCLING | XCS_FLAG_FLYING)) == 0;
  }
  ok1(forgotten);
  /* nor its airspace warnings (this flight has none by then; the
     Redmi 5's French replay through TMA Lyon showed one after Stop) */
  ok1(GetJson([core](char *b, size_t s, size_t *l){
    return xcs_get_airspace_warnings(core, b, s, l);
  }) == "[]");
}

/* a replay that reaches the end of its file ends itself; the core
   kept spinning in the watch timer it had just destroyed */
/* the replay's time of day (s), from its latest snapshot; -1 without */
static double
ReplayTimeOfDay(xcs_core *core)
{
  xcs_flight_snapshot s{};
  s.struct_size = sizeof(s);
  if (xcs_get_snapshot(core, &s) != XCS_OK || (s.valid & XCS_VALID_TIME) == 0)
    return -1;
  return std::fmod(s.time_utc, 86400);
}

/* the replay bar's slider: a jump to a time, forward or back, and an
   end before the file's */
static void
TestReplaySeek(xcs_core *core, Recorder &recorder)
{
  ok1(xcs_replay_seek(nullptr, 100) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_replay_seek(core, 100) == XCS_ERROR_FAILED);
  ok1(xcs_replay_set_end(core, 100) == XCS_ERROR_FAILED);

  recorder.Clear();
  ok1(xcs_replay_start(core, FLIGHT, 1) == XCS_OK);
  double start = -1;
  for (unsigned i = 0; i < 100 && start < 0; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    start = ReplayTimeOfDay(core);
  }

  /* half an hour ahead at once, then back to the tenth minute */
  ok1(xcs_replay_seek(core, start + 1800) == XCS_OK);
  ok1(std::fabs(ReplayTimeOfDay(core) - (start + 1800)) < 10);
  /* and on from there, a day and a time in every snapshot */
  std::this_thread::sleep_for(std::chrono::milliseconds(1500));
  ok1(std::fabs(ReplayTimeOfDay(core) - (start + 1800)) < 30);
  ok1(xcs_replay_seek(core, start + 600) == XCS_OK);
  ok1(std::fabs(ReplayTimeOfDay(core) - (start + 600)) < 10);

  /* ended five minutes later, as if the file ended there */
  ok1(xcs_replay_set_time_scale(core, 50) == XCS_OK);
  ok1(xcs_replay_set_end(core, start + 900) == XCS_OK);
  bool finished = false;
  for (unsigned i = 0; i < 300 && !finished; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    const std::lock_guard lock{recorder.mutex};
    finished = recorder.replay_finished > 0;
  }
  ok1(finished);
  /* with the flight and its contest, for its summary */
  {
    const std::lock_guard lock{recorder.mutex};
    ok1(Contains(recorder.replay_analysis, "\"flight\":{\"takeoff\":") &&
        Contains(recorder.replay_analysis, "\"contest\":{"));
  }
}

static void
TestReplayToEnd(xcs_core *core, Recorder &recorder)
{
  recorder.Clear();
  ok1(xcs_replay_start(core, FLIGHT, 2000) == XCS_OK);

  bool finished = false;
  for (unsigned i = 0; i < 1200 && !finished; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    const std::lock_guard lock{recorder.mutex};
    finished = recorder.replay_finished > 0;
  }
  ok1(finished);

  /* the replayed flight comes with the event, for its summary: the
     glide computer forgets it then */
  {
    const std::lock_guard lock{recorder.mutex};
    ok1(Contains(recorder.replay_analysis, "\"flight\":{\"takeoff\":") &&
        Contains(recorder.replay_analysis, "\"contest\":{"));
  }

  /* the core's main thread still answers, and the replay is over */
  double value;
  ok1(xcs_safety_get_option(core, XCS_SAFETY_MC, &value) == XCS_OK);
  ok1(xcs_replay_fast_forward(core, 600) == XCS_ERROR_FAILED);
  ok1(xcs_replay_set_time_scale(core, 1) == XCS_OK);

}

static std::string
HomeName(xcs_core *core)
{
  xcs_flight_snapshot s{};
  s.struct_size = sizeof(s);
  return xcs_get_snapshot(core, &s) == XCS_OK ? std::string{s.home_name}
    : std::string{};
}

static bool
WaitForHome(xcs_core *core, const std::string &name)
{
  for (unsigned i = 0; i < 50; ++i) {
    if (HomeName(core) == name)
      return true;
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
  }
  return false;
}

/** The id of the landable waypoint with this name; 0 if there is none. */
static unsigned
FieldId(xcs_core *core, const char *name)
{
  char buffer[4096];
  size_t length = 0;
  if (xcs_waypoints_search(core, name, XCS_WAYPOINTS_LANDABLE, 1,
                           buffer, sizeof(buffer), &length) != XCS_OK)
    return 0;

  const std::string json{buffer};
  const auto i = json.find("\"id\":");
  return i == std::string::npos ? 0
    : std::strtoul(json.c_str() + i + 5, nullptr, 10);
}

/**
 * Replay the test flight to just past its take-off, as
 * TestReplayControls(): at a speed at which the take-off is seen where
 * and at the height it happened.
 */
static bool
ReplayPastTakeoff(xcs_core *core)
{
  if (xcs_replay_start(core, FLIGHT, 1) != XCS_OK ||
      xcs_replay_fast_forward(core, 600) != XCS_OK ||
      xcs_replay_fast_forward(core, 900) != XCS_OK)
    return false;

  for (unsigned i = 0; i < 200; ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    if (xcs_get_snapshot(core, &s) == XCS_OK && (s.flags & XCS_FLAG_FLYING))
      return true;
  }
  return false;
}

/**
 * A take-off makes the field it was from the local field (D42), over
 * the pilot's choice from before; a replay's only while it runs.  The
 * test flight takes off at Corowa.
 */
static void
TestTakeoffField(xcs_core *core)
{
  const auto path = std::filesystem::absolute(
    std::filesystem::path{DATA_PATH} / "fields.cup").string();
  const auto write = [core, &path](const char *corowa_elevation,
                                   bool far = true){
    std::ofstream file{path};
    file << "name,code,country,lat,lon,elev,style,rwdir,rwlen,freq,desc\n";
    if (far)
      file << "\"Test Far Field\",FAR,AU,3633.083S,14600.333E,174m,5,,,,\n";
    file << "\"Test Corowa Field\",COR,AU,3559.617S,14621.200E,"
         << corowa_elevation << ",5,,,,\n";
    file.close();
    xcs_set_data_file(core, XCS_DATA_WAYPOINTS, path.c_str());
  };

  /* with no local field before (a new install), the replay's take-off
     chooses one and its end leaves none.  Without the far field: it is
     at Benalla, where TestHome()'s field was, which would come back by
     its location */
  write("122m", false);
  ok1(ReplayPastTakeoff(core));
  ok1(WaitForHome(core, "Test Corowa Field"));
  ok1(xcs_replay_stop(core) == XCS_OK);
  ok1(WaitForHome(core, ""));

  /* the field is at the height of the take-off */
  write("122m");
  {
    /* its style in the file is a paved airfield's */
    char buffer[4096];
    size_t length;
    ok1(xcs_waypoint_get(core, FieldId(core, "Test Corowa"), buffer,
                         sizeof(buffer), &length) == XCS_OK &&
        Has(buffer, "\"surface\":\"paved\""));
  }
  ok1(xcs_home_set(core, FieldId(core, "Test Far")) == XCS_OK &&
      WaitForHome(core, "Test Far Field"));
  ok1(ReplayPastTakeoff(core));
  ok1(WaitForHome(core, "Test Corowa Field"));
  /* XCSoar's goto to the take-off is not made: the pilot chose no route */
  {
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    ok1(xcs_get_snapshot(core, &s) == XCS_OK &&
        (s.valid & XCS_VALID_NEXT_NAME) == 0);
  }
  /* the replay takes its local field with it */
  ok1(xcs_replay_stop(core) == XCS_OK);
  ok1(WaitForHome(core, "Test Far Field"));

  /* a field far from the height of the take-off is not where the
     glider took off from: a take-off detected in the air */
  write("1000m");
  ok1(WaitForHome(core, "Test Far Field"));
  ok1(ReplayPastTakeoff(core));
  std::this_thread::sleep_for(std::chrono::milliseconds(1500));
  ok1(HomeName(core) == "Test Far Field");
  ok1(xcs_replay_stop(core) == XCS_OK);

  xcs_set_data_file(core, XCS_DATA_WAYPOINTS, nullptr);
}

static void
TestStarted(xcs_core *core, Recorder &recorder)
{
  ok1(xcs_start(core) == XCS_ERROR_STATE);

  xcs_flight_snapshot s{};
  s.struct_size = 4;
  ok1(xcs_get_snapshot(core, &s) == XCS_ERROR_INVALID_ARGUMENT);
  s.struct_size = sizeof(s);
  ok1(xcs_get_snapshot(core, &s) == XCS_OK);
  ok1(s.struct_size == sizeof(s));
  ok1(s.api_version == XCS_API_VERSION);
  ok1(s.sequence >= 1);
  /* that flight's settings are back */
  ok1(std::fabs(s.bugs - 0.85) < 0.001);
  ok1(std::fabs(s.qnh - 1003) < 0.01);
  /* no plane yet: no polar */
  ok1((s.flags & XCS_FLAG_NO_POLAR) != 0);

  ok1(xcs_set_mac_cready(core, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_mac_cready(core, 6) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_mac_cready(core, std::numeric_limits<double>::quiet_NaN()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_mac_cready(core, 1.5) == XCS_OK);

  /* the profile's plane decides the maximum (0 without water) */
  const double ballast = s.max_ballast / 2;
  ok1(xcs_set_ballast(core, -1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_ballast(core, std::numeric_limits<double>::quiet_NaN()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_ballast(core, s.max_ballast + 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_ballast(core, ballast) == XCS_OK);

  ok1(xcs_set_bugs(core, 0.4) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_bugs(core, 1.1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_bugs(core, std::numeric_limits<double>::quiet_NaN()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_bugs(core, 0.8) == XCS_OK);

  ok1(xcs_set_qnh(core, 849) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_qnh(core, 1301) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_qnh(core, std::numeric_limits<double>::quiet_NaN()) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_set_qnh(core, 1020) == XCS_OK);

  /* the host build always has a (possibly silent) vario sound */
  int32_t value = -1;
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO, 2) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_set_option(core, 99, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_VOLUME, 101) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_get_option(core, XCS_SOUND_VARIO, nullptr) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO, 1) == XCS_OK);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_VOLUME, 60) == XCS_OK);
  ok1(xcs_sound_get_option(core, XCS_SOUND_VARIO, &value) == XCS_OK && value == 1);
  ok1(xcs_sound_get_option(core, XCS_SOUND_VARIO_VOLUME, &value) == XCS_OK && value == 60);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO, 0) == XCS_OK);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_SWITCHING, 2) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_DEAD_BAND_MIN, 1) == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_DEAD_BAND_MIN, -50) == XCS_OK);
  ok1(xcs_sound_get_option(core, XCS_SOUND_VARIO_DEAD_BAND_MIN, &value) == XCS_OK && value == -50);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_SWITCHING, 1) == XCS_OK);
  ok1(xcs_sound_get_option(core, XCS_SOUND_VARIO_SWITCHING, &value) == XCS_OK && value == 1);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_SWITCHING, 0) == XCS_OK);
  ok1(xcs_sound_set_option(core, XCS_SOUND_VARIO_DEAD_BAND_MIN, -30) == XCS_OK);

  ok1(xcs_replay_run(core, "test/data/does-not-exist.igc", 60, nullptr)
      == XCS_ERROR_FAILED);

  /* deterministic replay of a whole flight */
  recorder.Clear();
  uint32_t fixes = 0;
  ok1(xcs_replay_run(core, FLIGHT, 60, &fixes) == XCS_OK);
  ok1(fixes > 1000);

  {
    const std::lock_guard lock{recorder.mutex};
    ok1(recorder.snapshots.size() > 50);
    ok1(recorder.replay_finished == 1);

    bool increasing = true, flew = false, located = false,
      mc_kept = true, polar_kept = true, qnh_kept = true, baro = false;
    uint64_t last = 0;
    for (const auto &snapshot : recorder.snapshots) {
      increasing = increasing && snapshot.sequence > last;
      last = snapshot.sequence;
      flew = flew || (snapshot.flags & XCS_FLAG_FLYING);
      located = located || (snapshot.valid & XCS_VALID_LOCATION);
      mc_kept = mc_kept && equals(snapshot.mac_cready, 1.5);
      polar_kept = polar_kept && equals(snapshot.ballast, ballast) &&
        equals(snapshot.bugs, 0.8) && snapshot.wing_loading >= 0;
      qnh_kept = qnh_kept && (snapshot.valid & XCS_VALID_QNH) &&
        equals(snapshot.qnh, 1020);
      /* the IGC file's pressure altitude, with the QNH set above */
      baro = baro || ((snapshot.valid & XCS_VALID_STATIC_PRESSURE) &&
                      (snapshot.valid & XCS_VALID_BARO_ALTITUDE));
    }
    ok1(increasing);
    ok1(flew);
    ok1(located);
    ok1(mc_kept);
    ok1(polar_kept);
    ok1(qnh_kept);
    ok1(baro);
  }

  /* the analysis pages after a whole flight */
  {
    size_t length;
    ok1(xcs_get_analysis(core, nullptr, 0, &length) == XCS_ERROR_INVALID_ARGUMENT);

    char small[16];
    ok1(xcs_get_analysis(core, small, sizeof(small), &length) == XCS_ERROR_INVALID_ARGUMENT &&
        length > sizeof(small));

    std::string json(length + 1, '\0');
    ok1(xcs_get_analysis(core, json.data(), json.size(), &length) == XCS_OK);
    json.resize(length);
    /* the app's parser test reads it (mobile/core: analysis.json) */
    if (const char *path = getenv("CORE_ANALYSIS_JSON"))
      if (FILE *f = fopen(path, "w")) {
        fputs(json.c_str(), f);
        fclose(f);
      }
    ok1(json.find("\"barograph\":{\"altitude\":[[") != std::string::npos);
    ok1(json.find("\"thermals\":[[") != std::string::npos &&
        json.find("\"average\":") != std::string::npos);
    ok1(json.find("\"results\":[{") != std::string::npos &&
        json.find("\"trace\":[[") != std::string::npos);
    /* the other pages of upstream's analysis dialog */
    ok1(json.find("\"vario_histogram\":{\"mac_cready\":") != std::string::npos &&
        json.find("\"circling\":[[") != std::string::npos);
    /* only heights with a wind measurement for the time now, which
       after this replay is the live clock */
    ok1(json.find("\"wind\":{\"levels\":[") != std::string::npos);
    ok1(json.find("\"thermal_band\":{") != std::string::npos &&
        json.find("\"collection\":[[") != std::string::npos);
    /* no plane yet, so no polar (TestPlanesAndCrew() has them) */
    ok1(json.find("\"polar\":{}") != std::string::npos);
    ok1(json.find("\"mac_cready\":{}") != std::string::npos);
    /* no temperature probe in the IGC file */
    ok1(json.find("\"temperature\":{\"levels\":[]}") != std::string::npos);
    /* the airspace cross-section: 50 km along the track, or none when
       the replay's last fix has no track */
    ok1(json.find("\"airspace\":{\"range\":5E4,\"heights\":[") != std::string::npos ||
        json.find("\"airspace\":null") != std::string::npos);
  }

  ok1(recorder.HasEvent(XCS_GCE_TAKEOFF));
  ok1(recorder.HasEvent(XCS_GCE_FLIGHTMODE_CLIMB));
  ok1(recorder.HasEvent(XCS_GCE_FLIGHTMODE_CRUISE));

  /* callbacks only ever run on one thread, the core main thread */
  {
    const std::lock_guard lock{recorder.mutex};
    ok1(recorder.callback_threads.size() == 1);
    ok1(recorder.callback_threads.count(std::this_thread::get_id()) == 0);
  }

  /* commands from several threads at once */
  std::atomic<unsigned> failures{0};
  std::vector<std::thread> threads;
  for (unsigned i = 0; i < 4; ++i)
    threads.emplace_back([core, &failures, i]{
      xcs_flight_snapshot t{};
      t.struct_size = sizeof(t);
      for (unsigned j = 0; j < 50; ++j) {
        if (xcs_set_mac_cready(core, (i + j) % 5) != XCS_OK ||
            xcs_get_snapshot(core, &t) != XCS_OK)
          ++failures;
      }
    });
  for (auto &t : threads)
    t.join();
  ok1(failures == 0);
}

static void
TestRepositoryList()
{
  std::filesystem::create_directories(DATA_PATH);
  const std::string path = std::string{DATA_PATH} + "/repository";
  {
    FILE *f = fopen(path.c_str(), "w");
    fputs("name=FRA_FULL.xcm\n"
          "uri=http://download.xcsoar.org/source/map/region/FRA_FULL.xcm\n"
          "type=map\n"
          "area=fr\n"
          "bbox=-5,42,9,51.5\n"
          "update=2026-05-01\n"
          "\n"
          "name=france.txt\n"
          "uri=https://example.org/france.txt\n"
          "type=airspace\n"
          "\n"
          "name=FR-RASP-National-ThermalMap.dat\n"
          "uri=https://example.org/fr-rasp.dat\n"
          "type=rasp\n", f);
    fclose(f);
  }

  char buffer[4096];
  size_t length = 0;
  ok1(xcs_repository_list(nullptr, buffer, sizeof(buffer), &length)
      == XCS_ERROR_INVALID_ARGUMENT);
  ok1(xcs_repository_list("does/not/exist", buffer, sizeof(buffer), &length)
      == XCS_ERROR_FAILED);
  ok1(xcs_repository_list(path.c_str(), buffer, sizeof(buffer), &length)
      == XCS_OK);

  const std::string json{buffer};
  ok1(json.find("\"name\":\"FRA_FULL.xcm\"") != std::string::npos);
  ok1(json.find("\"type\":\"map\"") != std::string::npos);
  ok1(json.find("\"folder\":\"maps\"") != std::string::npos);
  ok1(json.find("\"type\":\"rasp\"") != std::string::npos);
  ok1(json.find("\"updated\":\"2026-05-01\"") != std::string::npos);
  ok1(json.find("\"type\":\"airspace\"") != std::string::npos);
  /* west, south, east, north; the airspace file has none */
  ok1(json.find("\"bbox\":[-5E0,4.2E1,9E0,5.15E1]") != std::string::npos);
  ok1(json.find("\"bbox\"") == json.rfind("\"bbox\""));
}

int
main()
{
  plan_tests(4 + 4 + 9 + 17 + 6 + 55 + 15 + 35 + 11 + 23 + 11 + 7 + 23 + 17 + 8 + 9 + 14 + 10 + 7 + 1 + 10 + 2 + 11 + 16 + 9 + 6 + 28 + 5 + 15 + 7 + 38 + 7 + 2 + 1 + 8 + 2 + 9 + 2 + 2 + 8 + 1 + 1 + 3 + 1 + 1 + 3 + 3 + 3 + 1 + 1 + 1 + 2 + 1 + 5 + 24 + 2 + 2 + 1 + 7 + 8 + 5 + 5 + 1 + 1 + 3 + 2 + 2 + 2 + 13 + 6 + 1 + 4 + 4 + 3 + 1 + 14 + 1 + 1 + 3);

  Recorder recorder;
  TestCreateArguments(recorder);
  TestRepositoryList();

  /* start as on a new phone (and in CI): no profile, no plane; but
     with the session file of a flight that Android ended the app in */
  std::filesystem::remove_all(DATA_PATH);
  std::filesystem::create_directories(DATA_PATH);
  std::ofstream{std::filesystem::path{DATA_PATH} / "xcsoar-session.txt"}
    << "Flying=\"1\"\nBugs=\"0.85\"\nQNH=\"1003\"\n";

  const auto config = MakeConfig(recorder);
  xcs_core *core = nullptr;
  ok1(xcs_create(&config, &core) == XCS_OK);

  xcs_core *second = nullptr;
  ok1(xcs_create(&config, &second) == XCS_ERROR_BUSY);

  TestNotStarted(core);

  ok1(xcs_start(core) == XCS_OK);
  TestStarted(core, recorder);
  TestDataFiles(core);
  TestTask(core);
  TestHome(core);
  TestUnits(core);
  TestAirspaceOptions(core);
  TestSafety(core);
  TestWind(core);
  TestAutoMacCready(core);
  TestPlanesAndCrew(core);
  TestTracking(core);
  TestWeather(core);
  TestRasp(core);
  TestNotam(core);
  TestTiles(core);
  TestLanguage(core);
  TestFlightFile(core);
  TestTilePages(core);
  TestStatusPages(core);
  TestReplayControls(core);
  TestReplaySeek(core, recorder);
  TestReplayToEnd(core, recorder);
  TestTakeoffField(core);
  TestProfiles(core);

  /* the task is kept: saved as Default.tsk, loaded at the next start */
  {
    const auto map = std::filesystem::absolute(MAP).string();
    xcs_set_data_file(core, XCS_DATA_MAP, map.c_str());
    xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0);
    xcs_task_edit(core, XCS_TASK_CLEAR, 0, 0);
    for (const unsigned id : WaypointIds(core, 3))
      xcs_task_edit(core, XCS_TASK_APPEND, 0, id);
    ok1(xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0) == XCS_OK &&
        Count(TaskJson(core, XCS_TASK_ACTIVE), "\"waypoint_id\"") == 3);
  }
  /* the local field, by its name, for after the restart */
  std::string home_name;
  for (unsigned i = 0; i < 30 && home_name.empty(); ++i) {
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    xcs_flight_snapshot s{};
    s.struct_size = sizeof(s);
    if (xcs_get_snapshot(core, &s) == XCS_OK)
      home_name = s.home_name;
  }
  ok1(xcs_stop(core) == XCS_OK);

  /* the same core can be started again; a profile saved before
     MacCready was a tile gets it, in its third tile, once; saved with
     two rows, rows 3 and 4 are the design's */
  {
    const auto prf = std::filesystem::path{DATA_PATH} / "profiles" / "default.prf";
    std::ifstream in{prf};
    std::string text, line;
    while (std::getline(in, line)) {
      /* the waypoint files changed while the app was away: the number
         the local field was stored by is another field's now */
      if (line.rfind("HomeWaypoint=\"", 0) == 0) {
        const int id = std::atoi(line.c_str() + 14);
        line = "HomeWaypoint=\"" + std::to_string(id > 0 ? id - 1 : 1) + "\"";
      }
      if (line.rfind("MobileTiles", 0) != 0)
        text += line + "\n";
    }
    in.close();
    std::ofstream{prf} << text << "MobileTilesCruise=\"94,1,43,38,6,7\"\n"
                       << "MobileTilesCircling=\"21,10,117,94,1,25\"\n";
  }
  ok1(xcs_start(core) == XCS_OK);
  /* still the same field: it is looked up by its place, not its number */
  if (home_name.empty()) {
    skip(1, 0, "no local field before the restart");
  } else {
    std::string home_now;
    for (unsigned i = 0; i < 30 && home_now.empty(); ++i) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
      xcs_flight_snapshot s{};
      s.struct_size = sizeof(s);
      if (xcs_get_snapshot(core, &s) == XCS_OK)
        home_now = s.home_name;
    }
    ok1(home_now == home_name);
  }
  {
    using namespace InfoBoxFactory;
    const auto layouts = GetJson([core](char *b, size_t s, size_t *l){
      return xcs_tiles_layouts(core, b, s, l);
    });
    ok1(Contains(layouts, "{\"layouts\":[[94,1,10,38,6,7," +
                          std::to_string(e_Fin_Distance) + ",") &&
        Contains(layouts, "],[21,10,117,94,1,25," +
                          std::to_string(e_Thermal_30s) + ","));
  }
  ok1(Count(TaskJson(core, XCS_TASK_ACTIVE), "\"waypoint_id\"") == 3);
  xcs_task_edit(core, XCS_TASK_BEGIN, 0, 0);
  xcs_task_edit(core, XCS_TASK_CLEAR, 0, 0);
  xcs_task_edit(core, XCS_TASK_COMMIT, 0, 0);
  ok1(xcs_stop(core) == XCS_OK);
  xcs_destroy(core);

  /* after destroy, a new core may be created */
  ok1(xcs_create(&config, &second) == XCS_OK);
  xcs_destroy(second);

  return exit_status();
}
