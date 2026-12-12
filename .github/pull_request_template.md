<!--
Title in Conventional Commits form, for example "fix(watchdog): detect a stalled stream".
See CONTRIBUTING.md. Pull requests are written in English.
-->

## What and why

<!-- What changes, why, and the spec identifiers it touches (for example F22, N4). Closes #... -->

## How it was tested

<!-- Unit tests, end-to-end tests, and what you tried on a real phone with which camera. -->

## Checklist

- [ ] Changes to the watchdog, reconnect logic or alarm come with unit tests.
- [ ] No new dependency that is not free; no Google Play services, Firebase, analytics or advertising libraries in the `foss` variant or in shared code.
- [ ] No network access beyond the local network, no telemetry, no crash reporting to third parties.
- [ ] No credentials, addresses or camera names from a real household, also not in tests and examples.
- [ ] Credentials never appear in logs.
- [ ] All user-visible text is in resources, in English and German.
- [ ] The specification (`docs/Spezifikation.md`) is updated where behaviour changes.
- [ ] `./gradlew :core:test` and `./gradlew :app:lintFossDebug` pass locally, or I rely on the CI checks.
