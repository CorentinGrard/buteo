# Buteo

<p>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.corentin.buteo%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FCorentinGrard%2Fbuteo%22%2C%22author%22%3A%22CorentinGrard%22%2C%22name%22%3A%22Buteo%22%7D"><img
src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png"
alt="Get it on Obtainium" height="54"></a>
<a href="https://github.com/CorentinGrard/buteo/releases/latest"><img
src="https://img.shields.io/badge/Download-APK-2ea44f?style=for-the-badge&logo=github&logoColor=white"
alt="Download the APK from GitHub" height="54"></a>
</p>

[![Latest release](https://img.shields.io/github/v/release/CorentinGrard/buteo?label=release)](https://github.com/CorentinGrard/buteo/releases/latest)
[![Android 8 or newer, 64-bit](https://img.shields.io/badge/Android-8%2B%20(64--bit)-3DDC84?logo=android&logoColor=white)](#install)
[![No account, no ads, no analytics](https://img.shields.io/badge/privacy-no%20account%2C%20no%20ads%2C%20no%20analytics-2ea44f)](../mobile/docs/PRIVACY.md)
[![License GPL-2.0-or-later](https://img.shields.io/badge/license-GPL--2.0--or--later-blue)](../COPYING)

**A glide computer for your Android phone.** Buteo helps a glider pilot
fly cross-country: a moving map with airspace and the airfields in
reach, final glide, thermals, a route to follow and an automatic flight
log. It is free, has no ads and needs no account.

Its flight computer is [XCSoar](https://xcsoar.org)'s, the free glide
computer many pilots already know. Buteo puts a new touch interface,
made for the cockpit, on top of it.

> **Not made by the XCSoar project.** Buteo is an independent app built
> on XCSoar's code. Please report its problems
> [here](#report-a-problem-or-suggest-something), not to XCSoar.
>
> **A backup instrument.** It has flown on real flights, but it is no
> certified instrument: never use it as your only source for
> navigation, airspace or traffic.

[Install](#install) ·
[First start](#first-start) ·
[What it does](#what-it-does) ·
[Not there yet](#not-there-yet) ·
[Your files and privacy](#your-files-and-your-privacy) ·
[Report a problem](#report-a-problem-or-suggest-something)

## Install

You need an Android phone with **Android 8 or newer** and a 64-bit
processor, which is most phones made in the last six years.
Android refuses to install Buteo on an older one. The download is about
48 MB.

Buteo is not on Google Play yet: you install it from this page, with
one of the two ways below. It installs beside XCSoar and does not
replace it.

### Option 1: download the app file

1. On your phone, open the
   [latest release](https://github.com/CorentinGrard/buteo/releases/latest).
2. Scroll down to **Assets** and tap the file ending in `.apk`
   (`buteo-` and a version number). An APK is an Android app file.
   Ignore the "Source code" entries.
3. When the download ends, open the file.
4. Android may say your browser is not allowed to install apps. Tap
   **Settings**, switch on **Allow from this source**, press Back and
   tap **Install**. The wording changes from one phone to another.
   Google Play Protect may also offer to scan the app: let it.

To update, do the same with the new release: the new version installs
over the old one and keeps your files.

### Option 2: Obtainium, which updates Buteo for you

[Obtainium](https://github.com/ImranR98/Obtainium) is a free app that
installs apps from their GitHub pages and tells you when there is a new
version. With it, Buteo's updates come to you.

1. Install Obtainium (its page explains how).
2. On the phone, open
   [this link to add Buteo to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.corentin.buteo%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FCorentinGrard%2Fbuteo%22%2C%22author%22%3A%22CorentinGrard%22%2C%22name%22%3A%22Buteo%22%7D).
   Or in Obtainium tap **Add App** and enter
   `https://github.com/CorentinGrard/buteo`.
3. Tap **Install**.

## First start

Open Buteo. It asks for permission to use the phone's location (choose
**Precise**, and **While using the app** is enough) and, on Android 13
or newer, to show notifications. Allow both. While Buteo runs it keeps
a notification so that the glide computer, the airspace warnings and
the flight log go on when the screen is off.

A welcome page then takes you through three steps. "Set up later" skips
them: everything can be done from the menu afterwards.

1. **Units.** Each one can be changed later.
2. **You and your glider.** Your name goes into the flight log. The
   glider's polar gives final glide, speed to fly and the landable
   fields in reach. Without a glider, Buteo shows "NO POLAR" and leaves
   final glide out.
3. **Maps for where you fly.** Terrain, airspace and airfields for your
   region, from XCSoar's file repository. They are large downloads:
   use Wi-Fi.

Before a flight, **Menu → Pre-flight check** tells you whether the
terrain, the map, the airspace and the waypoints cover your route, and
how recent each file is. On Wi-Fi and on the ground, Buteo downloads
the map regions your route crosses, and newer versions of your files,
by itself.

**Coming from XCSoar?** Both apps can stay installed. Import your
profile with **Menu → Profiles → Import a .prf file…**: your units,
safety heights and airspace filters come along. Where each XCSoar
feature is in Buteo: [Moving from XCSoar](../mobile/docs/MIGRATING.md).

## The flight screen

- **The top card** shows the next point of your route (or Go to), when
  you have one, over your local field: its distance, its bearing and
  the margin you would arrive with, on your safety glide ratio.
- **The tiles** under the map are the numbers you choose. Hold a tile
  and lift to pick what it shows; tap it to open what it belongs to.
- **The vario and final glide bars** are on the map's edges.
- **Hold the map** and lift: a card shows what is under your finger.
  Tap an airfield for its page.
- **The Menu button** is the first of the buttons at the bottom left
  of the map.

## What it does

- **A map that works without a network.** Roads, towns, water and
  forests from OpenStreetMap, the relief from your terrain file, and
  your airspace, airfields and route on top. Its data comes in region
  files, updated every month, that Buteo downloads for you on Wi-Fi.
- **The numbers you choose.** Two to four rows of three tiles, one set
  for cruise and one for circling, with any of XCSoar's InfoBoxes
  (altitude, wind, MacCready, glide ratio and the rest). Light and dark
  themes, and a full-screen flight view.
- **Vario and final glide bars**, with vario and speed-to-fly sound.
- **A landing option always in view.** Your local field on top of the
  screen, with the margin you would arrive with, green in reach and
  orange out of it. Set a **safety glide ratio** (**Menu → Safety
  heights**) and a field counts as in reach only at that glide ratio,
  with the wind and the terrain. Buteo warns you when no field is left
  in your glide cone.
- **A page for every airfield.** Tap one on the map: Go to, elevation,
  runway, frequency, distance and reach, the waypoint file's notes, its
  METAR and TAF, and for French fields the approach chart (VAC), kept
  on the phone for flights without network.
- **Routes** (XCSoar calls them tasks). Build one on the map, or load a
  `.tsk` file, a SeeYou `.cup` file or a WeGlide task. Area tasks with
  their targets, start and finish rules, saved routes you fly in one
  tap. Go to the nearest landable fields, with their arrival heights.
- **Thermals.** While you circle, the map holds the thermal and a dot
  marks its core; the lift you flew shows as a colour scale around it,
  to help you find the core. The thermal assistant is there too.
- **Airspace warnings** with a banner, a tone and vibration, and
  NOTAMs. Airspace with a warning turns orange (ahead) or red (inside).
- **Spoken callouts** for airspace, final glide, task points and
  climbs (in English).
- **An automatic flight log.** An IGC file from take-off to landing and
  a summary after the landing. **Menu → Flights** lists them all: each
  page has the times, the contest result, the climbs and the map under
  your track, a replay you scrub like a video (on the ground), and
  Share, Upload to WeGlide and Delete.
- **Analysis.** XCSoar's pages: barograph, polar, climbs, wind, contest
  and more.
- **Live tracking**, off until you turn it on: XCSoar Cloud, SkyLines
  or LiveTrack24.
- **Your language.** French is complete. Other languages use XCSoar's
  translations where the words are XCSoar's, and English for the rest.
- **Your XCSoar profiles, planes and data files** work as they are.

## Not there yet

- **External devices.** Bluetooth, BLE and USB varios, loggers and
  FLARM: no FLARM traffic, no collision alarm, no task declaration.
  Buteo uses the phone's own GPS and barometer.
- **iPhone and iPad.** Android only for now.
- **Google Play.** Not yet; see [Install](#install).
- **Some XCSoar extras:** your own menus and input events (`.xci`
  files), XCSoar's simulator mode and the horizon InfoBox.

The whole list:
[Moving from XCSoar](../mobile/docs/MIGRATING.md#not-there-yet).

## Your files and your privacy

Buteo has no account, no advertising, no analytics and no crash
reporting. Its developer receives nothing from it. What you fly stays
on your phone, unless you turn on a feature that sends something to a
service you chose (live tracking, NOTAMs, a WeGlide upload, downloads
of maps and files). What goes where is in the
[privacy policy](../mobile/docs/PRIVACY.md).

Buteo keeps its files in its own folder,
`Android/data/app.corentin.buteo/files/XCSoarData`: your settings,
gliders, flight logs (`logs`), maps, airspace, waypoints and routes. A
computer sees it over a USB cable.

> **Uninstalling Buteo deletes that folder, flights included.** Copy it
> to your computer first. Updating does not delete it.

## Report a problem or suggest something

Something does not work, or something is missing? Please tell us on
[GitHub Issues](https://github.com/CorentinGrard/buteo/issues/new/choose).
You need a free GitHub account. For a problem, it helps to say:

- the Buteo version (Android **Settings → Apps → Buteo**, at the
  bottom), your phone and its Android version;
- what you did, what you expected and what happened;
- for a problem in flight, the IGC file of the flight and a screenshot
  if you can. Buteo's log, `xcsoar.log`, is in the folder above.

Report Buteo's problems here, not to the XCSoar project.

## How it is made

Buteo is written largely with Claude Code (AI), directed and tested by
a glider pilot.

The new code is a Kotlin / Jetpack Compose app (`mobile/`) and a
headless build of XCSoar's C++ backend behind a C API (`core/`,
`build/core.mk`). The rest of this repository is upstream XCSoar,
merged regularly and changed only where the core needs a seam.

- [Architecture](../mobile/docs/ARCHITECTURE.md)
- [Decisions](../mobile/docs/DECISIONS.md)
- [Plan and progress](../mobile/docs/PLAN.md)

<details>
<summary><b>Building Buteo from source</b> (for developers)</summary>

[![Buteo](https://github.com/CorentinGrard/buteo/actions/workflows/mobile.yml/badge.svg?branch=mobile)](https://github.com/CorentinGrard/buteo/actions/workflows/mobile.yml)

You need a full JDK 21 (not a JRE), the Android SDK and NDK
(`ide/provisioning/install-android-tools.sh` installs them) and the
packages XCSoar's
[build instructions](https://xcsoar.readthedocs.io/en/latest/build.html)
list. Then:

```sh
git clone --recurse-submodules -b mobile https://github.com/CorentinGrard/buteo
cd buteo/mobile
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleRelease -Pxcsoar.abis=arm64-v8a
```

The first build compiles XCSoar's third-party libraries and takes a
while. Tests: `./gradlew :core:test :app:verifyRoborazziDebug` for the
app, and `make VFB=y core-check` at the top for the core (see
[ARCHITECTURE.md](../mobile/docs/ARCHITECTURE.md), §6).

</details>

## License

GPL-2.0-or-later, like XCSoar: see [COPYING](../COPYING). XCSoar's
authors are in [AUTHORS](../AUTHORS); third-party code is listed in
[THIRD_PARTY_NOTICES.txt](../THIRD_PARTY_NOTICES.txt).
