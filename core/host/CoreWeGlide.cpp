// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

#include "CoreWeGlide.hpp"
#include "CoreNetwork.hpp"
#include "Interface.hpp"
#include "Plane/Plane.hpp"
#include "Plane/PlaneFileGlue.hpp"
#include "Profile/Profile.hpp"
#include "Profile/Keys.hpp"
#include "Formatter/TimeFormatter.hpp"
#include "time/Calendar.hxx"
#include "Operation/Operation.hpp"
#include "net/client/WeGlide/AircraftList.hpp"
#include "net/client/WeGlide/Auth.hpp"
#include "net/client/WeGlide/Error.hpp"
#include "net/client/WeGlide/UploadFlight.hpp"
#include "net/client/WeGlide/ListTasks.hpp"
#include "net/client/WeGlide/DownloadTask.hpp"
#include "Engine/Task/Ordered/OrderedTask.hpp"
#include "Engine/Task/TaskBehaviour.hpp"
#include "net/http/Init.hpp"
#include "lib/curl/CoRequest.hxx"
#include "lib/curl/CoStreamRequest.hxx"
#include "lib/curl/Easy.hxx"
#include "lib/curl/Global.hxx"
#include "lib/curl/Setup.hxx"
#include "lib/curl/Slist.hxx"
#include "json/ParserOutputStream.hxx"
#include "json/Serialize.hxx"
#include "io/FileLineReader.hpp"
#include "io/StringOutputStream.hxx"
#include "co/Task.hxx"
#include "system/Path.hpp"
#include "util/StringStrip.hxx"
#include "util/StringCompare.hxx"
#include "util/CharUtil.hxx"
#include "time/SystemClock.hxx"

#include <boost/json.hpp>
#include <fmt/format.h>

#include <algorithm>
#include <cstdio>
#include <mutex>
#include <stdexcept>

static std::string
Serialize(const boost::json::value &value) noexcept
{
  StringOutputStream os;
  Json::Serialize(os, value);
  return std::move(os).GetValue();
}

std::string
CoreWeGlide::DescribeSettings() noexcept
{
  const auto &settings = CommonInterface::GetComputerSettings().weglide;

  char date[16] = "";
  if (settings.pilot_birthdate.IsPlausible())
    FormatISO8601(date, settings.pilot_birthdate);

  const auto account = WeGlide::LoadAccountToken();
  return Serialize(boost::json::object{
    {"enabled", settings.enabled},
    {"pilot_id", settings.pilot_id},
    {"birthdate", date},
    {"signed_in", WeGlide::HasLogin(account)},
    {"user_id", account.user_id},
  });
}

CoreWeGlide::Account
CoreWeGlide::LoadAccount() noexcept
{
  Account account;
  account.token = WeGlide::LoadAccountToken();
  account.refresh_at_start = account.token.refresh_token;
  return account;
}

void
CoreWeGlide::Authorise(Account &account)
{
  if (!WeGlide::HasLogin(account.token))
    return;

  try {
    account.refresh =
      RunNetworkTask(WeGlide::RefreshAccount(*Net::curl, account.token));
  } catch (...) {
    /* a refresh that timed out does not stop a call whose access
       token is still good, as in UploadAuthorised() */
    if (!WeGlide::AccessTokenUsable(account.token))
      throw;
  }

  if (!account.token.HasAccessToken())
    throw std::runtime_error("Sign in to WeGlide again");

  if (account.token.user_id == 0) {
    try {
      account.learned_user_id =
        RunNetworkTask(WeGlide::EnsureUserId(*Net::curl, account.token));
    } catch (...) {
      /* asked again next time */
    }
  }
}

void
CoreWeGlide::CommitAccount(Account &account) noexcept
{
  WeGlide::CommitRefresh(account.token, account.refresh,
                         account.refresh_at_start,
                         account.learned_user_id);
}

/**
 * The sign-in in progress, shared by the worker threads that start,
 * poll and cancel it.  A new start or a cancel bumps #generation, so
 * a poll that was already running is ignored.
 */
