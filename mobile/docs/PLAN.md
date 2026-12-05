# Buteo — Plan & Progress

Design: [ARCHITECTURE.md](ARCHITECTURE.md) · Decisions: [DECISIONS.md](DECISIONS.md)

Legend: `[ ]` todo · `[~]` in progress · `[x]` done · `[-]` dropped (say why)

Every milestone ends with a **demo** you can run on your Android phone, and
nothing counts as done without its tests (levels L0–L5 in ARCHITECTURE §6).

---

## Status

| Milestone | Goal | State |
|---|---|---|
| M0 | Foundations: build, branch, CI baseline | ☑ done |
| M1 | Headless core behind the C API, replay tests on the host | ☑ done |
| M2 | Android skeleton: replay an IGC, see live InfoBoxes | ◐ demo works on the emulator |
| M3 | Moving map in the new app | ◐ map, gestures, hold card on the phone |
| M4 | Flyable with internal GPS: task, Go To, MC, airspace warnings, vario audio, IGC logging | ◐ all features in, flown (2026-10-10, 2026-11-21), L5 passes on the phone; IGC log the same as upstream XCSoar's; not yet compared with a certified instrument |
| M5 | External devices: Bluetooth / BLE / USB, drivers, declaration | ☐ on hold: no hardware ([not done](#not-done-no-external-hardware)) |
| M6 | Settings, profiles, data management | ◐ most pages in, every tile opens its page |
| M7 | Cockpit polish and beta release | ☐ |
| M8 | iOS | ☐ |

**Current focus:** M6 / M7 polish after the first upstream merge
(2026-11-18).  Open: the map that stopped drawing once
(M3, not reproduced; next idea: screen off/on cycles during a replay,
which locks the phone, so only with the pilot's OK).
M5 is on hold: no external device to test with.

---

## M0 — Foundations
- [x] Fork `XCSoar/XCSoar` on GitHub; `origin` → fork, `upstream` → XCSoar
- [x] Create a long-lived `mobile` branch (pushed to `origin/mobile`, 2026-09-30);
      decide on a regular upstream-merge routine (merge, not rebase:
      `mobile` is pushed; first merge 2026-11-18, on a `mobile-sync`
      branch tested before `mobile` moves).  Ended 2026-12-05 by the
      hard fork (D51): the last merge is upstream `8f2d6ac0e3`; before
      each release, `mobile/tools/upstream-watch.sh` lists the fixes to
      pick
- [x] macOS prerequisites: `./ide/provisioning/install-darwin-packages.sh BASE MACOS`
      plus `cmake ninja ccache` (the script only installs cmake/ninja for `IOS`,
      but the MACOS target builds SDL2 with them)
- [x] `git submodule update --init --recursive` (lib/glm, android/UsbSerial,
      android/ioio: a plain clone leaves them empty)
- [x] Host build works on macOS. Build command:
      `SDKROOT=/Applications/Xcode.app/Contents/Developer/Platforms/MacOSX.platform/Developer/SDKs/MacOSX.sdk gmake -j$(sysctl -n hw.ncpu) USE_CCACHE=y check`
      `SDKROOT` is needed because Command Line Tools 27 (macOS 27 SDK) is newer
      than Xcode 26.6's linker; the host helper tools otherwise fail to link.
      Updating Xcode to 27 should remove the need.
- [x] Install NDK r26d (26.3.11579264) alongside 27: upstream pins r26
      (the Makefile picks `$ANDROID_SDK/ndk/26.*` automatically)
- [x] `make check` passes on the host (**L0 baseline**): 2026-09-29, upstream
      `87f579c695`, 123 test programs, 11,642 checks, all PASS. The test run takes
      about 33 s; a rebuild + check with a warm ccache takes about 1 min 40 s
- [x] Android native build works (NDK r26d): 2026-09-30, `libxcsoar.so` arm64
      (28 MB stripped, 247 MB with debug info, 53 JNI exports). Needs `brew install vorbis-tools
      automake autoconf libtool` (`oggenc` converts the sounds; SQLite is
      patched and then autoreconf'd) and the same `SDKROOT=…` export as the macOS build:
      without it, third-party configure scripts (zlib) silently fail their checks.
      Also: build-tools 36.0.0 is expected, 36.1.0 works via
      `ANDROID_BUILD_TOOLS_DIR=$HOME/Library/Android/sdk/build-tools/36.1.0`; and
      use a **HotSpot** JDK (Android Studio's JBR). The default IBM Semeru
      (OpenJ9) JDK crashes in `d8` with a GC assertion and writes a 9 GB core dump.
      Command:
      `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
      PATH="$JAVA_HOME/bin:$PATH" SDKROOT=… gmake -j$(sysctl -n hw.ncpu)
      TARGET=ANDROIDAARCH64 USE_CCACHE=y ANDROID_SDK=$HOME/Library/Android/sdk
      ANDROID_BUILD_TOOLS_DIR=$HOME/Library/Android/sdk/build-tools/36.1.0
      ./output/ANDROID/arm64-v8a/dbg/bin/libxcsoar.so`
      Shortcut: `source mobile/tools/env.sh` then `xmake …` (sets all of the above).
- [x] Install upstream XCSoar from Play Store / F-Droid on your phone (reference for parity):
      `org.xcsoar.play` is on the Pixel 7 (seen 2026-10-20)
- [x] CI: `.github/workflows/mobile.yml` runs `make check` (TARGET=UNIX, Debian
      trixie, same setup as upstream) on `mobile`/`mobile-*` pushes and PRs.
      First run green on 2026-09-30 (8 min 21 s with cold caches). Upstream's
      `build-native.yml` only runs on `master`/release branches.

## M1 — Headless core (`core/`, C++)
Build (host): `source mobile/tools/env.sh && xmake VFB=y TARGET_DIR=MACOS_CORE core`
Run: `./output/MACOS_CORE/bin/CoreSmoke DATA_DIR [FLIGHT.igc]`

- [x] `build/core.mk`: every non-UI source of the main program goes into
      `core-candidates.a`; programs linked against it only pull in what their
      entry points reach, so every leftover UI call shows up as an undefined
      symbol (the seam list). 411 → 0 undefined symbols.
- [x] Seams implemented in `core/host` (link-time, D5):
      `Protection.cpp` (Trigger*, CreateCalculationThread, Suspend/Resume),
      `InputEvents::processGlideComputer` / `processNmea`, `Message::AddMessage`,
      `ShowMessageBox` (answers "yes/OK", reports the text as a message),
      `InfoBoxManager::SetDirty/ProcessTimer` (no-op), `AppendOverlayTitle`,
      the `*FileChanged` flags. All forward to a `CoreListener`.
- [x] `CoreStartup()` / `CoreShutdown()`: headless `Startup()`/`Shutdown()`
      (same order; default profile; terrain loaded synchronously)
- [x] Core main thread = XCSoar's own UI event loop in the headless `VFB`
      flavour (poll backend, no window). Needed because `Replay` and device
      `Descriptor`s use `UI::Timer`/`UI::Notify`. Merge/calculation results are
      handed over with `UI::Notify` (coalescing), then `CoreReceive` does the
      backend half of `UIReceiveBlackboard` (blackboard copy + listeners,
      settings from devices, device notification, task events) (D12)
- [x] Upstream refactor: `src/ActionInterface.cpp` split; MainWindow/page
      code moved to `src/ActionInterfaceUI.cpp` (pure move, D11)
- [x] Upstream fixes for the clang + no-OpenGL build: `Audio/Sound.cpp`
      unused parameter, `Terrain/RasterRenderer.cpp` unused constant,
      `ui/event/shared/Event.hpp` missing `<cstddef>`
- [x] `CoreSmoke`: starts the core, replays an IGC (timed, 200×) and prints
      listener counts + final state. Replay of `01lz1hq1.igc`: take-off,
      flight-mode and alternate events arrive; runs in ~100 s
- [x] `make all check` still green after the upstream changes (123 programs,
      11,642 checks, 2026-09-30)
- [ ] Topography, FLARM database and `AllMonitors` equivalents: topography moves
      to the map (M3); monitors become core events (task advance, airspace
      warnings, traffic) for the UI to present
- [x] Android core library: `xmake TARGET=ANDROIDAARCH64 core` →
      `libxcsoar_core.so` (22 MB stripped, linked with `--no-undefined`),
      exports the `xcs_*` API and the 27 JNI entry points of device/sensor
      I/O. The core runs XCSoar's Android event queue itself
      (`CoreEventQueue`, D12); Android globals (`context`, Bluetooth/USB/IOIO
      helpers) are defined by the core and filled by the app's JNI glue (M2)
- [x] Export only `xcs_*` and `Java_*` from `libxcsoar_core.so`
      (`core/api/libxcsoar_core.map`): 2,762 → 37 exported symbols. Add
      `JNI_OnLoad` there in M2
- [x] Runs on a device with the JNI glue of M2 (Pixel 7)
- [x] `core/api/xcsoar_core.h` v1: create/start/stop/destroy, snapshot and
      event callbacks (always on the core main thread), `xcs_get_snapshot`,
      `xcs_set_mac_cready`, `xcs_replay_start/stop` (timed) and
      `xcs_replay_run` (deterministic, every fix). Commands run on the core
      main thread; the caller waits. One core per process (XCSoar globals)
- [x] `xcs_flight_snapshot` v1 (280 bytes, layout locked by `static_assert`):
      time, flight time, position, track, ground/air speed, GPS/baro/nav
      altitude, terrain/AGL, vario/average/netto, wind, MC, next point
      (name/distance/bearing/altitude difference), final glide; validity bits
      and flags (flying, circling, final glide, replay, real GPS)
- [x] Stable public event codes (`xcs_gce`), mapped from the internal GCE
      list with a `static_assert` that fails when upstream adds one
- [x] Upstream: `InitThreadDebug()` on all platforms (thread/Debug);
      optional per-fix callback in `Replay::ProcessAllFixes()`;
      `TriangleContest` use-after-free fix
- [x] **L1** `TestCoreApi` (TAP, 45 checks): arguments, state errors,
      single-instance, deterministic replay (take-off, climb, cruise events;
      MC kept), callbacks only on the core main thread, 4 threads × 50
      concurrent commands, restart after stop
- [x] L1 under ASan + TSan (`SANITIZE=address|thread`; macOS needs
      `CFLAGS=-Wno-deprecated-declarations` for the vendored shapelib).
      ASan found a real upstream bug: `TriangleContest` kept using trace
      points freed by `Trace::Thin()` while resuming its search → fixed
      (restart the search when the master trace changed, like
      `ContestDijkstra`). TSan: 5 known upstream races (debug thread flag,
      event loop wake flag, curl shutdown), suppressed with reasons in
      `core/test/tsan.supp`; none in core code. Golden replays also clean
      under ASan
- [x] Upstream TAP regression test for the `TriangleContest` fix:
      `TestTriangleContest` (2026-10-20), a heap-use-after-free under ASan
      before the fix, clean after.  It needed the solver as
      ContestComputer runs it (predicting, incremental).  On the way: an
      upstream hang in `Trace::EraseDelta()` (ran past the end of its
      list when a trace is smaller than its no-thin window), fixed with
      a TestTraceBounds case.  Both ready to send upstream.  Upstream
      `make check` here: 123 of 124 programs pass (11,610 checks);
      `TestWrapText` aborts on this Fedora host: FreeType finds no font
      file (an environment matter; a build without VFB=y in the same
      output directory had also mixed OpenGL objects in)
- [~] Run L1 + L2 under ASan/TSan in CI.  ASan: job `core-asan`, green
      since 2026-11-18.  TSan: not yet; this host lacks the
      runtime (`sudo dnf install libtsan`, the pilot's call), and Ubuntu
      24.04 runners' ASLR setting breaks it in CI.  By hand on this Fedora host
      (2026-10-15, 373 checks clean, `ASAN_OPTIONS=detect_leaks=0`):
      `make SANITIZE=address TARGET_OUTPUT_DIR=output/UNIX-asan
      output/UNIX-asan/bin/TestCoreApi` with the usual Fedora variables
- [x] **L2** golden replays: `xcs-replay` (C API only, JSON lines) +
      `core/test/check_golden.py` (per-field tolerances, `--update`) on 4 IGC
      files; deterministic (byte-identical across runs)
- [x] `make VFB=y core-check` runs L1 + L2
- [x] CI job `core-api` runs `make TARGET=UNIX VFB=y core-check` on Linux
      x86_64: green (golden files from macOS arm64 hold within tolerance).
      Linux needed: `--start-group` (GNU ld), `-fno-finite-math-only` at the
      API boundary (GCC keeps `-ffinite-math-only`), vario audio init (ALSA).
      Failures are posted as annotations (readable without log access)

## M2 — Android skeleton (`mobile/`)
- [~] Gradle project (Gradle 9.8 wrapper, AGP 9.4.1, Kotlin 2.4.20, Compose
      BOM 2026.09, version catalog): `:core` (pure Kotlin/JVM) builds and its
      tests pass; `:app` needs Android SDK Platform 37 (compileSdk 37 is
      required by the current AndroidX libraries). `:platform` later
- [x] JNI glue (`core/jni/CoreJni.cpp`): `JNI_OnLoad` initialises the Java
      classes the app ships (`Java::*`, `Context`, `Environment`, internal
      sensors); `nativeInit(context, permissionManager)`; create/start/stop/
      destroy, MacCready, replay; snapshot → direct `ByteBuffer` (no copy),
      events → Kotlin, on the core main thread attached to the JVM
- [ ] More Java I/O classes (Bluetooth/BLE/USB/IOIO ports, device
      detection, storage hotplug) with their `Initialise()` calls (M5)
- [x] `NativeXcsoarCore` (Kotlin) + `XcsoarApp` owning the core for the
      process; falls back to `FakeXcsoarCore` without the native library
- [x] Upstream Java I/O reused unchanged: Gradle copies 7 classes from
      `android/src` (InternalGPS, NonGPSSensors, ...) into generated sources
      (D13); `org.xcsoar.AppPermissionManager` implements their
      package-private `PermissionManager` and shows the system dialog
- [x] Gradle task `nativeCore` runs XCSoar's `make` (via `env.sh`) and
      packages `libxcsoar_core.so` (`-Pxcsoar.abis=arm64-v8a,x86_64`)
- [x] Devices open like in XCSoar: the core runs the backend half of
      `ProcessTimer` every 500 ms (D14), including the first device open
- [x] **On the emulator (arm64, Android 16):** core starts, internal GPS
      asks for the location permission, a GPS fix shows up (1,147 m MSL for
      1,200 m ellipsoidal: the geoid correction), the bundled IGC replays
      through the real glide computer (take-off, tow climb, "Next (takeoff)")
- [x] `:core`: `XcsoarCore` interface, `FlightState`, `SnapshotDecoder`,
      `FakeXcsoarCore` (synthetic cruise/thermal flight); the JNI side is
      `NativeXcsoarCore` in `:app`
- [x] **L3** `SnapshotDecoderTest` (8 tests): every field and validity bit,
      buffer position, bad version/size, and the Kotlin constants
      (`XCS_GCE_*`, `XCS_VALID_*`, `XCS_FLAG_*`, API version) parsed from
      `xcsoar_core.h` so the two sides cannot drift
- [x] Snapshot v2 (struct_size 368): speed to fly, current and required
      L/D, time to the next point, task speed, current and last thermal,
      with the conditions of XCSoar's InfoBoxes; the design's cruise and
      circling boxes, ETE on the next waypoint card, "Set MC from thermal"
- [x] Units (Menu → Units): XCSoar's presets and a unit per group,
      saved in the profile and used by the map too (`xcs_units_get` /
      `_set` / `_preset`, `core/host/CoreUnits.cpp`).  The app formats
      with XCSoar's rules in Kotlin (`UnitFormatter`, D9), checked against
      799 outputs of the C++ Formatter (`core/test/FormatGolden.cpp` →
      `format-golden.txt`, compared by `make core-check`).  MacCready
      steps in the lift unit (0.1 m/s, 0.2 kt, 10 fpm).  Checked on a
      Pixel 7 (British preset, MC in knots, kept after a restart)
- [x] Flight screen v0: status line, 10 InfoBoxes, MC −/+, sunlight and
      night themes; screen kept on
- [~] Flight screen v1 after the design canvas "XCSoar — modern cockpit"
      (D16): daylight theme, bundled Barlow fonts, map area with next
      waypoint card, wind and status chips; vario instrument, 6 InfoBoxes
      per mode, MC stepper, final glide tile, Cruise/Circling switch
      (follows the flight mode, a tap overrides until the next change),
      menu (replay demo / stop). Portrait bottom sheet, landscape side
      panel. Missing until the snapshot grows: task leg/ETE, speed to
      fly, L/D, thermal stats, thermal assistant, climb per turn
- [x] Data files screen (Menu → Data files): pick a map (.xcm), airspace
      (OpenAir/.sua) and waypoint file with the system picker; copied into
      the XCSoarData folder of its kind, saved in the profile and loaded at
      once (`xcs_set_data_file`, `xcs_get_data_status` JSON). Tested on a
      Pixel 7 with benalla9.xcm, FRA_FULL.xcm and the French OpenAir file
- [x] Download maps, airspace and waypoints from XCSoar's repository
      (Data files → Download): the app fetches the index and the file
      (https, SHA-256 checked when listed), the core parses the index
      (`xcs_repository_list`, XCSoar's parser) and loads the file
- [x] Replay (Menu → Replay, on the ground): the demo flight, the
      recorded flights or any IGC/NMEA file (system picker, copied to the
      cache), at 1–50×.  A bar over the map while it runs: replayed time
      (UTC), pause, speed, "+10′" and Stop (`xcs_replay_set_time_scale`,
      `xcs_replay_fast_forward`).  Upstream's fast-forward now goes 4 s
      per 50 ms tick (~80×, was 10×).  When a replay stops or ends the
      core resets the glide computer and drops the goto task the
      replayed takeoff created (`TaskManager::ClearGoto()`): before, the
      live flight kept the replay's "(takeoff)" target 16,000 km away,
      its thermals and its task progress.  Checked on a Pixel 7.
      Fixed 2026-10-15: a replay that reached the end of its file froze
      the core (its watch timer destroyed itself from its own callback,
      then locked a freed mutex in a loop): the flight screen stayed on
      the last replayed values.  `EndReplay()` now cancels the timer;
      TestCoreApi replays a flight to its end.  On the host the test
      passes without the fix too, but under ASan it fails with a
      heap-use-after-free in that timer (checked 2026-10-15)
- [x] **L4** Roborazzi screenshot tests of the flight screen against the
      fake core (cruise, circling, night, no data, landscape); reference
      images in `app/src/test/screenshots`, checked in CI
      (`:app:verifyRoborazziDebug`; update with `:app:recordRoborazziDebug`)
- [x] **Demo:** replay an IGC on the phone and watch the InfoBoxes update
      (emulator; your phone next)

## M3 — Moving map
- [x] `core/map`: `MapWindow` + renderers with the OpenGL ES canvas on an
      EGL surface of the app, drawn on the core main thread (D17); looks and
      fonts as in MainWindow; icons are XCSoar's drawables
      (`make core-drawables`, packaged by Gradle) decoded by
      `org.xcsoar.CoreGraphics`; text via the reused `TextUtil.java`
- [x] `xcs_map_attach` / `detach` / `set_aircraft_position` / `zoom`;
      SurfaceView behind the Compose cards, attach on every size change,
      detach before the surface goes away; redrawn after every snapshot
- [x] Zoom buttons (XCSoar's scale list); north up; aircraft in the middle
      of the area the cards leave free
- [x] Gestures: pan and pinch-zoom (`xcs_map_pan`, `xcs_map_scale`), merged
      in the view model while the core draws; panning stops following the
      aircraft, a centre button (`xcs_map_follow`) brings it back
- [x] Orientation from the profile like GlueMapWindow (track, north,
      target, heading, wind up), button cycling north/track/target up
      (`xcs_map_set_orientation`, saved in the profile); look-ahead glider
      position in cruise; separate circling zoom when the profile has it
- [x] New data drawn at most 4 times per second (was one frame per snapshot,
      ~10/s); interactions draw at once
- [x] Fix: start without GPS fix and home waypoint crashed (no position);
      the map now starts on home, else on the middle of the map file
- [x] Daylight map look matching the design: Pastel terrain offered;
      airspace in the design's tones as thin outlines with a light band,
      filled orange (warning) or red (inside) until acknowledged;
      landables green / orange; the task in the app's magenta (D29,
      2026-11-22).  Checked on the Pixel 7 in a replay through CTA
      Limoges and R20H3 Avord
- [x] Map settings screen (Menu → Map): terrain on/off and colours
      (XCSoar's ramps; Pastel is closest to the design), topography,
      trail length (`xcs_map_set_option`, XCSoar's profile keys)
- [x] Hold the map (arms after 500 ms, commits on lift-off) →
      `xcs_map_items_at` (XCSoar's map item builder, JSON) → floating card,
      not modal: terrain, airspace with class and limits, waypoints with
      elevation and frequency, task points, thermals, traffic
- [x] Overlays in Compose: vario bar and final-glide bar on the map's edges,
      wind and status chips (D19)
- [ ] Map stopped drawing once (2026-10-15, Pixel 7, not reproduced):
      zoom did nothing, the map stayed on the middle of the map file
      while the tiles followed the GPS and a replay; going to the home
      screen and back (a new surface) cured it.  The app had started
      indoors without a fix.  Not reproduced in 8 cold starts (fix or
      none, Fly tapped 0.5–5 s after start), a replay or a fix coming in.
      A zoom that draws nothing means the core holds no EGL surface:
      `xcsoar.log` now says "Map attached WxH", "Map detached" and the
      first "Map frame not shown: EGL error" of a surface
- [~] Measure: frame time, CPU, battery over a 1-hour replay.  First look
      (debug build, Pixel 7, on the ground): core thread incl. map ~4 % of
      a core, Android main thread ~30 % (debug Compose, ~14 ms per frame).
      The flight screen now recomposes at most 5×/s.  Next: a release
      (R8) build for real numbers; simpleperf needs a rooted or
      perf-enabled device
- [x] **Demo:** replay with a live moving map + InfoBoxes (Pixel 7,
      2026-11-18: the demo flight's trail, glider, thermal circle, wind
      and circling tiles)

## M4 — Flyable with the internal GPS
- [x] Location permission + foreground service: `FlightService`
      (foregroundServiceType "location", partial wake lock, low-importance
      notification back to the flight screen) starts whenever the app comes
      to the front with the location permission, or right after it is
      granted; removing the app from the recent apps stops it.  The core
      stays in `XcsoarApp`.  Checked on a Pixel 7 (Android 16): GPS fixes
      keep reaching the app with the screen off and another app in front
- [x] Internal GPS + barometer → core: upstream's `InternalGPS.java` and
      `NonGPSSensors.java` (pressure through XCSoar's Kalman filter: vario,
      static pressure).  Menu → Flight setup → QNH (850–1300 hPa, 1 hPa /
      0.01 inHg steps, like XCSoar's dialog) and the barometric altitude;
      snapshot `qnh` / `static_pressure` (struct_size 416),
      `xcs_set_qnh`.  The baro altitude is only valid once QNH is known,
      so until then XCSoar uses the GPS altitude.  Checked on a Pixel 7
      (ICP20100 sensor): live vario indoors, XCSoar's automatic QNH set
      1026 hPa about 25 s after start, flight screen on the baro altitude.
      Not in the screen yet: XCSoar's forecast temperature
- [x] MC / ballast / bugs: MC −/+ on the flight screen; Menu → Flight
      setup for water ballast (5 l steps, Empty / Full, up to the plane's
      maximum), bugs (5 % steps, 0–50 % like XCSoar) and the wing loading.
      Snapshot fields `ballast`, `max_ballast`, `bugs`, `wing_loading`
      (struct_size 400), `xcs_set_ballast` / `xcs_set_bugs` (XCSoar's
      ActionInterface, so devices get them too).  Ballast dump timer and
      crew mass: later, with the plane settings (M6).
      Auto MacCready (2026-10-15): Flight setup's MacCready section, also
      opened by a MacCready tile (upstream's MacCready panels): the
      value, "Auto MacCready" and its mode (final glide, climbs, both:
      AutoMc, AutoMcMode); the flight screen's control says "MC auto";
      a step by hand turns it off, as in XCSoar.  Snapshot flag
      `XCS_FLAG_AUTO_MC`, `xcs_mac_cready_set_option` / `_get_option`.
      Checked on a Pixel 7: on the ground, and in a replay of the
      2026-10-10 flight (climbs: 0.5 → 0.9).  A step by hand saves the
      profile at once, else Android ending the app brought Auto back
- [x] Go To: from the map's hold card and from a waypoint list (Menu → Go
      to waypoint, or tap the next waypoint card): nearest first, landable /
      airports / all, name search, distance, bearing and arrival height
      (`xcs_waypoints_search`: XCSoar's WaypointFilter, WaypointListBuilder
      and CalculateWaypointReach; `xcs_goto_waypoint`)
- [x] Task (Menu → Task), like XCSoar's task manager: the pilot edits a
      copy that replaces the active task on "Done" (validated; saved as
      Default.tsk).  Points from the waypoint list, order, remove; zone
      type and size per point; task type (racing, AAT, MAT, FAI…) and AAT
      minimum time; load from XCSoarData (.tsk, SeeYou .cup tasks) and
      save as .tsk; Next / Previous / Restart on the active task.  C API
      `xcs_task_get` / `xcs_task_edit` / `xcs_task_list_files` /
      `xcs_task_load` / `xcs_task_save` (`core/host/CoreTask.cpp`).
      Checked on a Pixel 7.  Since 2026-11-22, as upstream's dialogs:
      each zone's shape settings (sector radials, symmetric and keyhole
      angles, inner radius; fixed zones such as FAI sectors stay
      fixed), the rules on their own page (start gate open and close
      times, start max speed and height, finish min height with AGL /
      MSL, FAI start and finish rules, arming, start exit, nearest
      point, PEV wait and window), other starts under the start point,
      and the active area task's targets in the C API (range, radial,
      lock, a place in the area; `xcs_task_set_target_location`).
      TestCoreApi (25 checks); checked on the Pixel 7 in French: an
      annular sector's radial and inner radius, a 13:35 start gate,
      1500 m MSL, another start.  On the map (D30, 2026-11-23): Task →
      Edit → "On the map" shows the edited task on the flight screen's
      map (framed, north up) with a panel instead of the tiles; a tap
      adds the waypoint under the finger, a point's chip sizes or
      removes its zone, "Done" makes it the active task.  An active
      area task's "Targets" frame each area: a tap inside puts the
      target there, steppers for upstream's distance and radial, the
      optimiser switch, the task time against the minimum and the
      speeds.  `xcs_map_set_mode`, `xcs_map_location_at`
- [~] Airspace warnings: banner above the cards (red inside, orange
      ahead or crossing the task, time and distance to it), "Ack" until it
      changes and "Day" (`xcs_get_airspace_warnings`,
      `xcs_airspace_acknowledge`, XCSoar's warning manager); polled every
      second and on airspace events.  Tested live (inside CTR Montpellier).
      A tone (alarm stream) and vibration once per new warning and again
      when it gets worse (ahead → inside).  Menu → Airspace alerts (also in
      Settings): warnings on/off (XCSoar's AirspaceWarn; the "Airspace alerts
      off" reminder on the map went on 2026-11-21: the pilot's own
      choice, not news), sound, vibration, and a banner that hides
      after 10 s with a countdown bar and comes back when it gets worse
      (`xcs_airspace_set_option` / `_get_option`)
- [x] Vario / speed-to-fly audio: XCSoar's synthesiser through its own
      OpenSL ES player (D18), switched by a speaker button over the map
      (`xcs_sound_set_option` / `xcs_sound_get_option`, saved in the
      profile, off by default like XCSoar); the volume keys set the media
      volume.  Checked on a Pixel 7 during a replay.  Volume, mode
      (auto / vario / STF) and dead band settings: later (M6)
- [x] IGC logging on by default; flight list with share/export.  The
      core starts XCSoar's IGC logger on takeoff and stops it on landing
      like default.xci's "AutoLogger" events (profile setting, on by
      default; never for replays): `CoreProcessGlideComputerEvent()`.
      Menu → Flights lists `XCSoarData/logs/*.igc`, newest first, and
      shares one through a FileProvider.  List and share checked on a
      Pixel 7.  Auto start/stop seen on a real flight (2026-10-10, LS 4:
      10:25–12:44 UTC, 2,837 fixes, plane and glider ID in the header)
- [x] Analysis pages (Menu → Analysis): barograph, climb history, task
      speed and contest, from XCSoar's FlightStatistics and contest
      results (`xcs_get_analysis`, `core/host/CoreAnalysis.cpp`), charts
      drawn in Compose; the numbers of upstream's captions (working band,
      ceiling and climb trends, Vave / Vest, distance / score / time /
      speed per contest result).  Refreshed every 5 s while shown.
      Checked on a Pixel 7 during a replay.  Also the thermal band, vario
      histogram, wind (heights with a wind measurement only), polar,
      MacCready, temperature trace and task pages: the core computes
      upstream's series and captions (CoreAnalysis.cpp, following each
      renderer), the app draws them (XYChart); checked on a Pixel 7
      during a replay (wind, polar, MacCready, thermal band, vario).
      Upstream fix: WindStore::GetWind() was [[gnu::pure]] with an out
      parameter.  The airspace cross-section (2026-10-20):
      50 km along the track, the airspaces in their map colours, terrain
      and the glide line, from CrossSectionRenderer's data in the core;
      screenshot and parser tests, not yet seen in flight.  The task
      page's observation zones (2026-11-19).  The task and contest
      maps (also the flight summary's and a flight's page) on the map's
      terrain, faded, as upstream's (2026-11-23,
      `xcs_map_terrain_image`: the core draws it offscreen for the
      chart's box)
- [x] **L5** instrumented tests (`app/src/androidTest`, 2026-10-20): the
      demo flight replays through the app and the flight screen shows it
      flying, with a vario and a wind estimate; each panel tile asks for
      its own page.  Build type `l5`: the release core (optimised, as it
      flies) in an app of its own (`org.xcsoar.mobile.l5`, "XCSoar L5
      test", shows over the lock screen), so installing and uninstalling
      it never touches the pilot's app and data.  On the phone:
      `ANDROID_SERIAL=… ./gradlew :app:connectedL5AndroidTest
      -Pxcsoar.abis=arm64-v8a` (2 tests, ~40 s, pass).  CI: jobs `l5-build`
      (x86_64 core) and `l5` (API 36 emulator) on every push to `mobile`,
      not nightly: GitHub schedules only run from the default branch
      (master).  Green in CI since 2026-11-18: the emulator's default
      320x640 dp screen had no room for the vario bar ("no climb or sink
      on the vario within 120 s"), so the job runs a Pixel 6 profile, the
      phone's size.  The job keeps logcat and a screenshot.  The tile
      test fails on the code before 616d42bde6 (panel seams folded by
      --icf=all, which the host tests cannot see); a third test sends a
      plane's details through JNI and back
- [~] **Demo / field test:** a real flight with the app open on the
      phone (2026-10-10): no bug seen by the pilot, IGC recorded, "last
      flown" plane kept.  Upstream XCSoar (Play, 7.45.3) logged that
      flight too, but Buteo's copy went with `org.xcsoar.mobile`'s data.
      Compared with upstream XCSoar (7.46.1) on the 2026-11-21 flight,
      both apps logging on the same phone (LS 4, 13:52–15:21 UTC):
      3,178 fixes each, 3,080 at the same second with the same
      position and GNSS altitude, pressure altitude within 1 m (6
      fixes); the other 98 are cruise fixes (every 5 s) one second
      apart.  Both G records verify (`VerifyGRecord`).  `AnalyseFlight`
      on each: take-off 13:57:16 / :17, release 14:00:26 / :22, landing
      15:21:16 both, OLC classic 33.53 / 33.59 km (the shifted fixes).
      Headers differ only in the glider type (WeGlide's "LS-4" against
      "LS4") and the version.  Not yet compared with a certified
      instrument, nor the values shown in flight (vario, wind, final
      glide)

## M5 — External devices
- [ ] Port abstraction: `xcs_port_ops` (platform supplies a byte stream)
- [ ] Reuse `android/src` port classes: Bluetooth classic, BLE (Nordic UART, HM-10),
      USB serial, TCP/UDP
- [ ] Device list and setup screen: pick a driver, baud rate, connect/reconnect
- [ ] FLARM: traffic on the map, radar screen, collision alarm banner + sound
- [ ] Task declaration to loggers (LX, FLARM, Volkslogger, …)
- [ ] Test with real hardware you own (list it here): …

### Not done: no external hardware

On hold (2026-10-03): the pilot owns no external device, so nothing in M5
gets built or tested until one is available.  Upstream XCSoar code that
the core already links but that has never run in this app:

- Ports: Bluetooth classic, BLE (Nordic UART, HM-10, BLE sensors), USB
  serial, IOIO, TCP/UDP, and their Java classes (`BluetoothHelper`,
  `UsbSerialHelper`, …) with their `Initialise()` calls
- Device configuration: the profile's `DeviceA`..`DeviceF`, driver and
  baud rate; a device list and setup screen; reconnect
- Drivers sending settings out: `xcs_set_mac_cready`, `xcs_set_ballast`,
  `xcs_set_bugs` and `xcs_set_qnh` call `PutMacCready` / `PutBallast` /
  `PutBugs` / `PutQNH` on the devices, and XCSoar's automatic QNH calls
  `PutQNH` / `PutElevation`, but no device has ever received them
- Settings coming in from devices (QNH, MC, ballast, bugs from a vario
  via `ApplyExternalSettings`): untested
- FLARM: traffic on the map, radar screen, collision alarm banner and
  sound (needs snapshot or event API for traffic)
- Task declaration to loggers (LX, FLARM, Volkslogger, …) and IGC
  download from loggers
- Airspeed, TE vario and netto from an external vario: the snapshot has
  the fields, never seen with real data

## M6 — Settings & data
- [x] Tiles: the flight screen's six tiles (cruise and circling layouts)
      are XCSoar's InfoBoxes, computed by upstream's InfoBox contents in
      the core (`core/host/CoreInfoBoxes.cpp`, their dialogs and drawing
      are seams in `InfoBoxSeams.cpp`): title, value, unit, comment and
      colour, translated.  A long press opens a searchable list of the
      types, by upstream's topics (2026-11-18); the choice is saved in
      the profile ("MobileTilesCruise" / "MobileTilesCircling").
      `xcs_tiles_*`.  Checked on a Pixel 7.  Graphical InfoBoxes: the
      core sends what they draw, the app draws it (sparklines, barogram,
      wind and next waypoint arrows, 2026-10-20; task progress, climb
      percentage pie, thermal band, the thermal assistant, 2026-11-19).
      Not yet: the horizon (attitude data the phone does not have),
      more or fewer tiles.  A tap does what upstream's InfoBox
      does (`xcs_tiles_click`: HandleClick() runs, the dialog seams record
      what it asked for, else its panels): analysis pages open Analysis
      on that page, alternates and waypoint lists open Go to, the
      altitude and MacCready panels Flight setup, the wind panel Wind,
      the status ones Status on their page, team code, radio, ATC and
      nearest airspace their own pages (below); the speed simulator
      panel is for XCSoar's simulator mode, which the app has not.  The Battery InfoBox shows the phone's charge
      and "AC ON"/"AC Off": upstream's BatteryReceiver (copied, D13)
      feeds src/Android/Battery.cpp, now linked into the core; checked
      on a Pixel 7 (plugged in, and unplugged at 57 % with `dumpsys
      battery`).  Upstream's BatteryTimer runs in the core's 500 ms timer:
      "Battery low" in the status line below 10 % when unplugged, again
      every 5 minutes (checked at 8 % with `dumpsys battery`)
- [x] Aircraft & crew: when the app opens (not when it restarts in the
      air), the pilot picks the plane, the last one flown first, and for
      a two-seater the co-pilot (solo, a recent one or a new one); also
      Menu → Aircraft & crew.  Planes are XCSoar's .xcp files (profiles/
      planes): registration, competition ID, type, built-in polar,
      WeGlide type and a new "DoubleSeater" key, set from WeGlide's
      `double_seater` when the type is picked.  The co-pilot goes to the
      IGC header (HFCM2CREW2); the profile keeps the recent ones
      ("MobileCoPilots") and the plane of the last take-off
      ("MobileLastFlownPlane").  C API `xcs_planes_*`, `xcs_plane_*`,
      `xcs_crew_*` (`core/host/CorePlanes.cpp`).  Checked on a Pixel 7.
      The editor's "Masses and limits" (empty and reference mass, water
      ballast, dump time, speed limit, wing area, handicap; the polar
      fills them in, `xcs_plane_set_details`) and the crew mass on the
      Flight setup page (`xcs_set_crew_mass`, also the default for the
      next start).  Checked on a Pixel 7 in the l5 app (2026-10-20): LS-4
      fills in 235 / 361 kg, 121 l, 120 s, 10.5 m², 104 %; empty mass
      +10 kg saved in the .xcp; crew mass 90 → 105 kg kept after a
      restart
- [~] WeGlide: Menu → Pilot & WeGlide (pilot name, pilot ID, date of
      birth, XCSoar's own profile keys); aircraft types downloaded from
      WeGlide; Flights → "Upload to WeGlide" with upstream's UploadFlight,
      the aircraft found from the IGC file's registration.  `xcs_weglide_*`
      (`core/host/CoreWeGlide.cpp`), network calls on a worker thread.
      Aircraft list and type lookup checked on a Pixel 7; **no real upload
      yet** (needs the pilot's own account and flight)
- [x] Airspace settings (Menu → Airspace, also in Settings): warn-ahead and
      acknowledgement times, and per class "Map" and "Warn" switches, the
      classes of the loaded files first with their counts (by class, or
      type when a file has none, as the warnings filter them):
      `xcs_airspace_classes`, `xcs_airspace_set_class`, options 5 and 6
- [x] Safety heights (Settings → Safety heights): arrival height, terrain
      clearance, safety MacCready, speed-to-fly risk factor, alternates
      order, turn back marker (`xcs_safety_set_option` / `_get_option`,
      XCSoar's SafetyFactorsConfigPanel keys)
- [x] Wind (Menu → Wind, a tap on the wind chip over the map or on a
      wind tile), like upstream's wind settings dialog: the wind in use
      and its source (circling, ZigZag, external, set by hand, none), the
      wind set by hand (5° and one unit steps, in use at once until a
      newer estimate replaces it: upstream's WindMonitor now runs in the
      core), Clear, and the circling / ZigZag / external estimates and
      trail drift switches (AutoWind, ExternalWind, TrailDrift).
      `xcs_wind_get`, `xcs_wind_set_manual`, `xcs_wind_clear_manual`,
      `xcs_wind_set_option` / `_get_option`.  Checked on a Pixel 7 on
      the ground and in a replay of the 2026-10-10 flight (circling
      estimate 271° 12 km/h, then a manual wind over it; in another
      replay a manual 000° 10 km/h gave way to a circling 343° 37 km/h
      and Clear went off)
- [x] Vario sound (Settings → Vario sound): on/off, volume, Vario or Auto
      (speed to fly in cruise, needs airspeed), dead band and its edges
      (`xcs_sound_option` 3–6).  Tone frequencies stay XCSoar's defaults
- [-] Settings screens backed by `xcs_settings_*` JSON sections: units, polar /
      plane, safety heights, airspace filters, audio, map, InfoBox pages.
      Dropped (2026-10-20): each became its own page with a small typed
      API instead (Units, Aircraft & crew, Safety heights, Airspace, Vario
      sound, Map, tiles), all of them done
- [x] Tile pages (2026-10-20), like upstream's dialogs, in
      `core/host/CoreTilePages.cpp`: Team code (own code, mate code, range
      and bearings, "Set code", "Set WP" saved as TeamcodeRefWaypoint;
      no "Flarm Lock" button: no FLARM yet), Radio (active / standby,
      ±5 kHz and ±1 MHz, typed in MHz; sent to radios once there are
      devices, M5), ATC radial (reference waypoint, Relocate / Clear,
      magnetic declination; not saved, as upstream), Airspace (the
      nearest airspace's class, limits, distance, radio and squawk;
      "Set active / standby" frequency, "Ack Day" / "Enable").
      `xcs_team_code_*`, `xcs_radio_*`, `xcs_atc_*`,
      `xcs_airspace_details*`; TestCoreApi (38 checks), screenshot tests.
      Checked on a Pixel 7: team code from LFMT (own code, mate 10 km
      at 129°), radio steps and typed frequencies (118.020 refused),
      ATC radial 321° 3.7 NM from LFMT, nearest airspace R108C Istres
      (frequency to standby, Ack Day and Enable).  Found on the way: panel
      tiles all opened Flight setup in release builds (616d42bde6), and
      the waypoint list re-sorted under the finger (6d90a3b5ef)
- [x] Status (Menu → Status, or a status tile on its page): XCSoar's
      status dialog, flight / system / task / rules / times, formatted
      and translated by the core after each panel's Refresh()
      (`core/host/CoreStatus.cpp`, `xcs_get_status_pages`), refreshed
      every second; "Share position" on the flight page sends the
      coordinates and an OpenStreetMap link (upstream opens a geo:
      link).  Left out: the network row (no NativeView in the core) and
      the task page's what-if MacCready.  Checked on a Pixel 7 (French).
      Upstream fix: the rules page's untranslated "No"
- [x] Profiles (Menu → Profiles): XCSoar's .prf files, the one in use
      first; Use (on the ground: the core saves the profile in use and
      the app restarts with the other one, kept in the app's
      preferences), Delete, New (empty or from the current settings),
      Import a .prf file (system picker → XCSoarData/profiles).  Profile
      passwords as upstream (asked before use or delete, case ignored).
      `xcs_profiles_list`, `xcs_profile_check_password`,
      `xcs_profile_create`, `xcs_profile_delete`
      (`core/host/CoreProfiles.cpp`).  Checked on a Pixel 7: a copy, a
      switch and back (the units stay per profile), an imported protected
      profile deleted with its password.  Not yet: setting or changing a
      password (upstream's Password button); the password field lets
      password managers offer to save it
- [x] Live tracking (Settings → Live tracking): XCSoar Cloud (position
      out, nearby traffic incl. OGN and thermals in), SkyLines (key,
      interval, friends, nearby pilots, roaming) and LiveTrack24 (server,
      account, interval), XCSoar's profile keys.  The core now creates
      the network components (tracking, thermal info map, NOTAMs) with
      its own NetComponents (D20); the map gets the SkyLines traffic and
      thermals.  `xcs_tracking_get` / `_set` (`core/host/CoreTracking.cpp`).
      Screen round trip checked on a Pixel 7; **no position sent yet**
      (needs a GPS fix and an account)
- [x] Weather (Menu → Weather): METAR and TAF of up to 20 stations from
      NOAA, a summary line (wind, QNH, temperatures) and XCSoar's decoded
      report; the map shows the stations.  `xcs_weather_*`
      (`core/host/CoreWeather.cpp`).  Checked on a Pixel 7 (LFMT)
- [x] RASP forecast on the map (Menu → Weather, Data files): a
      "-rasp.dat" from XCSoar's repository (thermalmap.info, 17 regions),
      a field and a time (or now), "Today's" downloads the file again.
      `XCS_DATA_RASP`, `xcs_rasp_get` / `_set` (`core/host/CoreRasp.cpp`),
      drawn by upstream's RaspRenderer.  Checked on a Pixel 7 with the
      France file (33 fields).  thermalmap.info's fields have labels
      and help in upstream's RaspStore (thermals first).  A new file
      each day: downloaded in the background once the file is older
      than today, on an unmetered network and not in flight
      (`WeatherUpdates`); the field shown is kept
- [x] METAR and TAF refresh every 30 minutes while the app runs
      (`WeatherUpdates`).  Checked on a Pixel 7
- [x] NOTAMs (Settings → NOTAMs): NOTAMConfigPanel's settings (radius,
      refresh, filters, hidden Q-codes) and the list, nearest first, with
      limits and validity; they become airspace (map and warnings); the
      cache loads at start.  `xcs_notam_*` (`core/host/CoreNotam.cpp`).
      Checked on a Pixel 7: settings, download and airspace rebuild
- [x] File manager: download waypoints, airspace, maps from the XCSoar repository
      (Data files → Download, M2)
- [x] Translations (D28): `values/strings.xml` in English, translated
      at build time from XCSoar's `po/` (the same English) and Buteo's
      own `mobile/po/` by `mobile/tools/po2strings.py`; a translation
      with other placeholders is left out.  `TranslationsTest` formats
      every text in all 33 languages and keeps French complete; French
      screenshots of the flight screen, menu, replay bar and an airspace
      warning (short phone too).  Done (2026-11-22): the flight screen,
      its cards, chips and edge bars, the menu, the replay bar, the map's
      hold card, the airspace banner (116 texts; German gets 35 from
      XCSoar).  Checked on the Pixel 7 in French; L5 finds its buttons
      by the app's texts, in the phone's language.  The first start
      (Welcome, its three steps) done too, French screenshots included
      (Android collapses a double space after a full stop in
      strings.xml: the English screenshots moved by that).  Every page
      of the menu is done (2026-11-22): data files and downloads,
      waypoints, aircraft and crew, pilot, the settings pages, tiles'
      pages, flight setup, task, summary, flights, profiles, weather,
      analysis; with the messages the logic makes (a `UiText` in the
      state, resolved when shown; the downloader's errors a
      `MessageException`).  French in XCSoar's words where it has them
      ("circuit" for a task).  Left in English: the spoken callouts (the
      voice is English on purpose) and what the core or the network says
      (an error's cause, airspace class names).  Android's per-app
      language list offers English and French (2026-11-22), and the
      core's texts follow a change without a restart

### Not done: weather and tracking

- RASP: no colour legend on the map (upstream draws none either; its
  dialog shows the field)
- SkySight, pc_met, EDL and xctherm overlays (accounts, or OpenGL tile
  stores the core leaves out, D20)
- NOTAMs: a real download with NOTAMs in it not seen yet (the replay's
  area had none); no NOTAM detail on the map's hold card
- Online traffic from the cloud and SkyLines reaches the map through
  the FLARM traffic: not yet seen with real data
- The labels of thermalmap.info's RASP fields are new msgids: in the
  translations after the next `make update-po` (po/xcsoar.pot is older
  than them; regenerating it here rewrapped every .po file)

### Not done: aircraft, crew and WeGlide

- WeGlide sign-in: done 2026-12-05 (see the log).  The pilot signed
  in on the test app the same day (the code, its confirmation on
  weglide.org); an upload and a token refresh are not tried yet.  It uses XCSoar's client ID (`xcsoar`)
  and User-Agent, which WeGlide registered for XCSoar: the pilot
  decides before the release whether to ask WeGlide for Buteo's own.
  Next with the sign-in: the co-pilot, the declared task at startup
  and WeGlide's Copilot tiles (all in the core since the last merge,
  D51)

- Co-pilot on WeGlide: the upload form has no co-pilot; WeGlide's
  `PATCH /v1/flightdetail/{id}` (`co_user_id`, `co_user_name`) needs
  the sign-in above.  The co-pilot is only in the IGC header
- Automatic upload after landing (upstream's "WeGlideAutomaticUpload" is
  for flights downloaded from loggers)
- "Last flown" is recorded at take-off: seen on a real take-off
  (2026-10-10)
- Plane editor: the polar's three points are editable in the pilot's
  units and a WinPilot .plr file can be imported (upstream's
  PlanePolarDialog "Import"), 2026-10-20; `xcs_plane_save` takes a
  custom shape, `xcs_polar_parse`.  Tested in TestCoreApi and the
  screenshots; the import's file picker not yet tried on the phone (it
  locked); masses, ballast, dump time, speed limit, wing area and
  handicap are editable (2026-10-03)
- Plane editor (2026-10-03): the pilot picks one model from WeGlide's
  types and XCSoar's built-in polars together; it sets the type, the
  polar (matched by name: 134 of the 201 polars have a WeGlide type),
  the WeGlide type and the seats.  A model without a polar asks for one
- WeGlide tasks: done (2026-10-20), Task → Load…: Mine / Declared /
  Today / Scores as upstream's WeGlideTasksPanel; a tap downloads the
  task into the editor (its own turn points), Done makes it active.
  Checked on the Pixel 7 (l5 app): a declared 1004 km triangle loaded
  with its 4 points; "Mine" asks for the pilot ID

## M7 — Polish & beta
- [~] Performance (2026-10-03, Pixel 7, CPU of one core, idle on the
      ground with the flight screen): debug APK 31 %; release build
      (`assembleRelease`: Kotlin not debuggable, core DEBUG=n, profileable,
      signed with the debug key until there is a release key) 23.5 %;
      after the changes below 16-21 % (varies with the GPS); replay in
      flight 27.6 %.  Done: the map redraws on a new GPS fix, a turn or a
      mode change (else every 5 s) instead of on every sensor merge;
      snapshots at most 10 per second (were up to ~30, sensors at 5 Hz
      each); tiles once per second; the screen once per second, the vario
      panel alone at 5 Hz in its own layer.  Ideas left: upstream's
      NonGPSSensors delivers sensor events on the main thread (~1 % CPU);
      the Mali driver allocates memory for every map frame (XCSoar draws
      from client arrays); R8 for the release build (needs JNI keep rules);
      the archive `core-candidates.a` gets `core.mk` as a member (harmless
      warning, from its dependency on build/core.mk).
      A low-end phone (2026-11-19, Redmi 5, Snapdragon 450, release build,
      replay at 1x in flight, one minute): as installed by adb (JIT) the
      app takes 22.7 % of one core and a frame 44 ms (median; 73 ms 95th
      percentile), the UI thread being slow in every frame; compiled with
      its profile (`cmd package compile -m speed-profile`, as Android does
      when idle or after a store install) 13.2 % and 24 ms (44 ms), the
      render thread then the slow part (libhwui 42 %, the Adreno driver
      31 %; the GPU itself 10 ms).  The APK's baseline profile only has
      the libraries' rules: an app profile (a Macrobenchmark module
      flying the demo replay) would compile the flight screen from the
      first start; the cards' shadows and overdraw are the next suspects
      on such GPUs.  Without the shadows (flat cards, 2026-11-19; same
      replay, 20 minutes in, compiled with its profile, dark theme): a
      frame 26-27 ms instead of 28-29 (median), 34-36 instead of 38-40
      (95th percentile), CPU the same 13 %: a small gain, the shadows
      were not the main cost
- [~] Design rework: brief written (2026-10-03, claude.ai doc "XCSoar
      Mobile — Product and Design Brief",
      https://claude.ai/code/artifact/76556a35-f3d5-43f3-acfb-8ee40fc07ff5):
      users and conditions, rules, every screen, alerts, planned features,
      10 known problems, deliverables, open questions (answered: gliders
      only, backup instrument, portrait first, no quick-action bar, a
      modern look).  First design canvas "XCSoar Mobile — Design rework"
      (https://claude.ai/artifact/5t6DJiHxmxJykMMzDUNvCA): flight screen
      cruise / circling / inside airspace / landscape, menu, Go to,
      settings; vario and final glide as bars on the map edges, sink in
      neutral ink.  Decision D19 replaces D16.  Built: flight screen
      (edge bars, map buttons in a row, tiles + MC + menu button), menu
      sheet (in flight / tiles Auto-Cruise-Circling / ground), Settings
      page with "Soon" rows, Go to with a button per row; Roborazzi
      screenshots re-recorded.  Not yet: the task editor, aircraft and
      crew screens, first run, night theme review, FLARM alarm
- [~] Cockpit UX pass: touch targets ≥ 56 dp, sunlight contrast audit,
      one-handed quick actions, landscape + portrait, tablet layouts.
      Touch targets done (2026-10-20): the theme sets Compose's minimum
      touch target to 56 dp (smaller controls get a 56 dp touch area
      where there is room, unchanged look); Analysis page tabs 56 dp;
      `TouchTargetsTest` checks 19 screens.  Tiles take a tap or a hold
      as XCSoar's InfoBoxes (doc/architecture.rst "Touch interaction"):
      both commit on lift-off, sliding off cancels, a one-way fill from
      150 to 500 ms and a haptic tick when the hold is armed
      (`TileGestureTest`; on the Pixel 7: the picker opens only on
      lift-off, the fill shows while held, sliding off cancels).  Sunlight contrast
      (`ContrastTest`, WCAG): text 15.8:1 or more in sunlight (10.8:1 at
      night), every other text colour 4.5:1 or more on the surfaces it
      is drawn on (lowest: caution on a tile, 4.72:1); caution and
      green on the bare map ground are 4.33 / 4.45:1, so they stay off
      it (chips are cards).  Landscape: the side panel's instruments sit
      at its bottom, MacCready and the menu under the hand as in
      portrait; tablet screenshots (10", both ways).  Left: one-handed
      quick actions; tablets could show more tiles.  Short screens
      (2026-11-19, a Redmi 5, 360x720 dp): in a replay the vario and final
      glide bars went (less than 120 dp above the map buttons); they now
      shrink instead, the vario last (its number stays down to 72 dp),
      with a screenshot test of that phone.  The status bar's icons, light
      in dark mode, were invisible on the white map: a strip in the
      theme's colour now sits behind them
- [x] Screen always on.  Orientation lock and a brightness shortcut: not
      wanted, the phone does both (pilot, 2026-10-07)
- [ ] Crash reporting (opt-in, privacy-friendly) + native crash symbolication
- [~] Distribution: GitHub releases signed with Buteo's key (D24,
      `.github/workflows/mobile-release.yml`, v1.0.0 2026-11-20,
      v1.1.0 2026-11-22, v1.2.0 2026-11-23);
      Obtainium links in the README; Google Play: internal test, the
      workflow uploads drafts (D26, `mobile/docs/PLAY.md`); F-Droid: open
- [x] User docs: migration guide from XCSoar (`mobile/docs/MIGRATING.md`,
      2026-10-20): data, where things are, what is not there yet

## Ideas: features and a more modern UX (2026-11-19)

Proposals, not decisions; they keep D19 / D21 (gliders only, a backup
instrument, portrait first, no quick-action bar, orange only for
caution).  From a fresh install tested on a Redmi 5 and the Pixel 7.

**What I would do next**, in this order:

1. **A first start that sets everything up in a minute.**  A fresh
   install now shows a white map, "NO GPS" and "NO POLAR", picks units
   from the phone's locale (miles and knots on an English phone in
   France) and asks for the aircraft at every start until one exists.
   One short flow instead: the plane (the picker exists), the pilot,
   units chosen once, and the data for where the phone is (the XCSoar
   repository's map, airspace and waypoints for that region, offered by
   location), then "Not now" really means not now.  **Done**
   (2026-11-19): three steps on a fresh install (no profile, plane or
   data yet): units from the phone's country (XCSoar's presets, each
   with its units), the pilot's name and the glider (the plane
   editor), then the region (the phone's network, SIM or language
   country if its files cover the last known position, else the
   closest fit of the repository's new bounding boxes) with its
   closest map, OpenAIP airspace and XCSoar's airfields, downloaded
   and loaded in one go.  "Set up later" ends it for good; the crew
   page opens at start only when there is a plane to choose.
2. **Flatter, lighter surfaces.**  The dozen floating cards and chips
   each cast a drop shadow; on a low-end phone the render thread is the
   slow part of every frame (PLAN, Performance).  Tonal surfaces
   (Material 3 surface tones, a 1 dp outline) look more current, cost
   less, and keep the map readable.  **Done** (2026-11-19): cards, map
   buttons, edge bars and the sheet are flat with an outline; frames
   2-4 ms faster on the Redmi 5 (Performance).
3. **Spoken callouts** (Android text-to-speech, each one switchable):
   airspace ahead and inside, final glide reached, task point reached,
   the average when leaving a climb ("climb 2.1, gained 450").  Eyes
   stay outside, which a backup instrument should allow.  **Done**
   (2026-11-19): Menu → Voice callouts, each one switchable, all on by
   default; airspace ahead or inside (each new or worse warning, with
   its time or distance), upstream's above / below final glide
   (ConditionMonitorFinalGlide, with its filter), task start, turn
   points with the next one, finish, and leaving a climb (one callout
   per thermal: XCSoar's circling flag flips in and out of a climb).
   Navigation guidance audio (other apps duck), English voice, the
   engine started with the flight screen (its first words took 10 s).
   Heard on the Redmi 5 in the demo replay.
4. **A circling view.**  When circling: zoom in, centre the glider and
   draw the thermal assistant around it (upstream's
   ThermalAssistantRenderer data: lift by direction), the last missing
   graphical InfoBox; back to cruise when the circling ends.  **Done**
   (2026-11-19): the core already zoomed in while circling (upstream's
   circling zoom, now a switch in Map settings) and kept the glider in
   the middle; the thermal assistant is drawn on the glider in the
   map's directions, turning with the map at the vario's rate
   (`xcs_thermal_assistant_get`: upstream's LiftDatabase, turn
   direction), also a switch (upstream's TAPosition), and is a tile
   (heading up, as upstream's gauge).  Seen on the Redmi 5 in the demo
   replay.
5. **A flight summary after landing.**  Time, distance, contest score,
   best climb and a small map, with Share and Upload to WeGlide (both
   exist under Flights): the end of a flight instead of a menu hunt.
   **Done** (2026-11-19): after a landing (flights of 2 minutes or
   more), and at the end of a replay, a page over the flight screen:
   landing and take-off times (XCSoar's local time), flight time, the
   contest result with the most points, its path over the flight's,
   the best climb, average climb and highest point, from the analysis
   (now with the flight's times); Share and Upload once the logger has
   signed the IGC file (its G record), Done back to the map.  It goes
   by itself if the glider takes off again.  A replay's end resets
   the glide computer, so the core sends that flight's analysis with
   XCS_EVENT_REPLAY_FINISHED.  Seen on the Redmi 5 at the end of the
   demo replay (5:14, 319 km, 417 points).

**In flight**

- A full-screen flight mode: the status bar hides after a few seconds
  (a swipe shows it), 24 dp more for the map on short phones.
  **Done** (2026-11-21, the pilot after a flight: "you can see the
  header bar of the phone"): the flight screen hides both bars, as
  XCSoar does; a swipe from an edge shows them for a few seconds, and
  pages keep them.  The app gets that swipe too: the status bar's band
  takes it, so it no longer pans the map away from the glider.  On the
  Pixel 7 the cards stay under the camera (its cutout is as high as
  the status bar), and the sheet gains the 24 dp of the gesture bar.
  The phone's clock and battery go with the bar: Time local and
  Battery percent are tiles.
- Theme from the light: the light sensor (or the sun's elevation at the
  position, which XCSoar computes) chooses White or Dark, with the
  manual choice still there.
- Swipe between pages, as XCSoar's pages: map, circling view, task
  overview.
- Chips on one line: "On ground" wraps onto a second line on a
  360 dp phone; it could join the wind chip, and "NO GPS" could open
  Status on its GPS page as "NO POLAR" opens Aircraft & crew.
- An ongoing notification (Android 16 "live update") with altitude,
  vario and the next point while another app is in front.
- Distinct haptics: airspace strong, entering a climb light, final
  glide reached a double tap.

**On the ground**

- The task editor on the map: tap waypoints to add them, drag a zone's
  size (the design rework's missing piece).  **Done** (2026-11-23,
  D30), the zone's size with a stepper rather than a drag.
- A briefing page for the day: METAR / TAF, RASP strength along the
  task, NOTAMs for it, sunset; data age (airspace, NOTAMs) with an
  update button before take-off.
- Upstream's checklists as a pre-flight page.
- A home screen widget: ready to fly (GPS, battery, data age, plane).

**Safety and sharing**

- After a landing away from home: a one-tap message with the position
  (a geo link) to chosen contacts, and the live tracking link to share
  before the flight.

**Look and motion**

- Short, purposeful transitions (a tile opening its page grows from
  the tile); none on flight values; the system's reduced-motion setting
  respected.
- Foldables and tablets: more tiles, and the analysis beside the map.

**Engineering for the experience**

- An app baseline profile (Macrobenchmark flying the demo replay): the
  flight screen compiled from the first start, which nearly halved CPU
  and frame time on the Redmi when compiled by hand.
- Translations of the app's own text (needs a decision: XCSoar's
  catalogues only cover XCSoar's wording).

## Ideas after the UX and circling pass (2026-11-26)

Proposals, not decisions; from replays on the Redmi 5 (test app).  The
list of 2026-11-19 above still holds for what it leaves open (theme
from the light, swipe pages, a live notification, haptics, a briefing
page, checklists, a widget, a message after landing away).

**Thermals**

- The trail drift switch (Wind page, XCSoar's TrailDrift) does nothing
  on the vector map: `CoreFeatures::Trail` draws the trail where it was
  flown.  XCSoar shifts each point downwind by the wind times its age
  while circling (TrailRenderer, near zoom only), so that the circles of
  one thermal stack over its core instead of smearing downwind.  Every
  point moves with the air, so while drifting the whole trail (not only
  its last two minutes) must come with every fix.  **Done**
  (2026-11-27, D35): the whole trail comes with every fix while it
  drifts.
- The thermal's core on the map: XCSoar's ThermalLocator estimate (the
  centre of the lift while circling), a marker the glider can circle
  round; and past climbs as small markers with their average along the
  flight, to find a thermal again on the way back.  Both are in the
  core (`calculated.thermal_locator`, the climbs of the analysis).
  **Done** (2026-11-27, D35), and more: circling, the map centres on
  the core as XCSoar's does, the assistant on it.

**Flight screen**

- Airspace alarms on the ground: XCSoar warns while the glider stands
  on a field inside a CTR ("Inside airspace CTR Montpellier" at the
  start).  Arming the banner and its sounds only from the take-off is a
  safety choice for the pilot.
- Found: after a replay stops, its last warning ("Inside TMA Lyon 4")
  stays on the flight screen while the glider is on the ground
  elsewhere, until the phone's next fix (the warning computer only runs
  with a fix).  **Fixed** (2026-11-27): the replay's warnings, and
  what was acknowledged "for the day" in it, end with it.
- Alerts in a replay: a replay warned like a flight (banner, tone,
  vibration, voice, the airspace red on the map), on the ground too.
  **Done** (2026-11-27): a replay warns of no airspace; those of the
  real position come back when it stops.  Its voice callouts (climbs,
  final glide, task points) went on: **done** (2026-11-27), a replay
  says nothing and plays no alert tone or vibration; the vario sound
  stays the menu's switch.
- Room on short phones: an airspace warning, the replay bar or the
  target card and the chips leave a short band of map (Redmi 5, 720 dp)
  and the vario bar shrinks to its number.  The target card could go
  to one line while a warning shows, the wind chip join it.
- The Route button could show the route flown ("Montelimar - Sagy -
  Grenoble"), as Flight setup shows its values; the core would need to
  tell a route from a Go to in the snapshot.

**Pages**

- Flights lists each file by its modification time: a flight copied in
  shows the day of the copy (a 2010 flight as "Nov 26, 2026").  The
  IGC's date and take-off time, its duration and distance (the core's
  flight file reader has them) would say which flight it is.  **Done**
  for the date (2026-11-27): listed and sorted by the first fix.

**Engineering**

- The baseline profile is a wildcard over the app's classes: a
  Macrobenchmark flying the demo replay would give a real one, with a
  startup profile to lay the dex out.
- A battery benchmark: a whole replay at 1x with the screen on,
  measured by the phone's charge counter, kept as a regression check
  for each release (the map, the trail and the assistant are the cost:
  about 70 % of a Redmi 5 core while circling track up).

## M8 — iOS
- [ ] Move `:core` + ViewModels to Kotlin Multiplatform; UI to Compose Multiplatform
- [ ] Build `libxcsoar_core` for iOS (the Makefile already supports iOS targets)
- [ ] CoreLocation / CoreBluetooth port implementations

---

## Log

- 2026-12-05 — Data files take several airspace and waypoint files:
  each is listed with its own Remove, and "Add files" picks one or
  more at once (beside those in use; a file of the same name takes the
  place of the old copy).  The map and the RASP forecast stay one file,
  replaced.

- 2026-12-05 — The pilot: why does the first start ask for the airspace
  and waypoints, when the pre-flight check downloads them?  The first
  start is two steps now (units, pilot and glider); its data step is
  gone.  What it still did, the check does: on mobile data under "Ask"
  (and "Never", the map's setting) the airspace and waypoints that are
  missing download by themselves, updates still wait for Wi-Fi; without
  a route or a position, the phone's country's come (D47).  Checked:
  the core's tests, the app's tests and screenshots.

- 2026-12-05 — WeGlide sign-in.  Menu → Pilot & WeGlide → "Sign in to
  WeGlide" shows a code to enter on weglide.org; once confirmed,
  uploads, the pilot's own tasks (private ones too) and task
  downloads use the token, which the core refreshes before it expires
  (upstream's `Account.cpp` and `DeviceFlow`).  The sign-in replaces
  the pilot ID and date of birth, which are forgotten; signed out,
  they still work as before.  A profile copied from another does not
  take its sign-in.  Core: `xcs_weglide_signin_start/_poll/_cancel`,
  `xcs_weglide_signout`, "signed_in" in `xcs_weglide_get`.  Checked:
  core-check, the app's tests and screenshots, and the pilot's own
  sign-in on the test app (OnePlus 6).

- 2026-12-05 — The pilot: delete the packaging, the process files and the
  frontends Buteo does not use.  Gone: Kobo, OpenVario, the macOS and
  iOS app bundles (the Apple targets and `src/Apple` stay, for M8),
  Windows, the Linux desktop packaging, XCSoar's cloud server and its
  tests, the XCSoar manual, fastlane, Debian/RPM packaging, 12 of
  XCSoar's CI workflows and its bots' configs.  XCSoar's Linux program
  stays: the core and the upstream tests are built from its source
  lists.  Checked: core-check, upstream's check (164 programs),
  XCSoar's Linux program, the APK and the app's tests.  Next: WeGlide
  sign-in.

- 2026-12-05 — The pilot: "go hard fork", then "do a last merge of
  upstream".  Buteo stops merging XCSoar (D51) after a last merge, up
  to upstream `8f2d6ac0e3` (2026-11-30): the CirclingWind, airspace
  below sea level, DecimalParser and replay seek fixes, c-ares and
  libusb.  What it changed for Buteo:
  - LiveTrack24 now uses its API v2, on livetrack24.com only: the
    server choice (DHV's livexc) is gone from Tracking.
  - WeGlide: upstream replaced the pilot ID and date of birth by a
    device sign-in; Buteo keeps them (the upload still takes them).
    The sign-in would allow the co-pilot and the declared task
    (M6, "Not done").
  - The golden replays did not change.
  Checked: core-check (614), upstream's check (167 programs, 14,852
  checks; TestWrapText aborts here as before), the app's tests and
  screenshots, L5 on the OnePlus 6 (3 of 3).
  Next: `mobile/tools/upstream-watch.sh` before each release.

- 2026-12-02 — The map before a flight is the flight's tiles (D31 amended), with
  "Map on mobile data" Ask/Always/Never; tried on the OnePlus 6 against the
  server: Wi-Fi, each choice on a metered network, Wi-Fi lost midway and resumed.
  A world overview would add 5.7 MB (zooms 0-4), 14 MB (0-5) or 42 MB (0-6).
  Next: the overview, then filling holes in flight after a battery test.

- 2026-12-02 — The pilot: "add on the replay tile a speed (x1,2,5,10...)
  button, next to the sliding bar."  The speed button the slider's bar
  dropped on 2026-11-27 ("10x always") is back, on the slider's own row:
  a tap goes 1×, 2×, 5×, 10×, 20×, 50× and round to 1×
  (`xcs_replay_set_time_scale`, nothing new in the core); a paused replay
  stays paused and goes on at the new speed.  The row grows to a 48 dp
  target, so the bar is a little taller.  Checked by the unit tests
  (steps, touch targets, French) and the replay screenshots at 360 and
  390 dp.  Redmi 5 (test app, the 5:14 flight): the replayed clock ran
  at 10.5×, 18.7×, 45×, 1.04×, 2.07× and 5.2× real time on 10×, 20×,
  50×, 1×, 2× and 5× (the button goes round in that order); paused, a
  tap changes the label and the replay stays paused, then goes on at
  the new speed (69 s in 6.7 s at 10×).

- 2026-12-02 (evening) — The pilot: "create a new release with this
  code".  Buteo 1.5.0: the circuit and the local field on top (D40), the
  map under a recorded flight (D39), the two quick settings and the
  Display page, the smoother map (mobile/docs/releases/v1.5.0.md).  Both
  phones ran the build before the tag: the Pixel 7 and the Redmi 5.

- 2026-12-02 — The pilot: "I don't like the 2 card on top of the UI ...
  the bottom one need to be the current local ... calculating our margin
  and being glide rate of it ... also need to be changed easily.  The
  second one must be our circuit if there is one.  If XCSoar backend
  doesn't enable this, create it."  The top card is now the circuit's
  next point (only with a route or a Go to) over the local field, XCSoar's
  home, with its distance, bearing and margin on the safety glide ratio
  (D40); the core gains `xcs_home_set` and `home_*` in the snapshot
  (struct_size 624).  A button on the row, and "Set as local field" on a
  field's page, change it.  D38's three ways and the Display page's Field
  row are gone.  Redmi 5 replay near Montélimar: LOCAL Orgon 86.4 km
  -1613 m, the same as its page; a Go to puts NEXT above it; a field
  picked without a fix shows its name at once.

- 2026-11-27 (night) — The pilot: "push and create a new minor
  release".  Buteo 1.4.0: the safety glide cone and the glide range,
  the field's page with its VAC and weather, VACs in the pre-flight
  check, the best field on top (three ways to try), the lift around
  the thermal, the replay's slider (mobile/docs/releases/v1.4.0.md).

- 2026-11-27 (late night) — The pilot: VACs in the pre-flight check,
  "yes"; and "know easily what airfield I'm on glide distance off ...
  my next point ... my current local ... 2 data on [the top card], or
  sliding pages? Experiment and get my opinion".  The check has a
  "Approach charts (VAC)" line: the French airports within its margin
  of the route, this cycle's chart on the phone or not; the missing
  ones come with the automatic downloads on Wi-Fi (an "SIA has none"
  marker stops asking).  The top card: three ways to try (D38).  Redmi
  5 replay near Lyon: FIELD LF3852 Frontonas 2.44 km +925 m under NEXT
  LFLQ 123 km, a tap on it opens its page; Pages swipes to it.

- 2026-11-27 (night) — The pilot: "click on an airfield on the map and
  to get a detail view about it, it's height, maybe the VAC, weather,
  have a go to button, see the frequencies".  A tap on a field opens
  its page (D37).  Redmi 5: Lyon St Exupéry from the map, its runway
  17/35 · 4000 m and 120.450 MHz, the live METAR and TAF, its VAC (two
  pages, 550 kB, kept in XCSoarData/vac), Go to sets it as the target.
  Not done: VACs downloaded ahead for the route's fields (pre-flight
  check), and charts of other countries.

- 2026-11-27 (evening) — The pilot: "I would like to select at which
  gliding ratio we are working with, usually between 10 and 30", then
  "I only set a max gliding rate, like 20, and I must always stay in
  this glide cone to be safe".  The safety glide cone (D36): a ratio on
  the Safety page for reach, fields in reach, alternates and the
  glide range on the map, with the wind, arriving at the arrival
  height; an alert when no field is left in it.  Redmi 5, replay near
  Lyon: the glide range shrinks from ratio off to 20, arrival margins
  give 18 to 23 by the wind's side; at 10 with 900 m to arrive, every
  field turns orange and "No landable in reach" shows once a field had
  been back in reach.  The tone and the voice are not heard in a
  replay (on purpose): not checked in the air.

- 2026-11-27 (afternoon) — The pilot: "the menus of the app are super
  laggy to open", then "the sub menus".  A page stood still for 250 to
  750 ms before it slid in, and again going back: the bars that come
  with it resized the map under it, and MapLibre's frame cap (4 a
  second on the ground) sleeps before it reports a frame, which the
  window waits for.  The flight screen keeps its insets under a page
  (Pixel 7: no frame over 50 ms after the first, in a replay too).
  Also seen: an Obtainium install runs uncompiled until the phone's
  maintenance compiles it (idle and charging), the UI twice as slow.
  Then: "Remove all the alerts when in replay mode, the audio alert
  and such": a replay says no callout and plays no alert (Redmi 5, 83
  minutes of the test flight at 50x: nothing said; the sample callout
  speaks).  Then: "there is still a bug with the thermal assistant, the
  zoom level have no impact on the drawn circles nor the thermal
  shape"; drawn in metres on the glider's circle, the pilot: "nonono,
  still bad ... I need to blue part to be static on the background",
  then a colour scale of the past lift, extrapolated, to find the
  centre (D35 amended): the core gives the climb's samples, the app
  fits the field (local linear regression) and draws it under the
  trail.  Redmi 5, replay at 1x: a blue cloud where the climb was,
  still on the map; 38-39 % of a core, as before the climb.  "use the
  warmer color": yellow to red.  Then: "on the replay, remove the 10x
  and 10" and add a slider that will span the whole flight and progress
  as the flight progress, like a youtube video bar.  Also can you cut
  the before takeoff and after landing part of the recording ?": the
  replay bar has pause, the time, a slider from the take-off to the
  landing (and a minute's roll) and Stop; the replay starts at the
  take-off and ends there with its summary, the file's own analysis.
  A jump computes every fix up to there (xcs_replay_seek, XCSoar's
  Replay::ProcessFixesUntil); the contest solver only at the last one:
  Redmi 5, three hours of flight in 4 s (45 s solving it at each fix).

- 2026-11-27 — The pilot: "commit, push, merge, and create a new
  release".  Upstream merged (41 commits; its team code now takes
  three to five characters, the app too).  Buteo 1.3.0: the vector
  map and its regions, the pre-flight check, routes, the circling view
  on the thermal, trail drift, the menu, flights by their date, no
  alerts in a replay (mobile/docs/releases/v1.3.0.md).

- 2026-11-27 (morning) — The pilot: "can you remove the alerts in
  replay mode?".  A replay warns of no airspace: the core runs it with
  the warnings off, and clears those of the real position as it starts
  (the replay's jump back in time resets XCSoar's warning computer,
  which then kept them on the screen for the whole replay).  Checked
  on the p7 emulator (no phone plugged in) with a restricted area
  around Benalla: the banner before the replay, none on the ground or
  in the air during it, back after Stop.  core-check (554) passes; its
  new check fails without the change.

- 2026-11-27 — The pilot, on the thermal assistant: "is it normal it is
  centered on the screen?  It feels like it should be static on the map
  and updated depending on the climbing rate", then "do the trail
  drift, mark the thermal core and show the previous one, fix the bug,
  sort the flights by igc own date".  Circling, the map centres on
  XCSoar's thermal locator's estimate as XCSoar's map does (D35): the
  map and the thermal stay, the glider circles; the assistant sits on
  the core with a sky blue dot; the earlier climbs' sources at the
  glider's altitude, labelled with their climb; the trail drifts with
  the wind when the option is on.  A replay's warnings and "Day"
  acknowledgements end with it (a "Day" in a replay silenced that
  airspace in the day's flight), its trail too.  Flights by the IGC's
  date.  Checked on the Redmi 5 (1x replay, north and track up).
  core-check (552), the app's tests and screenshots pass.

- 2026-11-26 (evening) — The pilot: "do an overall of the UX, make it
  more clear, especially the menu. Then look for optimisations
  performance wise. Then look at the thermal marking when spiraling,
  it's not really fluid. And finally propose me ideas".  Circling (1x
  replay of a 4 m/s thermal on the Redmi 5): the trail's end now comes
  with every fix (XCS_FEATURES_TRAIL_RECENT) instead of every 3 s, and
  the thermal assistant is a layer of the map, turned in its frames
  (it jumped 18 degrees with each fix track up).  The menu (D34): the
  in-flight buttons at the bottom under the thumb, icons, Flight
  setup's values, the vario sound by Map up; "No target" says what a
  tap does; "Set MC" no longer covers the vario bar.  Performance: an
  app baseline profile (main thread 26 % to 16 % of a core while
  circling, compiled); measured and dropped: a Compose overlay turning
  with the map (hwui 48 %), a north mark at 5 Hz, one trail layer per
  climb class (more draw calls).  Circling track up: 71 % of a core
  (67 % before the changes, without the profile).  Ideas above.
  core-check, the app's tests and screenshots pass.

- 2026-11-25 (late) — The pilot: "remove all together the xcsoar map,
  can you remove the information icon on the map?  Can you make the
  route menu even simpler, I need to be able to switch easily between
  circuits, quit a current circuit".  One map, MapLibre's (D33): no
  choice, no XCSoar map view; the relief switch and the trail's length
  drive it; the credit in the menu, no "i".  The Route page (D32): the
  route flown with Stop, the saved routes (a tap flies one), every route
  applied saved by name.  Checked on the Redmi 5: a new route built and
  applied by Back, the other flown from the list, stopped, flown again.
  core-check (547), the app's tests and screenshots pass.

- 2026-11-25 (night) — The pilot: "still bugs with the map … the
  performances are quite poor, I need more fps … rethink the way
  'task' work".  On `map-lab`, measured on the Redmi 5 (1x replay in
  flight, compiled): the vector map drew 5 frames a second for 56 % of
  a core; now about 10 (one per two pixels it moves, the screen's rate
  for gestures and zooms) for 48 %.  MapLibre's OpenGL build (Vulkan
  compiled pipelines in flight), the glider a location indicator and
  the camera MapLibre's own animation (the location component laid all
  labels out in every frame), paint without per-feature values
  (MapLibre copies them in every frame), the landables' reach in a
  small source.  The flight screen: a cheaper fit for the edge bars'
  numbers, the tiles' height kept, tiles drawn with the state (UI
  thread 31 % to 14 %).  Map bugs: the map not following at a replay's
  start, the whole world before a fix (now the last place), dead zoom
  buttons before a fix, streaks across the world (the relief beyond
  the terrain), the credit under the cards, blinking landable labels,
  an empty wind square, tile titles cut to "." ("MC").  The task is
  the route (D32).  core-check and the app's tests pass.

- 2026-11-23 — Buteo 1.2.0.  Checked on the Pixel 7 before it: an
  area task's targets (a tap in the area, the steppers, the next area,
  Done), terrain behind the task map and a flight's page, and the task
  back after a restart.  The 2026-11-22 "Done did not commit" was not
  the app: Default.tsk was written at that tap, with the finish; the
  uiautomator dump after it took about 12 s and showed the page from
  before.  The same sequence (built on the map, areas enlarged from
  the list, Done) commits and shows the task within 0.4 s.

- 2026-11-22 (night) — Translations (D28): every page of the menu in
  the phone's language, French complete (about 450 more texts).

- 2026-11-22 (evening) — Translations (D28): the Welcome pages in the
  phone's language, French complete.

- 2026-11-22 — Translations (D28): the flight screen and the menu in
  the phone's language, French complete, others from XCSoar's
  catalogues where the English matches.

- 2026-11-22 — The 2026-11-21 flight's IGC log compared with upstream
  XCSoar's, recorded on the same phone: the same fixes, both G records
  valid, the same take-off and landing (M4 field test).

- 2026-11-20 (evening) — Releases (D24): a tag v<x.y.z> builds the APK
  and the Play bundle signed with Buteo's own key (generated here,
  `~/.android/buteo-release.jks`) and publishes a GitHub release with
  notes from `mobile/docs/releases/`.  A signed 1.0.0 built and checked
  here (CN=Buteo, versionCode 10000).

- 2026-11-20 — The fork's page is Buteo's (D23): the repository is
  `CorentinGrard/buteo`, `mobile` its default branch, issues on, its
  description Buteo's; `.github/README.md` (what it does, not made by
  XCSoar, written largely with Claude Code, how to build) and Buteo's
  issue templates.  Then the launcher icon (D23): the pilot chose
  "Cloudbase" of three drafts, a buzzard under a cumulus on blue; an
  adaptive icon with a themed layer and the store's 512 px icon.  The
  release build passes; not yet seen on a phone (none attached).

- 2026-11-19 (night) — The app is Buteo (D23): published from the
  pilot's own account, "XCSoar Mobile" and `org.xcsoar.mobile` would
  pass for the XCSoar project's app.  Application ID
  `app.corentin.buteo`; the app's text says Buteo where it
  meant the app; the code's packages, XCSoarData and the IGC logger
  identity stay XCSoar's.  No aviation app of that name found.  The
  screenshots, the release build and L5 (3/3 on the Redmi 5) pass;
  installed there as a new app.  Left: the HTTP user agent (still
  `XCSoar/<version>`, needs a setting at run time) and a launcher icon.

- 2026-11-19 (evening) — The five ideas the pilot chose (Ideas,
  below): flat cards without drop shadows (frames 2-4 ms faster on the
  Redmi 5), a first start that sets up units, pilot and glider and
  downloads the map, airspace and airfields for where the phone is
  (the repository's bounding boxes, now parsed upstream-style in
  `Repository: Parse the bounding box of each file`), spoken callouts,
  the thermal assistant on the glider while circling (and as a tile),
  and a flight summary after landing or at a replay's end.  Each
  checked on the Redmi 5; core-check, the app tests and L5 (3/3 on the
  Redmi) pass.  Then, as the pilot asked: MacCready is a tile (tap for
  its stepper over the map) and Menu a button beside the zoom (D22):
  the row under the tiles goes, about 75 dp more map on the Redmi.  CI
  fix: the app's two makes ran at once and packed a half-written PNG.

- 2026-11-18 (night) — CI green again after the merge, and the core's
  startup follows upstream's: no polar without a plane (GlidePolar has
  no stand-in glider any more; the flight screen says "NO POLAR", the
  analysis leaves the polar out), MacCready at start from the new
  Startup Task MC (Safety heights page) instead of Safety MC, a
  restart in flight takes the flight up again from upstream's session
  file (bugs, ballast, crew, QNH, temperature, ATC, Go To; upstream's
  restore moved to Session/Restore.cpp, shared), the FLARM range file.
  CI fixes: TestCoreApi starts from an empty data directory (it had
  passed here on an old profile's plane), golden replays fly upstream's
  FlyablePolar glider as a plane (with Safety MC 0.5 they give the old
  files exactly; the new files follow the default of 3.2), the gesture
  icons' build race (two makes, one temporary file), and the L5
  emulator has a phone's screen (pixel_6).  Also from upstream: the
  plane's maximum take-off mass (plane editor; Flight setup shows the
  wing loading in red above it), the tile picker by upstream's topics,
  "Flight state" on the Times status page.  A replay no longer counts
  as a flight for the session restore (its QNH would have come back
  for the next real flight).  Branch `upstream-fixes` (local, not
  pushed; on upstream/master, `make check` passes but TestWrapText):
  the TriangleContest use-after-free and its test, the Trace thinning
  hang, the gesture icons' build race, three small fixes, ready for
  pull requests if the pilot wants them.

- 2026-11-18 — First upstream merge: 804 commits (7.46, 7.46.1 and
  7.47 so far), `upstream` remote added.  Upstream's changes to code
  `mobile` had moved went to the new files (ActionInterfaceUI.cpp,
  BackendProcessTimer.cpp).  The core follows new APIs and seams (the
  map's thermals and waves now come from one list, ObservationDatabase);
  the new Ballast and Forecast temperature tiles open Flight setup, and
  Custom text is not offered (its text lives in upstream's InfoBox
  panels).  Upstream builds zxing as a new third-party library: a local
  Android build made before needs its stamp removed once
  (`output/ANDROID/*/lib/*/stamp`).  Checked: upstream `make check` (but
  TestWrapText, no font on this host), TestCoreApi (but not the golden
  replays of core-check, which failed unseen: fixed the same night),
  app tests, L5 on the phone, the demo replay's map on the phone.
  Fixed on the way: TestCoreApi's wind arrow check needed the replay's
  wind, which ResetFlight() at the replay's end clears (the CI
  failure); a JVM test failed at random when the native core could
  not load twice.  The pilot's app was not on the phone any more (gone
  with its XCSoarData before this session); a fresh release build is
  installed.

- 2026-10-20 — Tile pages: team code, radio, ATC radial and nearest
  airspace, like upstream's dialogs; checked on the phone.  Fixed on
  the way: panel tiles opened Flight setup in release builds (the
  linker folded the panels' seams), and Go to / pickers re-sorted the
  list under the finger.  L5 tests (build type `l5`, its own app id)
  pass on the phone; CI jobs written, not yet run.  Next: push to see
  the L5 jobs, then M6 / M7.

- 2026-10-15 — First real flight with the app (2026-10-10, by the
  pilot): no bug seen, IGC logged on its own.  Wind page.  Fixed: a
  replay reaching the end of its file froze the core (ASan catches
  it), and a MacCready set by hand did not keep Auto off after Android
  ended the app.  Auto MacCready, Status page, upstream "No" translated
  in the rules status page.  Replay checks: a circling estimate
  replaced a manual wind, Auto MacCready rose 0.5 → 0.9 in climbs.
  The map stopped drawing once (not reproduced; xcsoar.log now records
  its surface).  Next: team code / airspace / radio tiles, L5, the map.


- 2026-10-07 — Analysis: all of upstream's pages but the airspace
  cross-section.

- 2026-10-07 — Tapping a tile does what XCSoar's InfoBox does (as far
  as the app has the page).  Upstream fix: analysis InfoBoxes opened
  nothing without terrain.

- 2026-10-07 — "Battery low" warning (upstream's BatteryTimer).

- 2026-10-07 — Flights remember their WeGlide upload (app preferences,
  by IGC file name): "On WeGlide: flight … · Open" after a restart.
  FlightsViewModelTest; not yet seen with a real upload.

- 2026-10-07 — Battery InfoBox reads the phone's battery.

- 2026-10-07 — Profiles: list, switch (app restart), new/copy, import,
  delete, passwords.  TestCoreApi 317 checks.

- 2026-10-07 — Replay page and controls (file, speed, pause, +10′,
  stop), faster upstream fast-forward, glide computer reset after a
  replay.  Checked on a Pixel 7; TestCoreApi (301), test_modes and the
  Roborazzi screenshots pass (`flight_tiles.png` re-recorded: it was
  left over from before the uniform tiles).  The map once stayed on the
  last frame during a replay right after installing; not reproduced.
Newest first. One line per session: what was done and what's next.

- 2026-10-03 — RASP: readable field names, daily download on Wi-Fi;
  METAR/TAF refresh every 30 min; NOTAM settings and list.
  TestCoreApi 288 checks.  Next: a flight with NOTAMs around, RASP legend.

- 2026-10-03 — Live tracking (Cloud, SkyLines, LiveTrack24), METAR/TAF
  stations and the RASP forecast on the map.  Network calls from the
  app no longer hold up commands (own lock).  TestCoreApi 278 checks.
  Next: send a position with a GPS fix, RASP legend.

- 2026-10-03 — Plane editor "Masses and limits" section and crew mass on
  the Flight setup page (the core API was in the commit before).
  Roborazzi screenshots re-recorded.  Next: check both on the Pixel 7,
  field test, WeGlide upload.

- 2026-10-03 — Performance: release build type (and its fix: the reused
  I/O classes' JNI functions are linked directly, else release builds
  dropped them and the app crashed on the first sensor event); map
  redraws only on change, snapshots throttled to 10/s, tiles 1/s, screen
  1/s with the vario at 5/s.  Idle CPU 31 % → 16-21 %.  Next: field
  test, WeGlide upload.

- 2026-10-03 — Tiles are XCSoar's InfoBoxes (any text type per tile,
  long press to change), computed by upstream's InfoBox code in the core.
  Fixed: "Map failed: … cancelled" after coming back to the flight
  screen.  TestCoreApi 189 checks.  Next: field test, WeGlide upload.

- 2026-10-03 — Aircraft & crew picker at app start (last plane flown,
  co-pilot for two-seaters), plane editor with built-in polars and
  WeGlide types, Pilot & WeGlide settings, upload to WeGlide from the
  flight list.  Fixed: curl crashed on Android (CertificateUtil was not
  initialised).  TestCoreApi 178 checks, TestPlanes 38.  Checked on a
  Pixel 7 with a test plane (removed again).  Next: a real WeGlide
  upload by the pilot, field test.

- 2026-10-03 — CI: the Gradle cache key is computed before the build
  (its post step failed and skipped saving every cache).  Barometer: the
  phone's pressure sensor already reached the core through upstream's
  code; QNH added to the C API and Flight setup, checked on a Pixel 7
  with XCSoar's automatic QNH.  TestCoreApi 146 checks pass.  M5 on hold
  (no hardware); what is not done is listed under M5.  Analysis pages
  (barograph, climb, task speed, contest) through `xcs_get_analysis`,
  checked on a Pixel 7 during a replay; TestCoreApi 153 checks.  Next:
  field test, L5.

- 2026-10-02 — `FlightService`: the flight computer keeps running with the
  screen off or another app in front (location foreground service, wake
  lock, notification). Checked on a Pixel 7. Flight setup screen: water
  ballast and bugs through the C API (TestCoreApi extended; not run
  locally, the Fedora host lacks fmt-devel and friends: CI runs it).
  Vario sound on/off (upstream's OpenSL player, D18). IGC logger starts
  on takeoff and stops on landing; flight list with Share. Next: see the
  logger start on a real takeoff, then the task.
- 2026-10-02 — Task: view, edit, zones, types, load/save, advance/restart
  (C API + task screens), checked on a Pixel 7. TestCoreApi extended
  (not runnable on this Fedora host: thirdparty.py has no native Linux
  target; needs the -devel packages). Next: field test, then M5.
- 2026-10-02 — `make core-check` runs on this Fedora host (139 TAP checks,
  golden replays, Formatter golden all pass) after fixing the host build
  of the task/units API and a test crash.  Fedora recipe: the -devel
  packages incl. libsodium, dbus, netcdf, libgeotiff, proj; a
  `lua5.4.pc` alias (`Requires: lua`) on `PKG_CONFIG_PATH`; and
  `LIBGEOTIFF_USE_PKG_CONFIG=y` (headers in /usr/include/libgeotiff).
- 2026-10-02 — Units: settings screen, XCSoar's formatting rules in
  Kotlin with a golden test against the C++ Formatter (D9 done). Next:
  field test, then M5.

- 2026-10-02 — Data files screen (map/airspace/waypoints via the system
  picker) and XCSoar's moving map in the app, both working on a Pixel 7
  with the French map and airspace. Upstream: `TextUtil` uses the calling
  thread's JNIEnv. Next: map gestures, redraw only on change, design look.

- 2026-10-02 — Flight screen v1 from the design canvas: theme, components,
  phone and landscape layouts against the current snapshot; L4 screenshot
  tests. Linux build: needs a full JDK (Fedora's default is a JRE without
  `javac`; Temurin 21 works) and `ANDROID_HOME`. Next: snapshot v2 (speed
  to fly, L/D, task progress, climb stats) to fill the design's gaps.

- 2026-09-30 — M2: Gradle project, Kotlin binding, JNI glue, flight screen. The
  app runs XCSoar's engine on the emulator: internal GPS (with permission
  prompt) and IGC replay. Found and fixed: devices were never opened
  (ProcessTimer split, D14), core objects ignored header changes (depfiles),
  a core start failure crashed the app. Next: your phone, CI for mobile/.

- 2026-09-30 — C API v1 (`xcsoar_core.h`), L1 contract tests (45) clean under
  ASan/TSan, L2 golden replays (4 flights, deterministic). ASan found and we
  fixed an upstream use-after-free in `TriangleContest`. Next: CI for the core,
  Android headless flavour, then M2.

- 2026-09-30 — M1 started: headless core links (411 → 0 seams), starts/stops,
  replays an IGC with glide computer events. Split `ActionInterface.cpp` (D11),
  core main thread on the VFB event loop (D12). Next: C API + golden tests.

- 2026-09-30 — Android arm64 native build green. Fixes: automake, vorbis-tools,
  HotSpot JDK (OpenJ9 crashed in d8), build-tools 36.1.0 override; all wrapped
  in `mobile/tools/env.sh` (`xmake`). Next: commit + push `mobile` (first CI run),
  then M1 (`libxcsoar_core`).

- 2026-09-29 — macOS host build + `make check` green (L0 baseline). Fixes: brew
  cmake/ninja, submodules, `SDKROOT` for the Xcode/CLT mismatch. Next: CI job,
  NDK r26d, Android native build.

- 2026-09-28 — Moved to the fork (`CorentinGrard/XCSoar`), created the `mobile` branch.
  Aligned the design with `AGENTS.md` and `doc/architecture.rst`: `UI::Notify` seam,
  core main-thread event loop, UI colour/touch rules, TAP tests, D9–D10. Next: macOS build + `make check`.
- 2026-09-28 — Analysed the codebase, chose the architecture (D1–D8), wrote the plan. Next: M0.
