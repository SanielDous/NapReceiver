# End-to-end tests

The tests in `app/src/androidTest` run the real app in an Android emulator against a test camera
(spec section 13).

- `start-camera.sh` starts MediaMTX with ffmpeg in Docker. It serves a test picture and a
  1000 Hz tone as `rtsp://tester:secret@10.0.2.2:8554/cam` (address as seen from the emulator),
  and the same tone as AAC, without a picture, at `.../aac`.
- `./gradlew :app:connectedFossDebugAndroidTest` runs the tests on a connected emulator.
- Another camera address can be passed with
  `-Pandroid.testInstrumentationRunnerArguments.cameraUrl=rtsp://...`.

The pipeline runs both steps in three shards in parallel, each with its own emulator and test
camera. `shard-args.sh` names the classes of shards 1 and 2; shard 3 runs all others, so a new
test class lands there. Each shard keeps its results as the artifact `e2e-results-1` to
`e2e-results-3` (HTML report, JUnit XML with a logcat per test, `camera.log`); the summary of the
run lists the failed tests, written by `junit-summary.py`. The check `End-to-end tests` passes
only when all three shards passed.

The script uses Docker's host network, which works on Linux. On Docker Desktop (Windows, macOS)
host networking has to be enabled in its settings first.
