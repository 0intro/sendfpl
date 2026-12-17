# SendFPL

[![CI](https://github.com/0intro/sendfpl/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/0intro/sendfpl/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

SendFPL sends a flight plan from a phone to a Garmin navigator in the panel,
over Bluetooth, as Garmin's own apps do. Type a route, or open the file your
planner exported, and the navigator holds it for preview. SendFPL runs on
Android 8.0 and newer and on iOS 16 and newer, in English and French.

<img src="www/og.png" alt="A route goes from a planning app to SendFPL on the phone, then over Bluetooth to the navigator in the panel.">

The Android app is on
[Google Play](https://play.google.com/store/apps/details?id=app.sendfpl). The
iPhone and iPad app is on
[AltStore PAL](https://altstore.io/source/sendfpl.net/altstore.json) in the
European Union, and in public beta on
[TestFlight](https://testflight.apple.com/join/SBX6B8pq) everywhere.

<img src="app/src/main/play/listings/en-US/graphics/phone-screenshots/1-route.png" alt="The route screen" width="320">

SendFPL is not certified avionics. The navigator holds an imported plan for
preview. Check every waypoint there before you accept it. The pilot in command
is responsible for the plan flown.

The [home page](https://sendfpl.net/) describes the app, and the
[privacy policy](https://sendfpl.net/privacy.html) lists what it keeps. The
[help page](https://sendfpl.net/help.html), also
[in French](https://sendfpl.net/aide.html), takes a pilot from the navigator's
settings to the plan on its screen.

## Navigators

SendFPL sends to the GPS 175, GNC 355, GNX 375, GTN 6xx/7xx, GTN Xi and G1000
NXi. A GTN talks Bluetooth through its Flight Stream 210 or 510, and a G1000 NXi
through its Flight Stream 510. Each model's limits come from its own flight plan
parser. A navigator names its model when it answers, and the route is built for
that model.

On the navigator, open Home > System > Connext Setup, turn Flight Plan Import
on, and open the paired devices page. On a G1000 NXi, show the MFD's Connext
Setup page, in the AUX group, and set Flight Plan Import to Enabled. Then pair
the navigator in the phone's Bluetooth settings, or with Pair a navigator in the
iPhone app.

## Routes

Type a route as identifiers separated by spaces: `LFPL CLM LFFZ LFQB`. A
position works as `N48.84/E3.01`, `N4851/E00301` or `N48507E003008`, and a
user waypoint is a name and a position: `LOBEL,N48475E002522`. Write `!V334`
to force an airway and `=E9` to force a waypoint.

A GPS 175, GNC 355 or GNX 375 is sent each position under a name, `WPT1` and
up, which it keeps in the flight plan alone. It refuses a whole flight plan in
which a point it finds in its database lies less than 25 m from the point
before, so where the route gives both positions SendFPL leaves one of the two
out, and says which. A GTN or a G1000 NXi is sent the position itself, and
stores it as a user waypoint.

Open a file with the file icon in the route box, or send it to SendFPL from
another app. SendFPL reads six formats:

| Format | Written by, among others |
|---|---|
| Garmin `.fpl` | SD-VFR, SkyDemon, ForeFlight, Garmin Pilot, Little Navmap |
| GPX | SD-VFR, SkyDemon |
| KML | SD-VFR, Google Earth |
| `.pln` | SD-VFR, Microsoft Flight Simulator |
| `.flightplan` | SkyDemon |
| `.gfp` | SkyDemon, Garmin's GTN trainers, Little Navmap |

SkyDemon's `.flightplan` gives positions alone, and SendFPL says so under the
route box. On an iPhone, SkyDemon's share hands SendFPL that file alone: for the
identifiers, save the share to Files and open its `.fpl` with the file icon, or,
from iOS 26, with Files' Open With.

Another app hands SendFPL a route as a link, on Android and iOS alike,
`sendfpl://send?route=LFPL%20CLM%20LFQB`, and on Android as shared text too.

## Building

The Android app builds with a JDK 17 or newer and the Android SDK's
`platforms;android-37.0` and `build-tools;36.0.0`. Name the SDK in
`$ANDROID_HOME`, or as `sdk.dir` in `local.properties`.

```sh
./gradlew :cxp:allTests :ui:testAndroidHostTest :app:testDebugUnitTest
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The iPhone app builds on a Mac with Xcode 27 and
[XcodeGen](https://github.com/yonaskolb/XcodeGen). Its Kotlin also compiles
on Linux, with `./gradlew :ui:compileKotlinIosArm64`.

```sh
cd ios && xcodegen generate && open SendFPL.xcodeproj
```

In the iPhone app, About's Try the demo navigator sends to a GPS 175 in
memory. A launch with `-demo` also brings a credential of its own, so a
simulator runs a whole transfer.

## Layout

- `cxp/`: the Connext protocol, the route parser and the file importers, in
  Kotlin Multiplatform. Its tests run on the JVM and natively.
- `ui/`: the screens both apps share, in Compose Multiplatform, and the
  iPhone app's Kotlin.
- `app/`: the Android app: the Bluetooth link, the device list, the
  credential store, and the store listing in `src/main/play`.
- `ios/`: the iPhone app's Xcode project for XcodeGen, its Swift entry point
  and its UI test.
- `www/`: the home page and its drawings, the privacy policy, the help page in
  English and French, and the AltStore PAL source.

The first eight commits add these a layer at a time, so `git log --reverse`
reads as a tour of the code.

## The credential

Connext authenticates every client with one secret, compiled into Garmin's
apps. Recovering it from a copy you own, to make two products work together,
is what the exception for interoperability in EU and US copyright law is for.
Redistributing it is a different act, so it stays out of this repository.

A build bundles `local/creds.json`, or the file named by
`-Psendfpl.credential` for Gradle or `SENDFPL_CREDENTIAL` for Xcode.
Otherwise the app asks for a credential, and keeps it encrypted, readable on
that device alone. A release build requires one, so that every released app
can authenticate.

## License

MIT. See [LICENSE](LICENSE).