static struct {
  std::mutex mutex;
  Net::Client::Auth::DeviceFlow flow;
  unsigned generation = 0;
} sign_in;

/** POST a form to WeGlide's API; the status and the body. */
static Co::Task<std::pair<unsigned, std::string>>
PostForm(CurlGlobal &curl, const char *path, std::string body)
{
  const auto url = WeGlideSettings::Url(path);
  CurlEasy easy{url.c_str()};
  Curl::Setup(easy);
  easy.SetTimeout(Net::Client::Auth::kHttpTimeoutSeconds);
  easy.SetPost();
  /* curl does not copy them: they stay in this frame */
  easy.SetRequestBody(body);
  CurlSlist headers;
  headers.Append("Content-Type: application/x-www-form-urlencoded");
  easy.SetRequestHeaders(headers.Get());

  auto response = co_await Curl::CoRequest(curl, std::move(easy));
  co_return std::pair{response.status, std::move(response.body)};
}

std::string
CoreWeGlide::StartSignIn()
{
  CancelSignIn();

  const auto [status, body] =
    RunNetworkTask(PostForm(*Net::curl, "/auth/device/authorize",
                            WeGlide::AuthorizeForm()));

  Net::Client::Auth::DeviceFlow flow;
  if (status != 200 || !flow.OnAuthorize(body, UnixNow())) {
    const auto message = Net::Client::Auth::ErrorText(body);
    throw std::runtime_error(message.empty()
                             ? fmt::format("WeGlide answered {}", status)
                             : message);
  }

  const auto &code = flow.pending;
  auto json = Serialize(boost::json::object{
    {"user_code", code.user_code},
    {"verification_uri", code.verification_uri},
    {"verification_uri_complete", code.verification_uri_complete},
    {"expires_in", code.expires_in_seconds},
    {"interval", flow.poll_interval_seconds},
  });

  const std::lock_guard lock{sign_in.mutex};
  ++sign_in.generation;
  sign_in.flow = std::move(flow);
  return json;
}

CoreWeGlide::SignInPoll
CoreWeGlide::PollSignIn()
{
  using Net::Client::Auth::DeviceFlowAction;

  std::string form;
  unsigned generation;
  {
    const std::lock_guard lock{sign_in.mutex};
    auto &flow = sign_in.flow;
    if (flow.pending.device_code.empty())
      return {};

    if (flow.Next(UnixNow(), 0) == DeviceFlowAction::RESTART) {
      flow.Clear();
      return {SignInState::EXPIRED};
    }

    form = Net::Client::Auth::DevicePollForm(WeGlide::kOAuthClientId,
                                             flow.pending.device_code);
    generation = sign_in.generation;
  }

  const auto [status, body] =
    RunNetworkTask(PostForm(*Net::curl, "/auth/token", std::move(form)));

  SignInPoll poll;
  {
    const std::lock_guard lock{sign_in.mutex};
    auto &flow = sign_in.flow;
    if (generation != sign_in.generation ||
        flow.pending.device_code.empty())
      /* cancelled, or started again, meanwhile */
      return {};

    switch (flow.OnPoll(status, body, UnixNow())) {
    case DeviceFlowAction::READY:
      poll.state = SignInState::SIGNED_IN;
      poll.token.access_token = std::move(flow.token.access_token);
      poll.token.refresh_token = std::move(flow.token.refresh_token);
      poll.token.access_expires_at = flow.access_expires_at;
      flow.Clear();
      break;

    case DeviceFlowAction::DENIED:
      poll.state = SignInState::DENIED;
      flow.Clear();
      return poll;

    case DeviceFlowAction::RESTART:
      poll.state = SignInState::EXPIRED;
      flow.Clear();
      return poll;

    case DeviceFlowAction::WAIT:
    case DeviceFlowAction::RETRY:
      poll.state = SignInState::PENDING;
      poll.wait = flow.wait_seconds != 0
        ? flow.wait_seconds
        : flow.poll_interval_seconds;
      return poll;

    case DeviceFlowAction::AUTHORIZE:
    case DeviceFlowAction::REFRESH:
      flow.Clear();
      const auto message = Net::Client::Auth::ErrorText(body);
      throw std::runtime_error(message.empty()
                               ? fmt::format("WeGlide answered {}", status)
                               : message);
    }
  }

  /* the account, for the pilot's own tasks; asked again later if
     this fails */
  try {
    RunNetworkTask(WeGlide::EnsureUserId(*Net::curl, poll.token));
  } catch (...) {
  }

  return poll;
}

