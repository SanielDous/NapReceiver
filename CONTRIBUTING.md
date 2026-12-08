# Contributing

Thank you for your interest in NapReceiver.

The project is in early development and the architecture is still moving.
Please open an issue before starting larger work.

## Ground rules

- **Reliability first.** A lost connection must never turn into unnoticed
  silence. Changes to the watchdog, reconnect logic or alarm need unit tests.
- **Free dependencies only.** No Google Play services, Firebase, analytics or
  advertising libraries in the `foss` variant or in shared code.
- **No network access beyond the local network.** No telemetry, no crash
  reporting to third parties.
- **No private data.** Never commit credentials, addresses or camera names
  from a real household, including in tests and examples. Use
  `rtsp://192.0.2.10:554/stream1` style documentation addresses.
- **Credentials never appear in logs.**
- **All user-visible text lives in resources**, in English and German.

## Workflow

1. Create a branch and open a pull request against `main`.
2. `./gradlew :core:test` and the CI checks must pass.
3. Keep `CHANGELOG.md` up to date for user-visible changes.

## Licence of contributions

By contributing you agree that your contribution is licensed under
`GPL-3.0-or-later` including the additional permission in
[LICENSE-EXCEPTION.md](LICENSE-EXCEPTION.md).
