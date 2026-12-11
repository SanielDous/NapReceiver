# NapReceiver

A lean Android baby monitor for RTSP cameras on your local network.

- **App open:** video and audio.
- **App closed or screen locked:** audio only, continuously in the background.
- **Connection lost:** never silent. After a grace period the phone raises an alarm.

NapReceiver is a pure receiver. It does not control the camera, does not analyse
anything and does not depend on any cloud service or account. Nothing leaves
your local network.

> **Status: early development.** There is no release yet. The current code is a
> prototype used to answer open technical questions.

## Important safety notice

NapReceiver is **not a medical device** and does not replace supervision.
RTSP inside a home network is transmitted unencrypted. Android may stop any app
without warning; the app cannot report its own death.

## Cameras

NapReceiver needs a camera with a local RTSP stream that carries sound.

- [Setting up a camera](docs/camera-setup.md): prepare any camera so that it works and stays private.
- [Cameras](docs/cameras.md): which models were tested, which should work and which do not.

## Building

Requirements: JDK 17 or newer and the Android SDK (platform 37).

```sh
./gradlew :core:test              # pure Kotlin logic, no Android SDK needed
./gradlew assembleFossDebug       # debug APK without proprietary components
```

Build variants:

| Variant | Purpose |
|---|---|
| `foss` | GitHub releases and F-Droid. Free dependencies only. |
| `play` | Google Play. Identical to `foss` in version 1. |

## Project layout

| Path | Content |
|---|---|
| `core/` | Android-free logic: watchdog state machine, reconnect policy, settings defaults, audio level |
| `app/` | Android app: service, player, user interface |
| `docs/` | Specification (German), camera setup guide and camera list |
| `e2e/` | Test camera for the end-to-end tests |
| `site/` | Project site in English and German (prepared, not published yet) |

## Licence

Copyright (C) 2026 the NapReceiver contributors.

NapReceiver is free software under the
[GNU General Public License v3.0 or later](LICENSE), with an
[additional permission](LICENSE-EXCEPTION.md) under section 7 that allows the
`play` variant to be combined with Google Play libraries.

### Name and logo

The name "NapReceiver", the app icon and the store listing texts are **not**
covered by the GPL. If you distribute a modified version, please give it a
different name and icon.
