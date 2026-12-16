# Documentation

| File | Content |
|---|---|
| [Spezifikation.md](Spezifikation.md) | The specification of the app, in German. It is the authoritative description: code and documentation follow it, and it is updated when behaviour changes. |
| [camera-setup.md](camera-setup.md) | How to prepare a camera so that it works and stays private. |
| [cameras.md](cameras.md) | Tested cameras, cameras that should work, and cameras that do not. |
| [play-console.md](play-console.md) | What to enter when the app is created in the Google Play Console, field by field, with sources and the decisions left to the owner. The store texts are in [`../fastlane/metadata/android/`](../fastlane/metadata/android/). |
| [releasing.md](releasing.md) | How releases are made and the one-time set-up of the release key. |
| [design/app-icon.svg](design/app-icon.svg) | The app icon as a vector file. The app's own copy is in `app/src/main/res`. |
| [site-drafts/](site-drafts/README.md) | Unpublished drafts for the project site (legal notice with placeholders) and how to publish them. |

## Reading the specification

Requirements and decisions carry short identifiers, so that code, tests and pull requests can
refer to them (a comment like `/** F12: ... */` or `// Spec N5`).

| Prefix | Meaning | Section |
|---|---|---|
| F | Functional requirement (F1 to F40) | 5 |
| N | Non-functional requirement: reliability, battery, delay, privacy, permissions, wake lock | 6 |
| P | Question for the prototype, with the results of the device tests | 8, 8.1 |
| E | Decision | 11 |
| O | Open source and outside users | 12.1, 12.2 |
| G | Google Play specifics | 12.3 |
| M | Income and protection against copies | 12.5 |
| W | Project website | 12.6 |
| R | Releases and store listing from the pipeline | 12.7 |
| T | Requirements of the end-to-end tests | 13 |
| S | Principles of the settings | 14.1 |

Where to find things:

- **Watchdog and alarm:** section 5.6 (states, triggers, alarm, warnings), reconnects in 5.5.
- **Known limits** (what the app cannot notice): section 7.
- **End-to-end tests:** section 13; the scenarios are numbered in 13.3, the pipeline stages are
  in 13.4, and what only a real phone can show is in 13.5.
- **Settings and defaults:** section 14; basic settings in 14.2, advanced settings in 14.3.
- **Acceptance tests on a real phone:** section 9.

Sections 15, 17 and 18 are kept outside the repository, so the numbering has gaps. Section 12.4
follows 12.7.
