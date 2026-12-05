/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright The XCSoar Project */

/*
 * xcsoar_core.h: the C API of XCSoar's headless core.
 *
 * This is the only interface between a user interface (Kotlin on
 * Android, Swift/Kotlin on iOS, test programs) and XCSoar's glide
 * computer.  See mobile/docs/ARCHITECTURE.md.
 *
 * Rules:
 *  - Plain C; no C++ types cross this boundary.
 *  - All values are SI units: metres, metres per second, degrees for
 *    angles and coordinates, seconds for time.
 *  - All functions are thread-safe unless noted.  Commands are
 *    executed on the core's own main thread; the calling thread blocks
 *    until the command has run.
 *  - Callbacks run on the core main thread.  They must return quickly
 *    and may call xcs_* functions (these run directly, without
 *    blocking).
 *  - Structs start with struct_size so fields can be appended without
 *    breaking older callers.  Existing fields never move.
 *  - Only one core may exist per process (XCSoar uses process-wide
 *    globals).
 */

#ifndef XCSOAR_CORE_H
#define XCSOAR_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** Bumped when the API changes incompatibly. */
#define XCS_API_VERSION 1

#if defined(__GNUC__) || defined(__clang__)
#define XCS_EXPORT __attribute__((visibility("default")))
#else
#define XCS_EXPORT
#endif

typedef enum xcs_status {
  XCS_OK = 0,
  /** An argument was invalid (null pointer, wrong struct_size, ...). */
  XCS_ERROR_INVALID_ARGUMENT = -1,
  /** The call is not allowed in the current state (e.g. not started). */
  XCS_ERROR_STATE = -2,
  /** Another core already exists in this process. */
  XCS_ERROR_BUSY = -3,
  /** The operation failed; details were reported as an XCS_EVENT_MESSAGE. */
  XCS_ERROR_FAILED = -4,
} xcs_status;

typedef struct xcs_core xcs_core;

/*
 * Flight snapshot: the live state, published after every sensor merge
 * and every calculation.
 */

/** Bits of xcs_flight_snapshot.valid. */
enum {
  XCS_VALID_TIME = 1u << 0,
  XCS_VALID_LOCATION = 1u << 1,
  XCS_VALID_TRACK = 1u << 2,
  XCS_VALID_GROUND_SPEED = 1u << 3,
  XCS_VALID_AIRSPEED = 1u << 4,
  XCS_VALID_GPS_ALTITUDE = 1u << 5,
  XCS_VALID_BARO_ALTITUDE = 1u << 6,
  XCS_VALID_NAV_ALTITUDE = 1u << 7,
  XCS_VALID_TERRAIN = 1u << 8,
  XCS_VALID_VARIO = 1u << 9,
  XCS_VALID_NETTO_VARIO = 1u << 10,
  XCS_VALID_WIND = 1u << 11,
  XCS_VALID_TASK = 1u << 12,
  XCS_VALID_NEXT_WAYPOINT = 1u << 13,
  XCS_VALID_FINAL_GLIDE = 1u << 14,
  XCS_VALID_SPEED_TO_FLY = 1u << 15,
  XCS_VALID_LD = 1u << 16,
  XCS_VALID_LD_REQUIRED = 1u << 17,
  XCS_VALID_NEXT_TIME = 1u << 18,
  XCS_VALID_TASK_SPEED = 1u << 19,
  XCS_VALID_CURRENT_THERMAL = 1u << 20,
  XCS_VALID_LAST_THERMAL = 1u << 21,
  XCS_VALID_QNH = 1u << 22,
  XCS_VALID_STATIC_PRESSURE = 1u << 23,
  /** There is a next point (a task or Go to); next_name is set, also
      before a GPS fix. */
  XCS_VALID_NEXT_NAME = 1u << 24,
  /** next_altitude_difference: needs a glide polar too. */
  XCS_VALID_NEXT_ARRIVAL = 1u << 25,
  /** thermal_latitude/longitude: circling, once XCSoar's thermal
      locator has an estimate (a few seconds in). */
  XCS_VALID_THERMAL = 1u << 26,
  /** alternate_*: XCSoar's best alternate (its "Alternate 1"), with a
      GPS fix and a polar. */
  XCS_VALID_ALTERNATE = 1u << 27,
  /** home_*: the local field, XCSoar's home (xcs_home_set()), on the
      safety polar; needs a GPS fix, a polar and the field's elevation */
  XCS_VALID_HOME = 1u << 28,
};

/** Bits of xcs_flight_snapshot.flags. */
enum {
  /** A real (non-replay, non-simulated) GPS is connected. */
  XCS_FLAG_GPS_REAL = 1u << 0,
  XCS_FLAG_FLYING = 1u << 1,
  XCS_FLAG_CIRCLING = 1u << 2,
  /** Above final glide to the task finish. */
  XCS_FLAG_FINAL_GLIDE = 1u << 3,
  XCS_FLAG_REPLAY = 1u << 4,
  /** XCSoar sets the MacCready itself (xcs_mac_cready_set_option()). */
  XCS_FLAG_AUTO_MC = 1u << 5,
  /** No glide polar: no plane is set up (or its polar is invalid), so
      final glide, speed to fly and reach are off (upstream's "No polar
      is set up" warning). */
  XCS_FLAG_NO_POLAR = 1u << 6,
  /** The all-up mass (glider, crew, water) is above the plane's maximum
      take-off mass (upstream shows the wing loading in red then). */
  XCS_FLAG_OVER_MTOW = 1u << 7,
};

typedef struct xcs_flight_snapshot {
  uint32_t struct_size;
  uint32_t api_version;

  /** Increases with every published snapshot. */
  uint64_t sequence;

  /** XCS_VALID_* bits: which fields below hold data. */
  uint32_t valid;
  /** XCS_FLAG_* bits. */
  uint32_t flags;

  /** UTC, seconds since 1970-01-01 (XCS_VALID_TIME). */
  double time_utc;
  /** Flight time so far; 0 if not flying yet. */
  double flight_time;

  /** WGS84 (XCS_VALID_LOCATION). */
  double latitude;
  double longitude;

  /** Track over ground, degrees true (XCS_VALID_TRACK). */
  double track;
  double ground_speed;
  /** XCS_VALID_AIRSPEED */
  double true_airspeed;
  double indicated_airspeed;

  /** Above MSL (XCS_VALID_GPS_ALTITUDE / _BARO_ALTITUDE / _NAV_ALTITUDE).
      nav_altitude is the one XCSoar uses for calculations. */
  double gps_altitude;
  double baro_altitude;
  double nav_altitude;

  /** XCS_VALID_TERRAIN */
  double terrain_altitude;
  double altitude_agl;

  /** Total energy vario, instantaneous and 30 s average (XCS_VALID_VARIO). */
  double vario;
  double average_vario;
  /** XCS_VALID_NETTO_VARIO */
  double netto_vario;

  /** Wind the glider flies in: speed, and the direction it comes from,
      degrees true (XCS_VALID_WIND). */
  double wind_speed;
  double wind_bearing;

  /** Current MacCready setting (always valid). */
  double mac_cready;

  /** Distance and bearing to the next task point
      (XCS_VALID_NEXT_WAYPOINT: a next point and a GPS fix). */
  double next_distance;
  double next_bearing;
  /** Altitude above (positive) or below the glide path to the next
      point, at the current MacCready (XCS_VALID_NEXT_ARRIVAL). */
  double next_altitude_difference;

  /** Final glide to the task finish (XCS_VALID_FINAL_GLIDE). */
  double task_remaining_distance;
  double final_glide_altitude_difference;

  /** UTF-8, zero-terminated, possibly truncated at a character
      boundary (XCS_VALID_NEXT_NAME). */
  char next_name[64];

  /* appended in API version 1 (struct_size 368); the values and their
     validity are those of the matching XCSoar InfoBoxes */

  /** Speed to fly, IAS (XCS_VALID_SPEED_TO_FLY; "Speed dolphin"). */
  double speed_to_fly;
  /** Current glide ratio over ground (XCS_VALID_LD; "L/D instantaneous"). */
  double ld;
  /** Glide ratio needed to the next point; 0 means "+++", no glide
      needed (XCS_VALID_LD_REQUIRED; "Next L/D"). */
  double ld_required;
  /** Time to the next point at the current MacCready, s
      (XCS_VALID_NEXT_TIME; "Next ETE"). */
  double next_time_remaining;
  /** Achieved task speed, m/s (XCS_VALID_TASK_SPEED; "Speed task"). */
  double task_speed;
  /** The thermal being climbed: average climb (m/s), height gained (m)
      and time (s) (XCS_VALID_CURRENT_THERMAL; "Thermal avg/gain"). */
  double current_thermal_lift;
  double current_thermal_gain;
  double current_thermal_duration;
  /** The last thermal, same fields (XCS_VALID_LAST_THERMAL). */
  double last_thermal_lift;
  double last_thermal_gain;
  double last_thermal_duration;

  /* appended in API version 1 (struct_size 400); always valid */

  /** Water ballast on board, litres. */
  double ballast;
  /** The plane's maximum water ballast, litres; 0 if it carries none. */
  double max_ballast;
  /** Performance left by bugs, XCSoar's convention: 1 clean, 0.5
      means the sink rate is doubled. */
  double bugs;
  /** Wing loading, kg/m²; 0 if the plane's wing area is unknown. */
  double wing_loading;

  /* appended in API version 1 (struct_size 416) */

  /** QNH, hPa (XCS_VALID_QNH: set by the pilot, a device or XCSoar's
      automatic QNH on the ground).  Without it, the standard
      atmosphere, and baro_altitude is not valid. */
  double qnh;
  /** Static pressure, hPa (XCS_VALID_STATIC_PRESSURE): from a
      barometer, the phone's or a device's. */
  double static_pressure;

  /** Where the lift is while circling: XCSoar's thermal locator's
      estimate of the thermal's core at the glider's altitude, degrees
      (XCS_VALID_THERMAL).  XCSoar's map centres on it then. */
  double thermal_latitude;
  double thermal_longitude;

  /* appended in API version 1 (struct_size 528) */

  /** XCSoar's best alternate, the first of its alternates as the
      safety settings sort them (XCS_VALID_ALTERNATE): on the safety
      polar (the glide cone when set), the field to land on if the
      day ends here.  Distance m, bearing degrees true, and the height
      left above the arrival height on getting there (negative: out
      of reach). */
  double alternate_distance;
  double alternate_bearing;
  double alternate_altitude_difference;
  /** For xcs_waypoint_get() and xcs_goto_waypoint(). */
  uint32_t alternate_id;
  uint32_t alternate_reserved;
  /** UTF-8, null-terminated. */
  char alternate_name[64];

  /* appended in API version 1 (struct_size 624) */

  /** The local field, XCSoar's home (XCS_VALID_HOME): the field the
      pilot flies from, set with xcs_home_set().  Like the alternate,
      on the safety polar (the glide cone when set), the arrival height
      kept and the terrain in the way counted when XCSoar knows it, as
      the waypoint's page: distance m, bearing degrees true, and the
      height left above the arrival height on getting there (negative:
      out of reach). */
  double home_distance;
  double home_bearing;
  double home_altitude_difference;
  /** For xcs_waypoint_get() and xcs_goto_waypoint().  XCSoar numbers
      the waypoints again when a waypoint file changes: read it from
      each snapshot, never keep it. */
  uint32_t home_id;
  uint32_t home_reserved;
  /** UTF-8, null-terminated.  Set as soon as a field is chosen, also
      without a fix; XCS_VALID_HOME then waits for it. */
  char home_name[64];
} xcs_flight_snapshot;

