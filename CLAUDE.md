# Ronin Dash: guide for a new conversation

Open-source Android app (Kotlin, Jetpack Compose) that replaces the official TVS Connect app for the **TVS Ronin SE 2024**
(internal model U368). It talks to the bike's instrument cluster over Bluetooth LE: Google Maps turns, calls, WhatsApp,
messages on the cluster; live bike data, fuel and trips in the app; sounds in the helmet intercom. Package `dev.ronindash`.

The owner rides with it and reports problems in plain words ("the arrow was wrong", "icons don't show"). Start from what they
describe, pull the ride log, find the cause in the data, fix, build, push the APK to the phone.

## Read only what the problem needs

| Problem is about | Look at |
|---|---|
| What the bike receives / shows on the cluster | `Protocol.kt` (frame builders + parser), `BikeService.kt` (when each frame is sent) |
| Google Maps turns on the cluster | `NotifListener.kt` → `MapsIcon.kt` (reads Maps' arrow picture) → `NavParser.kt` → `BikeService.onNav / updateTurn / navPump` |
| Calls, WhatsApp calls, I button | `Calls.kt`, `BikeService` (call section), `Buttons.kt` (starter / Mode / I gestures) |
| Messages, missed calls, status icons | `NotifListener.kt` (unread count), `BikeService.refreshMissed / sendStatus / onReady` |
| Indicators, helmet sounds | `BikeService` (indicators section), `Sounds.kt`, `res/raw/` (made by `tools/make_sounds.py`, `make_voice.py`) |
| Bike data values, glitches | `Protocol.parse`, `DataGuard.kt` (port of `tools/data_guard.py`) |
| Fuel, mileage, range | `Fuel.kt`, `FuelLearner.kt` |
| Trips, ride map, share card | `Trip.kt`, `TripsScreen.kt`, `TripMapActivity.kt`, `assets/trip.html`, `ShareCard.kt` |
| Phone screens | `MainActivity.kt` (nav), `RideScreen.kt` + `Dash.kt` (dashboard), `SettingsScreen.kt`, `Setup.kt`, `TestScreen.kt` |
| Start/stop with the bike | `Companion.kt` (companion-device presence starts `BikeService`), `BikeService` connect/reconnect |
| Crash alert | `Crash.kt`, `CrashActivity.kt` |
| Shared state | `Bike.kt` (StateFlows the service, listener and UI share), `Prefs` |
| Cluster experiments | `ClusterTests.kt` (Test & log → Cluster: timed frame sequences + mark buttons, all logged as `[ctest]`) |
| Bench testing over adb (debug builds) | `DebugReceiver.kt` |

`BikeService.kt` is large (~1.4k lines): grep for the `// ====` section headers instead of reading it whole.

Local-only notes (git-ignored, may exist on the owner's Mac): `PROJECT_STATUS.md` (long history), `PROTOCOL.md` (decoded
protocol, byte by byte, plus official-app bugs). Search them with grep for the frame or feature at hand; don't read them whole.
The public protocol summary is `docs/protocol.md`.

## Protocol in one screen

- Every frame is 20 bytes, XOR 0xEB on bytes 2–18 (`Protocol.xor`), byte 19 = `FF`. Logs show both raw and decoded.
- Bike → phone: `5A 10/11/12/18/19` rotate every ~0.25 s. `5A 11` = status (gear, neutral, indicators b13 bits 0x02/0x04,
  starter, clutch, brightness b17). Each type arrives only every ~0.5–3 s, so short events can be missed.
- Phone → bike: `5B 4A` status every 2 s (signal<<4 | battery, overspeed, clock, missed calls b10, SMS b15, voice assist b16),
  `5A 4E` + `5B 4F` navigation pair every 0.5 s (arrow id b9 in Mappls numbering, state b14, checksum b18 =
  255 − sum(0..17)), `5B 43` caller, `5B 53` SMS, `5B 4C` free text (blank = clear), `5B 52` greeting, `5B 5C` place,
  `5A F1` brightness.
- Cluster arrow ids (Mappls): 0 left, 1 sharp L, 2 slight L, 3 right, 4 sharp R, 5 slight R, 7 straight, 8 arrived,
  41 U-turn, 65 roundabout (`BikeService.PICTO`).

## How to work here (owner's standing preferences)

- **Ride logs first.** After a ride, with the phone on USB:
  `adb pull /sdcard/Android/data/dev.ronindash/files/notes/ logs/<ride>/` and
  `adb pull /sdcard/Android/data/dev.ronindash/files/logs/ logs/<ride>/`.
  `logs/ride_*.csv` has every TX/RX frame (decoded column) and `LOG` lines (`[maps]`, `[msg]`, `[call]`, `[ind]`, `[ctest]` …).
  `notes/ISSUES.md` = what the rider wrote down; `notes/maps_icons/` = every Maps arrow picture seen + `icons.tsv` with our guess.
- **Compare with the official app before guessing.** `captures/frames_*.csv` (local) are the official app's frames from real
  rides. Diff ours field by field before asking for a bike test; bike tests cost the owner time.
- **Install route (owner's Xiaomi):** `cd android && ./gradlew assembleDebug`, then
  `adb push app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/RoninDash-<version>.apk`; the owner opens it from the
  Xiaomi File Manager. `adb install` and Files by Google fail on that phone.
- **Riding UX:** short earcons, not sentences; icons and bars, not text; don't repeat what the cluster already shows.
- **Invisible app:** starts when the bike turns on, nothing runs while it's off; the only notification is service due.
- UI changes are reviewed on browser HTML mocks first, batched, then applied to the app.
- When something can't be settled from data, add a test to `ClusterTests.kt` with mark buttons rather than guessing.
- Bump `versionCode` / `versionName` in `android/app/build.gradle.kts` for each build the owner installs.
- Never publish `apk/`, `decompiled/`, `native/`, `captures/`, `reference/`, `logs/` (all git-ignored; official TVS material
  or personal data).

## State as of 0.6.15 (2026-12-01)

- Maps arrows: forks / keep / slight turns, U-turn, roundabouts and the destination pin used to be read as full turns or
  wrong sides. `MapsIcon` now has a table of confirmed pictures (`KNOWN`) plus a shape reader (faint "road not taken" pixels,
  rings, square-corner vs chevron heads) that reads all 15 pictures from the 2026-11-30 ride correctly. New pictures are
  still saved for checking.
- Status icons: only battery showed on the cluster (no signal / SMS / missed calls) although our `5B 4A` matched the official
  one. Now copying the official connect sequence (greeting ×3, status, `5B 5C` place, two blank `5B 4C` ~12 s later).
  **Unconfirmed:** the owner runs Test & log → Cluster → "Signal, messages, missed calls" and taps when icons appear.
- Indicator sound: a burst of 3 ticks per lit report (like the official app) instead of a continuous tick with a 3.5 s hold.
- Still to confirm on the bike: slight arrows (ids 2/5) look different from full turns (Test & log → Cluster → Arrows).