const char *
CoreWeGlide::ToString(SignInState state) noexcept
{
  switch (state) {
  case SignInState::PENDING:
    return "pending";
  case SignInState::SIGNED_IN:
    return "signed_in";
  case SignInState::DENIED:
    return "denied";
  case SignInState::EXPIRED:
    return "expired";
  case SignInState::NONE:
    break;
  }
  return "none";
}

void
CoreWeGlide::CancelSignIn() noexcept
{
  const std::lock_guard lock{sign_in.mutex};
  ++sign_in.generation;
  sign_in.flow.Clear();
}

void
CoreWeGlide::SaveSignIn(const WeGlide::AccountToken &token) noexcept
{
  /* a new account: not the previous one's user ID */
  WeGlide::SaveAccountToken(token, false);

  /* the sign-in replaces them: WeGlide needs them no more */
  auto &settings = CommonInterface::SetComputerSettings().weglide;
  settings.pilot_id = 0;
  settings.pilot_birthdate = BrokenDate::Invalid();
  Profile::Set(ProfileKeys::WeGlidePilotID, 0u);
  Profile::Set(ProfileKeys::WeGlidePilotBirthDate, "");
  Profile::Save();
}

void
CoreWeGlide::SignOut() noexcept
{
  CancelSignIn();
  /* an empty refresh token also clears the user ID */
  WeGlide::SaveAccountToken({});
}

bool
CoreWeGlide::SetSettings(bool enabled, unsigned pilot_id,
                         const char *birthdate) noexcept
{
  BrokenDate date = BrokenDate::Invalid();
  if (birthdate != nullptr && *birthdate != '\0') {
    /* as Profile::Load(WeGlideSettings) reads it */
    unsigned year, month, day;
    if (sscanf(birthdate, "%04u-%02u-%02u", &year, &month, &day) != 3)
      return false;
    date = {year, month, day};
    if (!date.IsPlausible() || day > DaysInMonth(month, year))
      return false;
  }

  auto &settings = CommonInterface::SetComputerSettings().weglide;
  settings.enabled = enabled;
  settings.pilot_id = pilot_id;
  settings.pilot_birthdate = date;

  Profile::Set(ProfileKeys::WeGlideEnabled, enabled);
  Profile::Set(ProfileKeys::WeGlidePilotID, pilot_id);
  char buffer[16] = "";
  if (date.IsPlausible())
    FormatISO8601(buffer, date);
  Profile::Set(ProfileKeys::WeGlidePilotBirthDate, buffer);
  Profile::Save();
  return true;
}

/** @p name contains @p query, ignoring ASCII case (UTF-8 bytes of
    other letters compare as they are). */
static bool
ContainsIgnoreCase(std::string_view name, std::string_view query) noexcept
{
  return std::search(name.begin(), name.end(), query.begin(), query.end(),
                     [](char a, char b){
                       return ToUpperASCII(a) == ToUpperASCII(b);
                     }) != name.end();
}

std::string
CoreWeGlide::SearchAircraft(const char *query, unsigned max) noexcept
{
  const std::string_view q = query != nullptr ? query : "";

  boost::json::array a;
  for (const auto &type : WeGlide::LoadAircraftListCache()) {
    if (a.size() >= max)
      break;
    if (ContainsIgnoreCase(type.name.c_str(), q))
      a.emplace_back(boost::json::object{
        {"id", type.id},
        {"name", type.name.c_str()},
      });
  }
  return Serialize(a);
}

