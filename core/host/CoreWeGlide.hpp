// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

#pragma once

#include "net/client/WeGlide/Account.hpp"
#include "net/client/WeGlide/Settings.hpp"

#include <cstdint>
#include <memory>
#include <string>

class OrderedTask;
struct TaskBehaviour;

/**
 * WeGlide (https://www.weglide.org) without the UI: the settings of
 * WeGlideConfigPanel, the aircraft types of WeGlideTypePicker and the
 * flight upload of src/net/client/WeGlide/UploadIGCFile.cpp, and the
 * sign-in of src/Dialogs/Settings/WeGlideDeviceSignIn.cpp (RFC 8628:
 * the pilot enters a code on weglide.com; the token is kept in the
 * profile by src/net/client/WeGlide/Account.cpp).
 *
 * Settings functions run on the core main thread.  The network
 * functions block: call them from a worker thread, never the core main
 * thread or the network thread.  They throw on network and server
 * errors, with WeGlide's message.
 */
namespace CoreWeGlide {

/**
 * {"enabled": true, "pilot_id": 1234, "birthdate": "1980-05-31",
 * "signed_in": true, "user_id": 5678}
 *
 * "signed_in": a sign-in token is stored; "user_id" is its WeGlide
 * account, 0 while it is not known yet.
 */
std::string
DescribeSettings() noexcept;

/**
 * Save the settings; @p birthdate is "YYYY-MM-DD" or empty.
 *
 * @return false if the date is not valid
 */
bool
SetSettings(bool enabled, unsigned pilot_id, const char *birthdate) noexcept;

/**
 * The sign-in, as loaded on the core main thread for one network call
 * on a worker, and what that call learned about it.
 */
struct Account {
  WeGlide::AccountToken token;
  /** the refresh token when loaded: a newer one is not overwritten */
  std::string refresh_at_start;
  WeGlide::RefreshResult refresh;
  bool learned_user_id = false;
};

/** Core main thread. */
Account
LoadAccount() noexcept;

/**
 * Refresh the access token when it is due, and learn the account's
 * user ID.  Does nothing when the pilot is not signed in.  Blocks.
 * Throws only when the access token cannot be sent any more.  Call
 * CommitAccount() afterwards, whether it threw or not.
 */
void
Authorise(Account &account);

/**
 * Save what Authorise() learned, and let the next refresh go.  Core
 * main thread.
 */
void
CommitAccount(Account &account) noexcept;

/**
 * Ask WeGlide for a sign-in code, replacing a sign-in in progress.
 * Blocks.
 *
 * @return {"user_code": "ABCD-EFGH", "verification_uri": "https://…",
 * "verification_uri_complete": "https://…", "expires_in": 1800,
 * "interval": 5} (seconds)
 */
std::string
StartSignIn();

enum class SignInState : unsigned {
  /** the pilot has not confirmed yet: poll again after "wait" */
  PENDING,
  /** confirmed: SaveSignIn() the token */
  SIGNED_IN,
  /** the pilot refused it on weglide.com */
  DENIED,
  /** the code expired: start again */
  EXPIRED,
  /** no sign-in in progress (cancelled, or never started) */
  NONE,
};

struct SignInPoll {
  SignInState state = SignInState::NONE;
  /** seconds to wait before the next poll */
  unsigned wait = 0;
  /** the new sign-in, for SIGNED_IN */
  WeGlide::AccountToken token;
};

/** Ask WeGlide once whether the pilot confirmed.  Blocks. */
SignInPoll
PollSignIn();

[[gnu::const]]
const char *
ToString(SignInState state) noexcept;

/** Stop a sign-in in progress; a poll still running is then ignored. */
void
CancelSignIn() noexcept;

/**
 * Store a new sign-in.  It replaces the pilot ID and date of birth,
 * which are forgotten.  Core main thread.
 */
void
SaveSignIn(const WeGlide::AccountToken &token) noexcept;

/** Forget the sign-in.  Core main thread. */
void
SignOut() noexcept;

/**
 * WeGlide's aircraft types from the downloaded list whose name contains
 * @p query (any case), at most @p max of them, by name:
 * [{"id": 160, "name": "LS 4"}, ...].  Empty before the list was
 * downloaded once (UpdateAircraftList()).
 */
std::string
SearchAircraft(const char *query, unsigned max) noexcept;

/** Download WeGlide's aircraft list into the cache.  Blocks. */
void
UpdateAircraftList();

/**
 * One aircraft type from WeGlide: {"id": 160, "name": "LS 4",
 * "double_seater": false, "kind": "GL", "sc_class": "ST"}.  Blocks.
 */
std::string
DescribeAircraft(unsigned id);

/**
 * What an upload needs from the core: the settings and WeGlide's
 * aircraft type for an IGC file, from the plane whose registration
 * the file's header names, else the active plane.  Core main thread.
 */
struct UploadRequest {
  WeGlideSettings settings;
  unsigned aircraft_id = 0;
  Account account;
};

/**
 * @return false if WeGlide is not configured: enabled, and signed in
 * or with the pilot ID and date of birth
 */
bool
PrepareUpload(const char *igc_path, UploadRequest &request) noexcept;

/**
 * Upload an IGC file, signed in if the pilot is, else with the pilot
 * ID and date of birth.  Blocks; CommitAccount() afterwards.
 *
 * @return the flight WeGlide made of it: {"flight_id": 123456,
 * "url": "https://www.weglide.org/flight/123456", "date": "2026-10-02",
 * "pilot": "Jane Doe", "aircraft": "LS 4", "registration": "D-1234",
 * "competition_id": "XY"}
 */
std::string
Upload(const char *igc_path, UploadRequest &request);

/** WeGlide's task lists, as upstream's WeGlideTasksPanel offers them. */
enum class TaskList : unsigned {
  /** the pilot's own tasks (needs the sign-in or the pilot ID) */
  MINE,
  /** every pilot's declared task */
  DECLARED,
  /** today's daily competitions */
  TODAY,
  /** recently scored tasks */
  SCORES,
};

/**
 * Download a task list.  Blocks.
 *
 * @return [{"id": 123, "name": "...", "user_name": "...",
 * "distance": 312000.0, "kind": "triangle", "ruleset": "D",
 * "scoring_date": "2026-10-20", "turnpoints": ["Start", ...],
 * "scores": [{"user": "...", "points": 812.0, "speed": 25.1}]}, ...]
 * (m, m/s).  CommitAccount() afterwards.
 */
std::string
ListTasks(TaskList which, const WeGlideSettings &settings,
          Account &account);

/**
 * Download one task with its own turn points (not matched to the
 * waypoint database, which belongs to the core main thread), signed in
 * for the pilot's private tasks.  Blocks; CommitAccount() afterwards.
 *
 * @return nullptr if WeGlide has no such task
 */
std::unique_ptr<OrderedTask>
DownloadTask(uint64_t id, const TaskBehaviour &behaviour,
             Account &account);

} // namespace CoreWeGlide