/*
 * Events: things that happen, as opposed to state.
 */

typedef enum xcs_event_type {
  /** A glide computer event; code is an XCS_GCE_* value. */
  XCS_EVENT_GLIDE_COMPUTER = 1,
  /** A message for the pilot; text (and optionally detail) are set. */
  XCS_EVENT_MESSAGE = 2,
  /** The replay reached the end of its file; detail is the replayed
      flight's analysis (xcs_get_analysis()) if it took off, as the
      glide computer forgets it then. */
  XCS_EVENT_REPLAY_FINISHED = 3,
} xcs_event_type;

/** Stable codes of XCS_EVENT_GLIDE_COMPUTER. */
typedef enum xcs_gce {
  XCS_GCE_OTHER = 0,
  XCS_GCE_TAKEOFF = 1,
  XCS_GCE_LANDING = 2,
  XCS_GCE_FLIGHTMODE_CLIMB = 3,
  XCS_GCE_FLIGHTMODE_CRUISE = 4,
  XCS_GCE_FLIGHTMODE_FINALGLIDE = 5,
  XCS_GCE_FINALGLIDE_ABOVE = 6,
  XCS_GCE_FINALGLIDE_BELOW = 7,
  XCS_GCE_FINALGLIDE_TERRAIN = 8,
  XCS_GCE_LANDABLE_UNREACHABLE = 9,
  XCS_GCE_TASK_START = 10,
  XCS_GCE_TASK_NEXTWAYPOINT = 11,
  XCS_GCE_TASK_FINISH = 12,
  XCS_GCE_ARM_READY = 13,
  XCS_GCE_AIRSPACE_NEAR = 14,
  XCS_GCE_AIRSPACE_ENTER = 15,
  XCS_GCE_AIRSPACE_LEAVE = 16,
  XCS_GCE_FLARM_TRAFFIC = 17,
  XCS_GCE_FLARM_NOTRAFFIC = 18,
  XCS_GCE_FLARM_NEWTRAFFIC = 19,
  XCS_GCE_GPS_CONNECTION_WAIT = 20,
  XCS_GCE_GPS_FIX_WAIT = 21,
  XCS_GCE_HEIGHT_MAX = 22,
  XCS_GCE_TEAM_POS_REACHED = 23,
  XCS_GCE_POLAR_CHANGED = 24,
  XCS_GCE_ALTERNATE_CHANGED = 25,
  XCS_GCE_COMMPORT_RESTART = 26,
} xcs_gce;

typedef struct xcs_event {
  uint32_t struct_size;
  /** xcs_event_type */
  uint32_t type;
  /** Depends on type (xcs_gce for XCS_EVENT_GLIDE_COMPUTER). */
  uint32_t code;
  /** UTF-8 or NULL; valid only during the callback. */
  const char *text;
  const char *detail;
} xcs_event;

typedef void (*xcs_snapshot_callback)(void *ctx,
                                      const xcs_flight_snapshot *snapshot);
typedef void (*xcs_event_callback)(void *ctx, const xcs_event *event);

/** Bits of xcs_config.flags. */
enum {
  /** Do not open any device (GPS, sensors, varios, loggers): for replay,
      flight analysis and tests, e.g. on machines without the hardware. */
  XCS_CONFIG_NO_DEVICES = 1u << 0,
};

typedef struct xcs_config {
  uint32_t struct_size;
  /** Must be XCS_API_VERSION. */
  uint32_t api_version;

  /** The XCSoarData directory (UTF-8).  It is created if missing. */
  const char *data_path;

  /** Profile file name inside profiles/, or NULL for "default.prf". */
  const char *profile;

  /** Optional; called on the core main thread. */
  xcs_snapshot_callback on_snapshot;
  xcs_event_callback on_event;
  void *callback_ctx;

  /** XCS_CONFIG_* bits. */
  uint32_t flags;
} xcs_config;

/*
 * Lifecycle.  create → start → (commands) → stop → destroy.  A core may
 * be started again after stop.
 */

XCS_EXPORT xcs_status
xcs_create(const xcs_config *config, xcs_core **core_r);

/** Start the main thread, load profile and data files, start the
    glide computer.  Blocks until the core is running. */
XCS_EXPORT xcs_status
xcs_start(xcs_core *core);

/** Save the profile and task, stop everything.  Blocks. */
XCS_EXPORT xcs_status
xcs_stop(xcs_core *core);

/** Stops the core if needed and frees it.  NULL is allowed. */
XCS_EXPORT void
xcs_destroy(xcs_core *core);

/** The version this library implements (XCS_API_VERSION). */
XCS_EXPORT uint32_t
xcs_api_version(void);

/*
 * Commands.  Require a started core.
 */

/** Set the MacCready value (m/s, 0..5) and send it to the devices.
    Like a pilot's change in XCSoar, it turns the automatic MacCready
    off. */
XCS_EXPORT xcs_status
xcs_set_mac_cready(xcs_core *core, double mac_cready);

/** XCSoar's automatic MacCready (XCSoar's profile keys in brackets). */
typedef enum xcs_mac_cready_option {
  /** 0/1: XCSoar sets the MacCready [AutoMc] */
  XCS_MC_AUTO = 1,
  /** How: 0 for final glide, 1 the average climb, 2 for final glide
      once above it, else the average climb [AutoMcMode] */
  XCS_MC_AUTO_MODE = 2,
} xcs_mac_cready_option;

/** Set an automatic MacCready option; saved in the profile.
    XCS_ERROR_INVALID_ARGUMENT for an unknown option or value. */
XCS_EXPORT xcs_status
xcs_mac_cready_set_option(xcs_core *core, uint32_t option, int32_t value);

XCS_EXPORT xcs_status
xcs_mac_cready_get_option(xcs_core *core, uint32_t option, int32_t *value_r);

/** Set the water ballast (litres, 0..max_ballast of the snapshot) and
    send it to the devices. */
XCS_EXPORT xcs_status
xcs_set_ballast(xcs_core *core, double litres);

/** Set the bugs (0.5..1, 1 = clean, as in the snapshot) and send them
    to the devices. */
XCS_EXPORT xcs_status
xcs_set_bugs(xcs_core *core, double bugs);

/** Set the QNH (hPa, 850..1300, the range of XCSoar's flight setup)
    and send it to the devices. */
XCS_EXPORT xcs_status
xcs_set_qnh(xcs_core *core, double hpa);

/**
 * XCSoar's units and the pilot's choice, for the app to format values
 * like XCSoar's Formatter (JSON, UTF-8, null-terminated):
 *
 *   {"units": [{"unit": 1, "name": "km", "factor": 0.001,
 *               "offset": 0.0}, ...],
 *    "groups": [{"group": 1, "unit": 1, "choices": [3, 2, 1]}, ...],
 *    "presets": [{"name": "European",
 *                 "units": [{"group": 1, "unit": 1}, ...]}, ...],
 *    "preset": 0}
 *
 * A unit's value is SI × factor + offset.  "unit" is XCSoar's Unit
 * enum, "group" its UnitGroup (1 distance, 2 altitude, 3 temperature,
 * 4 aircraft speed, 5 vertical speed, 6 wind speed, 7 task speed,
 * 8 pressure, 9 wing loading, 10 mass); "choices" are the units the
 * pilot may set (wind speed follows aircraft speed).  A preset's
 * "units" are those it sets, by group.  "preset": the preset the
 * settings equal, -1 for none.
 *
 * @param length_r as for xcs_get_data_status()
 */