void
CoreWeGlide::UpdateAircraftList()
{
  WeGlideSettings settings;
  settings.SetDefaults();
  NullOperationEnvironment env;
  RunNetworkTask(WeGlide::DownloadAircraftList(*Net::curl, settings, env));
}

/** GET {default_url}/aircraft/{id}, as DownloadAircraftList() does. */
static Co::Task<boost::json::value>
DownloadAircraft(CurlGlobal &curl, unsigned id)
{
  const auto url = fmt::format("{}/aircraft/{}",
                               WeGlideSettings::default_url, id);
  CurlEasy easy{url.c_str()};
  Curl::Setup(easy);
  easy.SetTimeout(25);

  Json::ParserOutputStream parser;
  const auto response =
    co_await Curl::CoStreamRequest(curl, std::move(easy), parser);
  auto body = parser.Finish();

  if (response.status != 200)
    throw WeGlide::ResponseToException(response.status, body);

  co_return body;
}

std::string
CoreWeGlide::DescribeAircraft(unsigned id)
{
  const auto value = RunNetworkTask(DownloadAircraft(*Net::curl, id));
  const auto &o = value.as_object();

  auto string = [&o](const char *key) -> std::string {
    const auto *v = o.if_contains(key);
    return v != nullptr && v->is_string() ? v->as_string().c_str() : "";
  };
  const auto *double_seater = o.if_contains("double_seater");

  return Serialize(boost::json::object{
    {"id", id},
    {"name", string("name")},
    {"double_seater", double_seater != nullptr &&
                      double_seater->is_bool() && double_seater->as_bool()},
    {"kind", string("kind")},
    {"sc_class", string("sc_class")},
  });
}

/** The "HFGIDGLIDERID:" line of an IGC file's header, trimmed. */
static std::string
ReadGliderId(Path igc_path) noexcept
try {
  FileLineReaderA reader(igc_path);
  char *line;
  while ((line = reader.ReadLine()) != nullptr) {
    /* the header ends where the fixes begin */
    if (*line == 'B')
      break;

    static constexpr char prefix[] = "HFGIDGLIDERID:";
    if (StringStartsWithIgnoreCase(line, prefix)) {
      std::string_view id{line + sizeof(prefix) - 1};
      return std::string{Strip(id)};
    }
  }
  return {};
} catch (...) {
  return {};
}

bool
CoreWeGlide::PrepareUpload(const char *igc_path,
                           UploadRequest &request) noexcept
{
  const auto &settings = CommonInterface::GetComputerSettings();
  request.account = LoadAccount();
  if (!settings.weglide.enabled ||
      !(settings.weglide.IsConfigured() ||
        WeGlide::HasLogin(request.account.token)))
    return false;

  request.settings = settings.weglide;

  /* the plane that flew it, if we know it, else the active one */
  request.aircraft_id = settings.plane.weglide_glider_type;
  const auto registration = ReadGliderId(Path{igc_path});
  if (const auto path = PlaneGlue::FindByRegistration(registration.c_str());
      path != nullptr) {
    Plane plane{};
    if (PlaneGlue::ReadFile(plane, path) && plane.weglide_glider_type != 0)
      request.aircraft_id = plane.weglide_glider_type;
  }

  return true;
}

