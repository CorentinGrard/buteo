// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

#include "TaskEventsPrint.hpp"
#include "harness_flight.hpp"
#include "Engine/Waypoint/Waypoints.hpp"
#include "test_debug.hpp"

#include "FlyablePolar.hpp"
extern "C" {
#include "tap.h"
}

static bool
test_abort(int n_wind)
{
  GlidePolar glide_polar = FlyablePolar(2);
  Waypoints waypoints;
  SetupWaypoints(waypoints);

  if (verbose)
    PrintDistanceCounts();

  TaskBehaviour task_behaviour;
  task_behaviour.SetDefaults();
  task_behaviour.DisableAll();

  TaskManager task_manager(task_behaviour, waypoints);

  TaskEventsPrint default_events(verbose);
  task_manager.SetTaskEvents(default_events);

  task_manager.SetGlidePolar(glide_polar);

  test_task(task_manager, waypoints, 1);

  task_manager.Abort();
  task_report(task_manager, "abort");

  autopilot_parms.goto_target = true;
  return run_flight(task_manager, autopilot_parms, n_wind);
}

static bool
test_goto(int n_wind, unsigned id, bool auto_mc)
{
  GlidePolar glide_polar = FlyablePolar(2);
  Waypoints waypoints;
  SetupWaypoints(waypoints);

  if (verbose)
    PrintDistanceCounts();

  TaskBehaviour task_behaviour;
  task_behaviour.SetDefaults();
  task_behaviour.DisableAll();
  task_behaviour.auto_mc = auto_mc;

  TaskManager task_manager(task_behaviour, waypoints);

  TaskEventsPrint default_events(verbose);
  task_manager.SetTaskEvents(default_events);

  task_manager.SetGlidePolar(glide_polar);

  test_task(task_manager, waypoints, 1);

  task_manager.DoGoto(waypoints.LookupId(id));
  task_report(task_manager, "goto");

  waypoints.Clear(); // clear waypoints so abort wont do anything

  autopilot_parms.goto_target = true;
  return run_flight(task_manager, autopilot_parms, n_wind);
}

static bool
test_null()
{
  GlidePolar glide_polar = FlyablePolar(2);
  Waypoints waypoints;
  SetupWaypoints(waypoints);

  if (verbose)
    PrintDistanceCounts();

  TaskBehaviour task_behaviour;
  task_behaviour.SetDefaults();
  task_behaviour.DisableAll();

  TaskManager task_manager(task_behaviour, waypoints);

  TaskEventsPrint default_events(verbose);
  task_manager.SetTaskEvents(default_events);

  task_manager.SetGlidePolar(glide_polar);

  task_report(task_manager, "null");

  waypoints.Clear(); // clear waypoints so abort wont do anything

  autopilot_parms.goto_target = true;
  return run_flight(task_manager, autopilot_parms, 0);
}

/* ClearGoto() forgets the goto task a takeoff created, and the next
   takeoff creates one again */
static bool
test_clear_goto()
{
  Waypoints waypoints;
  SetupWaypoints(waypoints);

  TaskBehaviour task_behaviour;
  task_behaviour.SetDefaults();

  TaskManager task_manager(task_behaviour, waypoints);
  const GeoPoint takeoff = waypoints.LookupId(1)->location;

  task_manager.TakeoffAutotask(takeoff, 0, waypoints);
  if (task_manager.GetMode() != TaskType::GOTO)
    return false;

  task_manager.ClearGoto();
  if (task_manager.GetMode() != TaskType::NONE ||
      task_manager.GetActiveTask() != nullptr)
    return false;

  task_manager.TakeoffAutotask(takeoff, 0, waypoints);
  return task_manager.GetMode() == TaskType::GOTO;
}

/* without takeoff_goto a takeoff makes no goto task, but still the
   "(takeoff)" waypoint */
static bool
test_no_takeoff_goto()
{
  Waypoints waypoints;
  SetupWaypoints(waypoints);

  TaskBehaviour task_behaviour;
  task_behaviour.SetDefaults();
  task_behaviour.takeoff_goto = false;

  TaskManager task_manager(task_behaviour, waypoints);
  /* far from the waypoints, where there is no field to go to */
  const GeoPoint takeoff{Angle::Degrees(100), Angle::Degrees(-40)};

  task_manager.TakeoffAutotask(takeoff, 0, waypoints);
  return task_manager.GetMode() == TaskType::NONE &&
    task_manager.GetActiveTask() == nullptr &&
    waypoints.LookupName("(takeoff)") != nullptr;
}

int
main(int argc, char** argv)
{
  // default arguments
  autopilot_parms.SetIdeal();

  if (!ParseArgs(argc, argv))
    return 0;

  plan_tests(6);

  ok(test_abort(0), "abort", 0);
  ok(test_goto(0, 5, false), "goto", 0);
  ok(test_goto(0, 5, true), "goto with auto mc", 0);
  ok(test_null(), "null", 0);
  ok(test_clear_goto(), "clear goto", 0);
  ok(test_no_takeoff_goto(), "no takeoff goto", 0);

  return exit_status();
}