XCS_EXPORT xcs_status
xcs_units_get(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/** Set the unit of a group (one of its "choices"); applied at once
    (the map too) and saved in the profile. */
XCS_EXPORT xcs_status
xcs_units_set(xcs_core *core, uint32_t group, uint32_t unit);

/** Load XCSoar's unit preset `index` (see "presets"); saved. */
XCS_EXPORT xcs_status
xcs_units_preset(xcs_core *core, uint32_t index);

/** Load the translations again, as at start: the profile's language,
    else the platform's (on Android, the app's own language, which the
    pilot can change while the core runs). */
XCS_EXPORT xcs_status
xcs_reload_language(xcs_core *core);

/** Sound options (XCSoar's profile keys in brackets). */
typedef enum xcs_sound_option {
  /** 0/1: the vario sound, XCSoar's synthesiser [AudioVario2] */
  XCS_SOUND_VARIO = 1,
  /** 0..100: its level in XCSoar's mixer; the system volume (media
      stream on Android) applies on top [SoundVolume] */
  XCS_SOUND_VARIO_VOLUME = 2,
  /** 0 manual (the vario), 1 auto: speed to fly in cruise, which needs
      airspeed and a total energy vario, else the vario
      [VarioSoundSwitchingMode] */
  XCS_SOUND_VARIO_SWITCHING = 3,
  /** 0/1: silent while the lift is in the dead band
      [VarioDeadBandEnabled] */
  XCS_SOUND_VARIO_DEAD_BAND = 4,
  /** cm/s, -500..0: the dead band's lower edge [VarioDeadBandMin] */
  XCS_SOUND_VARIO_DEAD_BAND_MIN = 5,
  /** cm/s, 0..200: the dead band's upper edge [VarioDeadBandMax] */
  XCS_SOUND_VARIO_DEAD_BAND_MAX = 6,
} xcs_sound_option;

/** Set a sound option; saved in the profile.  XCS_ERROR_INVALID_ARGUMENT
    for an unknown option or value, XCS_ERROR_FAILED if this device has
    no audio output for the vario. */
XCS_EXPORT xcs_status
xcs_sound_set_option(xcs_core *core, uint32_t option, int32_t value);

XCS_EXPORT xcs_status
xcs_sound_get_option(xcs_core *core, uint32_t option, int32_t *value_r);

/** Copy the latest snapshot. */
XCS_EXPORT xcs_status
xcs_get_snapshot(xcs_core *core, xcs_flight_snapshot *snapshot);

enum {
  XCS_WAYPOINTS_ALL = 0,
  /** Airfields and outlandings. */
  XCS_WAYPOINTS_LANDABLE = 1,
  XCS_WAYPOINTS_AIRPORT = 2,
};

/**
 * Search the waypoints like XCSoar's waypoint list: name (a substring,
 * NULL or "" for all) and type filter, nearest first (from the
 * aircraft, else from home), at most max entries, as JSON:
 *
 *   [{"id": 42, "name": "Anduze", "landable": true, "airport": false,
 *     "elevation": 136.0, "distance": 23400.0, "bearing": 41.0,
 *     "reachable": true, "arrival": 340}, ...]
 *
 * "arrival" is the arrival height in metres as XCSoar's map labels
 * show it (around terrain when known, else straight glide); it and
 * "reachable" are only there for landables, with a GPS fix.  Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_waypoints_search(xcs_core *core, const char *name, uint32_t filter,
                     uint32_t max, char *buffer, size_t size,
                     size_t *length_r);

/**
 * One waypoint (an id from xcs_waypoints_search() or the map), as XCSoar's
 * waypoint details show it, as JSON:
 *
 *   {"id": 42, "name": "LFLQ Montelimar Ancone", "code": "LFLQ",
 *    "landable": true, "airport": true, "latitude": 44.58,
 *    "longitude": 4.74, "elevation": 73.0, "runway": 20,
 *    "runway_length": 1200, "surface": "paved",
 *    "frequency": "123.500",
 *    "comment": "...", "details": "...", "distance": 23400.0,
 *    "bearing": 41.0, "reachable": true, "arrival": 340}
 *
 * "code" is the file's short name (may be ""); "runway" its direction
 * in degrees, "runway_length" metres; "surface" "grass" or "paved";
 * "details" the waypoint details file's text.  Values the file does not give are left out; distance
 * and bearing need a GPS fix, "reachable" and "arrival" (as
 * xcs_waypoints_search()) a landable too.  XCS_ERROR_INVALID_ARGUMENT
 * for an unknown id.  Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_waypoint_get(xcs_core *core, uint32_t waypoint_id, char *buffer,
                 size_t size, size_t *length_r);

/**
 * Fly directly to a waypoint (XCSoar's "Go to"): the next point of the
 * snapshot becomes that waypoint.  waypoint_id comes from
 * xcs_map_items_at().  XCS_ERROR_FAILED when the profile only allows
 * landable go-to targets and this one is not.
 */
XCS_EXPORT xcs_status
xcs_goto_waypoint(xcs_core *core, uint32_t waypoint_id);

/** Make a waypoint the local field, XCSoar's home (like "Set as home" in
    its waypoint dialog): saved in the profile, the home_* fields of
    the snapshot follow it.  XCS_ERROR_INVALID_ARGUMENT for an unknown
    waypoint, or one that is not landable.

    A take-off sets it too, to the landable waypoint within 5 km of
    where the glider took off (the nearest one, at the height of the
    take-off); none, and it stays as it was.  A choice made in flight
    stands until the next take-off.  A replay's take-off is not kept: the
    profile is not written, and the local field from before comes back
    when the replay ends. */
XCS_EXPORT xcs_status
xcs_home_set(xcs_core *core, uint32_t waypoint_id);

/*
 * Airspace warnings, as XCSoar's warning manager computes them.
 */

/**
 * The active (not acknowledged) airspace warnings, most severe first, as
 * a JSON array (UTF-8, null-terminated):
 *
 *   [{"id": "0x7c3a...", "state": "inside", "name": "LF-R 46 N",
 *     "class": "Restricted", "top": "FL95", "base": "SFC",
 *     "distance": 1200.0, "time": 85.0}, ...]
 *
 * "state" is inside, near (predicted to be entered soon) or task (the
 * task crosses it); "distance" (m) and "time" (s) to the airspace are
 * present when known.  "id" is for xcs_airspace_acknowledge().  Buffer
 * rules as for xcs_get_data_status().  XCS_GCE_AIRSPACE_* events tell
 * when to ask again.
 */
XCS_EXPORT xcs_status
xcs_get_airspace_warnings(xcs_core *core, char *buffer, size_t size,
                          size_t *length_r);

enum {
  /** Until the warning changes (e.g. from near to inside). */
  XCS_ACK_WARNING = 0,
  /** For the rest of the day. */
  XCS_ACK_DAY = 1,
};

XCS_EXPORT xcs_status
xcs_airspace_acknowledge(xcs_core *core, const char *id, uint32_t mode);

/** Airspace warning options (profile keys in brackets).  The core
    computes warnings only when XCS_AIRSPACE_WARNINGS is on; the others
    say how the app presents them, and the core only keeps them. */
typedef enum xcs_airspace_option {
  /** 0/1: XCSoar's airspace warnings, on by default [AirspaceWarn] */
  XCS_AIRSPACE_WARNINGS = 1,
  /** 0/1: a tone for a new or worse warning, on by default
      [MobileAirspaceSound] */
  XCS_AIRSPACE_ALERT_SOUND = 2,
  /** 0/1: vibrate for a new or worse warning, on by default
      [MobileAirspaceVibration] */
  XCS_AIRSPACE_ALERT_VIBRATION = 3,
  /** 0..600: hide a warning after this many seconds, 0 (the default)
      keeps it until acknowledged [MobileAirspaceAutoHide] */
  XCS_AIRSPACE_AUTO_HIDE = 4,
  /** 10..1000: warn this many seconds before entering, 30 by default
      [WarningTime] */
  XCS_AIRSPACE_WARNING_TIME = 5,
  /** 10..1000: an acknowledged warning stays quiet this many seconds,
      30 by default [AcknowledgementTime] */
  XCS_AIRSPACE_ACK_TIME = 6,
} xcs_airspace_option;

/** Set an airspace warning option; saved in the profile.
    XCS_ERROR_INVALID_ARGUMENT for an unknown option or value. */
XCS_EXPORT xcs_status
xcs_airspace_set_option(xcs_core *core, uint32_t option, int32_t value);

XCS_EXPORT xcs_status
xcs_airspace_get_option(xcs_core *core, uint32_t option, int32_t *value_r);

/*
 * Safety: the margins of XCSoar's glide computer (its "Safety factors"
 * settings).
 */

typedef enum xcs_safety_option {
  /** m, 0..2000: height above the field to arrive at
      [SafetyAltitudeArrival] */
  XCS_SAFETY_ARRIVAL_HEIGHT = 1,
  /** m, 0..1000: terrain clearance on final glide
      [SafetyAltitudeTerrain] */
  XCS_SAFETY_TERRAIN_HEIGHT = 2,
  /** m/s, 0..10, in 0.1 steps: MacCready for reach and arrival heights
      [SafetyMacCready] */
  XCS_SAFETY_MC = 3,
  /** 0..1, in 0.1 steps: lowers MacCready for speed to fly when low
      [RiskGamma] */
  XCS_SAFETY_RISK_FACTOR = 4,
  /** How alternates are sorted: 0 nearest, 1 along the task, 2 toward
      home [AbortTaskMode] */
  XCS_SAFETY_ALTERNATES = 5,
  /** 0/1: the turn back marker on the map [TurnBackMarkerEnabled] */
  XCS_SAFETY_TURN_BACK_MARKER = 6,
  /** m/s, 0..5, in 0.1 steps: MacCready at start; setting it also sets
      the MacCready now [TaskMacCready] */
  XCS_SAFETY_STARTUP_MC = 7,
  /** 0 (off) or 5..60, whole: the safety glide cone.  Reach, landables
      and alternates glide at most this ratio, at Safety MC zero
      [SafetyGlideRatio] */
  XCS_SAFETY_GLIDE_RATIO = 8,
} xcs_safety_option;

/** Set a safety option; saved in the profile.  XCS_ERROR_INVALID_ARGUMENT
    for an unknown option or a value out of range. */
XCS_EXPORT xcs_status
xcs_safety_set_option(xcs_core *core, uint32_t option, double value);

XCS_EXPORT xcs_status
xcs_safety_get_option(xcs_core *core, uint32_t option, double *value_r);

/*
 * Wind: how XCSoar estimates it (its "Wind Settings") and the wind the
 * pilot sets by hand.
 */

typedef enum xcs_wind_option {
  /** 0/1: estimate the wind while circling, needs a GPS only
      [AutoWind, bit 0] */
  XCS_WIND_CIRCLING = 1,
  /** 0/1: estimate the wind in glides, needs an airspeed sensor
      [AutoWind, bit 1] */
  XCS_WIND_ZIG_ZAG = 2,
  /** 0/1: take the wind of other instruments [ExternalWind] */
  XCS_WIND_EXTERNAL = 3,
  /** 0/1: drift the snail trail with the wind when circling
      [TrailDrift] */
  XCS_WIND_TRAIL_DRIFT = 4,
} xcs_wind_option;

/** Set a wind option; saved in the profile.  XCS_ERROR_INVALID_ARGUMENT
    for an unknown option or a value other than 0 and 1. */
XCS_EXPORT xcs_status
xcs_wind_set_option(xcs_core *core, uint32_t option, int32_t value);

XCS_EXPORT xcs_status
xcs_wind_get_option(xcs_core *core, uint32_t option, int32_t *value_r);

/** Where the wind in use comes from. */
typedef enum xcs_wind_source {
  XCS_WIND_SOURCE_NONE = 0,
  XCS_WIND_SOURCE_MANUAL = 1,
  XCS_WIND_SOURCE_CIRCLING = 2,
  XCS_WIND_SOURCE_ZIG_ZAG = 3,
  XCS_WIND_SOURCE_EXTERNAL = 4,
} xcs_wind_source;

typedef struct xcs_wind {
  /** Must be sizeof(xcs_wind). */
  uint32_t struct_size;
  /** An xcs_wind_source; NONE when there is no wind. */
  uint32_t source;
  /** 1 while the pilot's manual wind is set: it is used until an
      estimate newer than it comes in, which clears it */
  uint32_t manual;
  /** The wind in use, valid unless source is NONE: m/s, and degrees
      it comes from */
  double speed;
  double bearing;
} xcs_wind;

/** The wind in use and where it comes from. */
XCS_EXPORT xcs_status
xcs_wind_get(xcs_core *core, xcs_wind *wind_r);

/** Set the wind by hand: m/s (0..200 km/h) and the direction it comes
    from (0..360 degrees).  Not saved; a newer estimate replaces it. */
XCS_EXPORT xcs_status
xcs_wind_set_manual(xcs_core *core, double speed, double bearing);

/** Forget the manual wind; the estimates are used again. */
XCS_EXPORT xcs_status
xcs_wind_clear_manual(xcs_core *core);

/*
 * The pages some tiles open (xcs_tiles_click() actions "team_code",
 * "radio", "atc" and "airspace"): their JSON is described in
 * core/host/CoreTilePages.hpp.  Buffer rules as for
 * xcs_get_data_status().
 */

/** The team code dialog: own and mate codes, the mate's range and
    bearing, the reference waypoint. */
XCS_EXPORT xcs_status
xcs_team_code_get(xcs_core *core, char *buffer, size_t size,
                  size_t *length_r);

/** The team mate's code: three to five letters or digits ("" forgets
    it).  XCS_ERROR_INVALID_ARGUMENT for anything else. */
XCS_EXPORT xcs_status
xcs_team_code_set_mate(xcs_core *core, const char *code);

/** The waypoint team codes count from (a waypoint id, -1 for none);
    saved in the profile [TeamcodeRefWaypoint]. */
XCS_EXPORT xcs_status
xcs_team_code_set_reference(xcs_core *core, int32_t waypoint_id);

/** The active and standby radio frequencies and their names, and
    whether a radio that can be tuned is connected ("connected"). */
XCS_EXPORT xcs_status
xcs_radio_get(xcs_core *core, char *buffer, size_t size, size_t *length_r);

typedef enum xcs_radio_slot {
  XCS_RADIO_ACTIVE = 0,
  XCS_RADIO_STANDBY = 1,
} xcs_radio_slot;

/** Set a frequency in MHz ("122.5") and its name (nullptr or ""
    for none); sent to the radios.  XCS_ERROR_INVALID_ARGUMENT unless
    it is a VHF voice channel (118.000 to 136.990). */
XCS_EXPORT xcs_status
xcs_radio_set(xcs_core *core, uint32_t slot, const char *mhz,
              const char *name);

/** Move a frequency by @p khz (the radio panel's 5 kHz and 1 MHz
    steps); nothing happens without a frequency or beyond the band. */
XCS_EXPORT xcs_status
xcs_radio_offset(xcs_core *core, uint32_t slot, int32_t khz);

/** The ATC radial's reference and magnetic declination. */
XCS_EXPORT xcs_status
xcs_atc_get(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/** Move the ATC reference to a waypoint (-1 clears it).  Not saved,
    as in XCSoar. */
XCS_EXPORT xcs_status
xcs_atc_set_reference(xcs_core *core, int32_t waypoint_id);

/** The magnetic declination, -30..30 degrees, east positive; rounded
    to whole degrees.  Not saved, as in XCSoar. */
XCS_EXPORT xcs_status
xcs_atc_set_declination(xcs_core *core, double degrees);

/** The airspace the last tapped tile asked for ("{}" if none). */
XCS_EXPORT xcs_status
xcs_airspace_details(xcs_core *core, char *buffer, size_t size,
                     size_t *length_r);

/** Acknowledge that airspace for the day (1) or warn of it again (0).
    XCS_ERROR_STATE without one. */
XCS_EXPORT xcs_status
xcs_airspace_details_acknowledge(xcs_core *core, int32_t acknowledge);

/**
 * XCSoar's airspace classes, in its numbering, with whether each is
 * drawn on the map and warned of, and how many the loaded airspace
 * files hold (by class, or by type when a file gives none, as the
 * warnings filter them), as a JSON array (UTF-8, null-terminated):
 *
 *   [{"class": 2, "name": "Prohibited", "display": true,
 *     "warning": true, "count": 14}, ...]
 *
 * Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_airspace_classes(xcs_core *core, char *buffer, size_t size,
                     size_t *length_r);

/** Draw (@p display 0/1) and warn of (@p warning 0/1) one class; saved
    in the profile [AirspaceDisplay<n>, AirspaceWarning<n>]. */
XCS_EXPORT xcs_status
xcs_airspace_set_class(xcs_core *core, uint32_t airspace_class,
                       int32_t display, int32_t warning);

/*
 * Data files: the same files and profile settings as XCSoar.
 */

typedef enum xcs_data_file {
  /** Map (.xcm): terrain and topography; may also contain waypoints
      and airspace.  Profile key MapFile. */
  XCS_DATA_MAP = 1,
  /** Airspace (OpenAir .txt/.air, .sua).  Profile key AirspaceFileList. */
  XCS_DATA_AIRSPACE = 2,
  /** Waypoints (.cup, .dat, ...).  Profile key WPFileList. */
  XCS_DATA_WAYPOINTS = 3,
  /** RASP forecast ("-rasp.dat", see xcs_rasp_get()).  Profile key
      RaspFile. */
  XCS_DATA_RASP = 4,
} xcs_data_file;

/**
 * Use this file for one kind of data (replacing the files configured
 * for it), save the profile and load the data again.  Blocks while
 * loading.  Load errors are reported as XCS_EVENT_MESSAGE.
 *
 * @param kind an xcs_data_file value
 * @param path UTF-8; files inside the data directory are stored
 * relative to it, like XCSoar does.  NULL or "" removes the file.
 * Airspace and waypoints: several files separated by '|'; refused as
 * invalid, with nothing changed, if the profile could not hold them
 * all.
 */
XCS_EXPORT xcs_status
xcs_set_data_file(xcs_core *core, uint32_t kind, const char *path);

/*
 * The task, like XCSoar's task manager: the pilot edits a copy of the
 * active task, which replaces it on XCS_TASK_COMMIT, so a half-built
 * task never guides the glider.
 */

enum {
  XCS_TASK_ACTIVE = 0,
  XCS_TASK_EDITED = 1,
};

/**
 * The active or the edited task as JSON (UTF-8, null-terminated):
 *
 *   {"type": 4, "type_name": "Racing", "name": "", "editing": false,
 *    "valid": true, "errors": "", "distance": 123400.0, "active": 1,
 *    "types": [{"type": 0, "name": "FAI badges/records"}, ...],
 *    "points": [{"waypoint_id": 42, "name": "Anduze", "kind": "start",
 *                "type": 1, "type_name": "Start line", "radius": 1000.0,
 *                "leg": 0.0,
 *                "types": [{"type": 1, "name": "Start line"}, ...]}, ...]}
 *
 * The task "type" is XCSoar's TaskFactoryType, a point's "type" its
 * TaskPointFactoryType; "types" lists the ones allowed, with XCSoar's
 * names.  "radius" (half the length for lines) only for zones that have
 * one; "distance_min",
 * "distance_max" and "aat_min_time" (s) only for area tasks; "active"
 * (the index of the point flown to) only for the active task.  "errors"
 * is XCSoar's validation message for an invalid task.
 *
 * The active task has the "mode" XCSoar flies: "ordered" (this task),
 * "goto" (a waypoint of xcs_goto_waypoint() meanwhile, the task kept:
 * "goto": {"id": 42, "name": "Anduze"}), "abort" or "none".
 *
 * A point's "zone" has its "shape" ("cylinder", "line", "sector",
 * "annular_sector", "symmetric_sector", "keyhole", "fai_sector", …)
 * and the sizes the pilot may change, as upstream's zone editors:
 * "radius" (m), "inner_radius" (m), "start_radial" and "end_radial"
 * (degrees true), "angle" (degrees).
 *
 *   "optional_starts": [{"waypoint_id": 7, "name": "Alès"}, ...],
 *   "rules": {"start_open": 750, "start_close": -1,
 *             "start_max_speed": 0.0, "start_max_height": 0,
 *             "start_height_ref": "agl", "finish_min_height": 0,
 *             "finish_height_ref": "agl", "fai_start_finish": false,
 *             "fai_allowed": false, "start_requires_arm": false,
 *             "start_score_exit": false, "navigate_nearest": false,
 *             "pev_start_wait": 0, "pev_start_window": 0}
 *
 * The rules are TaskPropertiesPanel's (see xcs_task_rule): start gate
 * times in local minutes of the day (-1: none), m/s, m, s; 0 means no
 * limit.  "fai_allowed": the task type has FAI start and finish rules.
 *
 * For an active area task, each area point has its "target" ("range"
 * -1..1, "radial" degrees from the leg, "locked", "movable": not passed
 * yet, "latitude", "longitude"), and "area" has TargetDialog's numbers:
 * "estimated_time" and "time_delta" (to the minimum time, s),
 * "speed_remaining" and "speed_achieved" (m/s) when known.
 *
 * @param which XCS_TASK_ACTIVE or XCS_TASK_EDITED (XCS_ERROR_FAILED if
 * no edit is in progress)
 * @param length_r as for xcs_get_data_status()
 */
XCS_EXPORT xcs_status
xcs_task_get(xcs_core *core, uint32_t which, char *buffer, size_t size,
             size_t *length_r);

/** Operations of xcs_task_edit(). */
typedef enum xcs_task_op {
  /** Start editing a copy of the active task (again, if already). */
  XCS_TASK_BEGIN = 1,
  XCS_TASK_CANCEL = 2,
  /** Make the edited task active and save it as the default task;
      XCS_ERROR_FAILED if it is not valid (editing goes on).  An empty
      task means no task. */
  XCS_TASK_COMMIT = 3,
  /** Append waypoint `value` (an id from xcs_waypoints_search()). */
  XCS_TASK_APPEND = 4,
  XCS_TASK_REMOVE = 5,
  /** Swap the points `index` and `index` + 1. */
  XCS_TASK_SWAP = 6,
  XCS_TASK_CLEAR = 7,
  /** Task type `value` (TaskFactoryType); the points follow. */
  XCS_TASK_SET_TYPE = 8,
  /** Type `value` (TaskPointFactoryType) of point `index`. */
  XCS_TASK_SET_POINT_TYPE = 9,
  /** Radius `value` (m; lines: half their length) of point `index`. */
  XCS_TASK_SET_RADIUS = 10,
  /** Minimum time `value` (s) of an area task. */
  XCS_TASK_SET_AAT_MIN_TIME = 11,
  /** Active task: fly to the next (`value` 1) or previous (-1) point. */
  XCS_TASK_ADVANCE = 12,
  /** Active task: start again, as if not flown yet. */
  XCS_TASK_RESTART = 13,
  /** Inner radius `value` (m) of point `index`'s zone. */
  XCS_TASK_SET_INNER_RADIUS = 14,
  /** Start radial `value` (degrees true) of point `index`'s sector. */
  XCS_TASK_SET_START_RADIAL = 15,
  XCS_TASK_SET_END_RADIAL = 16,
  /** Angle `value` (degrees) of point `index`'s symmetric sector. */
  XCS_TASK_SET_SECTOR_ANGLE = 17,
  /** Rule `index` (xcs_task_rule) to `value`. */
  XCS_TASK_SET_RULE = 18,
  /** Another start: waypoint `value`. */
  XCS_TASK_ADD_OPTIONAL_START = 19,
  /** Remove optional start `index`. */
  XCS_TASK_REMOVE_OPTIONAL_START = 20,
  /** Active area task: the target of point `index` at `value` (-1..1)
      from the nearest to the farthest point of its area; locks it. */
  XCS_TASK_SET_TARGET_RANGE = 21,
  /** Active area task: the target's radial `value` (degrees from the
      leg, -180..180); locks it. */
  XCS_TASK_SET_TARGET_RADIAL = 22,
  /** Active area task: lock (`value` 1) the target of point `index`, or
      let XCSoar's optimiser move it (0). */
  XCS_TASK_LOCK_TARGET = 23,
  /** Fly the task again after xcs_goto_waypoint(); not without a
      task. */
  XCS_TASK_RESUME = 24,
} xcs_task_op;

/** The task's rules, XCS_TASK_SET_RULE's `index`. */
typedef enum xcs_task_rule {
  /** Start gate opens / closes at `value` local minutes of the day;
      -1 for none. */
  XCS_TASK_RULE_START_OPEN = 0,
  XCS_TASK_RULE_START_CLOSE = 1,
  /** m/s; 0 for no limit. */
  XCS_TASK_RULE_START_MAX_SPEED = 2,
  /** m; 0 for no limit. */
  XCS_TASK_RULE_START_MAX_HEIGHT = 3,
  /** 0 above the start point (AGL), 1 above sea level (MSL). */
  XCS_TASK_RULE_START_HEIGHT_REF = 4,
  XCS_TASK_RULE_FINISH_MIN_HEIGHT = 5,
  XCS_TASK_RULE_FINISH_HEIGHT_REF = 6,
  /** 0/1: FAI start and finish rules (FAI task types only). */
  XCS_TASK_RULE_FAI_START_FINISH = 7,
  /** 0/1 */
  XCS_TASK_RULE_START_REQUIRES_ARM = 8,
  XCS_TASK_RULE_START_SCORE_EXIT = 9,
  XCS_TASK_RULE_NAVIGATE_NEAREST = 10,
  /** s after a pilot event (PEV), 0..1800. */
  XCS_TASK_RULE_PEV_START_WAIT = 11,
  XCS_TASK_RULE_PEV_START_WINDOW = 12,
} xcs_task_rule;

/**
 * Change the task.  Operations other than XCS_TASK_BEGIN, ADVANCE and
 * RESTART need an edit in progress.  XCS_ERROR_INVALID_ARGUMENT for an
 * unknown operation, a bad index or value, or a change the task type
 * does not allow.
 */
XCS_EXPORT xcs_status
xcs_task_edit(xcs_core *core, uint32_t op, uint32_t index, double value);

/**
 * Active area task: move the target of point `index` to this place,
 * which must be inside its area (XCS_ERROR_INVALID_ARGUMENT otherwise);
 * locks it, as dragging it on upstream's target map does.
 */
XCS_EXPORT xcs_status
xcs_task_set_target_location(xcs_core *core, uint32_t index,
                             double latitude, double longitude);

/**
 * The task files XCSoar finds (.tsk files in XCSoarData/tasks and the
 * tasks in other files it reads, e.g. SeeYou .cup), as JSON:
 *
 *   [{"name": "Grenoble 300.tsk", "path": "/…/Grenoble 300.tsk",
 *     "index": 0}, ...]
 *
 * @param length_r as for xcs_get_data_status()
 */
XCS_EXPORT xcs_status
xcs_task_list_files(xcs_core *core, char *buffer, size_t size,
                    size_t *length_r);

/** Load task `index` of a file into the editor (editing starts).
    XCS_ERROR_FAILED if it cannot be read. */
XCS_EXPORT xcs_status
xcs_task_load(xcs_core *core, const char *path, uint32_t index);

/** Save the edited task as XCSoarData/tasks/<name>.tsk (name: UTF-8,
    no folder, no extension).  XCS_ERROR_FAILED on I/O errors. */
XCS_EXPORT xcs_status
xcs_task_save(xcs_core *core, const char *name);

/**
 * The data of XCSoar's analysis pages (barograph, climb history, task
 * speed, contest) as a JSON object (UTF-8, null-terminated); the
 * format is described in core/host/CoreAnalysis.hpp.  Buffer rules as
 * for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_get_analysis(xcs_core *core, char *buffer, size_t size,
                 size_t *length_r);

/**
 * A recorded flight's analysis, from its IGC file: the part of
 * xcs_get_analysis()'s format a flight's summary uses, plus its date
 * (core/host/CoreFlightFile.hpp), for the contest chosen in the
 * settings.  Reads the file on the calling thread, not the core's main
 * thread (seconds for a long flight), which it must not be.
 * XCS_ERROR_FAILED if the file cannot be read.  Never retry it for a
 * small buffer (the file would be read again): at most about 50 KiB.
 */
XCS_EXPORT xcs_status
xcs_analyse_flight_file(xcs_core *core, const char *igc_path, char *buffer,
                        size_t size, size_t *length_r);

/**
 * XCSoar's status dialog (flight, system, task, rules and times
 * pages) as JSON: translated labels and values formatted in the
 * pilot's units, as core/host/CoreStatus.hpp describes.  Buffer rules
 * as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_get_status_pages(xcs_core *core, char *buffer, size_t size,
                     size_t *length_r);

/*
 * The flight screen's tiles: XCSoar's InfoBoxes (JSON formats in
 * core/host/CoreInfoBoxes.hpp).  Buffer rules as for
 * xcs_get_data_status().
 */

/** Layouts of tiles: cruise and circling. */
enum {
  XCS_TILES_CRUISE = 0,
  XCS_TILES_CIRCLING = 1,
};

/** The InfoBox types a tile can show, with XCSoar's names. */
XCS_EXPORT xcs_status
xcs_tiles_types(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/** The types shown in each layout's tiles. */
XCS_EXPORT xcs_status
xcs_tiles_layouts(xcs_core *core, char *buffer, size_t size,
                  size_t *length_r);

/** Show InfoBox @p type in tile @p tile of @p layout (saved). */
XCS_EXPORT xcs_status
xcs_tiles_set(xcs_core *core, uint32_t layout, uint32_t tile, uint32_t type);

/** The tiles of @p layout now: title, value, unit, comment, colours. */
XCS_EXPORT xcs_status
xcs_tiles_update(xcs_core *core, uint32_t layout, char *buffer, size_t size,
                 size_t *length_r);

/** Tap a tile: what XCSoar's InfoBox would open, as a page for the app
    (core/host/CoreInfoBoxes.hpp, Click()). */
XCS_EXPORT xcs_status
xcs_tiles_click(xcs_core *core, uint32_t layout, uint32_t tile, char *buffer,
                size_t size, size_t *length_r);

/*
 * Planes and crew (core/host/CorePlanes.hpp has the JSON formats).
 * Buffer rules as for xcs_get_data_status().
 */

/** The plane files, the active one and the one of the last take-off. */
XCS_EXPORT xcs_status
xcs_planes_list(xcs_core *core, char *buffer, size_t size,
                size_t *length_r);

/** XCSoar's built-in polars: a JSON array of names, by index. */
XCS_EXPORT xcs_status
xcs_polars_list(xcs_core *core, char *buffer, size_t size,
                size_t *length_r);

/** A polar of the pilot's: three points of the sink rate over speed. */
typedef struct xcs_polar_shape {
  /** m/s, slowest first, 0..300 km/h */
  double speed[3];
  /** m/s, negative (sink) */
  double sink[3];
  /** kg; 0 keeps the plane's */
  double reference_mass;
} xcs_polar_shape;

/**
 * Create (empty @p path) or change a plane file and write its path
 * (null-terminated) into @p buffer.  @p polar is an index into
 * xcs_polars_list(), or -1 to keep the polar; or @p shape (not NULL)
 * replaces the polar with the pilot's, named @p polar_name, as XCSoar's
 * plane polar dialog does.  A new plane needs one of them.
 * XCS_ERROR_INVALID_ARGUMENT also for a @p shape that is no polar.
 * The active plane is flown with the new values at once.
 */
XCS_EXPORT xcs_status
xcs_plane_save(xcs_core *core, const char *path, const char *registration,
               const char *competition_id, const char *type, int32_t polar,
               const xcs_polar_shape *shape, const char *polar_name,
               uint32_t weglide_type, int double_seater,
               char *buffer, size_t size, size_t *length_r);

/**
 * A WinPilot polar file's text (.plr, UTF-8) as JSON, SI units:
 * {"reference_mass": 403.0, "max_ballast": 101.0, "wing_area": 0.0,
 *  "max_speed": 0.0, "points": [[speed, sink], ...]}.
 * XCS_ERROR_INVALID_ARGUMENT if it has no valid polar.  Buffer rules as
 * for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_polar_parse(xcs_core *core, const char *text, char *buffer, size_t size,
                size_t *length_r);

/**
 * One of XCSoar's built-in polars (an index into xcs_polars_list()) with
 * the plane values it brings, as a JSON object:
 *
 *   {"name": "LS-4", "reference_mass": 361.0, "empty_mass": 220.0,
 *    "max_ballast": 120.0, "wing_area": 10.5, "max_speed": 0.0,
 *    "handicap": 104}
 *
 * kg, litres, m², m/s; 0 where the polar does not say.
 */
XCS_EXPORT xcs_status
xcs_polar_get(xcs_core *core, uint32_t index, char *buffer, size_t size,
              size_t *length_r);

/** A plane's masses, ballast and limits (XCSoar's plane dialogs). */
typedef struct xcs_plane_details {
  /** sizeof(xcs_plane_details) */
  uint32_t struct_size;
  /** s, 10..300: time to dump full ballast */
  uint32_t dump_time;
  /** %, 50..150 */
  uint32_t handicap;
  uint32_t reserved;
  /** kg, 0..1000: the rigged glider */
  double empty_mass;
  /** kg, 1..1000: the polar's reference mass */
  double reference_mass;
  /** litres, 0..500 */
  double max_ballast;
  /** m/s, 0..160: limit for speed to fly; 0 none */
  double max_speed;
  /** m², 0..40 */
  double wing_area;

  /* appended in API version 1 (struct_size 64); a smaller struct keeps
     the plane's */
  /** kg, 0..1000: the maximum take-off mass; 0 if not known */
  double max_takeoff_mass;
} xcs_plane_details;

/** Change a plane file's details; the active plane is flown with them at
    once.  XCS_ERROR_INVALID_ARGUMENT for a value out of range. */
XCS_EXPORT xcs_status
xcs_plane_set_details(xcs_core *core, const char *path,
                      const xcs_plane_details *details);

/** kg, 0..300: all on board but the empty glider and the water, for this
    flight; also the default for the next start [CrewWeightTemplate]. */
XCS_EXPORT xcs_status
xcs_set_crew_mass(xcs_core *core, double kg);

XCS_EXPORT xcs_status
xcs_get_crew_mass(xcs_core *core, double *kg_r);

/** Fly this plane from now on (saved in the profile). */
XCS_EXPORT xcs_status
xcs_plane_activate(xcs_core *core, const char *path);

/** Delete a plane file (not the active plane). */
XCS_EXPORT xcs_status
xcs_plane_delete(xcs_core *core, const char *path);

/** The pilot, co-pilot and recent co-pilots. */
XCS_EXPORT xcs_status
xcs_crew_get(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/** Set the crew for the next IGC files; "" co-pilot: solo; NULL: keep. */
XCS_EXPORT xcs_status
xcs_crew_set(xcs_core *core, const char *pilot, const char *copilot);

/*
 * Profiles (core/host/CoreProfiles.hpp has the JSON format).  The core
 * runs with the profile of xcs_config: to switch, stop it and create
 * it again with another one.  Buffer rules as for
 * xcs_get_data_status().
 */

/** The profile files, the current one marked. */
XCS_EXPORT xcs_status
xcs_profiles_list(xcs_core *core, char *buffer, size_t size,
                  size_t *length_r);

/** XCS_OK if the profile has no password or @p password is its own,
    else XCS_ERROR_FAILED. */
XCS_EXPORT xcs_status
xcs_profile_check_password(xcs_core *core, const char *path,
                           const char *password);

/**
 * Create profiles/<name>.prf, empty or a copy of @p copy_from (NULL:
 * empty; a protected profile needs its @p password).  The new path goes
 * to @p buffer.  XCS_ERROR_FAILED if the name is taken or not a file
 * name, or the password is wrong.
 */
XCS_EXPORT xcs_status
xcs_profile_create(xcs_core *core, const char *name, const char *copy_from,
                   const char *password, char *buffer, size_t size,
                   size_t *length_r);

/** Delete a profile file (never the current one); a protected profile
    needs its @p password. */
XCS_EXPORT xcs_status
xcs_profile_delete(xcs_core *core, const char *path, const char *password);

/*
 * Live tracking: SkyLines, LiveTrack24 and the XCSoar Cloud (which also
 * sends nearby traffic, including OGN).  The core sends positions while
 * it runs; these are XCSoar's settings (TrackingConfigPanel,
 * CloudConfigPanel), saved in the profile.
 */

/**
 * The settings as JSON:
 *
 *   {"skylines": {"enabled": false, "roaming": true, "interval": 5,
 *                 "traffic": false, "near_traffic": false, "key": "0"},
 *    "livetrack24": {"enabled": false, "username": "", "password": "",
 *                    "interval": 60,
 *                    "vehicle_type": 0, "vehicle_name": ""},
 *    "cloud": {"enabled": null, "show_traffic": true,
 *              "show_thermals": true, "roaming": true}}
 *
 * "key" is hexadecimal; cloud "enabled" is null until the pilot
 * answered; intervals are seconds, one of 1, 2, 3, 5, 10, 15, 20, 30,
 * 45, 60, 120, 180, 300, 600, 900, 1200, 1800, 2400, 3000, 3600;
 * "vehicle_type" 0..5 (glider, paraglider, powered, balloon, flex and
 * rigid hang glider).
 */
XCS_EXPORT xcs_status
xcs_tracking_get(xcs_core *core, char *buffer, size_t size,
                 size_t *length_r);

/**
 * Change the settings: JSON shaped like xcs_tracking_get(), every
 * section and value optional.  Turning the cloud on creates its key.
 * XCS_ERROR_INVALID_ARGUMENT (nothing changed) for malformed JSON or a
 * value out of range (strings: at most 63 bytes of UTF-8).
 */
XCS_EXPORT xcs_status
xcs_tracking_set(xcs_core *core, const char *json);

/*
 * RASP forecasts drawn on the map, from the XCS_DATA_RASP file.
 */

/**
 * The fields of the RASP file and what the map shows, as JSON:
 *
 *   {"fields": [{"name": "wstar", "label": "W*", "help": "...",
 *                "times": ["09:00", ..., "18:00"]}, ...],
 *    "field": 0, "time": "13:00", "file_date": "2026-10-03",
 *    "out_of_date": false}
 *
 * Times are local.  With a configured file, "file_date" is the day it
 * was written (UTC) and "out_of_date" says it is older than today:
 * download it again (RASP forecasts are new every day).  "field" is -1 when the map shows none; "time" is
 * null when it follows the clock.  No file: no fields.
 */
XCS_EXPORT xcs_status
xcs_rasp_get(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/**
 * Show @p field on the map (-1: none) at @p time "HH:MM" local, one of
 * the field's times; NULL or "" follows the clock.
 * XCS_ERROR_INVALID_ARGUMENT if the field or time is not in the file.
 */
XCS_EXPORT xcs_status
xcs_rasp_set(xcs_core *core, int32_t field, const char *time);

/*
 * NOTAMs (core/host/CoreNotam.hpp has the JSON formats), from XCSoar's
 * NOTAM server around the aircraft.  They become airspaces: the map
 * draws them and the warnings include them.
 */

/** NOTAMConfigPanel's settings as JSON. */
XCS_EXPORT xcs_status
xcs_notam_settings_get(xcs_core *core, char *buffer, size_t size,
                       size_t *length_r);

/** Change the settings (JSON, every value optional).
    XCS_ERROR_INVALID_ARGUMENT (nothing changed) if malformed or out of
    range. */
XCS_EXPORT xcs_status
xcs_notam_settings_set(xcs_core *core, const char *json);

/** The NOTAMs the settings show, nearest first, and the download
    state. */
XCS_EXPORT xcs_status
xcs_notam_list(xcs_core *core, char *buffer, size_t size, size_t *length_r);

/** Download the NOTAMs around the aircraft now (in the background).
    XCS_ERROR_STATE without a GPS fix or when switched off. */
XCS_EXPORT xcs_status
xcs_notam_refresh(xcs_core *core);

/*
 * Weather: METAR and TAF of the pilot's stations, from NOAA (XCSoar's
 * weather station list; the map shows the stations).
 */

/**
 * The stations as a JSON array (core/host/CoreWeather.hpp has the
 * format): code, METAR and TAF as received, the decoded values, and
 * XCSoar's decoded report in the user's units.
 */
XCS_EXPORT xcs_status
xcs_weather_list(xcs_core *core, char *buffer, size_t size,
                 size_t *length_r);

/** Add a station by its four letter ICAO code; saved in the profile.
    XCS_ERROR_INVALID_ARGUMENT if the code is not valid, is already
    there, or the list is full (20). */
XCS_EXPORT xcs_status
xcs_weather_add(xcs_core *core, const char *code);

/** XCS_ERROR_INVALID_ARGUMENT if there is no such station. */
XCS_EXPORT xcs_status
xcs_weather_remove(xcs_core *core, const char *code);

/**
 * Download METAR and TAF of every station.  Blocks: call it from a
 * worker thread (XCS_ERROR_STATE on the core main thread).
 * XCS_ERROR_FAILED if no station got anything.
 */
XCS_EXPORT xcs_status
xcs_weather_update(xcs_core *core);

/**
 * METAR and TAF of one station (four letter ICAO code) without adding
 * it to the list: an object as in xcs_weather_list().  Blocks: call it
 * from a worker thread (XCS_ERROR_STATE on the core main thread).
 * XCS_ERROR_INVALID_ARGUMENT for an invalid code, XCS_ERROR_FAILED
 * when NOAA has nothing for it or cannot be reached.
 */
XCS_EXPORT xcs_status
xcs_weather_station(xcs_core *core, const char *code, char *buffer,
                    size_t size, size_t *length_r);

/*
 * WeGlide (core/host/CoreWeGlide.hpp has the JSON formats).
 *
 * The functions marked "blocks" use the network: call them from a
 * worker thread (XCS_ERROR_STATE on the core main thread).  When they
 * fail with XCS_ERROR_FAILED, @p buffer holds {"error": "..."} with
 * WeGlide's message, if it fits.
 */

/** {"enabled": …, "pilot_id": …, "birthdate": "YYYY-MM-DD",
    "signed_in": …, "user_id": …} */
XCS_EXPORT xcs_status
xcs_weglide_get(xcs_core *core, char *buffer, size_t size,
                size_t *length_r);

/**
 * Sign in to WeGlide (RFC 8628): ask for a code that the pilot enters
 * on weglide.com, then xcs_weglide_signin_poll() until they confirm.
 * Writes {"user_code": "ABCD-EFGH", "verification_uri": "https://…",
 * "verification_uri_complete": "https://…", "expires_in": 1800,
 * "interval": 5} (seconds).  Replaces a sign-in in progress.  Blocks.
 */
XCS_EXPORT xcs_status
xcs_weglide_signin_start(xcs_core *core, char *buffer, size_t size,
                         size_t *length_r);

/**
 * Ask WeGlide once whether the pilot confirmed the code.  Writes
 * {"state": "pending", "wait": 5}: poll again after "wait" seconds.
 * The other states end the sign-in: "signed_in" (stored; the pilot ID
 * and date of birth are forgotten), "denied", "expired", "none" (none
 * in progress, or cancelled).  Blocks.
 */
XCS_EXPORT xcs_status
xcs_weglide_signin_poll(xcs_core *core, char *buffer, size_t size,
                        size_t *length_r);

/** Stop a sign-in in progress. */
XCS_EXPORT xcs_status
xcs_weglide_signin_cancel(xcs_core *core);

/** Forget the WeGlide sign-in. */
XCS_EXPORT xcs_status
xcs_weglide_signout(xcs_core *core);

/** @p birthdate "YYYY-MM-DD" or ""; XCS_ERROR_INVALID_ARGUMENT if it
    is not a date.  The pilot ID and date of birth are for a pilot who
    has not signed in. */
XCS_EXPORT xcs_status
xcs_weglide_set(xcs_core *core, int enabled, uint32_t pilot_id,
                const char *birthdate);

/** Aircraft types from the downloaded list, matching @p query. */
XCS_EXPORT xcs_status
xcs_weglide_aircraft_search(xcs_core *core, const char *query, uint32_t max,
                            char *buffer, size_t size, size_t *length_r);

/** Download WeGlide's aircraft list.  Blocks. */
XCS_EXPORT xcs_status
xcs_weglide_aircraft_update(xcs_core *core, char *buffer, size_t size,
                            size_t *length_r);

/** One aircraft type, with "double_seater".  Blocks. */
XCS_EXPORT xcs_status
xcs_weglide_aircraft_get(xcs_core *core, uint32_t id, char *buffer,
                         size_t size, size_t *length_r);

/**
 * Upload an IGC file to WeGlide, signed in or with the pilot ID and
 * date of birth, and with the plane that flew it.  XCS_ERROR_FAILED if WeGlide is not set up (see
 * the error).  Blocks.  Never retry it for a small buffer: the result
 * is small, and a second call uploads again.
 */
XCS_EXPORT xcs_status
xcs_weglide_upload(xcs_core *core, const char *igc_path, char *buffer,
                   size_t size, size_t *length_r);

/** WeGlide's task lists (xcs_weglide_tasks()). */
typedef enum xcs_weglide_task_list {
  /** the pilot's own tasks; needs the sign-in or the pilot ID */
  XCS_WEGLIDE_TASKS_MINE = 0,
  /** every pilot's declared task */
  XCS_WEGLIDE_TASKS_DECLARED = 1,
  /** today's daily competitions */
  XCS_WEGLIDE_TASKS_TODAY = 2,
  /** recently scored tasks */
  XCS_WEGLIDE_TASKS_SCORES = 3,
} xcs_weglide_task_list;

/**
 * A WeGlide task list as JSON (core/host/CoreWeGlide.hpp ListTasks()).
 * Blocks; not on the core main thread.  XCS_ERROR_FAILED with
 * {"error": "..."} on a network or WeGlide error.
 */
XCS_EXPORT xcs_status
xcs_weglide_tasks(xcs_core *core, uint32_t which, char *buffer, size_t size,
                  size_t *length_r);

/**
 * Download a WeGlide task into the task editor, with its own turn
 * points; the pilot reviews it and commits it as with xcs_task_load().
 * Writes {"points": 4}.  Blocks; XCS_ERROR_FAILED as xcs_weglide_tasks().
 */
XCS_EXPORT xcs_status
xcs_weglide_task_load(xcs_core *core, uint64_t task_id, char *buffer,
                      size_t size, size_t *length_r);

/**
 * Describe the configured data files and what was loaded from them, as
 * a JSON object (UTF-8, null-terminated):
 *
 *   {"map": {"files": ["..."], "terrain": true},
 *    "airspace": {"files": ["..."], "count": 123},
 *    "waypoints": {"files": ["..."], "count": 456}}
 *
 * "count" includes what came from the map file.
 *
 * @param length_r receives the JSON length without the terminator; if
 * it does not fit into size bytes, nothing is written and the call
 * fails with XCS_ERROR_INVALID_ARGUMENT (retry with a larger buffer)
 */
XCS_EXPORT xcs_status
xcs_get_data_status(xcs_core *core, char *buffer, size_t size,
                    size_t *length_r);

/**
 * What the data files hold along a flight, for a check before it:
 * @p lines lists lines as GeoJSON positions, [[[lon, lat], ...], ...]
 * (a task's legs and zones; a line of one point is that point, such
 * as the glider's position).  JSON (UTF-8, null-terminated):
 *
 *   {"terrain": {"bounds": [w, s, e, n], "gap": [lon, lat]},
 *    "airspace": 12, "waypoints": 40, "landables": 9,
 *    "airports": ["LFLQ", "LFLU"]}
 *
 * "terrain" is null without terrain.  "gap" is the first place along
 * the lines where the terrain does not reach @p margin metres around,
 * left out when it reaches everywhere.  "airspace", "waypoints" and
 * "landables" count those within @p margin metres of the lines;
 * "airports" are the short names (codes) of the airports among them,
 * those that have one, e.g. for their approach charts.
 * Buffer rules as for xcs_get_data_status().
 *
 * @param margin metres, up to 1000 km
 * @return XCS_ERROR_INVALID_ARGUMENT also for @p lines that are not
 * such a list, or too long a list (a few thousand kilometres sampled
 * every kilometre)
 */
XCS_EXPORT xcs_status
xcs_data_coverage(xcs_core *core, const char *lines, double margin,
                  char *buffer, size_t size, size_t *length_r);

/**
 * The thermal assistant's data (upstream's ThermalAssistantRenderer),
 * JSON:
 *
 *   {"kind": "thermal_assistant", "circling": true, "left": true,
 *    "heading": 274.0, "average": 1.2, "lift": [0.4, 0.9, ...]}
 *
 * "lift": the climb XCSoar measured on each heading of the circle, 36
 * values (m/s) from north in 10° steps.  The glider flew that heading
 * at bearing heading + 90° from the circle's centre when turning left
 * ("left"), heading − 90° when turning right.  "average": the 30 s
 * average climb.  Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_thermal_assistant_get(xcs_core *core, char *buffer, size_t size,
                          size_t *length_r);

/**
 * Parse a repository index file (XCSoar's https://download.xcsoar.org/
 * repository format, downloaded by the app) into a JSON array:
 *
 *   [{"name": "FRA_FULL.xcm", "uri": "http://...", "type": "map",
 *     "area": "fr", "description": "...", "updated": "2026-05-01",
 *     "bbox": [-5.0, 42.0, 9.0, 51.5],
 *     "folder": "maps", "sha256": "ab12..."}, ...]
 *
 * "type" is map, airspace, waypoint or other; "bbox" the region the
 * file covers (west, south, east, north, degrees); "folder" is where
 * XCSoar keeps that kind of file inside XCSoarData.  Optional fields
 * may be missing.  Needs no core: it only parses.  Buffer rules as for
 * xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_repository_list(const char *path, char *buffer, size_t size,
                    size_t *length_r);

enum {
  /** Airspace outlines (GeoJSON FeatureCollection of polygons). */
  XCS_FEATURES_AIRSPACE = 0,
  /** The airspaces with a warning: [[id, "near"|"inside", acked], ...]. */
  XCS_FEATURES_AIRSPACE_STATE = 1,
  /** Every waypoint (points). */
  XCS_FEATURES_WAYPOINTS = 2,
  /** The ordered task: legs, zones and points. */
  XCS_FEATURES_TASK = 3,
  /** The flight's trail by climb, as long as the trail option says
      (none, 10 minutes, an hour, all). */
  XCS_FEATURES_TRAIL = 4,
  /** The task being edited (XCS_TASK_BEGIN): as XCS_FEATURES_TASK. */
  XCS_FEATURES_TASK_EDITED = 5,
  /** XCS_FEATURES_TRAIL's last two minutes, for every fix. */
  XCS_FEATURES_TRAIL_RECENT = 6,
  /** The flight's earlier thermals, where they are at the glider's
      altitude. */
  XCS_FEATURES_THERMALS = 7,
  /** The current climb's samples, while circling. */
  XCS_FEATURES_LIFT = 8,
  /** The glide range on the safety polar, while flying. */
  XCS_FEATURES_REACH = 9,
};

/**
 * What XCSoar's moving map draws over the terrain, for a map the app
 * draws itself, as GeoJSON ([longitude, latitude], degrees):
 *
 * - XCS_FEATURES_AIRSPACE: one polygon per airspace of a class the
 *   pilot shows, properties "id" (stable until the airspace file
 *   changes), "name", "class", "kind" (controlled, restricted, gliding
 *   or other), "base" and "top" as XCSoar writes them ("FL65",
 *   "1067 m"), "base_m" and "top_m" above sea level (XCSoar's estimate
 *   for ground and flight level limits) and "ground".
 * - XCS_FEATURES_AIRSPACE_STATE: not GeoJSON; each warned airspace's
 *   id, whether the glider is near or inside, and whether the warning
 *   is acknowledged.
 * - XCS_FEATURES_WAYPOINTS: "id", "name", "code" (the file's short
 *   name), "label" (the name without a leading code), "landable",
 *   "airport", "elevation", "runway" (degrees), "surface" ("grass" or
 *   "paved") and "frequency" when known.
 * - XCS_FEATURES_TASK: "layer" is "leg" (with "done"), "zone" (the
 *   observation zone's outline) or "point" (the target, with "name");
 *   each has "index" and "active".
 * - XCS_FEATURES_TRAIL: lines with "climb", the netto vario's class
 *   from -2 (sink over 1.5 m/s) to 3 (lift over 3 m/s).
 * - XCS_FEATURES_TASK_EDITED: the task being edited as the map draws
 *   it in XCS_MAP_MODE_TASK (its last point a finish, as on "Done"),
 *   none "active"; no features without an edit in progress.
 * - XCS_FEATURES_TRAIL_RECENT: as XCS_FEATURES_TRAIL, at most its last
 *   two minutes (unthinned, a point per fix): a map can draw it over
 *   the whole trail at every fix, and the whole trail less often.
 *   While the trail drifts (circling with the trail drift option, as
 *   XCSoar's map: each point moved downwind by the wind times its age,
 *   so that the circles of a thermal stack up), every point moves with
 *   each fix: then XCS_FEATURES_TRAIL_RECENT is the whole trail and
 *   XCS_FEATURES_TRAIL has no features.
 * - XCS_FEATURES_THERMALS: points, the sources of the flight's climbs
 *   (XCSoar's thermal locator, the last 20) moved to the glider's
 *   altitude with the wind, as XCSoar's map shows them; "lift" (m/s,
 *   the climb's average) and "age" (s).  None below the glider's
 *   altitude's ground source, none without an altitude.
 * - XCS_FEATURES_LIFT: points, the trace's fixes since the current climb
 *   began (its last ten minutes at most) with "climb", the netto vario
 *   there (m/s), where XCS_FEATURES_TRAIL_RECENT draws them (moved with
 *   the wind while the trail drifts); none while not circling.  A map
 *   can draw the climb around the thermal from them.
 * - XCS_FEATURES_REACH: polygons, where the glider can glide on the
 *   safety polar (the safety glide cone, XCS_SAFETY_GLIDE_RATIO, when
 *   set; with the wind) keeping the terrain clearance, its obstacles
 *   cut out, as XCSoar's map draws its glide range.  None on the
 *   ground, without terrain or while the reach option is off.
 *
 * Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_map_features(xcs_core *core, uint32_t which, char *buffer, size_t size,
                 size_t *length_r);

/**
 * The terrain's heights for a map the app draws itself (its relief,
 * from the same terrain the glide computer uses): tile (zoom, x, y) of
 * the Web Mercator grid of OpenStreetMap's tiles, `size` by `size`
 * heights in metres at the pixels' centres, row by row from the north.
 * Water and the area outside the terrain take the height beside them.
 * From zoom 9, loads the detailed terrain there first.  zoom 0..20,
 * x and y below 2^zoom, size 1..512; XCS_ERROR_FAILED without terrain
 * or for a tile outside it.
 */
XCS_EXPORT xcs_status
xcs_terrain_tile(xcs_core *core, uint32_t zoom, uint32_t x, uint32_t y,
                 uint32_t size, int16_t *heights);

/*
 * Moving map: XCSoar's map drawn by the core with OpenGL ES into a
 * surface of the app.  Android only for now; elsewhere these return
 * XCS_ERROR_FAILED.  New data is drawn at most
 * four times per second, and each of these calls redraws at once.
 */

/**
 * Draw into this surface (Android: an ANativeWindow *, which gains a
 * reference), replacing a previous one.  Call again when the size
 * changes.
 *
 * @param width, height the surface size in pixels
 * @param dpi the screen density, for symbol and text sizes
 */
XCS_EXPORT xcs_status
xcs_map_attach(xcs_core *core, void *native_window, uint32_t width,
               uint32_t height, uint32_t dpi);

/** Stop drawing; call before the surface is destroyed. */
XCS_EXPORT xcs_status
xcs_map_detach(xcs_core *core);

/** Where to draw the aircraft, in pixels from the top left corner
    (e.g. the middle of the part not covered by the app's cards). */
XCS_EXPORT xcs_status
xcs_map_set_aircraft_position(xcs_core *core, int32_t x, int32_t y);

/** Zoom in (steps < 0) or out (steps > 0) along XCSoar's scale list. */
XCS_EXPORT xcs_status
xcs_map_zoom(xcs_core *core, int32_t steps);

/** Move the map with the finger by (dx, dy) pixels; the map stops
    following the aircraft until xcs_map_follow(). */
XCS_EXPORT xcs_status
xcs_map_pan(xcs_core *core, float dx, float dy);

/** Zoom continuously (pinch): factor > 1 zooms in. */
XCS_EXPORT xcs_status
xcs_map_scale(xcs_core *core, float factor);

/** Centre on the aircraft again and follow it. */
XCS_EXPORT xcs_status
xcs_map_follow(xcs_core *core);

/** Which way is up on the map (XCSoar's map orientation setting). */
typedef enum xcs_map_orientation {
  XCS_MAP_TRACK_UP = 0,
  XCS_MAP_NORTH_UP = 1,
  /** Towards the next waypoint. */
  XCS_MAP_TARGET_UP = 2,
  XCS_MAP_HEADING_UP = 3,
  /** The wind comes from the top. */
  XCS_MAP_WIND_UP = 4,
} xcs_map_orientation;

/** Set the orientation for cruise and circling; saved in the profile.
    In track and target up, the aircraft is drawn lower in cruise (the
    profile's glider position) to show more ahead. */
XCS_EXPORT xcs_status
xcs_map_set_orientation(xcs_core *core, uint32_t orientation);

/** The orientation in cruise (an xcs_map_orientation). */
XCS_EXPORT xcs_status
xcs_map_get_orientation(xcs_core *core, uint32_t *orientation_r);

/** Display options of the map (XCSoar's profile keys in brackets). */
typedef enum xcs_map_option {
  /** 0/1: draw the terrain [DrawTerrain] */
  XCS_MAP_TERRAIN = 1,
  /** Colour ramp of the terrain, XCSoar's numbering, e.g. 0 "Low
      lands", 1 "Mountainous", 5 "Imhof Atlas", 6 "ICAO", 11 "Pastel",
      14 "French SIA VFR Chart" [TerrainRamp] */
  XCS_MAP_TERRAIN_RAMP = 2,
  /** 0/1: roads, rivers, towns [DrawTopology] */
  XCS_MAP_TOPOGRAPHY = 3,
  /** Snail trail: 0 off, 1 long, 2 short, 3 full [SnailTrail] */
  XCS_MAP_TRAIL = 4,
  /** 0/1: a zoom of its own while circling, kept apart from the
      cruise's [CircleZoom] */
  XCS_MAP_CIRCLING_ZOOM = 5,
  /** 0/1: the thermal assistant while circling (the app draws it,
      xcs_thermal_assistant_get()) [TAPosition: off, or where upstream
      puts its gauge] */
  XCS_MAP_THERMAL_ASSISTANT = 6,
} xcs_map_option;

/** Set a display option; saved in the profile.  XCS_ERROR_INVALID_ARGUMENT
    for an unknown option or value. */
XCS_EXPORT xcs_status
xcs_map_set_option(xcs_core *core, uint32_t option, int32_t value);

XCS_EXPORT xcs_status
xcs_map_get_option(xcs_core *core, uint32_t option, int32_t *value_r);

/** What the map shows and does (xcs_map_set_mode()). */
typedef enum xcs_map_mode {
  /** The flight: the active task, following the glider. */
  XCS_MAP_MODE_FLIGHT = 0,
  /** The edited task (XCS_TASK_BEGIN), north up, framed; for building
      it on the map. */
  XCS_MAP_MODE_TASK = 1,
  /** Area `index` of the active task and its target, north up,
      framed; for moving the target. */
  XCS_MAP_MODE_TARGET = 2,
} xcs_map_mode;

/**
 * Switch what the map shows.  The task and target modes frame what
 * they show in the part of the map the cards leave free (around
 * xcs_map_set_aircraft_position()) and stop following the glider;
 * back to XCS_MAP_MODE_FLIGHT, the map follows it again.
 * XCS_ERROR_INVALID_ARGUMENT for an unknown mode, no edit in progress
 * (task) or no area at `index` (target); XCS_ERROR_FAILED without a map.
 */
XCS_EXPORT xcs_status
xcs_map_set_mode(xcs_core *core, uint32_t mode, uint32_t index);

/**
 * The map's terrain (its colours and shading, as the map draws it) for
 * the box from north-west to south-east, north up, on a flat projection
 * around its middle (longitudes shrunk by the cosine of its latitude):
 * RGBA, 4 bytes a pixel, row by row from the top.  For maps drawn by
 * the app, e.g. the analysis pages'.  `size` at least width * height * 4;
 * width and height 1..2048.  XCS_ERROR_FAILED without a map, terrain,
 * or with the terrain off.
 */
XCS_EXPORT xcs_status
xcs_map_terrain_image(xcs_core *core, double north, double west,
                      double south, double east, uint32_t width,
                      uint32_t height, uint8_t *rgba, size_t size);

/** The place under pixel (x, y) of the map; XCS_ERROR_FAILED without
    a map. */
XCS_EXPORT xcs_status
xcs_map_location_at(xcs_core *core, int32_t x, int32_t y,
                    double *latitude_r, double *longitude_r);

/**
 * What is on the map around pixel (x, y) (XCSoar's map item list), as a
 * JSON array, nearest first (UTF-8, null-terminated):
 *
 *   [{"type": "airspace", "name": "LF-R 46 N", "class": "Restricted",
 *     "top": "FL95", "base": "SFC"},
 *    {"type": "waypoint", "id": 42, "name": "Anduze", "landable": false,
 *     "elevation": 136.0, "frequency": "123.500", "detail": "..."},
 *    {"type": "location", "elevation": 646.0}, ...]
 *
 * "type" is one of location, self, task, airspace, thermal, waypoint,
 * traffic, other; elevations are metres; airspace limits are formatted
 * like XCSoar does.  Buffer rules as for xcs_get_data_status().
 */
XCS_EXPORT xcs_status
xcs_map_items_at(xcs_core *core, int32_t x, int32_t y, char *buffer,
                 size_t size, size_t *length_r);

/*
 * Replay of IGC or NMEA files.
 */

/** Replay in (scaled) real time.  time_scale 1 = real time.  An
    XCS_EVENT_REPLAY_FINISHED event follows the end of the file. */
XCS_EXPORT xcs_status
xcs_replay_start(xcs_core *core, const char *path, double time_scale);

XCS_EXPORT xcs_status
xcs_replay_stop(xcs_core *core);

/** Change the speed of the replay: 0 pauses it, 1 = real time. */
XCS_EXPORT xcs_status
xcs_replay_set_time_scale(xcs_core *core, double time_scale);

/** Skip ahead: replay the next \a seconds of the file (flight time)
    as fast as possible, then go on at the chosen speed.
    XCS_ERROR_FAILED without a replay. */
XCS_EXPORT xcs_status
xcs_replay_fast_forward(xcs_core *core, double seconds);

/**
 * Jump to \a time of the replayed file: seconds since midnight UTC of
 * its first day, as the flight times of xcs_get_analysis() ("takeoff",
 * "landing").  Earlier than now, the file starts again.  Every fix up
 * to \a time goes through the calculations as fast as possible (the
 * trail, the climbs and the task as if flown; the contest gets one
 * pass of its solver there and improves from it as the replay goes
 * on), then the replay goes on at its speed (paused stays paused).  Blocks meanwhile; one snapshot
 * follows.  XCS_ERROR_FAILED without a replay, or when the file ends
 * before \a time (XCS_EVENT_REPLAY_FINISHED follows then).
 */
XCS_EXPORT xcs_status
xcs_replay_seek(xcs_core *core, double time);

/**
 * End the replay at \a time (as xcs_replay_seek()), as if its file
 * ended there (within a second): XCS_EVENT_REPLAY_FINISHED follows.
 * 0: at the end of the file.  XCS_ERROR_FAILED without a replay.
 */
XCS_EXPORT xcs_status
xcs_replay_set_end(xcs_core *core, double time);

/**
 * Replay the whole file as fast as possible and deterministically:
 * every fix goes through the merge and calculation code, in order,
 * with no timing involved.  Snapshots and events are published as
 * usual (snapshots at most once per snapshot_interval seconds of
 * flight time; 0 = after every fix).  The last snapshot (the state at
 * the end of the file) and XCS_EVENT_REPLAY_FINISHED are published
 * before the core resumes live operation.  Blocks until the file has
 * been processed.  For tests and flight analysis.
 *
 * @param fixes_r if not NULL, receives the number of fixes processed
 */
XCS_EXPORT xcs_status
xcs_replay_run(xcs_core *core, const char *path, double snapshot_interval,
               uint32_t *fixes_r);

#ifdef __cplusplus
}
#endif

#endif
