<img src="docs/design/app-icon.svg" width="96" height="96" alt="NapReceiver app icon: a sleeping face with signal arcs">

# NapReceiver

[![CI](https://github.com/SanielDous/NapReceiver/actions/workflows/ci.yml/badge.svg)](https://github.com/SanielDous/NapReceiver/actions/workflows/ci.yml)

A lean Android baby monitor for RTSP cameras on your local network.

- **App open:** video and audio.
- **App closed or screen locked:** audio, continuously in the background.
  Going to the phone's home screen from the app's home screen keeps the picture
  in a small window (picture-in-picture, on by default; Back closes the app
  without it). A still picture in the notification only if you switch it on.
- **Connection lost:** never silent. After a grace period the phone raises an alarm.

NapReceiver is a pure receiver. It does not control the camera, does not analyse
anything and does not depend on any cloud service or account. It connects only
to the camera address you enter and, when you set up a camera or search for it
again, searches your own network for cameras. The details are under
[Permissions and network behaviour](#permissions-and-network-behaviour).

> **Status: in development, not available yet.** It is planned for Google Play.

Project site with a set-up guide for parents, in English and German:
[sanieldous.github.io/NapReceiver](https://sanieldous.github.io/NapReceiver/)

## Status

**Works today** in the code on `main`:

- A guided first start: the safety note, the permissions with a sentence on
  why, the camera, a connection test, battery optimisation and a test alarm. It
  can be opened again from the settings.
- Setting up a camera with an assistant (find, sign in, check): it searches the
  Wi-Fi network and, where Android reports it as a network (about Android 16
  QPR2 and newer), the phone's own hotspot for cameras (ONVIF and a look at the
  RTSP ports), asks the camera for its streams, picks a smaller one for the
  background and checks picture and sound before saving. By hand, with address,
  port and path or the whole RTSP address.
- Monitoring: picture and sound while the app is open, sound while it is
  closed or the screen is locked, with zoom, a sound level, mute and stop, also
  from the notification. Picture-in-picture when you go to the phone's home
  screen or the overview of recent apps (on by default; Back closes the app
  without a window), and, off by default, a still picture in the notification.
- The watchdog: reconnects by itself, raises an alarm after the grace period
  (alarm sound on the alarm channel, vibration, a full-screen alarm screen) and
  repeats it while the camera stays away.
- Checks before a start (access to the local network, notifications, alarm and
  media volume, a mode such as Do Not Disturb that silences alarms, Bluetooth output, battery
  optimisation, battery level), a battery warning while monitoring, a note
  while monitoring when such a mode would silence the alarm (its sound and its
  vibration, which the app cannot override) or the sound
  moves to Bluetooth, a hint after a long silence, and a
  vibration on a noise while you may not hear the monitor (during a call, for
  example).
- Settings with defaults, saving and reading them as a file (without
  passwords), a test alarm, a reminder after a restart of the phone, and a
  diagnostic log you can share.
- Monitoring resumes by itself after an update of the app.
- The app in eight languages: English, German, Spanish, French, Italian,
  Dutch, Polish and Portuguese (Brazil).

**Missing**, among others: hints for phone makers that stop background apps,
and long tests through whole nights.

**Tried on:** one Pixel 10 with Android 17 and a TP-Link Tapo C110 camera, and
in the automated tests on an Android 16 emulator with a test camera. No other
phones or cameras have been tried yet.

## Requirements

- An Android phone with Android 13 or newer. Only Android 17 has been tried on
  a real phone so far, and the automated tests run on Android 16. The plan is to
  test the latest three Android versions automatically
  ([specification](docs/Spezifikation.md), section 4).
- A camera with a local RTSP stream **that carries sound**, see
  [Cameras](docs/cameras.md).
- Phone and camera in the same Wi-Fi network.

## Get it

NapReceiver is not available yet. It is planned for Google Play, as a paid app
for a one-time price of €5, with no trial and no in-app purchases. On request,
the purchase is refunded up to one week after buying.

The releases on GitHub contain the source code and the release notes, no app
file. To work on the app, build it from source (see [Building](#building)).

## Setting up, in short

1. Set the camera up with the app of its manufacturer and install all updates.
2. Switch on the camera's local stream (RTSP) with its own user name and a
   strong password.
3. Give the camera a fixed address in your router.
4. Optional: block the camera's access to the internet in your router.
5. Add the camera in NapReceiver, start monitoring and try the alarm once by
   pulling the camera's plug.

The full guide, with the consequences of each step, is
[Setting up a camera](docs/camera-setup.md).

## Cameras

NapReceiver needs a camera with a local RTSP stream that carries sound.
A picture is optional. If your phone has no decoder for the format of the
camera's picture, monitoring works with sound alone, and the app says that this
phone cannot show the picture. If the camera names another stream that may
show a picture, the check when you add the camera says so.

- [Setting up a camera](docs/camera-setup.md): prepare any camera so that it works and stays private.
- [Cameras](docs/cameras.md): which models were tested, which should work and which do not.

## Permissions and network behaviour

The permissions the app asks Android for:

| Permission | What for |
|---|---|
| `INTERNET` | Any network connection at all, also to a camera in your home. Android has no permission for "local network only". |
| `ACCESS_LOCAL_NETWORK` | Reaching devices in your home network. Android 17 and newer ask you for it. |
| `ACCESS_NETWORK_STATE` | Noticing when the Wi-Fi drops or comes back, and finding the Wi-Fi network for the camera search. |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | The camera search: it asks all devices in the network at once and listens for their answers. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Keeping the sound running while the app is closed or the screen is locked. |
| `POST_NOTIFICATIONS` | The notification while monitoring runs, the alarm and the warnings. |
| `WAKE_LOCK` | Keeping the phone awake enough while monitoring, so that reconnects and the alarm come on time. |
| `VIBRATE` | Vibration with the alarm and on a noise from the camera. |
| `USE_FULL_SCREEN_INTENT` | Showing the alarm on the whole screen, like an alarm clock. |
| `RECEIVE_BOOT_COMPLETED` | The reminder after a restart of the phone. It shows a notification and starts nothing. |

What the app talks to:

- **The camera address you enter or pick.** The app connects to that address
  and nothing else for the stream. It does not check that the address is in your
  home network: if you enter an address on the internet, it connects there. A
  host name instead of a number is looked up by Android as usual.
- **Your own network, when you set up a camera or search for it again.** The
  search runs only when "Set up camera" opens, when you tap "Search again" or,
  on the page of a camera, "Search for the camera again", for at most ten
  seconds, over Wi-Fi (or a network cable) and, where Android reports it as a
  network (about Android 16 QPR2 and newer), in the phone's own hotspot, never
  over mobile data. In each of these networks it sends one ONVIF question to all
  devices (multicast) and tries the RTSP ports 554 and 8554 on every address, in
  larger networks only on the 256 addresses around the phone. It sends no user
  name or password.
- **The camera, to ask for its streams or to find it again.** When you ask a
  camera for its stream addresses, the sign-in goes only to that camera and only
  if its address is in your own network or in the phone's own hotspot, and the
  password is sent as a digest, not as plain text. If the camera stops answering
  at its address during monitoring, the app looks for it again by itself (spec
  F38): with the same ONVIF question to all devices, in your home network and,
  where the search looks there too, in the phone's own hotspot, without user name
  or password. It looks only for a camera whose ONVIF id it knows, and signs in
  at a new address only if exactly one device answers with that id.
- **The camera and your router, while the camera does not answer.** During an
  outage the app knocks at the camera's RTSP port about once a second to notice
  when it is back (spec F16), and asks the router of your own Wi-Fi whether it
  answers, for the diagnostic log. Each time it opens a TCP connection and closes
  it at once, sending nothing; nothing goes past the router.
- **A VPN app on the phone, if you run one.** Most VPN apps do not let other
  apps go past them. The connection to the camera and the lookup of a camera's
  name then go the way the VPN app decides: straight into your Wi-Fi if it
  leaves the local network out, otherwise into its tunnel, where the camera is
  not. The app cannot tell which (spec N4a).
- **A VPN app over mobile data, only if you allow it** in the settings (off by
  default). Otherwise the app reaches the camera only over Wi-Fi, a network
  cable or the phone's own hotspot. With it, picture, sound and the sign-in to
  the camera may travel through the tunnel of the VPN app over the mobile
  network.

What the app does not do:

- It contains no analytics, crash-reporting or advertising libraries, and it
  sends nothing to the developers or anyone else. Google Play itself gives the
  developer statistics and, from phones that share diagnostics data with Google,
  crash reports with the phone model, the Android version and probably the
  error text; Android and Google collect those, not the app (see the privacy
  policy).
- User name and password are stored encrypted (AES-GCM with a key that stays in
  the Android Keystore). The key needs no unlock, so that monitoring can
  reconnect while the phone is locked.
- Android's backup and Android's transfer to a new phone are switched off for the app
  (`allowBackup="false"` and data extraction rules that exclude everything). To move to
  another phone, save the settings to a file; it holds addresses and user names
  but no passwords.
- The diagnostic log is kept in memory on the phone. It leaves the phone only
  when you share or save it from the settings, as a file or as a shortened
  text. A log shared as a file stays as a copy in the app's cache until the
  next share, until you clear the log or until the app starts again. The app
  removes credentials from it where it recognises them, but the addresses and
  host names of your camera, the models of phone and camera, the version of the
  app and the package names of other apps that connect to the app's media
  controls stay in; the detailed log also holds every message the app and the
  camera exchange. A file you share or save also starts with the versions of
  the app and of Android, the phone model and the time zone of the phone. Read
  it before you pass it on.

## Important safety notice

NapReceiver is **not a medical device** and does not replace supervision.
Picture and sound travel through your home network unencrypted (RTSP), unless
the camera offers `rtsps://` and you enter its address that way. Android may
stop any app without warning; the app cannot report its own death.

### When NapReceiver stays silent

There are cases in which the phone gives **no alarm**:

- **The phone restarted.** Since Android 15 an app may not start playback by
  itself after a restart. Monitoring stays off. If you switch on the reminder in
  the settings, a notification asks you to start again, but only after the
  phone has been unlocked once. A restart at night, for a system update for
  example, stays silent until somebody unlocks the phone and taps.
- **The phone's battery is empty or the phone is off.** The app warns you
  before that while the phone is not charging (below 15 % by default), but it
  cannot raise an alarm once the phone is off.
- **Android ends the app.** If the app's process dies while monitoring runs (a
  crash, or Android ends it), Android usually starts it again after a few
  seconds. Monitoring then resumes by itself, and if the gap was longer than
  the time after which an outage alarms, the alarm sounds at once. There is
  no alarm during the gap itself, and Android does not always restart: after
  repeated crashes it waits 30 minutes or more, after "Force stop" it does not
  restart at all, and the power savers of some phone makers end apps the same
  way. After an update of the app, the app starts monitoring again by itself
  and a notice says how long it was interrupted. If the app keeps crashing soon after each resume, it
  stops resuming and sounds an alarm that says monitoring ended. Exempting the
  app from battery optimisation makes an end by Android less likely.
- **The camera is in privacy mode, or its microphone is muted or broken.** The
  connection keeps running and sounds like a quiet room. After a long silence
  (30 minutes by default) the app shows a quiet hint, not an alarm.
- **The camera cuts off quiet sound.** Some cameras, the Tapo C110 among them,
  drop quiet sounds themselves before they reach the app.

## Languages

Code, commit messages and pull requests are in English. The
[specification](docs/Spezifikation.md) is in German and is the authoritative
description of the app. Issues are welcome in English or German.

## Building

Requirements:

- A JDK 17 or newer. The pipeline runs Gradle on Temurin 21. The `core` module
  compiles with a Java 17 toolchain and the build does not download one, so a
  JDK 17 must be installed in any case.
- The Android SDK with the platform for API 37.2 (`compileSdk` 37, minor API
  level 2). `minSdk` is 33, `targetSdk` 37.

The commands the pipeline runs:

```sh
./gradlew :core:test                                     # unit tests, no Android SDK needed
./gradlew :app:lintFossDebug                             # lint
./gradlew :app:assembleFossDebug :app:assemblePlayDebug  # debug builds of both variants
```

The debug APK lands in `app/build/outputs/apk/foss/debug/` (and `play/debug/`).
Debug builds have their own application id, `io.github.sanieldous.napreceiver.debug`,
so they can be installed next to a release build.

The release build is shrunk, optimised and obfuscated by R8 with the rules in
`app/proguard-rules.pro`; the debug build is not. See
[docs/releasing.md](docs/releasing.md#r8-and-the-mapping-file).

The end-to-end tests run the app in an emulator against a test camera; see
[e2e/README.md](e2e/README.md).

Build variants (identical in function):

| Variant | Meant for |
|---|---|
| `foss` | Building from source and development. Free dependencies only. |
| `play` | Google Play (planned). The price is set in the Play Console; the app contains no billing code. |

## Project layout

| Path | Content |
|---|---|
| `core/` | Android-free logic: watchdog state machine, reconnect policy, settings defaults, audio level |
| `app/` | Android app: service, player, user interface |
| `docs/` | Specification (German), camera setup guide and camera list; see [docs/README.md](docs/README.md) |
| `e2e/` | Test camera for the end-to-end tests |
| `site/` | Project site in English and German, published at [sanieldous.github.io/NapReceiver](https://sanieldous.github.io/NapReceiver/) |

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Please report security problems
privately as described in [SECURITY.md](SECURITY.md), not in a public issue.

## Licence

Copyright (C) 2026 the NapReceiver contributors.

NapReceiver is free software under the
[GNU General Public License v3.0 or later](LICENSE), without additional
permissions. Neither build variant contains proprietary components.

### Name and logo

The name "NapReceiver", the app icon and the store listing texts are **not**
covered by the GPL. If you distribute a modified version, please give it a
different name and icon.
