# End-to-end tests

The tests in `app/src/androidTest` run the real app in an Android emulator against a test camera
(spec section 13).

- `start-camera.sh` starts MediaMTX with ffmpeg in Docker. It serves a test picture and a
  1000 Hz tone as `rtsp://tester:secret@10.0.2.2:8554/cam` (address as seen from the emulator),
  and the same tone as AAC, without a picture, at `.../aac`, a larger picture without sound at
  `.../silent`, and the picture with a sound track of digital silence (a quiet room) at `.../quiet`.
  The paths `.../format-...` send the tone in one sound format each beside an H.264 picture (and
  `format-h265...` an H.265 picture beside G.711) for `StreamFormatsE2eTest`; they start only when a
  test asks for them, so they cost the other tests nothing.
- `./gradlew :app:connectedFossDebugAndroidTest` runs the tests on a connected emulator.
- Another camera address can be passed with
  `-Pandroid.testInstrumentationRunnerArguments.cameraUrl=rtsp://...`.

The pipeline runs both steps in eight shards in parallel, each with its own emulator and test
camera. `shard-args.sh` names the classes of shards 1 to 5, 7 and 8; shard 6 runs all others, so a new
test class lands there. Each shard keeps its results as the artifact `e2e-results-1` to
`e2e-results-8` (HTML report, JUnit XML with a logcat per test, `camera.log`); the summary of the
run lists the failed tests, written by `junit-summary.py`. That script also judges the shard: a
failed test, a run that broke off or a test class without a result fails it, even when Gradle
reports success (it does when the emulator is gone before the first test). A skipped test fails its shard unless
`expected-skips.txt` names it with its reason (issue #183): an assumption that stops holding on the
emulator must not switch a test off unseen. What the pipeline's emulator (API 36) must provide, a
test asks with `assumeOnPhonesRequireOnThePipeline`: a failure there, a skip on other devices.
A shard whose tests take more than 1140 s (19 minutes, about 23 on the clock of its 30-minute job)
fails as well (`junit-summary.py --budget`): rebalance `shard-args.sh` with the times of that run.
`test_shard_args.py` (job "CI scripts") checks that every test class runs in exactly one shard, that `ci.yml` and the nightly run start them all,
and that a file holds one test class of its name. The
check `End-to-end tests` passes only when all eight shards passed, or when they were skipped because
the pull request changes
nothing they test (only documentation, the site or the store texts, for example; the rules are in
`.github/ci/changes.sh`, their cases in `.github/ci/test.sh`).

Beside the shards, the job `Release build smoke` of `ci.yml` builds the release build of the
`play` variant, as it goes to Google Play, and runs `ReleaseSmokeTest` in it: a camera entered by
hand and checked, monitoring started, the test tone arrives, stop. `release-smoke.gradle` builds
the test APK against the release build instead of the debug build; the job signs both with the
public debug key of the repository through the `NAPRECEIVER_KEY*` variables, so no secret is
involved. R8 shrinks and renames the release build, so a test APK would not find the app's classes:
`release-tests.sh` lets R8 list what the test APK uses and keeps just that, on top of the app's own
rules, in the build the test runs in. It also builds the APK exactly as it ships; the job checks that
one, installs it and looks from outside whether its first screen comes (`lifecycle.sh`, case `open`). Its
alarm, its restarts and an update to it are tested by blocks 8 and 9 of the big run.
In every other run the class is skipped. It is needed whenever the shards are, and
"CI result" fails with it.

Pull requests and the nightly run share the steps before the emulator starts (Java, Gradle, the
build and the test camera) in the composite action `.github/actions/e2e-prepare`.

Once the emulator runs, `quiet-emulator.sh` switches off the Google app and Settings Intelligence
of the emulator image. Now and then they made Settings search for Wi-Fi networks for about 4 s;
the virtual Wi-Fi then stalled the camera's stream, and the sparse AAC sound got nothing for 5 to
6 s, an outage in tests that expect none. It also switches "Do not disturb" off, in case a test
that switched it on (`DeviceNotesE2eTest`) died before its teardown. And it keeps the emulator from
scanning for Wi-Fi networks while it is connected (location off, and a setting of its Wi-Fi service that switches off
Android's search for a better Wi-Fi), because a scan can lose a packet on the virtual Wi-Fi; the
script says why and how, and warns where an image refuses.

`IdlePhoneE2eTest` switches location off while it runs, for the same reason: with location on,
Doze passes through a step that asks for a location and so for a Wi-Fi scan, and on the API 33
image the scan loses a segment of the camera's stream, so no sound reaches the app for 1.2 to 2 s
(Doze trial 10 of the big run; the evidence is in the test's comment). Whether a scan on a real
Wi-Fi interrupts the sound is a device test (spec 13.5). The test keeps the app off the Doze
allow-list, though the set-up's battery step leads a user onto it: a phone without that exemption
is the harder case, and the allow-list changed nothing about the gap.

## Waits of the player

Tests that want the sound to play on read the player's waits (state 2) from the detailed log,
through `WaitSpan` in `PlayerWaits.kt`. For each wait it names the renderer that Media3 last
reported as not ready before it.

- Where a stream starts or changes (a decoder set up, the picture's surface gone or back, the
  return to the app), N8 allows an interruption under 1 s.
- `assertVideoNeverHeldTheSound` in `NotificationPictureE2eTest` tolerates only one kind of wait:
  a wait under 1 s whose named cause is the audio renderer. That is the emulator's audio stall
  (AudioTrack `device stall time corrected`, the HAL's `pcm_writei failed`; see #288). Anything
  else fails: a wait of 1 s or more, any report of the video renderer as not ready, a wait with
  the video named, and a wait with no renderer named.
- In `aVideoRendererThatIsNotReadyNeverHoldsTheSoundInTheBackground` (both spans) and in the other
  waits of `theFirstWaitForTheVideoEndsThePicture`, nothing happens at a decoder or at the
  picture's surface. N8 does not cover them, and by N8 any interruption there is a defect. The
  tolerance of the audio renderer's short wait rests there on a decision taken for PR #287, not
  on N8. Once the emulator's audio path runs without driver errors (#288), it can be tightened.
- A failure lists every wait with its renderers and the audio device's stall lines in logcat
  during the span.

## A test run that ends with "Process crashed"

One cause is the app itself: when Android's decoders get stuck in the process (issue #316), the app
ends its own process once monitoring is off and the app is left, and the instrumentation with it.
Before, the tests after it failed one by one. The app's log says "playback wedged".

## The emulator's audio path

Every emulator of the tests (the shards and the release smoke test in `ci.yml`, the audible-sound
block, the big run) starts with the same audio path: `emulator-audio.sh` starts PulseAudio on the
runner with a null sink as the speaker and a virtual display, and sets `EMULATOR_OPTIONS`, the
action's default options without `-noaudio` and `-no-window`.

- The sound server does not remove the driver errors of the API 35 and 36 images ("pcm_writei
  failed ... I/O error" in logcat). Per job of three runs, shards 1/2/3/4 and the release smoke
  test: 1736/1546/3226/1324 and 100 (CI 51268465538), 2033/5513/2236/2176 and 65 (CI 51296566536).
  The images of API 33 and 37.2 showed none.
- The errors sit below Android, in the emulator's sound device (virtio-snd). The app's AudioTrack
  never ran dry; it reports a stall ("device stall time corrected"), and Media3's audio renderer
  is "not ready" for a moment (see "Waits of the player").
- Images that report the player's position late, for which a run passes the instrumentation
  argument `positionReportedLate=true`: **API 33** (issue #348, variant A). There, by ear, the
  sound reached the speaker flat 0.74 to 0.92 s after the camera, and the reported position fell
  0.41 ms further behind per second of the emulator's uptime (run 51579623294). Beside that, a lag
  read from the position is larger in later repeats on the same emulator (big run 51523643807:
  238, 1881 and 2737 ms in three repeats of
  `NotificationPictureE2eTest.aDecoderWithoutVideoAtTheReturn…`; trial 407 alike on two
  emulators). The drift does not account for the step within one session (307 to 2737 ms in 26 s,
  at the video decoder's return); it is unexplained, and it was read through the media
  controller's estimated position, so it may be the estimate's error at a decoder change. With the
  argument, that test waits up to 10 s instead of 5 s for the returning picture, which follows the
  reported position (the largest lag measured at a return was 3.15 s, probe run 51443274695, plus
  up to 2 s for the next key frame). With the argument, too, `LiveLag` reads the sound that waits
  before the level tap (#309: what the app catches up, N3 "nur Ton, der vor der Ausgabe wartet")
  and adds the size of the audio track's buffer after the tap, as the session's sink reports it
  (debug builds; 4000 frames of 8 kHz, about 500 ms, on API 33 in big run 51656579230), instead of
  reading the position. The track holds at most its size, so the figure counts no less than the
  lag read from the position on the other images (the tap's own figure can be below zero, -81 ms
  there, where the camera delivered ahead), and every assertion on the lag
  (`NotificationPictureE2eTest`'s start and "at most 2 s after the picture's return",
  `ShortHoldE2eTest`'s held sound and its controlling hold) applies there too; the station lines
  log the player, the controller and the tap side by side. The owner decided so on 24.12.2026
  (issue #348); the other images keep the bound by the position. Every other assertion stays. A
  release build cannot read the track's size (its probe is a stub), so on such an image the
  test is skipped (`LiveLag.trackBufferMs`; block 10 of the big run on API 33, `allowed-skips.txt`).
  The big run's `suite.sh` passes the argument from `e2e/big-run/images.txt` (`position-late 33`). This list is the one place for such images.
- What the path brings, as measured: every emulator has the same audio path as the audible-sound
  block, which needs it to hear the speaker, and after each run `audio-driver-errors.py` counts
  the driver errors in the job summary. Elsewhere it only reports until three full runs in a row
  have shown none; the audible-sound block judges them itself (below). Fewer flaky player tests
  are not shown.
- It costs no measurable time: the shards took 1060 to 1199 s with it (the two CIs above) and
  1103 to 1335 s without (six CIs of other pull requests on the same day, 51284818588 to
  51305855715); the release smoke test 340 and 361 s against 261 to 367 s.
- Its packages come from the runners' apt mirror, which sometimes crawls (25 KB/s, single
  packages stalling for minutes; the release smoke test of run 51404730916 hit its job limit
  after 22 minutes in this step, and no test ran). So the step downloads as little as it can:
  `pulseaudio` depends on `libasound2-plugins`, which pulls in FFmpeg's codecs (about 30 of the
  40 MB). Nothing of the path uses ALSA (QEMU talks to PulseAudio itself, `host-ear.py` records
  with `parec`), so an empty package that provides `libasound2-plugins` stands in for it. apt
  retries a stalled download (`Acquire::Retries=3`, `Acquire::http::Timeout=30`), and the step
  has a limit of 6 minutes. A mirror that crawls steadily (20 to 30 KB/s, so that no retry starts)
  still ran out of those 6 minutes in 3 of about 510 jobs with the step over the last 148 runs of
  CI, the audible block and the big run (CI 51520229647 and 51546370916, big run 51456837247). So the downloaded `.deb` files are cached with
  `actions/cache`, keyed on the runner image (`ImageOS`, `ImageVersion`) and on
  `emulator-audio.sh`: with the cache the step installs them without the mirror
  (`EMULATOR_AUDIO_DEBS`, `dpkg -i` of exactly those files; `apt-get` would resolve them against
  the image's older package lists and download anyway), and only the first job of a new image
  downloads them. A job whose cached files do not suffice says so in a warning, "Audio packages
  from the mirror", and downloads as before. When it fails, `emulator-audio-failed.sh` names the job's failure in
  an annotation and the job summary: "environment: the apt mirror was too slow ..." while the
  packages were not yet in place, otherwise a failed audio setup. The job stays red: no test ran.

## The alarm screen over the lock screen

`AlarmScreenE2eTest` lets Android open the alarm screen over the dark, locked phone and
acknowledges it there. `AlarmScreenCloseE2eTest` (issue #350) does the same six times in a
row and ends each alarm in one of three ways: before the screen is even created (four tries; the
first is the first alarm screen of the test, the others come with a warm process), with the
notification's acknowledge 500 ms after the screen resumed, and by opening the way to the camera as
the screen resumes; the alarm falls silent some seconds later, when the camera is back. For the early tries the test clears `MonitorMode.alarmSounding` in the callback
before `onCreate` and sends the acknowledge: the service's command alone reaches the main thread
behind the launch and may come after the first frame, and then the try would not test the case.
That the service took the acknowledge is read from its log line "alarm acknowledged".

Each try records the first draw of the screen's window (an `OnDrawListener`: the start of the first
draw pass on the main thread, not the frame the system counts as shown), whether the alarm
was silent and the screen already finishing then, and when the screen paused and was destroyed;
"finishing seen" is read every 5 ms on the busy main thread and comes a little late. A try fails
when the screen was finished before its first draw, when an early try's alarm still sounded at the
first draw (the case was not tested), or when the screen is not gone 4 s after the silence without
unlocking. The logcat lines (tag `AlarmScreenCloseE2eTest`) list every try.

Why: in run 51588141339 a test's own `finish()` about 50 ms after the resume, before the first
frame, stayed without effect until the phone was unlocked. Why it hung is not known, and that is
the only sample. The app finishes the screen by itself only in its loop. Until issue #425 the loop's
first check came with the first composition. In run 51621972965 that earliest close came 36 to 100 ms after the first draw
began (360 ms in the cold first try), within some tens of ms of the system's `Displayed`, once
before `Displayed` was logged at all, and before or while the lock screen moved aside; the screen
closed in four of four tries. So "after `Displayed`" is not the boundary. We took that to mean that
the app never closes the screen before its first draw. It could: in big run 53105396451 (API 33)
`finish()` came up to 9 ms before the first draw began, in one of 140 tries over five runs. That
screen closed as well. Since then the loop waits for the first draw (`FirstDraw`), at most 1 s, so
that a window that never draws closes too.

`AlarmScreenFirstDrawTest` (issue #425) makes the order certain instead of likely: it cancels the
draws of the screen's window for at least 200 ms and three passes, so that whatever the composition
started has run, and expects the screen not to be finishing before it may draw. It does so for an alarm that is
over and for the notice that monitoring ended (F41), and checks that a window that never draws
closes by the limit and that "Acknowledge" closes the screen at once during the wait. It needs no
camera. The fault `alarm-screen-closes-at-once` of the big run takes the wait away.

## Screens: sizes, fonts, languages

`ScreenMatrixTest` (issue #264) shows every screen of the app with made-up states (no camera, no
network) and checks each with `ScreenChecks`: no text cut off, broken inside a word, overlapped or
standing half behind a pinned button (the bottom of the home screen); the safety notes, the state
and "Acknowledge alarm" in view or reachable by scrolling; touch targets of at least 48 x 48 dp;
a label for TalkBack on whatever can be tapped. All findings of one configuration are listed
together in one failure. `SetupPicturesTest` and `CameraPicturesTest` run the same checks on each
picture they take.

The screens: the home screen without a camera, off, connecting, connected, interrupted, during an
alarm and a test alarm, with the notice that monitoring ended, with the notes about the phone
("Do not disturb" would silence the alarm, sound on Bluetooth, the media volume at zero under "Do
not disturb", #284), and its choice of the camera; the
checks before the start with every problem; the alarm screen (also of the test alarm); every page
of the setup, also with the test alarm sounding; the list of cameras, also locked during an alarm;
the assistant's pages find, sign in and check; the camera search and the choice of streams; the
page of a stored camera, also locked while monitoring runs; the list of the settings, each of its
pages with "Advanced" open, and its safety note; the log.

The matrix is the eight languages, the font scales 1.0, 1.3 and 2.0, and seven windows:
`phone-small` 320x640, `phone` 411x891, `store-phone` 411x731 (the phone of the store pictures),
`foldable-outer` 360x800, `foldable-inner` 673x841, `tablet-landscape` 1280x800 and
`tablet-upright` 800x1280 dp. The pipeline has one emulator, an upright phone: each window is
simulated in a box of that size at a density that fits it on the emulator, with the bars of a
phone (24 dp at the top, 48 dp at the bottom); dialogs keep the width of the emulator's window.

- In every pull request (shard 6) the class runs a sample only, without arguments: the home
  screen during an alarm on the store phone in Spanish and German at font scale 1.0; the home
  screen in Spanish on the small phone at 1.3 drawn as before PR 282, without the room the picture
  makes and without the fade (the counter-proof: the check must find the safety note behind the
  buttons there); the alarm screen and the safety note of the setup on the small phone in French
  at 2.0; a page of the settings; a tablet; the notes about the phone of #284 in German at 2.0 and Polish at 1.3 on the small
  phone, with the check before the start; and the home screen during an alarm on the small phone
  at 1.3 and 2.0 in all eight languages, where the safety note is reached only by scrolling (the
  logcat line `at rest:` of `ScreenChecks` says how many of its lines stand in view). On the
  home screen the check also expects the fade `home_more_below` exactly while more is below.
- `-Pandroid.testInstrumentationRunnerArguments.screens=all` runs the whole matrix: one test per
  language, window and font scale (168), each with every screen. Block 6 ("screens") of the big run
  (PR #275) runs it, with this argument and the class.
- A slice, to prove a finding cheaply: `screensLanguages=es,it`, `screensSizes=store-phone`,
  `screensFonts=1.0` and `screensCases=home-alarm` (ids in `ScreenMatrixTest.Case`), each a
  comma-separated list; any of them alone runs the matrix narrowed to it. For example
  `./gradlew :app:connectedFossDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.sanieldous.napreceiver.ScreenMatrixTest -Pandroid.testInstrumentationRunnerArguments.screensLanguages=es,it -Pandroid.testInstrumentationRunnerArguments.screensCases=home-alarm`.

## Audible sound

Every other test reads the app's own level meter and flags, which sit in front of the player's
volume, the stream volumes and Android's mixer. `AudibleSoundE2eTest` listens at the emulator's
speaker instead (`.github/workflows/audible-sound.yml`; by hand on any branch, called by another
workflow with `workflow_call`, or on a pull request that changes this block):

- It runs on API 37.2 (the input `api` picks another). The block proves the app's audible path,
  not every Android version's sound driver: the emulator's audio driver of the API 35 and 36
  images failed hundreds to thousands of writes per run ("pcm_writei failed ... I/O error"; the
  guest's virtio-snd device then plays nothing until the stream closes), the images of API 33 and
  37.2 none (runs 51270493699, 51273484357, 51278318087 and 51283076681 of #285, December 2026).
  The app's own log showed no underrun at those breaks ("sound output ran dry"): the loss was
  below Android's mixer, not in the app's player. Of the two clean images 37.2 is the steady one:
  the alarm's loop restart stayed at 0.5 to 0.6 s over three runs, while on API 33 it grew from
  run to run (0.6, 1.0, 1.5 s in 51283076681). API 33, the oldest version the app supports, can
  join as a second image once that growth is understood; `audio-objects.sh` keeps Android's audio
  objects after each run for it.
- `host-ear-setup.sh` sets up the audio path above, whose null sink `ear` is the emulator's
  speaker, and starts `host-ear.py`, which records the monitor of `ear` and answers
  the tests on 10.0.2.2:8766 with the level of what it heard, the level of the 1000 Hz test tone
  and of 1500 Hz as a control.
- The emulator starts without `-noaudio` and without `-no-window`: with `-no-window` it runs its
  headless QEMU, which has no PulseAudio ("Could not init `pa' audio driver"). `-qt-hide-window`
  keeps the window hidden.
- `host-ear-priority.sh` gives the sound threads of QEMU (`threaded-ml`) and of PulseAudio
  real-time priority once the emulator runs. Without it the emulator's audio driver failed under
  load, mostly while the camera's picture was decoded ("pcm_writei failed ... I/O error" in
  logcat), and the speaker stayed silent until the stream closed.
- Before the class and before each test a tone of the test itself must be heard steadily without
  a driver error, so that a silence in a test is the app's. A failure names the driver errors
  seen meanwhile.
- Once the driver fails, the guest's sound device plays nothing until Android closes the stream
  (3 s without sound); the ear then hears the open stream's silence, about -100 dBFS. When the ear
  misses a sound (a tone, the alarm) and the driver failed writes inside that listening span, the
  test fails with `HostAudioBroken`, "Host audio broken: ...": the instrument's failure. A sound
  missed without a driver error in its span, and any other failure, is a finding about the app
  and is never relabelled. Sound where silence was expected counts as host audio only if the
  driver's errors began before that span and went on into it (a broken device lets out stale
  sound late); errors that begin only inside it leave the failure the app's (`HostAudioSpans`).
- The app's own log shows no underrun ("sound output ran dry") at these breaks: the loss is below
  Android's mixer, in the guest's sound device, not in the app's player.
- The alarm plays as a looping `Ringtone`, a `MediaPlayer`: the phone's alarm sound (on the
  emulator about 1 s of beep in a 1.9 s file) and then the player's restart of the loop, 0.7 to
  1.6 s on the emulator. The ear hears beep, gap, beep, with gaps of up to about 2.5 s (run
  51273484357). Because of Android's looping player the alarm tests therefore ask for a loud
  quarter second at least every 3.5 s, over 11 s (at least three loops), not for sound all
  through (`AlarmGaps.MAX_GAP_MS`, checked by `AlarmGapsTest`). The loop pauses are a known limit
  of the platform player: by the owner's decision (issue #292) the alarm stays on Android's
  `Ringtone` player. The job summary shows the longest gap of each alarm test and the player's loop
  restarts from the logcat; the rest of a gap is the file's own silence. "Quieter at the lowest
  alarm volume" compares the loudest quarter seconds (the beeps), at least 10 dB apart, from the
  first beep heard at the new volume on: on this path the level changes only at the next loop of
  Android's looping player, and Android applies a stream volume to the mixer after
  `getStreamVolume` reports it, on the emulator once about 3 s later (run 51292419061). The new
  level must be heard within 10 s (`VOLUME_EFFECT_MS`; the same limit of the platform
  player, issue #292), and the summary shows the time it took in each run.
- Measured in the first green run with these rules (51278318087, API 37.2): longest alarm gap
  1250 ms, loop restarts 0.50 to 0.61 s; at full alarm volume an 11 s rms of -26.9 dBFS and a
  loudest quarter of -21.1 dBFS, at alarm volume 1 -56.6 and -50.8 dBFS: about 30 dB apart.
- The tests reach the ear through the emulator's network to the host. Only the connection is
  tried again, up to three times of 5 s (`EarConnection`, checked by `EarConnectionTest`); a
  request is never repeated, and until one is sent nothing is measured. The summary counts the
  further tries. When no try answers, the test fails with `EarUnreachable`, "Harness: ear
  unreachable: ...": nothing was measured, so it says nothing about the app.
- `host-ear-report.py` splits the driver's errors of each run by when they came (while the ear
  listened, at a stream's close, which is expected, or other) and gives the verdict. When every
  failure was one of the environment ("Host audio broken" or "Harness: ear unreachable"), the
  workflow boots a fresh emulator and runs the class once more (an environment retry; the summary
  says "The emulator broke N times ..., repeated on a fresh emulator"); the job is green only if
  that repeat is clean. Two broken emulators in a row
  are red, and a failure of the app is never repeated. A run whose tests passed may have at most
  3 x 62 driver errors (62: the worst passing run measured, run 1 of 51259374259); more fails the
  job, so that a worse driver shows.
- QEMU's PulseAudio voice has a buffer of 8192 samples. The emulator has four CPUs on API 35
  and 36, where with two the driver broke more often, and three on the clean images (33, 37.2):
  with four of the runner's four the host was about 95 % busy and the ear once unreachable (see
  the comment in the workflow).
- `host-ear-watch.sh` keeps the emulator's kernel log (`ear/dmesg.txt`), the runner's load
  (`ear/vmstat.txt`) and the busiest processes and QEMU threads (`ear/top*.txt`) of the run.
- The tests: the G.711 and the AAC camera's tone heard while connected and nothing after the
  stop; the app's mute silences the speaker and unmute brings the tone back; the alarm of an
  outage heard with no gap over the bound above until acknowledged and then nothing; at a media
  volume of zero no camera but the alarm, which is much quieter at the lowest alarm volume step (alarm stream).
- They run only with the instrumentation argument `audibleSound=true`; in the shards they are
  skipped. The artifact `audible-results` holds the recording (`ear/heard.wav`) and its marks.

## Big run

`big-run/` holds the big emulator run, `.github/workflows/big-run.yml`: weekly on `main` and by hand
on any branch, in blocks: 1 `versions` (the whole suite on Android 13, 15, 16 and 17), 2 `soak`
(two hours), 3 `lifecycle` (real process death, reboot, update, Doze), 4 `network` (every network
fault), 5 `cameras` (formats, rtsps, several cameras, the camera variety), 6 `screens` (every screen
in every language, font scale and window), 7 `audible` (the sound heard), 8 `release` (the suite
against the release build, as far as it needs no switch for tests), 9 `shipped` (the APK as it ships,
from outside), 10 `switches` (the rest of the suite on a build with R8), 11 `hotspot` (a camera in the phone's own
hotspot, on Android 17), and `counter-proof` (builds broken on purpose). The table of
[big-run/README.md](big-run/README.md) says which test classes each block runs. Each test runs
three times (the soak, block 10 and the counter-proof once); a flaky or unexpectedly skipped test fails it. To
run it on a branch before a merge:

```sh
gh workflow run big-run.yml --ref <branch>                                # every block
gh workflow run big-run.yml --ref <branch> -f blocks=versions -f apis=37.2 -f repeats=1
```

It runs at most 11 jobs at once and block 7 (input `parallel`), so that a pull request keeps its 8 runners (GitHub gives the repository 20);
start one big run at a time and cancel one you no longer need. How it works, how to read its
verdict and how to add a block: [big-run/README.md](big-run/README.md).

A native crash of the app is always red, never a known failure: the app died. The report names it
"native crash of the app" with the signal, the thread and the top frames. One signature is known,
issue 336: `SIGSEGV in ExoPlayer:Playb at memmove <- GetByteArrayRegion <- DirectByteBuffer.put <-
SampleDataQueue.readData`, about 1 ms after `Codec reported err … actionCode 0` of a video decoder
that fails (a race in Android's MediaCodec, androidx/media#3650). Seen once in two full runs, on API
36 with H.265. If it shows up, add the run to issue 336 rather than opening a new one.
Since #407 the app copies a sample into its own memory first (`StagedInput`) and into the decoder's
buffer only when queueing. What remains is a crash with `StagedInput.fill` among the frames, far rarer,
and red as well. The old frames in the video of monitoring would mean that this copy is bypassed.
The signal line and the tombstone are matched by the crashed process's pid, so two crashes at once
stay apart; a fatal signal whose tombstone is missing is red as "fatal signal in pid N, process
unknown".

### Images that report their play position late

On the API 33 image (r17, emulator 37.3.10) the position that Android's `AudioTrack` reports falls
behind what the speaker plays, by an offset that grows with the emulator's uptime, about 0.4 ms per
second; the real delay to the speaker stays flat. Measured in run 51579623294 (issue #348): a plain
`AudioTrack` of the test itself reported its play head 88 ms ahead of its timestamp at 113 s of
uptime, 395 ms at 721 s, 624 ms at 1353 s and 862 ms at 1984 s, steady within each minute and back
at 85 to 88 ms after every fresh boot. The host's ear meanwhile heard the test's bursts at the
speaker 680 to 760 ms after they were written, from 720 to 2040 s of uptime alike, and the app's
sound 720 to 1000 ms after the relay held the stream, while the lag the player reported went from
706 to 1250 ms. The emulator never slept (its awake time equalled its uptime). So on that image a
lag computed from the player's position grows by itself, while the sound is on time.

By the owner's decision (issue #348, variant A) the big run passes the instrumentation argument
`positionReportedLate=true` on the images that `big-run/images.txt` lists as `position-late`,
today API 33 only; `big-run/suite.sh` reads that list. Tests that measure the sound's lag through
`LiveLag` (#309) then take the sound still waiting before the level tap plus the size of the
audio track's buffer (`LiveLag.measureMs`) instead of the player's position, and `NotificationPictureE2eTest` gives the picture's return a
longer wait. A new image is measured
again before its line stays or goes.

Where the position cannot be trusted, the ear checks the real delay instead: `EarDelayProbeTest`
(app/src/androidTestBigRun) runs first in shard 1 of the versions block on every Android version,
`EarDelayProbeLastTest` last in the same job, on the same emulator, in each of its three runs. The
job starts `host-ear.py` (`--no-recording`; plan.py sets `ear` for it). The probe lets the app play
the test camera, waits 15 s, marks the moment the relay holds the stream for 2.3 s and asks the ear
when the camera's tone stopped at the speaker (`tonestop`): that is when the sound the app held
has played out, the real delay from the stream to the speaker. It must be at most 2 s: the
specification allows the sound 2 s behind the camera, twice the most measured above (1000 ms).
Only the first hold of a session counts; later holds in run 51579623294 heard no gap. When the
emulator's audio driver fails writes during the probe ("pcm_writei failed", the speaker then plays
nothing) the probe measures nothing, tries once more in a new session, and skips if that measured
nothing either. A measurement is never repeated. The API 35 and 36 images do that now and then, most
in the first minutes after boot, so there a skip beside measured runs is allowed ("at times:" in
`big-run/allowed-skips.txt`); on 33 or 37.2 such a skip is red like any other. In the first trial
(51600394062, the three runs of shard 1, early and late) the ear heard the tone stop 640 to 1020 ms
after the hold began on API 33 (from 123 to 2904 s of uptime, no growth), 680 to 800 ms on 37.2,
and 660 to 760 ms on 35 and 36 where it measured (it skipped 2 of 6 probes on each).

Every probe so far, in ms from the hold to the tone's stop at the speaker, with the emulator's uptime
(≈: uptime taken from the ear's clock, the probe's log line was missing); "first" is the first
probe after boot. A skip names its driver errors.

| Run | API | Run of the job | Early probe (uptime) | Late probe (uptime) |
|---|---|---|---|---|
| 51600394062 | 33 | 1 (first) | 1020 (123 s) | 720 (1027 s) |
| 51600394062 | 33 | 2 | 800 (1061 s) | 640 (1966 s) |
| 51600394062 | 33 | 3 | 640 (2000 s) | 820 (2904 s) |
| 51600394062 | 35 | 1 (first) | skipped, 78 errors (91 s) | skipped, 7 errors, heard 760 (966 s) |
| 51600394062 | 35 | 2 | 700 (994 s) | 700 (1866 s) |
| 51600394062 | 35 | 3 | 660 (1893 s) | 700 (2763 s) |
| 51600394062 | 36 | 1 (first) | skipped (≈120 s) | 700 (1036 s) |
| 51600394062 | 36 | 2 | 740 (≈1066 s) | skipped, 79 errors (1968 s) |
| 51600394062 | 36 | 3 | 760 (≈1998 s) | 760 (2896 s) |
| 51600394062 | 37.2 | 1 (first) | 740 (≈116 s) | 680 (1095 s) |
| 51600394062 | 37.2 | 2 | 800 (≈1128 s) | 740 (2096 s) |
| 51600394062 | 37.2 | 3 | 720 (≈2130 s) | 760 (3090 s) |
| 51618625443 | 33 | 1 (first) | **2100** (89 s), red | 720 (948 s) |
| 51618625443 | 35 | 1 (first) | 720 (97 s) | 1420 (940 s) |
| 51618625443 | 36 | 1 (first) | 1900 (≈110 s) | 760 (967 s) |
| 51618625443 | 37.2 | 1 (first) | 1840 (≈102 s) | 1040 (1021 s) |

The early probes of run 51618625443 on 36 and 37.2 come from the ear's own marks (logcat had
rolled over); their uptime is reckoned back from the late probe.
The 2100 ms right after boot (run 51618625443, without #304) had its cause found once the probe
also logged, just before the hold, what the player holds (the controller's position, buffered
position and the time it holds ahead, the level meter's buffers), the output's own figures from
`dumpsys media.audio_flinger` (latency, frame counts, the track rows) and `/proc/loadavg`. Main
before #304 let the sound wait for the first picture: sound queued in the app before the start,
and the session began 1 to 2 s behind, worked off only slowly. #304 (the sound starts without
waiting for the picture) removed it. The output's part stayed about the same.

| Probe, about 15 s into the session | Main before #304 (run 51655720034) | With #304 (run 51644298315) |
|---|---|---|
| API 33, early (uptime 86 / 80 s) | **1600 ms**; player 1237 ms ahead; track latency 587 ms | 580 ms; player 202 ms ahead; track latency 498 ms |
| API 35, early (uptime 121 / 99 s) | **2200 ms**, red; player 1931 ms ahead; track latency 590 ms | 800 ms; player 462 ms ahead; track latency 522 ms |
| API 36, early | skipped (no tone before the hold) | skipped (no tone before the hold) |
| API 37.2, early | 1220 ms | 700 ms |
| API 33, late (≈930 / 967 s) | 1400 ms (player 3408 ms ahead, reported late on this image) | 720 ms (player 2427 ms ahead, reported late) |
| API 35, late | skipped, 80 driver errors | 720 ms; player 334 ms ahead |
| API 36, late | 740 ms; player 359 ms ahead | 680 ms; player 284 ms ahead |
| API 37.2, late | 680 ms; player 379 ms ahead | 740 ms; player 328 ms ahead |

The first run after each boot, early / late probe in ms, over more boots ("skip": the driver failed,
nothing measured). Main before #304: boot 1 run 51655720034, boots 2 and 3 run 51775453545 (base
8946ec8a). With #304: run 51644298315 and run 51656579230 (#309 on main with #304, first of three
runs).

| Android | Before #304, boot 1 | boot 2 | boot 3 | With #304, boot 1 | boot 2 |
|---|---|---|---|---|---|
| 33 | **1600** / 1400 | 960 / 940 | 1000 / 800 | 580 / 720 | 780 / 760 |
| 35 | **2200** red / skip | 900 / skip | skip / skip | 800 / 720 | skip / skip |
| 36 | skip / 740 | 760 / 1180 | **2120** red / skip | skip / 680 | 780 / skip |
| 37.2 | 1220 / 680 | **1880** / 980 | 1060 / 960 | 700 / 740 | 940 / 700 |

Before #304 the early probe reached 1.6 to 2.2 s in four of eleven measured probes, each time with
the player 1.2 to 1.9 s ahead; with #304 no early probe was over 940 ms. The load right after boot
was 10 to 16 on both sides. The bound stays at 2 s, with no retry; a settle rule for the early probe
would be the owner's decision.

What the probe measures: since review round 4 of #275 it first waits until the speaker plays the
test's own tone steadily and starts the app while that tone still holds the output open, so the
app's sound goes into an output that is already open and working. A cold output (the first sound
after the output went to standby) is not what this probe measures; it measures how far the app's
sound is behind once it plays.

Cost: each probe takes about half a minute (the start, 15 s of settling, the hold and the stop),
two per run, so about 3 minutes for the three runs of that job on each Android version, 12 runner
minutes a big run. The ear keeps no whole recording, only each probe's stretch of about 4 s
(`ear/tonestop-<n>.wav`, about 140 kB) and its marks: under 1 MB per job.


## A failing video decoder

`FailedDecoderCrashE2eTest` (issue #336) runs one of its two tests in the shards. The other,
`queueingWhileTheDecoderFails`, measures how often a failing video decoder still ends the app; it
crashes now and then by design and runs only by hand, with these two arguments of Gradle:

```
-Pandroid.testInstrumentationRunnerArguments.class=io.github.sanieldous.napreceiver.FailedDecoderCrashE2eTest#queueingWhileTheDecoderFails
-Pandroid.testInstrumentationRunnerArguments.decoderFailures=2000
```

## Camera variety (block 5 of the big run)

Three classes play the cameras of a real household on the user's way through the app (spec 13.3,
scenario 31). Without an argument each runs a short sample in the pull request's shards; with the
instrumentation argument `cameraVariety=all` the full set, in block 5 of the big run.

- `CameraVarietyE2eTest`: the check of the setup, saving, monitoring with tone and picture (size
  from the player, frame rate and bit rate counted in the relay), 10 s without an outage, then
  the camera switched off and the alarm. Every start plays its sound soon after it is ready and
  connects within the detection time, without waiting for the picture (issue #280). Sample: 2K
  (2560x1440) at 15 fps, and 320x240 at 5 fps with a key frame every 4 s (the start that waited
  longest for its picture). Full set: also Full HD at 25 fps with about 6 Mbit/s, 718x404 at
  10 fps, upright 360x640 at 30 fps, sound only ("Save anyway", and the home screen says in place
  of the picture that the camera sends none), picture only (no saving at all). The pictures are
  the paths `variety-...` of `mediamtx.yml`, started when asked for.
- `CameraRestartE2eTest`: the camera restarts and comes back with another session description;
  `TrackRelay.servedPath` leads the app's requests to another path. Sample: from H.264 and G.711, AAC and H.264 change
  places and payload types with another picture size, then H.264 and AAC; and a camera that first
  sends sound only (the home screen says in place of the picture that it sends none) and comes back
  with a picture, which takes those words away. Full set: also a restart without
  the sound track (alarm, cause "The stream has no sound") and back.
- `CameraCredentialsE2eTest`: a long camera name with odd characters, and credentials with a space,
  `+ & @ : / ? # %41` and letters outside ASCII; `TrackRelay.account` plays a camera that asks for
  them (MediaMTX takes only a few characters in a password and its Basic sign-in refuses a colon).
  Sample: Digest, typed into the fields, and the whole address pasted with Basic. Full set: also a
  password of 64 characters (Media3 breaks its Basic header into two lines). The check passes, the
  camera is saved as typed, monitoring connects again by itself, and neither name nor credentials
  are in the detailed log.

`UnplayablePictureE2eTest` (in the pull request's shards) plays a picture that no decoder of the
phone takes: the emulator's images decode every picture format Media3 takes from RTSP, so the test
takes every decoder away from the picture (`MonitorService.noVideoDecoderForTests`) and expects
the words of a picture this phone cannot show in place of the picture (F8, issues #323 and #356),
„Ton ja, aber dieses Handy kann das Bild nicht zeigen“ from the camera check (F1), no hint to
another stream there (typed by hand, the camera named none), and the same sentence with the hint
to „Haupt-Stream“ from the connection test in the camera's settings. Its log names the image's
video decoders. The hint on the check page, with streams the camera named, is in `ScreenMatrixTest`
(`camera-check-unplayable`); when it shows is decided in core (`StreamChoiceTest`).

## Store screenshots

`store/` holds the camera of the store screenshots (issue #161, spec 12.7 R5a): `mediamtx.yml`
sends the drawing `scene.png` (source `scene.svg`, written by `scene.py`) in a loop with a soft steady tone, at the same
address as the test camera (`start-camera.sh store/mediamtx.yml cam`). `take-screenshots.sh`
sets Android's demo mode and runs `StoreScreenshotsTest`, which is skipped in every other run,
on a phone and on a 10-inch tablet in landscape (where the test does not turn the screen);
`take-changed.sh` keeps only the pictures whose pixels changed. The workflow is
`.github/workflows/store-screenshots.yml`; how to run it is in `docs/releasing.md`.

## Nightly run

`.github/workflows/nightly.yml` runs every night on `main`, and can be started by hand there. It
runs the whole suite on API 36, the version of the pull requests, every night, also when `main` did
not change: repeated nights are how flaky tests show. It runs in the same shards as the pull
requests (`nightly-plan.sh` counts those of `shard-args.sh`). Each shard runs its tests three times
in a row on one emulator (`repeat-tests.sh`); the results of run k land in `rep-k`, kept as the
artifact `nightly-results-<api>-shard-<n>`. `junit-summary.py --repeats` lists the tests that failed
in every run apart from the flaky ones that failed in some runs only, per shard and for the whole
night. A red night opens the issue "Nightly tests failing" (label `nightly`) or adds a comment to
the open one; the next green night closes it (`nightly-issue.sh`, which with `--dry-run` only says
what it would do). The other Android versions (33, 35 and 37, the `targetSdk`, on its image 37.2) run in block 1 of
the weekly big run (see above), which replaced the weekly night with API 37.0. The summary also
says whether Docker Hub has a newer test camera image (`camera-image-check.py`); the pinned image
changes only by hand.

`python3 -I e2e/test_junit_summary.py` checks the summary script on sample results; the nightly
run starts with it. The nightly summary fails on an unexpected skip as well.

### When adb loses the emulator

"Test run failed to complete" with `adb: device offline` in the log means that the run lost the
emulator (issue #413). The artifact then says which part went (`keep-connection-logs.sh`): in
`rep-k` the emulator's log after the failed run, and `device-before.txt` and `device.txt` (the same
process ids in both: the emulator ran on; both also compare the emulator's clock with the machine's),
and beside the runs the log of the adb server (`adb.log`), the load and memory of the machine every
second (`load.txt`) and `memory.txt` (what its kernel killed for want of memory, and the end of its log). The output of the emulator itself
is in the log of the job. The difference
between the two clocks is not constant (0.53 to 0.87 s within one job), so the logs tell which side
lost the connection first only if the corrected times differ by clearly more than about 0.3 s.

The shards of a pull request, the nightly run and the Gradle runs of the big run (not the soak)
repeat such a run once by themselves (`run-shard.sh`, spec T4f). This follows the owner's rule from
issue #361, that a fault of the test set-up is explained and the measurement taken again. It is not a
retry of a failed test: the whole run is repeated, at most once per job, only the results of the repeat
count, and only if `adb_drop.py` finds all of its evidence (the list is at the top of that file). A test
with a result of its own, a crash, ANR or kill of the app, a new boot, an emulator that ended or a log
that cannot be read stays red. So does a drop during a test that hung: the last start or end of a test
must lie at most 180 s before the drop (`LONGEST_TEST_SECONDS`; the slowest of about 10,500
passed tests of the nights 52496211434, 52725061410 and 52942782242 and of big runs up to 53174990127
took 132 s, `SoundLagE2eTest.aLinkTooSlowForTheStream…`).
A test slower than that needs a new limit, or a drop during it stays red. Every drop is listed with its evidence and how the repeat ended, in
green runs too; the logs and the broken-off results are in the artifact under `adb-drops/<n>/`.
After a drop between two tests, or just as one starts, Gradle says "BUILD SUCCESSFUL" although the run
broke off. So `run-shard.sh` believes a success only with results of a whole run (readable, at least
one test, no failure and no "Test run failed to complete"). Otherwise the run counts as failed, and the
same rule decides about a repeat. The script does not count the tests itself: that some are missing it
knows only from Gradle's own entry "Expected N tests, received M".

The evidence is a snapshot a few seconds after the drop; what the running test would have done later
is not seen. No result of the broken-off run counts, and every test of it has to pass in the repeat.

Before the repeat the app is removed with its data, and `reset-phone.sh` puts back what tests change:
airplane mode, Wi-Fi, Do not disturb, battery, forced idle, the volumes of media and alarm, night mode,
the lock screen and the settings listed in the script; then `quiet-emulator.sh` runs again. Not put
back: the clock, an open hotspot, the test addresses of the internet check (Android drops them by
itself) and notifications of other apps.

More than two jobs with a repeat in one nightly or big run turn that run red and open its issue
(`REPEATED_JOBS`), because so many drops are a finding. A pull request names its repeated shards as a
warning in the job "CI result". `python3 -I e2e/test_adb_drop.py` checks the rule and the script.

Every shard of a pull request, the release smoke and every nightly shard fail when Android dropped
an update of one of the app's notifications (`shed-notifications.py`, issue #370). Android drops
updates of a package that posts more than five notifications a second and logs "Package enqueue
rate is … Shedding <key>" for it, at most once in 5 s for the whole phone; a dropped update can be
a lost ring or a notification that stays wrong. Which ids do not fail the run is in
`e2e/shed-ids.txt`, which the big run reads as well: only 9001 (`UpdateBurst`) and 40
(`NotificationChannelsTest`), which tests shed on purpose. A shed of id 1, the monitoring
notification, fails the run like any other. The lines come from `watch-sheds.sh`, which records
them from the system log of the device; the logcat Gradle keeps per test is the buffer `main` only
and does not hold them. A run whose recording is not whole (nothing in it, or the recorder ended
before the tests) fails too. Because Android logs one shed in 5 s, any logged shed hides the
others in the 5 s after it. `python3 -I e2e/test_shed_notifications.py` checks the script.

`start-camera.sh` uses Docker's host network, which works on Linux. On Docker Desktop (Windows,
macOS) host networking has to be enabled in its settings first.
