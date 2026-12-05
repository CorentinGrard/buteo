# Decisions

Short architecture decision records. Add new ones at the bottom; don't
rewrite old ones. If a decision is reversed, add a new record that replaces it.

Status values: **Accepted** · **Proposed** · **Superseded by #N**

---

## D1 — Keep the C++ core, rewrite only the UI
**Status:** Accepted (2026-09-28)

The core is about 170k lines of flight-critical code (engine, computer,
drivers, parsers) with years of edge-case fixes and a large test suite.
Rewriting it would be a multi-year project and a flight-safety risk. The UI
layer (`ui/`, `Form/`, `Widget/`, `Dialogs/`, `InfoBoxes/`, `Menu/`) is the
only part being replaced.

## D2 — Kotlin + Jetpack Compose, Android first; keep a path to iOS
**Status:** Accepted (2026-09-28)

Android is the primary target. Compose is the native, best-supported Android
UI toolkit, and the existing Java I/O code (Bluetooth, BLE, USB serial, IOIO,
sensors) can be reused as-is.

We start as a **plain Android project**, not Kotlin Multiplatform. The rule:
`:core` and the ViewModels must not import `android.*`. That keeps a later move
to KMP + Compose Multiplatform (for iOS) a mechanical change instead of a
rewrite.

*Rejected: Flutter.* It is a good cross-platform option, but it would add Dart
and a second FFI layer, cannot reuse the Java I/O code, and Android is the
priority.

## D3 — Plain C ABI between UI and core
**Status:** Accepted (2026-09-28)

`xcsoar_core.h` is plain C. There is no JNI in the API itself, and JNI glue
is a thin separate layer. This lets Kotlin/Native (iOS), Swift, or a desktop
test harness use the same API, and it keeps C++ types from leaking into the UI.

## D4 — Two data paths: POD snapshot (hot) and JSON (cold)
**Status:** Accepted (2026-09-28)

Live flight state is a fixed-layout struct pushed several times a second and
copied in one step. Everything else (task, waypoints, settings, lists) is JSON.
We will reconsider protobuf or FlatBuffers only if JSON becomes a measurable
performance or maintenance problem.

## D5 — Seams by link-time substitution in `core/host`
**Status:** Accepted (2026-09-28)

The backend reaches the UI only through `Protection.cpp`,
`InputEvents::processGlideComputer`, `Message::` and `CommonInterface::`. We
provide headless implementations of those symbols in `core/host`, the same
technique the C++ tests use in `test/src/Fake*.cpp`. We change existing
upstream files only when a symbol can't be replaced cleanly, and keep those
changes small enough to upstream.

## D6 — Reuse XCSoar's OpenGL map renderer first
**Status:** Accepted (2026-09-28)

This gives feature parity (terrain, airspace, task, topography, RASP, FLARM)
immediately. The map draws into a `SurfaceView` and Compose draws controls on
top. A MapLibre renderer may be evaluated later behind the same `xcs_map_*` API.

## D7 — Build the native library with the existing Makefile system
**Status:** Accepted (2026-09-28)

The Makefile already cross-compiles every third-party dependency for all
Android ABIs. Gradle calls `make` and packages the `.so`. We will not port
the build to CMake.

## D8 — Separate app ID, same data format
**Status:** Accepted (2026-11-19)

An application ID of its own, so the app installs alongside upstream
XCSoar: `app.corentin.buteo` since D23 (was
`org.xcsoar.mobile`). It reads the same `XCSoarData` layout and `.prf`
profiles, so pilots can migrate by copying files.

## D9 — The core is the single source for units and formatting
**Status:** Accepted (2026-09-28)

Upstream's rule is to reuse `Units/` and `Formatter/` and never build a
parallel API. Formatting every value in C++ and sending strings over JNI
several times a second would be wasteful, so the core exports its unit
conversion tables and per-unit format rules once (JSON), and Kotlin applies
them. A golden test compares Kotlin output with the C++ `Formatter` for the
same values, so the two can't drift apart.

Done 2026-10-02: `xcs_units_get` exports the unit table and the pilot's
choice; `UnitFormatter` (Kotlin) mirrors `Formatter/Units.cpp`, including
printf's rounding of the exact binary value and "-0.0".
`core/test/FormatGolden.cpp` (built from six sources, no libraries) writes
`mobile/core/src/test/resources/format-golden.txt`; the Kotlin test
replays it, and `make core-check` fails when the C++ output changes.
The app keeps two presentation choices of its own: vario values carry a
sign except at zero, and speeds have no decimals.

## D10 — Upstream rules apply to the new code
**Status:** Accepted (2026-09-28)

`AGENTS.md` and `doc/architecture.rst` apply to everything in this project:
layer rules, the threading model (the core runs its own main-thread event
loop so `InMainThread()`, `UI::Notify` and `BlackboardListener` keep working),
TAP tests for C++ logic, the UI colour and touch guidelines, 79 columns and
SPDX headers in C++. For user-visible changes to upstream code: update
`NEWS.txt` and `doc/manual/en/`.

## D11 — Split ActionInterface.cpp instead of copying its setters
**Status:** Accepted (2026-09-30)

`ActionInterface.cpp` mixed UI-free setters (MacCready, ballast, bugs,
masses, radio, transponder, startup location, blackboard receive) with
code that pushes state to `MainWindow`. Backend code
(`ApplyExternalSettings`) and our C API need the setters. The
`MainWindow`/page functions (and `SetQNH`, which calls them) moved,
unchanged, to `src/ActionInterfaceUI.cpp`. Pure move, upstreamable. The
setters' remaining UI call (`InfoBoxManager::SetDirty`) is a no-op seam in
the core.

## D12 — The core main thread runs XCSoar's own event loop (VFB flavour)
**Status:** Accepted (2026-09-30)

`Replay` and device `Descriptor`s rely on `UI::Timer` and `UI::Notify`, and
several backend duties run on the UI thread (`UIReceiveBlackboard`). The core
therefore keeps a main thread running upstream's `UI::EventLoop`. On the host
this is the existing headless `VFB=y` flavour (poll backend, virtual
display), built into its own folder with `TARGET_DIR=MACOS_CORE`. On Android
no new flavour is needed: XCSoar's Android event queue is a plain C++ queue
(mutex, condition variable, timers) that Java merely feeds, so the core runs
it on its own thread. Upstream's `UI::EventLoop` needs a `TopWindow`, so the
core has its own small loop (`CoreEventQueue::Run()`: callbacks and timers
only) on both platforms.

## D13 — Reused Java I/O classes keep their `org.xcsoar` names
**Status:** Accepted (2026-09-30)

`libxcsoar_core.so` contains the JNI side of XCSoar's device and sensor I/O
(`NativePortListener`, `NativeSensorListener`, `NativeInputListener`,
`NativeDetectDeviceListener`, `StorageHotplugReceiver`: 27 entry points).
JNI binds by fully qualified class name, so the Java classes reused from
`android/src` (ports, Bluetooth/BLE/USB, IOIO, internal sensors) stay in
package `org.xcsoar` with unchanged names. The new app's own code lives in
its own package. The old UI's JNI (`NativeView`, `EventBridge`) is not in the
core library.

## D14 — Split ProcessTimer.cpp like ActionInterface.cpp
**Status:** Accepted (2026-09-30)

`ProcessTimer()` (twice per second on the UI thread) also does backend work:
it opens devices (`MainWindow::LateInitialise`, then `AutoReopen`), ticks
them, stops a replay on real movement, raises the GPS wait events, updates
the UTC offset, dumps ballast, degrades bugs and drives the network clients.
Following D11, those parts moved unchanged to `src/BackendProcessTimer.cpp`
(`BackendSettingsTimer()`, `BackendDeviceTimer()`), called by `ProcessTimer()`
at the same points; the core calls them from its own 500 ms timer.

## D15 — Hosts can run the core without devices
**Status:** Accepted (2026-09-30)

`xcs_config.flags = XCS_CONFIG_NO_DEVICES` leaves every device closed. Used by
replay, analysis and tests: on macOS the default device is the built-in GPS,
whose CoreLocation code needs the process main thread, which a test blocks
while waiting in `xcs_stop()`. For the iOS app (M8) this means the host's
main thread must never block on the core while devices are open.

## D16 — Flight screen follows the "modern cockpit" design canvas
**Status:** Superseded by D19

The flight screen follows the design canvas "XCSoar — modern cockpit"
(claude.ai artifact DNgXpmeJEMwtP2HTs1qzNy): pale map ground, white
floating cards, one dark vario instrument, Barlow / Barlow Condensed
(SIL OFL, bundled in `res/font`, licence in `assets/licenses`). Its
palette becomes the daylight theme and replaces the pure white/black
sunlight theme; every text colour keeps at least 4.5:1 contrast.

Where the design conflicts with ARCHITECTURE §7, §7 wins:
- controls are 56 dp, not the design's 44 px;
- MacCready steps by 0.1 m/s, like XCSoar, not 0.5;
- the 30 s average is drawn in updraft sky blue, not amber, because
  amber means caution;
- values the core does not publish yet are left out instead of shown
  with sample numbers, and the map area stays a placeholder until M3.

## D17 — The core draws the map on its main thread, into the app's surface
**Status:** Accepted (2026-10-02)