std::string
CoreWeGlide::Upload(const char *igc_path, UploadRequest &request)
{
  /* signed in, the token replaces the pilot ID and date of birth */
  Authorise(request.account);

  NullOperationEnvironment env;
  const auto value =
    RunNetworkTask(WeGlide::UploadFlight(*Net::curl, request.settings,
                                         request.aircraft_id,
                                         Path{igc_path}, env,
                                         request.account.token
                                         .access_token));

  /* the first flight of the answer, as UploadJsonInterpreter() in
     src/net/client/WeGlide/UploadIGCFile.cpp reads it */
  const auto &flight = value.as_array().at(0).as_object();
  auto string = [](const boost::json::object &o, const char *key) {
    const auto *v = o.if_contains(key);
    return v != nullptr && v->is_string()
      ? std::string{v->as_string().c_str()} : std::string{};
  };

  const auto id = flight.at("id").to_number<int64_t>();
  const auto *user = flight.if_contains("user");
  const auto *aircraft = flight.if_contains("aircraft");

  return Serialize(boost::json::object{
    {"flight_id", id},
    {"url", fmt::format("https://www.weglide.org/flight/{}", id)},
    {"date", string(flight, "scoring_date")},
    {"pilot", user != nullptr && user->is_object()
              ? string(user->as_object(), "name") : ""},
    {"aircraft", aircraft != nullptr && aircraft->is_object()
                 ? string(aircraft->as_object(), "name") : ""},
    {"registration", string(flight, "registration")},
    {"competition_id", string(flight, "competition_id")},
  });
}

static Co::Task<std::vector<WeGlide::TaskInfo>>
DownloadTaskList(CoreWeGlide::TaskList which, const WeGlideSettings &settings,
                 const WeGlide::AccountToken &account,
                 ProgressListener &progress)
{
  switch (which) {
  case CoreWeGlide::TaskList::MINE:
    /* signed in, the list has the private tasks too */
    return WeGlide::ListTasksByUser(*Net::curl, settings,
                                    WeGlide::RequestUserId(settings.pilot_id,
                                                           account.user_id),
                                    progress, account.access_token);
  case CoreWeGlide::TaskList::DECLARED:
    return WeGlide::ListDeclaredTasks(*Net::curl, settings, progress);
  case CoreWeGlide::TaskList::TODAY:
    return WeGlide::ListDailyCompetitions(*Net::curl, settings, progress);
  case CoreWeGlide::TaskList::SCORES:
    break;
  }
  return WeGlide::ListRecentTaskScores(*Net::curl, settings, progress);
}

std::string
CoreWeGlide::ListTasks(TaskList which, const WeGlideSettings &settings,
                       Account &account)
{
  if (which == TaskList::MINE) {
    Authorise(account);
    if (WeGlide::RequestUserId(settings.pilot_id,
                               account.token.user_id) == 0)
      throw std::runtime_error("Sign in to WeGlide first");
  }

  NullOperationEnvironment env;
  const auto tasks =
    RunNetworkTask(DownloadTaskList(which, settings, account.token, env));

  boost::json::array a;
  for (const auto &task : tasks) {
    boost::json::array turnpoints;
    for (const auto &tp : task.turnpoints)
      turnpoints.emplace_back(tp.name.c_str());

    boost::json::array scores;
    for (const auto &score : task.scores)
      scores.emplace_back(boost::json::object{
        {"user", score.user_name.c_str()},
        {"points", score.points},
        /* km/h in WeGlide's answer */
        {"speed", score.speed / 3.6},
      });

    a.emplace_back(boost::json::object{
      {"id", task.id},
      {"name", task.name.c_str()},
      {"user_name", task.user_name.c_str()},
      {"distance", task.distance},
      {"kind", WeGlide::ToString(task.kind)},
      {"ruleset", task.ruleset.c_str()},
      {"scoring_date", task.scoring_date.c_str()},
      {"turnpoints", std::move(turnpoints)},
      {"scores", std::move(scores)},
    });
  }
  return Serialize(a);
}

std::unique_ptr<OrderedTask>
CoreWeGlide::DownloadTask(uint64_t id, const TaskBehaviour &behaviour,
                          Account &account)
{
  try {
    Authorise(account);
  } catch (...) {
    /* a public task does not need the sign-in */
    account.token.access_token.clear();
  }

  WeGlideSettings settings;
  settings.SetDefaults();
  NullOperationEnvironment env;
  return RunNetworkTask(WeGlide::DownloadTask(*Net::curl, settings, id,
                                              behaviour, nullptr, env,
                                              account.token.access_token));
}