Refines D6. In XCSoar's OpenGL builds the UI thread paints the map
(`GlueMapWindow::OnPaintBuffer`), reading the blackboard directly. The
core does the same on its main thread, which also owns the EGL context:
the app passes the `Surface` of a `SurfaceView` (`xcs_map_attach`), the
core creates the EGL surface, paints a plain `MapWindow` (no parent
window, `Window::Create(nullptr, …)`) and swaps buffers after every
snapshot. No separate render thread, no locking beyond upstream's.

The core does its own projection (north up, aircraft position from the
app, zoom along XCSoar's scale list) instead of `GlueMapWindow`, whose
display modes, gestures and overlays belong to the old UI.

Seams (D5) for the map: images are decoded by the app's
`org.xcsoar.CoreGraphics` instead of the old `NativeView`
(`core/map/AndroidBitmap.cpp` replaces `ui/canvas/android/Bitmap.cpp` in
a core-only screen library); SkySight overlays, `GlueMapWindow` lookups
and download progress widgets are no-ops (`core/map/MapSeams.cpp`). One
upstream change: `TextUtil` uses the calling thread's `JNIEnv` instead of
the one cached at initialisation.

## D18 — The vario sound keeps upstream's OpenSL ES player
**Status:** Accepted (2026-10-02)

The plan said "AAudio sink". The core already runs XCSoar's own audio
chain on Android (`AudioVarioGlue`, `PCMMixer`, `AndroidPCMPlayer` over
OpenSL ES), set up like `Startup()` does; it plays on the media stream.
Keeping it means no new audio code and the same sound as XCSoar. OpenSL
ES is deprecated but still supported on current Android; replace it
upstream (for both apps) if it ever goes away.

The app only turns the sound on and off (`xcs_sound_set_option`, saved
under upstream's profile keys) and makes the volume keys control the
media stream.

## D19 — Map first: the "Design rework" canvas replaces the modern cockpit
**Status:** Accepted (2026-10-03)

The design brief ("XCSoar Mobile — Product and Design Brief", claude.ai
doc 76556a35-f3d5-43f3-acfb-8ee40fc07ff5) and the pilot's answers set the
direction: gliders only; the phone is mostly a backup next to a
certified vario; portrait first, landscape supported; same features as
XCSoar, but a modern look of its own.  The design canvas "XCSoar Mobile —
Design rework" (claude.ai artifact 5t6DJiHxmxJykMMzDUNvCA) draws it.

- The map gets most of the screen (about 70 % in portrait, was 40 %).
- The dark vario panel goes.  The vario is a bar on the map's left edge
  (number, bar from zero, 30 s average marker, netto); final glide is a
  bar on the right edge.  A backup instrument does not need half the
  screen.
- Sink is neutral grey, never orange: orange only ever means caution
  (arrival below glide, airspace ahead).  Lift stays green.
- No quick-action bar (ARCHITECTURE §7): it costs room for no gain.
  MacCready stays one tap away; "Set MC" appears beside it in lift.
- The Cruise / Circling switch leaves the flight screen: the tiles
  follow the flight mode, and the menu has Auto / Cruise / Circling.
- The menu is a sheet: four large in-flight buttons (Go to, Task, Flight
  setup, Analysis), then a list for the ground (Aircraft & crew,
  Flights, Data files, Settings, Replay).  Units, Map and Pilot &
  WeGlide move to a Settings page, which lists the planned settings as
  "Soon".
- Go to: only each row's "Go" button acts, so a bumpy tap on the list
  does not change the target.
- Map buttons sit in one row along the bottom of the map; the north mark
  is black, not red (red means warning).

## D20 — The core's own NetComponents
**Status:** Accepted (2026-10-03)

Live tracking, the thermal info map and NOTAMs live in upstream's
`NetComponents`, which the backend timer and the merge thread already
feed.  Its constructor also creates the RASP, xctherm and EDL download
glue, which reach dialogs and the main window.  The core defines the
`NetComponents` constructor, destructor and `BeginShutdown()` itself
(`core/host/CoreNetComponents.cpp`, a link-time seam like D5) and creates
only tracking, TIM and NOTAMs; the never-created members' destructors are
empty seams there too.  If one of those downloads is wanted later, its
seam goes and the real object is linked (the linker reports duplicates).

In the app, blocking network calls (WeGlide, weather) take their own
lock instead of the one every command takes, so a slow download never
holds up a MacCready change; stopping the core waits for both.


## D21 — One menu, uniform tiles
**Status:** Accepted (2026-10-04)

Amends D19 after flying it.

- Every tile has the same height: the InfoBox comment (e.g. the altitude
  in feet) shares the caption's line instead of adding a third line.
  It is in the value's condensed font, 18 sp beside a short title, smaller
  down to 12 sp beside a longer one, to be read at a glance.
  A comment with a number is left out when it does not fit, never cut
  ("178…" for 1784 ft reads as another value); text ends with "…".
- MacCready is a tile spanning two columns, and the menu is the last
  tile beside it: one 3-column grid, no row of odd sizes.  (Replaced
  by D22.)
- "Set MC" floats over the bottom left of the map in lift, within reach
  of the thumb, since the grid has no free cell for it.
- The vario sound and map orientation buttons leave the map; the menu
  has a "Quick settings" group with Tiles, Map up (North / Track /
  Target) and a vario sound switch.  A turned map shows a passive north
  mark beside the zoom buttons.
- Quick settings also has the theme: System (the phone's, the default
  and first), White (sunlight) or Dark (night).  It is the app's own choice, kept in its
  preferences, not in XCSoar's profile; the status bar icons follow it.
- The Settings page goes: its entries are a section of the menu, each
  page listed once (Airspace and Data files were in both).  "Polar and
  masses" goes too: Aircraft & crew edits the plane.  The "Soon" rows
  go; they return when they are built.

## D22 — MacCready is a tile, Menu a map button
**Status:** Accepted (2026-11-19)

Amends D21: the pilot found the Menu tile took valuable room.  The row
of MacCready and Menu (as high as a tile, about 75 dp of a 720 dp
phone) goes, and the map gets it.

- MacCready is one of the six tiles: XCSoar's own MacCready InfoBox,
  third in both default layouts (it replaces Vopt in cruise, whose
  speed to fly is now its comment, and the time in the thermal when
  circling).  Manual shows as plain "MC" (green value), automatic as
  upstream's "MC AUTO" (blue), so the speed to fly fits.  A tap opens
  the − / + stepper over the bottom of the map, under the thumb; it
  closes 5 s after the last step.  The tile can be moved or replaced
  like any other.
- A layout saved before gets MacCready once, in its third tile, unless
  it has it (profile key "MobileTilesMacCready"; layouts saved since
  are the pilot's choice).
- Menu is a filled button left of the target card, as high as it,
  always there (in landscape beside the card in the side panel), where
  the hand that is not on the stick reaches.

## D23 — The app is Buteo
**Status:** Accepted (2026-11-19)

The XCSoar project does not make this app, so it does not carry
XCSoar's name or the project's `org.xcsoar` namespace.  Published from
the pilot's own account, "XCSoar Mobile" would read as the project's
app: Play's impersonation rule, and pilots taking its bugs to XCSoar
(and XCSoar's to it).  The app is Buteo, the buzzard genus: the bird
that thermals over every airfield.  No aviation app of that name was
found (2026-11-19).  It says what it is built on: XCSoar's flight
computer, under the GPL.

- Application ID `app.corentin.buteo` (the L5 app's: `.l5`), the
  author's choice.  A store keeps it for good after the first upload.
- Unchanged, because they are XCSoar's, not the app's identity: the
  Kotlin package `org.xcsoar.mobile` and the reused Java classes in
  `org.xcsoar` (D13); the `XCSoarData` folder and its formats (D8);
  the IGC files' logger identity (A record `XCS`, FR type): contest
  servers validate them with XCSoar's `vali-xcs`, chosen by that code;
  log tags.
- The app's text says Buteo where it means the app, and XCSoar where it
  means XCSoar's servers, repository and file formats.
- Not yet: the HTTP user agent still says `XCSoar/<version>`
  (`src/lib/curl/Setup.cxx`).  The core reuses the main program's
  objects (`build/core.mk`), so `make PRODUCT_NAME=Buteo` for the core
  would leak into XCSoar's own build in the same output directory; it
  needs a setting at run time.
- The launcher icon (2026-11-20, the pilot's pick of three drafts on
  the canvas https://claude.ai/artifact/2ZyJzfyFwS5KLieMtdbH9z):
  a buzzard under a flat-based cumulus, ink and white on the
  theme's updraft blue.  An adaptive icon (`mipmap-anydpi`) with a
  monochrome layer for themed icons; `ic_launcher-playstore.png` is
  the store's 512 px icon.  The status bar's notification icon is
  its buzzard alone.
- Not a hard fork: the name changes, the engine stays upstream's and
  the branch keeps merging it.
- The repository is `CorentinGrard/buteo` (was `CorentinGrard/XCSoar`;
  GitHub redirects the old URLs), its default branch `mobile`.  Its
  page shows `.github/README.md`, which GitHub prefers to the root
  `README.md`: upstream's stays as it is, so merges leave it alone.  The
  issue templates are Buteo's: an upstream merge that changes
  `.github/ISSUE_TEMPLATE/` keeps ours.

## D24 — Releases on GitHub, signed with Buteo's own key
**Status:** Accepted (2026-11-20)

- A tag `v<major>.<minor>.<patch>` runs
  `.github/workflows/mobile-release.yml`: versionName from the tag,
  versionCode major × 10000 + minor × 100 + patch; arm64-v8a only.
  The APK goes on a GitHub release whose notes are
  `mobile/docs/releases/<tag>.md` (the workflow stops without them);
  the Play bundle (`.aab`) is a workflow artifact for 90 days.
- The release key: `~/.android/buteo-release.jks` on the author's
  machine (PKCS12, RSA 4096, `CN=Buteo`, alias `buteo`, certificate
  SHA-256 `b7:9d:7e:87:3a:9c:85:54:2f:86:b7:4f:b9:e1:d7:58:d2:17:e4:80:34:95:24:46:5d:36:b1:c3:4a:7b:15:3e`),
  its passwords beside it in `buteo-release.properties`, and in the
  repository's secrets for the workflow.  Without it, no update can
  follow an installed release: keep a copy off this machine.
- Builds without the key's Gradle properties (`buteoKeystore`, …:
  local builds, CI on branches, L5) are signed with the debug key; the
  workflow refuses to publish one.  Android does not update an app
  across keys, so a debug build cannot replace a release on a phone.
- Google Play: open.  Play App Signing either keeps this key (uploaded
  once: GitHub and Play builds then update each other) or makes its own
  (they then cannot replace each other).

## D25 — The menu among the map buttons, a shorter menu
**Status:** Accepted (2026-11-21)

Amends D21 and D22 after the pilot flew the app on 2026-11-21: the
Menu button beside the target card was "lost space" in flight, and
the settings were too many.

- The flight screen is full screen (the phone's bars come back with a
  swipe from an edge; mobile/docs/PLAN.md, "In flight").
- Menu is the first of the map buttons, at the bottom left, where the
  map is free under the vario bar: the target card gets the whole
  width (in landscape too), and the button is under the thumb, in the
  same place on the ground and in flight.  "Set MC" sits beside it in
  lift, above it when the row has no room.
- The "Airspace alerts off" chip goes: warnings off is the pilot's own
  setting, not news; the menu's Airspace row says "Off".
- Two to four rows of three tiles: Quick settings has Rows (2 / 3 / 4,
  two by default), kept on the phone like the theme.  The core keeps
  twelve tiles per layout (profile keys as before; a layout saved with
  six gets the design's rows 3 and 4): final distance, final arrival
  and task speed in cruise, 30 s average, time in the thermal and
  final arrival when circling, then flight time, local time and
  battery in both, which the full-screen flight screen no longer shows
  in the status bar.
- A shorter menu: 11 rows instead of 17 under the in-flight buttons.
  Pages that belong together open from one another, as the plane
  editor from Aircraft & crew: the pilot and WeGlide from Aircraft &
  crew, the replay from Flights (its "Stop replay" row goes: the
  replay bar has Stop), NOTAMs from Airspace, units from the map's page
  ("Map & units"), the wind from Flight setup (the wind chip and wind
  tiles still open it directly).  The vario sound and the voice
  callouts are one Sound page.  The Airspace row says whether warnings
  are on.

## D26 — Google Play: drafts on the internal track, Buteo's own key
**Status:** Accepted (2026-11-21); the key is chosen in the Play Console

Amends D24's "Google Play: open".  The steps: `mobile/docs/PLAY.md`.

- A tag's bundle also goes to Play's internal track as a **draft**
  (`r0adkll/upload-google-play`, when the secret
  `PLAY_SERVICE_ACCOUNT_JSON` is set; skipped without it).  Rolling out
  and promoting stay in the Play Console: a person looks at each
  release of a flight instrument before pilots get it, and the service
  account may only release to testing tracks.  Play's "What's new":
  `mobile/docs/releases/<tag>.play.txt`, else a link to the GitHub
  release.
- Recommended app signing key: Buteo's own (uploaded with PEPK, and
  the upload key as well), so that Play, GitHub and Obtainium builds
  update one another.  With a Google-made key they would be two apps
  that only an uninstall, which deletes `XCSoarData`, can swap.  Play
  allows the change until a release reaches open testing or
  production.
- Only the core's ABIs (arm64-v8a) in the APK and the bundle:
  `androidx.graphics.path` made them claim 32-bit and x86 phones,
  where the core is missing.
- The privacy policy, required by Play for location, is
  `mobile/docs/PRIVACY.md`; it says what the optional features send
  where.

## D27 — A flight's page, read from its IGC file
**Status:** Accepted (2026-11-21)

The pilot asked to tap a recorded flight for what it was, to replay it
from there and to delete flights; Status, diagnostics, moves to the
bottom of the menu.

- A recorded flight's page is the summary after a landing (D25's
  Flights): its times, contest result over its path, climbs and highest
  point, from the IGC file (`xcs_analyse_flight_file()`,
  `core/host/CoreFlightFile.cpp`).  The core runs XCSoar's AnalyseFlight
  (the analysis SkyLines runs on uploaded flights): its replay and
  flight phase detector from `test/src`, built into the core; the
  contest and handicap of the settings.  It reads the file on the
  caller's thread, not the core's (seconds for a long flight), with the
  network calls' lock so the core cannot stop under it; the app keeps
  each analysis for the session.
- The page has Replay and Share at the bottom, then Upload to WeGlide
  and Delete (confirmed; the remembered upload goes too, as the logger
  may give a new file the name).  Replay and Delete only on the
  ground: in flight the logger writes the newest file.  The Flights list
  is rows that open it.
- The Replay page goes: its speed is the replay bar's, its demo flight
  went with it (`test/data/01lz1hq1.igc` stays in the l5 app, which
  its end-to-end test replays from Flights), and its "Open a file…"
  too: an IGC file copied into `XCSoarData/logs` is a flight like the
  others.  The `demo.igc` older versions copied there is deleted.

## D28 — Translations from XCSoar's catalogues and Buteo's own
**Status:** Accepted (2026-11-22)

The core already speaks the phone's language (tile names, status pages,
from XCSoar's built-in catalogues), the app's own words were English:
on a French phone, "Européen" sat under "Welcome".

- The English is Android's: `app/src/main/res/values/strings.xml`, read
  with `stringResource()`.  Android's resources, not gettext through the
  core: Compose reads them without JNI, the phone's per-app language
  applies, and Compose Multiplatform has the same format for iOS (D2).
- The translations are generated at build time
  (`mobile/tools/po2strings.py`, Gradle task `translatedStrings`) into
  `values-<lang>/strings.xml`, for XCSoar's 33 languages.  A text that
  XCSoar has (the same English and context, no placeholders) takes
  XCSoar's translation from `po/<lang>.po`, so existing translations
  carry over (ARCHITECTURE "Language"); Buteo's own texts are in
  `mobile/po/buteo.pot` and `mobile/po/<lang>.po`.  Kept apart from
  `po/`: upstream merges stay clean, and XCSoar's `make update-po` would
  drop msgids its sources do not have.
- Where the same English means something else, a `po:msgctxt` gives it
  a context of XCSoar's (`Button`, `Status`…): "Open" a tile's page is
  not XCSoar's "Open" ("Ouvert", an open airspace).
- A translation whose placeholders differ from the English is left out
  (the English shows): a wrong one throws when the text is formatted,
  in flight.  `TranslationsTest` formats every text in every language.
- French is complete, the pilot's language, and a test keeps it so.
  Other languages get XCSoar's translations and English for the rest
  until someone translates `mobile/po/<lang>.po`.
- Android's own language choice for the app (Settings → Apps → Buteo →
  Language, Android 13+) lists the complete languages only, English and
  French (`res/xml/locales_config.xml`): a mostly English "Deutsch"
  would mislead.  A phone in another language still gets what is
  translated.  The process goes on when the pilot changes it, so the
  core loads its catalogue again (`xcs_reload_language`).
- A message the logic makes (a failed save, "The task is full") is a
  `UiText` (`ui/UiText.kt`) in the state: the string resource and its
  arguments, resolved when the screen shows it, so it follows the
  phone's language, and the logic tests need no Android resources.  What
  the core or the network said stays as it came (`UiText.Plain`).  Code
  with no `Context` (the downloader) throws a `MessageException` that
  carries one.
- No plurals: Android's `<plurals>` are not in the pipeline, so a count
  is worded "Airspaces loaded: 812" and not "812 airspaces loaded".  A
  text with a literal percent is formatted with arguments
  (`%1$d %%`): aapt2 reads "% d" as a placeholder.
- The spoken callouts stay English: aviation English, a voice the phone
  may not have in the pilot's language, and a changed wording in flight
  is no small thing.  The Sound page quotes them as they are said.
- ICAO abbreviations and names stay as they are (`doc/i18n.rst`):
  "METAR, TAF, RASP", "ETE", "Cloud, SkyLines, LiveTrack24" are not in
  the resources.  Chips and tags are stored in sentence case ("No GPS",
  XCSoar's) and shown in capitals with the language's own rules.
- A French text is a third longer than the English, and a 320 dp phone
  has the room of a 4-inch one: the controls give way instead of
  cutting.  `Segmented` shrinks a label to 11 sp (a word is never
  broken) before it ellipsizes, a `Stepper` caption wraps to two lines
  and leaves the buttons their place, buttons that do not fit go to a
  second line (`FlowRow`).  The French screenshots are 390 dp wide and
  missed all of this: `fr_safety_320` and `fr_data_files_320` are the
  narrow ones, and a new page is worth a look in the `l5` emulator
  (320 dp) with `persist.sys.locale fr-FR`.

## D29 — The map in the design's colours, airspace as bands
**Status:** Accepted (2026-11-22)

The core draws XCSoar's map (D17) with XCSoar's looks: pure red and blue
airspace in thick ICAO bands, magenta landables, a violet task.  The
"Design rework" canvas (D19) draws airspace as a thin outline over a
light fill, red when inside; landables green when reachable and orange
when not; the task in magenta (the app's `task` colour).

- The core sets Buteo's look over XCSoar's after creating it
  (`core/map/CoreMap.cpp`, `ApplyButeoLook()`), in the app's colours
  (`ui/theme`).  Settings without a page in the app (landable style,
  airspace fill modes) are set in memory, not saved: the profile stays
  XCSoar's.  Airspace colours from the pilot's profile stay; XCSoar's
  pure primaries take the design's tones.
- Airspace keeps a band along the inside of its outline (XCSoar's
  padding, a third of its width, lighter) instead of the canvas's
  light fill: over France's stacked airspace the fills added up to a
  grey wash over the whole map.  An airspace with a warning is filled
  and outlined in orange, one the glider is inside of in red, as the
  warning banner, until acknowledged.
- Landables: XCSoar's "traffic lights" vector symbols, green reachable,
  orange otherwise (orange is caution: marginal and unreachable alike),
  with a thin ink outline.  The canvas rings them in white, but XCSoar
  draws the runway with the same pen, and ring and runway ran into one
  white blot.
- Two small upstream changes make this possible without changing
  XCSoar's own drawing: `AirspaceLook` has the fill alpha and optional
  warning colours (OpenGL), `WaypointLook` the landables' outline pen;
  their defaults are what XCSoar drew before.

## D30 — The task on the map: modes of the one map
**Status:** Accepted (2026-11-23)

Building a task and moving AAT targets want a map: upstream has a task
list and a separate target map window.  The app has one map, the core's
(D17), and it keeps running under the pages.

- The map has modes (`xcs_map_set_mode`): the flight, the edited task,
  or an area of the active task.  The task and target modes frame what
  they show in the part of the map the panel leaves free, north up, and
  stop following the glider; the flight mode follows it again.  The
  edited task is drawn from a task manager of its own (a copy, its last
  point a finish as on "Done"), so the active task keeps guiding.
- The flight screen keeps the map and the airspace warnings and swaps
  its tiles for a panel: the points (to size a zone or remove one) and
  "Done", or the area's target (upstream's distance and radial, the
  optimiser switch, the task time against the minimum).  A tap on the
  map, on lift-off, adds the waypoint under the finger
  (`xcs_map_items_at`) or puts the target there
  (`xcs_map_location_at`, inside the area only); holds and their "Go
  to" card are off meanwhile.
- A zone's size stays a stepper, not a drag on the map: it is precise
  with a glove in turbulence, and a drag would fight the pan.

## D31 — The data for a flight: checked before it, downloaded by itself
**Status:** Proposed (2026-11-25, on `map-lab` with the vector map)

The pilot's worry from the map review (2026-11-24): "before flight we
must be sure we have cached everything for the flight… it can be bad to
lose the map in flight".  Nothing in the air may depend on a network.

- A pre-flight page (Menu → Before and after the flight) checks each
  kind of data against the task, else 50 km around the glider (or the
  phone's last position): the terrain reaches 10 km around every leg and
  zone, the vector map's regions have no hole there, and how many
  airspaces and landables are near (none is a caution: a file for
  another region).  The core answers from its own data and spatial
  indexes (`xcs_data_coverage`), the same the glide computer uses; the
  vector map's coverage is its tiles' (`OfflineMap.firstGap`).
- On an unmetered network, on the ground, while the app runs (every 5
  minutes, and when the page opens), what can come without a choice
  downloads by itself: a newer file of the same name in XCSoar's
  repository (its `updated` after the phone's copy), and the vector map's
  regions the flight reaches.  A file that would cover what the pilot's
  does not (a larger map, another country's airspace) is offered on the
  page, not swapped in: that is the pilot's choice.  On a metered
  network the page offers "Download all".
- The vector map's regions: Protomaps' daily planet build (basemap
  schema 4, from OpenStreetMap), cut by region to zoom 11.  One map of
  the planet, so a tile on two regions' border is the same in both and
  the map has no seam; no build of our own (a planet build needs a
  machine of 64 GB for hours), and the map's style follows Protomaps'
  layers.  The regions are Geofabrik's smallest extracts (510 for the
  world; not those that join others, like "alps"), read by HTTP ranges
  (mobile/tools/map_regions.py): only their tiles, without buildings and
  the fields and meadows the map does not draw (85 % of the tiles is
  land use): Rhone-Alpes is 27 MB, France about 330 MB.
- Once a month, the workflow map-regions (GitHub Actions, one job a
  continent) cuts them and publishes them with their index, regions.json
  (each region's outlines, size, SHA-256, the day of its data), in the
  release "maps" of Buteo's repository: a pre-release, never "latest",
  so that Obtainium does not take it for the app.  The index's address
  is a build setting (`buteo.mapRegionsUrl`); the test app may reach a
  server on the computer through `adb reverse`, in clear text to
  127.0.0.1 only.
- No map from the network any more (OpenFreeMap's was another schema):
  without regions, the relief and the core's layers on a blank ground.
  The regions around the glider (or the phone) download too, 50 km
  around, beside the task's.  With neither a route nor a position (no
  location permission, no fix yet) the phone's country's regions come
  (the index lists each region's countries: `countries.json` from
  Geofabrik's tree), so the map is not blank at the first start; not for a
  country whose regions weigh over 500 MB (the United States), where the
  position decides.
- Not done: running without the app open (WorkManager), deleting
  regions no flight needs, adding a second airspace file (the core takes
  one list per kind; with several files, an update loads at the next
  start).

**Amended (2026-12-02, agreed with the pilot): tiles instead of regions.**
With a route or a position, only the flight's tiles come, by HTTP range
out of the region files: 50 km around the route, else 150 km around the
pilot (Grenoble: 38 MB instead of 324 MB of regions).  They are kept in
`fetched-<day>.pmtiles` in XCSoarData/maps, one file for each day of the
map's data, 500 MB in all (the oldest go first, never the newest).  What
is fetched and what is checked are the same tiles (`FlightTiles`).
Without a position, the phone's country's regions come as before (since
D46: nothing comes).
Setting "Map on mobile data" (any metered network): Ask (default: the
pre-flight page shows the size, the pilot downloads), Always, Never; older
tiles are only refreshed on an unmetered network.  Under Ask the size
costs the regions' directories (about 0.3 MB).
Next: a world overview in the app; then filling holes in flight, a
setting of its own, off by default, after a battery test.

## D32 — The task is the route; Back applies it, Go to pauses it
**Status:** Proposed (2026-11-25), the pilot to confirm the name

The pilot (2026-11-25): "rethink the way 'task' work … we could also
change the name as it is not super clear".  "Task" is the competition
word; most flights are a club pilot's out-and-return or triangle.

- In English the app says **Route** for its own texts (menu, page,
  editor, messages, pre-flight, analysis); French keeps XCSoar's
  "Circuit".  XCSoar's own names stay (InfoBoxes "Task speed", status
  pages): those are competition terms the core translates.  "Route"
  has a context of Buteo's (`po:msgctxt="Flight route"`): XCSoar's
  "Route" is its route planner.
- **No route yet:** the page opens on building one, not on "Edit".
- **Back applies** what was changed, as "Done" did: a half-done edit
  no longer waits unseen while the old route guides.  A route that is
  not valid keeps the pilot on the page with XCSoar's reason; "Cancel"
  drops the edit; nothing changed, nothing is applied (the route's
  progress stays).
- **Go to pauses the route.**  XCSoar keeps the task while it flies to
  a waypoint of "Go to", and the app showed the task as if flown.  The
  page now says "Route paused · Flying to X" with **Resume the route**
  (`XCS_TASK_RESUME`, upstream's `TaskManager::Resume()`; the task's
  JSON has the "mode" and the "goto" waypoint).
- **Finish at the start:** one tap appends the start again (the finish
  once applied) for the usual flight back home.
- **Switching and stopping** (the pilot, later that night: "I need to
  be able to switch easily between circuits, quit a current circuit"):
  the page is the route flown (its points, Previous / Next / Restart,
  Edit, **Stop** with a second tap) and **Your routes**, the saved ones,
  the last first: a tap flies one at once, no editing and no "Done";
  the one flown says "Flying".  Every route applied is saved in
  XCSoarData/tasks by its name, or one made of its points
  ("Montelimar Ancone - Sagy - Grenoble Isere", without the leading
  codes and the finish back home), so it is in the list; a task file
  loaded is named after the file (core).  Delete with a second tap.
  "New route" at the bottom; WeGlide and other files behind one button.
  The editor lost Save, Load and Clear: the list does those.
- **A route flown is not changed by a slip** (the pilot, 2026-11-26: "if
  a route is selected don't let the user change easily … if it close
  the route/cancel it, then show him all the saved routes … on the route
  details we could show a preview map of it"): while a route is flown
  the page shows it alone (Edit, Stop, "to fly another, stop this
  one"); the saved routes, "New route" and the files come only without
  one.  With none flown and none saved the page still opens on building
  one.  A tap on a saved route loads it into the editor and shows it on
  the flight screen's map, framed north up (`TaskMapMode.Preview`, the
  edited task's features), with its points under the map: "Fly this
  route" applies it, Back drops it and returns to the list.  The real
  map, not a second MapLibre view: one region reader and one GL map.
- Not done: the name on the flight screen's next-point card ("NEXT" also
  under Go to).

## D33 — One map: MapLibre's; XCSoar's map leaves the app
**Status:** Accepted (2026-11-25, the pilot: "remove all together the
xcsoar map")

The vector map (map review 2026-11-24, D31) is the app's only map: no
choice in the menu, no XCSoar map view (`CoreMapView`), no pan, zoom,
hold or task taps by the core's pixels (Kotlin, JNI).  Map & units keeps
what the vector map uses: the relief on or off (XCSoar's terrain switch),
the circling zoom, the thermal assistant and the trail's length (the
core's trail features now follow it: off, 10 minutes, an hour, all);
topography and terrain colours went.  The map's credit (OpenStreetMap,
Protomaps) is in the menu under the map's coverage, not an "i" on the
map, as the pilot asked.

The core's renderer (`core/map`, `xcs_map_*`) still builds into the
library: the map's options and orientation are stored through it, and
the analysis pages draw their terrain with it (`xcs_map_terrain_image`).
Moving those into the host and dropping the renderer, its fonts and
drawables, is the next step.

## D34 — The menu: in-flight buttons under the thumb, an icon per entry
**Status:** Proposed (2026-11-26), the pilot to confirm

Amends D21 and D25.  The pilot (2026-11-26): "do an overall of the UX,
make it more clear, especially the menu".  The menu button is at the
bottom left of the map, but the sheet it opened was taller than the
screen and began with the in-flight buttons: they sat in the top half,
far from the thumb that opened it, and everything was text.

- The in-flight buttons (Go to, Route, Flight setup, Analysis) are the
  first part of the sheet's list, under its title; four in a row on a
  wide sheet (landscape, tablets).  The list scrolls as one, from the
  top: In flight, Quick settings, Before and after the flight,
  Settings.  A fade at the bottom says when there is more below.
  (Amended 2026-12-01, the pilot: "I'm unsure of the in-flight buttons
  to be at the bottom", then "can the flight menu scroll with the rest
  of the menu?": they were a band at the bottom that did not scroll.)
- Every entry has an icon (Buteo's own line icons, `ic_menu_*`), above
  the name on the large buttons (the name keeps the button's width: no
  word broken, "Configuration vol"), left of it in the lists, which are
  grouped on panels.
- Flight setup's button shows its values now ("MC 0.5 · Bugs 0 % ·
  QNH 1013", the ballast while there is some) instead of what the page
  holds.
- Quick settings: Map up, then the vario sound as one more row of
  segments (On / Muted): the two used in the air.  Tiles, Rows, Field
  and Theme are the Display page, one row of the Settings list (the
  pilot, 2026-12-01: "too many quick settings").
- The vector map's coverage is no longer a row of its own: when it has
  something to see to (no map stored, the glider beyond it, a hole on
  the route) Pre-flight check's row says it in orange; the map's credit
  is at the end of the lists.
- On the flight screen, "No target" says what a tap does ("Choose where
  to go", the Go to icon) on one compact card instead of dashes; "Set
  MC" over the menu button (short screens) shortens the vario bar
  instead of covering its bottom.

## D35 — Circling, the map holds the thermal
**Status:** Proposed (2026-11-27), the pilot to confirm in flight

The pilot (2026-11-26), on the thermal assistant drawn on the glider:
"It feels like it should be static on the map and updated depending on
the climbing rate on the thermal".  XCSoar's own map does that: while
circling it centres on its thermal locator's estimate of the core
(GlueMapWindow::UpdateProjection()), and its assistant gauge has the
circle's centre in the middle and the glider on the ring.

- While circling, the camera looks at the thermal's core
  (`xcs_flight_snapshot.thermal_*`, the locator's estimate, sent only
  while circling) instead of the glider: the map and the thermal stay,
  the glider circles on them.  Track up, the map turns round the core
  and the glider stays on the side of it, as on XCSoar's gauge.  When
  the core is so far that the glider would leave the free part of the
  map, the camera looks between them (30 % of that part at most).  The
  camera eases to each new estimate with the fix, as to the glider.
- The core is marked by a sky blue dot (updraft data).  No core yet
  (the first seconds of a climb): no dot.
- On the map the thermal assistant is the climb around the thermal
  (amended 2026-11-27).  Its gauge on the core, a fixed screen size,
  ignored the zoom; drawn in metres on the glider's circle it moved
  with that circle; the pilot: "I need the blue part to be static on
  the background", then "draw on top of the map some kind of color
  scale with the past lift and extrapolate for the rest of the map, the
  idea would be to help find the center of the thermal".  The core
  gives the climb's samples (`xcs_map_features` LIFT: the trace since
  the climb began, ten minutes at most, netto, where the trail draws
  them); the app fits a plane to the samples near each cell of a grid
  round them (local linear regression, 60 m), so a climb growing
  across the circle goes on growing past it, fading out 250 m from the
  samples, and the map draws it under the trail, from none to the best
  climb in warm colours, yellow to red (the pilot's choice over the
  updraft's blues).  No rings, no advisor's line: the
  gauge stays in its tile.  With the assistant off (Map & units), the
  dot alone.
- The earlier climbs: XCSoar's thermal sources (the last 20, kept only
  where the terrain gives their ground) carried downwind to the glider's
  altitude, as XCSoar's map shows them, a dark sky blue dot with the
  average climb in the pilot's unit, from zoom 7 (the label from 8).
- The trail drift option (Wind page) now applies: circling, each point
  moves downwind by the wind times its age (XCSoar's TrailRenderer), so
  the circles of one thermal stack over its core.  Every point moves
  with each fix then, so the whole trail comes with every fix (the
  recent part's layer) until the climb ends.

## D36 — The safety glide cone
**Status:** Accepted (2026-11-27), the pilot's choices

The pilot (2026-11-27): "I only set a max gliding rate, like 20, and I
must always stay in this glide cone to be safe".  Asked, they chose the
wind counted, "ratio 20, arriving at 300 m", and the safety MacCready
at 0 while the cone is on.

- One setting, Safety page: the safety glide ratio, off or 10 to 40
  (+ on "Off" gives 20).  The core takes 5 to 60
  (`XCS_SAFETY_GLIDE_RATIO`, profile key `SafetyGlideRatio`).
- It changes XCSoar's safety polar only (`TaskManager::
  UpdateSafetyPolar()`): sink rates scaled like bugs so its still-air
  best glide is the ratio, at MacCready 0, never better than the
  glider's own.  The safety polar is what reach, the landables' colours
  and arrival heights, the alternates and "no landable in reach" use;
  final glide, speed to fly, the task and the netto vario keep the
  real polar.  A scaled polar, not a flat ratio: the wind tilts the
  cone (with it, a field 5.6 km away crosswind takes 19.8, headwind
  legs about 18, tailwind about 23, in the Redmi check).
- The arrival height stays: a field is in the cone when the glider
  gets there at the ratio with the arrival height left.  The "Alternate
  1 altitude difference" tile is the margin above the cone at the best
  field; no new tile.
- The map draws XCSoar's glide range again (`XCS_FEATURES_REACH`, a
  dashed green line): where the glider reaches on the safety polar
  above the terrain clearance.
- Out of the cone (no landable left in reach): with the cone on, the
  warning tone, a vibration and "Out of the glide cone, no field in
  reach", besides the chip every pilot gets; nothing in a replay.
  Upstream's monitor warned once a flight (it re-armed only after a
  warning); it now re-arms when a field has been in reach for a minute,
  and warns at most every five minutes.

## D37 — A field's page, from a tap on the map
**Status:** Accepted (2026-11-27)

The pilot: "click on an airfield on the map and get a detail view about
it, its height, maybe the VAC, weather, have a go to button, see the
frequencies".

- A tap on a waypoint of the map (out of the route modes, which have
  their own taps) opens its page; a hold still shows the card of all
  that is there.  A page, not a dialog over the map (ARCHITECTURE §1).
- The page (`xcs_waypoint_get`): Go to at the bottom, under the thumb;
  code, elevation, runway ("02/20 · 1200 m", both ends from the file's
  direction), radio with Set active / standby as the airspace page
  (on both only while a radio that can be tuned is connected, 2026-12-03),
  distance and bearing, reach on the safety polar (D36), the file's
  description and the waypoint details file's text.
- Weather: a field with an ICAO code (four letters; "LF3852" has
  none) gets its METAR and TAF from NOAA as the page opens
  (`xcs_weather_station`), without joining the Weather page's list.
- VAC: French fields (LF..) open SIA's chart in the app (Android's PDF
  renderer, two fingers zoom).  SIA keeps only the cycle in force
  (eAIP_<DD_MMM_YYYY>/Atlas-VAC/PDF_AIPparSSection/VAC/AD/AD-2.<ICAO>.pdf,
  past cycles' folders removed), so the app counts the 28-day AIRAC
  cycles from 26 NOV 2026.  Charts stay in XCSoarData/vac: one opened on
  the ground opens in flight without network; an older edition shows
  when the new one cannot be had, and goes once it is.

## D38 — The best field beside the next point
**Status:** Superseded by D40 (2026-12-02): the pilot did not like the
experiment's cards and asked for the local field and the circuit instead

The pilot: "I'm interested of knowing where is my next point, but if I
need to change local, I'm also interested in my current local, maybe
the top card ... could 2 data on it, or maybe having sliding pages?
Experiment and get my opinion."

- The field is XCSoar's best alternate (its "Alternate 1"), on the
  safety polar: in the glide cone (D36) when set, sorted as the Safety
  page says.  It comes with every snapshot (alternate_*, struct_size
  528): name, distance, bearing, the height left above the arrival
  height (green in reach, orange out of it).
- Three ways, switched on the Display page (Field: Rows,
  Pages, Chip), kept on the phone: a second, smaller row in the NEXT
  card; the card swiping between NEXT and FIELD; a chip beside the
  wind.  A tap on the field opens its page (D37: Go to, VAC, weather).
- Known: the map's label at a field (the route around the terrain) and
  the alternate's margin (XCSoar's straight glide) can differ by some
  tens of metres.
- Once chosen, the others and the menu row go.

## D39 — The flight log's map under the track
**Status:** Proposed (2026-12-01), the pilot to confirm

The pilot (2026-12-01): "on the replay detail view, display the map
under the track".  A recorded flight's page drew its track and contest
route on a flat projection over the relief's faded image only.

- On that page (FlightFacts, from Menu → Flights) the vector map is the
  chart's background: a still picture (`StaticVectorMap`, no gestures,
  the page scrolls over it) of the box the chart fits to the track, with
  the region files and the relief the flight screen's map has set up
  (`MapNetwork`).  The Analysis page and the summary after a landing keep
  the faded relief: only the flight log provides `LocalMapBackdrop`.
- It is a MapLibre texture view: a surface view inside the page's
  rounded, scrolling chart showed only the style's background.
- The map is light in both themes, so the flown path is drawn dark on
  it (and 3 px).
- Known: the chart is a flat projection and the map Web Mercator; over
  a long flight they differ by the map's scale across it.  Outside the
  stored regions it is the style's plain background.

## D40 — The local field and the circuit on top
**Status:** Proposed (2026-12-02), the pilot to confirm

The pilot (2026-12-02): "I don't like the 2 card on top of the UI, first
of all the bottom one need to be the current local, what is the local
airfield we are working from: calculating our margin and being glide rate
of it, glide rate defined in the app. Also need to be changed easily.
The second one must be our circuit if there is one.  If XCSoar backend
doesn't enable this, create it."

- The top card is one card of two rows.  The first is the circuit: the
  route's next point (the NEXT row, as before), shown only when there is a
  route or a Go to.  The second is the local field.
- The local field is XCSoar's home waypoint (`poi.home_waypoint`, kept in
  the profile).  Its row shows the distance, the bearing and the margin:
  the height above the arrival height on the safety polar, so on the
  Safety glide ratio of D36, with terrain counted when XCSoar knows it
  (`CalculateWaypointReach`, as the field's page of D37 does, so the two
  agree).  Green in reach, orange out of it.
- Easy to change: a button at the end of the row opens the landable
  waypoints to pick from ("Set"); a field's page has "Set as local
  field".  A tap on the row itself opens the field's page.  With no local
  field yet the row asks for one (in the air only, and a take-off chooses
  the field it was from: D42).
- A tap on the circuit row opens the Route page (switch, edit, stop; with a
  Go to it says "Route paused" and offers Resume), not the waypoint list
  (the pilot, 2026-12-02: tapping the circuit "doesn't open the circuit
  menu but something else").  Go to stays in the menu.
- The core: `xcs_home_set(id)` (a landable waypoint only), and the snapshot
  fields `home_*` (struct_size 624; `XCS_VALID_HOME`).  The id is read from
  the snapshot each time: waypoint ids are renumbered when the files reload,
  so the app never keeps one.
- It is kept like XCSoar's home: `HomeWaypoint` (a number in the waypoint
  files) and `HomeLocation` in the profile.  A reload of the files looks
  it up by its location again; at start XCSoar trusted the number, so with
  a file added or removed while the app was away the local field became
  another one, and the core now drops a number that points more than 100 m
  from the stored location (TestCoreApi changes the number and restarts).
- The margin follows the Safety glide ratio, a few seconds after a change
  (the safety polar, then the route planner's reach): over 69 km the
  height needed grew by about 3900 m going from 30 to 10 (4586 m by
  distance over ratio).
- The best alternate leaves the cards: D38's Rows, Pages and Chip and the
  Display page's Field row are gone.  `alternate_*` stays in the snapshot
  and the D36 warning when the glider leaves the cone still uses it.
- Not done: the glide ratio needed to the field, or the ratio in use, on
  the row.

## D41 — The terrain from Buteo's server, per country; airspace and waypoints stay on XCSoar's
**Status:** Replaced: the terrain by D44's tiles (the files, `terrain_regions.py` and its workflow
are gone, 2026-12-02), the airspace and waypoints by D47

The pilot (2026-12-02): is it not possible to stop depending on XCSoar for
the terrain, and have "just a map for the altitude"?  The first start
asked for XCSoar's map (a `.xcm` with the terrain, and topography the
vector map of D33 does not use), a download of a hundred megabytes to
several hundred for nothing the pilot sees.

- The terrain files are made by `mobile/tools/terrain_regions.py` from the
  Copernicus DEM (GLO-90, 3 arc seconds, AWS' open data), one file a
  country as Geofabrik groups them, and published in the release "maps"
  beside the vector map's regions, with `terrain.json` (name, title, URL,
  size, SHA-256, day, box, countries, `main`).  One a country, not a
  region: the core opens one terrain file at a time (the profile's
  `MapFile`), and a country's box, with half a degree and out to whole
  degrees, holds the border a task crosses.  Regions of a country more
  than a degree apart (Guyane, Reunion) are files of their own, not
  `main`; where the box would exceed 150 million samples at 3" the step
  is 6" or 9" (France, Germany, Spain, Italy, the United Kingdom: 6");
  where it is over 1500 degree tiles or 150 million samples at 9" (the
  United States, Russia: by the code, only Europe was planned), the
  regions are the files, and none is `main`.  Europe: 60 files, 48 of them
  a country's own.
- The file is what the core reads of XCSoar's own maps: a zip with
  `terrain.jp2` stored (not deflated; the core reads it by offsets), a
  tiled 16 bit JPEG2000 (256 pixel tiles, 6 resolutions, 64 pixel code
  blocks, lossless), and its world file `terrain.j2w` (corner origin).
  Below sea level is 0.  Pillow's own JPEG2000 writer corrupts a 16 bit
  image as soon as it is tiled (Pillow 12.3, OpenJPEG 2.5.4: the tiles
  after the first column read back wrong, with OpenJPEG's decoder and the
  core's JasPer alike, and no error), so `opj_compress` writes it, and
  each file is decoded again and compared with its heights before it is
  kept.  `TestTerrainFile` (core, `test/data/terrain-gradient.xcm`) opens a
  generated degree with the core and checks each corner, so that a
  mirrored, shifted or half-tile file shows; on the Swiss file the core
  finds Zurich at 409 m, Lugano 270 m, Sion 505 m.
- The pre-flight check (D31) reads `terrain.json` like `regions.json`.
  The terrain of the flight is kept as it is when it holds the task and
  its margin.  Otherwise Buteo's smallest file that holds the margin around
  every sample, as the core tests its own (`xcs_data_coverage`), so that
  the file shows no gap once in use: it downloads by itself on Wi-Fi (and
  on the page's button) when the phone has no map file, or the one in use
  is Buteo's own, and the one it replaces is deleted.  A map the pilot
  chose (XCSoar's, imported) stays: it may hold waypoints (`waypoints.xcw`
  in the archive is loaded), so Buteo's file is offered, not swapped.
  A Buteo file in use whose index box holds the flight is never swapped
  for another, whatever the core says (no terrain: it did not load; a
  gap: the file is not what the index says): another would be swapped
  back and forth, a download each time, and the check stays not ok.  One
  gone from the disk comes again, as it was.  A terrain file put in use
  from the flight screen makes the map open again (`regionsVersion`): the
  relief's tiles, asked before there was terrain, were answered 404 and
  would stay empty until a restart.
  Without a route or a position, the phone's country's `main` file.  A
  newer day in the index than the file's: it comes again.  An index that
  cannot be read (not published, no network): the check is what it was,
  XCSoar's repository maps.
- The first start no longer offers a map: its list is the repository's
  airspace and waypoints, and a sentence says the map and the terrain
  download by themselves.  Publish the files before a release that has
  this: until then a new install has no terrain beyond the page's offer of
  the repository's map.
- The licence asks for the notice "Produced using Copernicus WorldDEM-90
  © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018
  provided under COPERNICUS by the European Union and ESA; all rights
  reserved" with adapted data: the menu shows it under the map's credit
  (not translated, so as to be what it asks for).
- What it costs in accuracy: a 90 m surface model (trees and buildings
  included) lowers sharp summits, as the core reads them: the Matterhorn
  4263 m for 4478, the Jungfrau 4082 for 4158, the Bernina 3931 for 4049;
  the Mont Blanc and the plains are within 15 m.  At 6" it is more: the core reads the
  real France file (6", 43 by 29 tiles, 27 MB) 41 m low at the Puy de
  Dôme, 33 at the Ventoux, 49 at the Mont Blanc, 83 at the Pic du Midi,
  119 at the Monte Cinto.  The same 350 points of the Alps read from the
  France and the Swiss files: 4 m apart (median), 69 m (99%), 96 m at
  most, 0 m on average; the last partial column and row of the France
  file right (Lille 27 m, 480 m south of Madrid).  The
  glide computer's reach over a summit is a little optimistic by that
  much; not for obstacle clearance.  GLO-30 would be nine times the
  samples.
- Not done: running the workflow (`terrain-regions`, by hand: Actions, Run
  workflow, the area "europe"; a push of `.github/workflows` is the
  pilot's); Norway is five files by region (Svalbard's box joins the
  mainland's, which is too large), Portugal's box holds the Atlantic with
  the Azores and Madeira; a max rather than a mean when a step is
  coarsened; the other continents.

**Airspace and waypoints (the same review).**  They stay on XCSoar's
repository (OpenAIP's files, `FR-ASP-National-OpenAIP.txt`,
`FR-WPT-Airports-OpenAIP.cupx`), with D31's updates, and the pre-flight page
now says when airspace is older than an AIRAC cycle (28 days from the day of
the data, so without a network): a file older than that is not ok, and the
pilot is told to update it.  The terrain is data that does not change; the
airspace does, and its licence is the thing to read before Buteo relies on
OpenAIP's files for good (not read yet).  The official French source, to
study on the model of the approach charts (`Vac.kt`): the SIA's "Données
aéronautiques XML AIRAC", one page and one archive a cycle under
`sia.aviation-civile.gouv.fr/produits-numeriques-en-libre-disposition/les-bases-de-donnees-sia/`,
free, under the SIA's open licence, the metropolitan AIP and the four
overseas, in the SIA's XML and in AIXM 4.5.  Not checked: the archive's
address (the pages were not opened), the licence's current text (the one
found is from 2020); and nothing in the core reads AIXM, so airspace would
need a converter to OpenAir, run by a workflow like the regions': not
started, and worth it only for France.

## D42 — The take-off chooses the local field; on the ground nothing asks for one
**Status:** Proposed (2026-12-02), the pilot to confirm

The pilot (2026-12-02): "make the choose your local field hidden on the
ground, and use the takeoff point/airfield as local field when on flight, at
least the first one, then the user can change it during the flight if
needed."

- On the ground, with no local field chosen, the top card has no row for
  it (D40's "Choose your local field"); with a route the card is the
  circuit alone, without one there is no card.  A field already chosen stays
  on the card, on the ground too.  In the air with none, the row asks for
  one as before.
- A take-off sets the local field: the core (`xcs_core::CheckTakeoff()`,
  on the snapshot that first shows the glider flying) takes the nearest
  landable waypoint of a waypoint file within 5 km of where the glider took
  off, the range of XCSoar's own take-off goto (`TakeoffAutotask()`), and
  makes it XCSoar's home like `xcs_home_set()` does, profile included.  This
  is at every take-off, not the first of the app's life: the field the pilot
  chose yesterday is not today's, and a choice made in flight (the button on
  the row, a field's "Set as local field") stands until the next take-off.
  No field in range: the local field stays as it was, and the row asks for
  one in the air.
- XCSoar's "(takeoff)" point, added where no field is near, is not a
  field: it has no origin (a file's waypoints have), and its number would
  not outlive the waypoint files.
- A take-off makes no route.  XCSoar's own take-off goto
  (`TaskManager::TakeoffAutotask()`, a goto to the nearest field or to the
  "(takeoff)" point when there is no task) showed on the top card as a
  circuit the pilot never chose (the pilot, 2026-12-02: "no circuit should
  be created on takeoff if not set previously").  The core turns it off
  (`TaskBehaviour::takeoff_goto`, on in XCSoar): a route chosen before the
  take-off is untouched, as before; the "(takeoff)" waypoint is still added.
- A take-off detected in the air (the app killed and started again in
  flight) must not replace the pilot's field with whatever is below: the
  field's elevation must be within 300 m of the altitude of the take-off
  (a barometer with the wrong QNH is 250 m out at 30 hPa); a field without
  an elevation is taken.
- A replay is not the pilot's flight.  Its take-off sets the local field so
  that it can be seen working, but nothing is written to the profile, and
  the local field from before comes back when the replay ends, or none
  when there was none; a field the pilot chooses during the replay is
  kept.  (Found on the OnePlus 6, 2026-12-02: with none before, XCSoar
  took the replay's field back from its home flag, until the next start.
  The core now clears it, `Waypoints::ClearHome()`.)  The headless `xcs_replay_run()`
  (tools) leaves it alone.
- `TestCoreApi` flies the test flight from a generated waypoint file: the
  field at the take-off (Corowa) becomes the local field, over none and
  over another, what was before is back after the replay, and a field at
  another height is not taken.  Not tested: the live take-off (needs a GPS), the profile written.
- Not done: asking the pilot (a toast "Local field: Corowa") when it
  changes; a take-off from a strip that is in no file.

## D43 — An overview of the world in the app, under the regions
**Status:** Accepted (2026-12-02, the pilot: up to 42 MB)

The map is never blank: where the phone has no tile (D31), a coarse map of
the whole world shows.

- `map_regions.py overview` takes zooms 0 to 7 of Protomaps' planet with
  only what the overview draws: water, forest and glacier cover, country
  borders, motorways.  39.6 MB (the regions' layers to zoom 6 were 41.6 MB,
  most of it land use).  No labels: they would take the place of the
  regions' ones, covered or not.
- It is a source of its own, not a region: a file of zoom 7 in
  XCSoarData/maps would cap the whole map at 7, and the pre-flight check
  must not take it for coverage.  MapLibre enlarges its tiles.
- Its layers lie right over the background.  Over them the regions' land
  ("earth") is an opaque fill of the background's colour, and their water
  over that, so nothing of the overview shows where there is a region tile.
- The file is stored uncompressed in the APK and read in place
  (`PmTiles.open(file, channel, base)`): the app is 40 MB larger, not 80.
- Not in git (40 MB at each change): the build's `worldOverview` task
  downloads it from the release "maps" once, into ~/.gradle/caches/buteo,
  and checks its SHA-256.  A new overview gets a new name; upload it before
  pushing the build that names it.
- OnePlus 6, 2026-12-02: a covered area is the same to the pixel as before;
  CPU during a 10x replay there 3 % higher (3221 to 3310 ticks in 40 s,
  two runs each); the Australian replay, blank before, has coast, forest
  and roads.  Not measured: frame rate, memory.  Known: the overview's sea
  lies under the relief and can be a shade off the regions' sea.

## D44 — The terrain as tiles, joined on the phone, one distance for map and terrain
**Status:** Accepted, built (2026-12-02), the world's tiles published (to 60 S, 297 blocks, 8 GB; D41's files deleted). Replaces D41's country files

The pilot (2026-12-02): a tile system for the terrain like the map's, a
setting of the distance to fetch, and a confirmation with the size, "that
way the app is not as much country dependent".  D41's choice by the
smallest box gives Grenoble the Swiss file, 22 km from its edge.

- One world grid of 256 sample tiles at 3 arc seconds, from 180 W, 90 N
  (tiles 0.2133 degrees).  The server encodes them in blocks; the phone
  joins the tiles it wants into one JPEG2000 without encoding: main header
  (SIZ with the new size, COD and QCD as encoded), each tile part with its
  tile number in SOT changed, EOC.  In between, a "no terrain" tile (20
  bytes, all 32768): a tile part must be there for each tile, as the core
  would read one that is missing as 0 or as memory never written.  32768
  becomes `TerrainHeight::Invalid()`.  The file is under RTC's 4096 tiles.
- Proved on the computer (2026-12-02): 12 degrees of the Alps encoded by
  OpenJPEG 2.5.4 as two images; COD and QCD the same in both and in the no
  terrain tile; a circle of 69 tiles of both, in 154, joined.  OpenJPEG
  decodes it byte for byte; the core (`RasterTerrain`, UNIX build) reads all
  4,521,984 heights exactly, and no height in any of the 85 tiles without
  terrain, from the overview before tiles load and from the tiles after.
  38 kB a tile there: about 7.5 MB for 150 km in the Alps.
- Server: `mobile/tools/terrain_tiles.py`, blocks of 64 by 64 tiles, each a
  PMTiles file (zoom 11, the grid's numbers) read by range like the map's
  (`MapPlan`, `TileStore`).  In a block, a tile not in the file is the sea
  (0 m); outside the blocks nothing is known.  Block 13-3 (49.1 to 35.4 N,
  2.5 W to 11.2 E): 80 MB, one minute.  Europe is 24 blocks
  (`.github/workflows/terrain-tiles.yml`).
- Phone: `TerrainTiles.kt`.  The tiles are in `XCSoarData/terrain-tiles`,
  apart from the map's; the file made of them is `maps/terrain-tiles-*.xcm`,
  a new name at each change (the core reads the one in use), the earlier
  one and D41's country files deleted.  `TerrainTilesTest` joins the bytes
  `terrain_tiles.py` joins, and the core reads their heights
  (`TestTerrainFile`).  Joined on the ground only: loading a file of 400 km
  holds the core for 9.5 s on the OnePlus 6 (cached for the next starts).
- On the OnePlus 6: 150 km is 4.9 MB at Montpellier; 400 km, 26 MB more.
- Beside "no terrain": the glide range takes the terrain's end as a file's
  (read in `Intersection.cpp`, not flown); the relief is at sea level, and
  shows a line there.  A glider over "no terrain" within the file's box
  counts as clear, as beyond its edge: `FirstIntersection` took it as
  blocked at once, so that every field looked out of reach.
- Across 180 E: the map, the route, the airspace and the files of both
  sides are there; the terrain is the glider's side's only.  The grid has
  1687.5 columns, so the tiles of the two sides do not join, and the core
  does not read across.  The check says where it ends, and the file is made
  for the other side on the ground there.  The last column is taken: its
  east half, beyond 180 E, is never read.
- Without a position nothing comes (D41 took the country's file).
- "Download around you": one distance for map and terrain (150 km by
  default).  With a route, the route and 50 km.  A confirmation with the
  size: on mobile data under Ask, on Wi-Fi only above 50 MB.
  "Not now" on another distance takes the former one back; on Wi-Fi it is
  not asked again near there until the app starts again.
- The coverage check looks at the tiles of Buteo's file (an entry in it
  lists them); `xcs_data_coverage` tests the box of the pilot's files.
- The map's fetched tiles may take 1 GB (500 MB before).

## D45 — The map's holes filled in flight, if the pilot wants it
**Status:** Accepted, built (2026-12-02); off by default until a battery test on a phone with a SIM

The map is the pre-flight's to guarantee.  With "Fill map holes in flight"
on, the vector map's tiles missing ahead are fetched (`HoleFill`, the rules
in the core module, tested; `FlightData.fillHoles`).

- Once a minute, when the glider has gone 10 km since the last look: 15 km
  around it and the line 40 km ahead on its track (around it alone while
  circling), in one batch.
- 20 MB a flight, the region files' directories included; a batch that
  would go over ends it.  After 2, 5, 15, 15... minutes when one fails.
  Nothing under 20 % battery, in battery saver, while roaming or without a
  validated network.  Five minutes on the ground make a new flight.
- Not the terrain: the core would stop for seconds to load it (D44), so
  glide range and height above ground stay those of the pre-flight.
- The tiles go in `fetched-<date>-flight.pmtiles`, so the large file of
  before the flight is neither written again nor pruned in the air.
- The map is not made again: `MapNetwork` reads the new file beside the
  opened ones, the source loses its bounds, and "no tile" is asked again
  after a minute.
- A replay counts as a flight, but only on an unmetered network.
- "Never" on mobile data (D44) holds in flight too: the switch is off and
  cannot be changed (the pilot, 2026-12-02).  It comes back as it was.

## D46 — No country for the map and the terrain
**Status:** Accepted, built (2026-12-02)

The pilot: "completely get rid of the country selection".

- Without a route or a position nothing of the map comes: the world
  overview shows until the first fix.  The phone's country's regions
  (D33) are no longer read; the published index never named a region's
  country, so they never came from it.
- XCSoar's repository maps, one a country or so, are no longer offered
  for the terrain: Buteo's tiles come, or nothing does.  A map file the
  pilot chose stays theirs, and is asked about as before (D44).

## D47 — The airspace and the waypoints of every country of the flight
**Status:** Accepted, built (2026-12-02)

The pilot: "the entire world airspace available ... downloaded depending
on our position".  OpenAIP's national files, as XCSoar's repository lists
them (130 countries, 62 MB in all), whole, for every country the flight
touches, without a question.  Replaces D41's one country.

- **Which countries:** `assets/airspace-countries.txt`, the degree cells
  each file's zones touch (`tools/airspace_countries.py`, 24 kB), not the
  repository's boxes: the United States' and Russia's go around the world,
  and every flight of the northern hemisphere would fetch both (26 MB).
  The flight's cells must have their files; those of the next cells
  download too.  A country the grid does not know is judged by its box.
  Make the grid again now and then (a country new on OpenAIP).
- **Which are held** is read from the files' names ("FR-ASP-..."), so a
  missing country is told offline too ("Airspace not on the phone"), and a
  place where no country has data is said not to be a clear sky (Ukraine).
- **The pilot's own files** are never removed or replaced.  With one that is
  not named as a national file, nothing is added by itself: it may be any
  country's, and its zones would be there twice.  A country of which the
  pilot has another file of the repository gets no second one.
- **Several files:** `xcs_set_data_file` takes a list ('|', the profile's own
  form), and refuses one the profile could not give back: `GetMultiplePaths`
  reads into 4096 bytes and would load none at all (about 70 files).
- Files are only added.  One far from the flight is neither updated nor
  counted in the airspace's age.  Removing airspace in Data files: it comes
  again at the next check.
- **The day of the data** is OpenAIP's server's (Last-Modified), and a file in
  the area comes again after 7 days: XCSoar's index stood at 2 November on 2
  December while OpenAIP wrote its files daily, so that new data was called
  30 days old and no update was ever found.
- Never loaded in flight.  On mobile data, whatever the map's setting, what
  is missing comes; newer copies wait for Wi-Fi.
- Waypoints: the country's XCSoar file, else OpenAIP's airports; not the
  navaids, model fields or hang gliding sites.
- No step of the first start asks for them (2026-12-05): they come by the
  check.  Without a route or a position, the phone's country's (its mobile
  network, its SIM, its language) when no file of the kind is in use.
- Licence read (2026-12-02): CC BY-NC 4.0, the credit is in the menu.  Buteo
  is free; anything sold would need OpenAIP's agreement.

## D48 — Airfields on the map: grounds, runways and a runway bar
**Status:** Accepted, built (2026-12-03)

The pilot: "the level of detail of the map is not big enough to show the
airfields", and "show on the UI the airfield direction".

- The region files already hold the aerodromes' grounds (`landuse`) and
  runways (`roads`, `kind_detail`): the style draws them, from zoom 8 and 9.
- From zoom 9 a landable's dot is a ring in its colour of reach, with a bar
  along its runway, from the waypoint file's direction (no direction, no
  bar).  It covers the strips OpenStreetMap does not have.  The ring's
  inside fades out between zooms 12 and 13, where the real runway is larger
  than the ring.
- The bar has the ring's colour, the reach, whatever the surface (the pilot,
  2026-12-03, after a try with a colour for grass and one for paved).  The
  surface, from the CUP styles 2 and 5, is on the field's page; the map's own
  runways are in its colour (D49).
- The direction to a field is not changed: the local field's and the next
  point's arrows stay north up.

## D49 — The map's runways in the colour of their surface
**Status:** Accepted, built (2026-12-03)

The pilot, zoomed on St Martin de Londres: grass and paved looked the same;
"real airfield to have different colors instead of being black".  The ring
tells the reach only, nothing else changes it.

- Protomaps' basemap does not have the surface, OpenStreetMap does:
  `mobile/tools/runways.py` takes the world's runways from Overpass (one
  query) and makes vector tiles of them, zooms 9 to 11, with "grass" (all
  bare ground), "paved" or none.  Where a line runs inside an area of the
  same surface, only the area stays.
- The file (9.4 MB, 64,484 runways, a quarter of unknown surface) is
  downloaded by the build and read in place as the overview (D43): upload a
  new one before pushing the build that names it.  It replaces the region files' runways on the map.
- Grass green with a dark edge (the pilot; straw at first), lighter and
  yellower than the green of "in reach", dark grey for paved, and mid grey
  where the surface is not known.  One layer a surface, filtered, no data-driven
  paint.

## D50 — No final glide bar on the map
**Status:** Accepted, built (2026-12-03)

The pilot: the "Final" bar on the map's right edge "is redundant with the
route tile at the top"; "remove this final bar all together".

- The next point's card shows the arrival height there, the same number when
  that point is the finish.  With no route the bar was an empty card.
- Given up: the height at the finish while turnpoints remain.
- The core still counts final glide, for the voice callouts and the events.

## D51 — A hard fork: Buteo maintains its own core
**Status:** Accepted (2026-12-05)

The pilot: "go hard fork", then "do a last merge of upstream".  Buteo no
longer merges XCSoar's master.  The last merge (2026-12-05) took upstream
up to `8f2d6ac0e3` (2026-11-30).  This replaces
D23's "Not a hard fork" and ARCHITECTURE's principle 3, "Stay mergeable
with upstream".

- **Why:** Buteo stands apart from XCSoar (D23), and most of upstream's
  work is out of its scope.  Of the 163 commits on XCSoar's master
  between 2026-11-25 and 2026-12-04, about 130 touch only XCSoar's own
  screens, Kobo and desktop packaging, its manual or its translations.
  Those screens are what Buteo's app replaces.
- **What we take on:** about 263,000 lines of XCSoar's non-UI C++ and its
  third-party libraries.  That means keeping it building with new NDKs and
  compilers, updating the libraries for security fixes (curl, c-ares,
  sqlite), and fixing the bugs our own flights and replays find.  Upstream
  made about 850 commits a year to that code, mostly device drivers and
  the task engine.
- **Fixes are still taken, one at a time.**  Before each release,
  `mobile/tools/upstream-watch.sh` lists upstream's new commits to the
  shared code, leaving out XCSoar's own screens.  We take the safety and
  correctness fixes (wind, glide, airspace, task, parsers, the
  libraries) with `git cherry-pick -x`.  We note what we pass on, with
  why, in `mobile/tools/upstream-skipped.txt`, so it is not looked at
  again.
- **The golden replays are the reference.**  A change to anything that
  computes a flight value needs a `check_golden.py` diff that can be
  explained, and its TAP tests.  No one else reviews this code now.
- **`src/` may change freely,** past the small seams of ARCHITECTURE §1.
  Every such change makes an upstream fix harder to take; weigh that when
  the code is one XCSoar still works on.
- **Not changed:**
  - XCSoar's credit, the GPL-2.0-or-later licence and the SPDX headers.
  - The `upstream` remote, kept for the watch list.
  - Fixes worth offering to XCSoar may still go on `upstream-fixes`.
  - The file formats, servers and repository Buteo shares with XCSoar.
- **Look again when M5 starts.**  Device drivers are where upstream does
  most of its work, by people who own the hardware.  Buteo has no device
  to test them with.  Until then the drivers stay as of the fork, plus
  the fixes picked from upstream.
