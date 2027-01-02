# The big run

`.github/workflows/big-run.yml` runs the tests that are too long or too wide for every pull request
(owner's decision of 22 Dec 2026, issue #264; spec 13.4). It runs every Sunday on `main` and can be
started by hand on any branch, for example before the merge of a risky change. The pull request
checks stay as fast as they are. Before version 1.0.0 goes to production, the big run must be green
once with all blocks.

Robustness comes before breadth: each test runs several times, a test with mixed results is
**flaky** and turns the run red, a test that is skipped without being allowed turns it red, and
no test is retried. Two things are done twice, and the report names each: the class of the audible
sound once on a fresh emulator when only the emulator's audio failed (block 7, decided in issue
#264), and a step of block 3 that never began because adb had lost the emulator (`adb_was_lost` in
`lifecycle.sh`: the try ended within ten seconds, and adb or the emulator's adbd says so). A red run is a finding to fix, not to start again.

## Start it on a branch

```sh
gh workflow run big-run.yml --ref <branch>                                # all blocks, each test 3 times
gh workflow run big-run.yml --ref <branch> -f blocks=versions,lifecycle   # some blocks
gh workflow run big-run.yml --ref <branch> -f blocks=1 -f apis=37.2 -f shards=2 -f repeats=1
gh workflow run big-run.yml --ref <branch> -f blocks=counter-proof -f faults=alarm-silent
gh workflow run big-run.yml --ref <branch> -f blocks=1 -f apis=33 -f repeats=10 \
  -f tests=IdlePhoneE2eTest#inDozeTheSoundGoesOnAndTheAlarmComesOnTime  # one finding, ten times
gh run list --workflow big-run.yml --branch <branch>
```

Inputs: `blocks` (names or numbers, comma-separated, or `all`), `repeats` (default 3; the soak and
the counter-proof run once), `apis` and `shards` (narrow a block down), `faults` (some faults of the
counter-proof), `soak_minutes` (default 120), `tests` (test classes or `Class#method`, simple names:
one job per Android version runs only these instead of the shards, to check one finding many times),
`variants` (sets of test arguments separated by `;`, an empty set for the defaults: every job runs
once per set, side by side, to compare two settings in one run, for example
`-f variants=";audioOnlyInBackground=true"`; the test has to read the argument).
The plan of the run is in the summary of its job
"Plan".

### From another workflow

Another workflow can run some blocks as a job of its own, with the same inputs:

```yaml
jobs:
  lifecycle:
    uses: ./.github/workflows/big-run.yml
    with:
      blocks: lifecycle
      repeats: 1
```

The call's result is the verdict (output `result`; the called run fails when red). A called run
never writes to the issue: its job "Issue" is skipped. GitHub still checks the permissions of every
job of a called workflow when the caller starts, so the calling job grants `contents: read` and
`issues: write`. The limit of jobs at once (`parallel`) holds per call, so a caller starts one call at a time.

## Blocks

| Block | Name | What | Android | Jobs |
|---|---|---|---|---|
| 1 | `versions` | the whole suite of `app/src/androidTest`, in the shards of `e2e/shard-args.sh`; and `ScreenPictureSequencesE2eTest` (eleven ways of a user through the app in one process, the picture checked after each; #315) and the two further sessions of the short holds of #290 (`ShortHoldAllSessionsE2eTest`, kept out of the shards by `bigRunOnly` in `e2e/shard-args.sh`) in a job of their own; shard 1 also runs the ear's probe of the real delay to the speaker, first and last (`EarDelayProbeTest`, `EarDelayProbeLastTest`; see "Images that report their play position late" in `e2e/README.md`) | 33, 35, 36, 37.2 | one per version and shard, and one per version |
| 2 | `soak` | `SoakE2eTest`: two hours of monitoring in the background with the screen off, outages on a script, bounds on memory, threads, players, open files and wake locks; and one hour of the same script with the screen on and the picture in the small window (#416) | 36 | one each |
| 3 | `lifecycle` | `lifecycle.sh`: real process death, reboot, update from the last release, Doze, app standby, battery saver, driven by adb from the runner | 36 | one |
| 4 | `network` | `NetworkFaultsE2eTest` with `networkFaults=all`: every network fault on the camera's leg (scenario 11; the pull requests run three cases); `WifiWithoutInternetE2eTest` (`app/src/androidTestBigRun`, #353): monitoring and the connection test over a Wi-Fi without internet beside mobile data | 36 | one |
| 5 | `cameras` | `StreamFormatsE2eTest` (the formats of sound and picture, H.265 open GOP pinned to #280), `RtspsE2eTest`, `SeveralCamerasE2eTest`, `SeveralCamerasUiTest`, `StreamProofE2eTest`, and with `cameraVariety=all` the full set of `CameraVarietyE2eTest`, `CameraRestartE2eTest`, `CameraCredentialsE2eTest` (scenario 31; the pull requests run a sample) | 33, 36, 37.2 | one per version |
| 6 | `screens` | `ScreenMatrixTest` with `screens=all`: every screen in the eight languages, at font scales 1.0, 1.3 and 2.0, in seven windows (168 configurations; see "Screens: sizes, fonts, languages" in `e2e/README.md`; the pull requests run a sample) | 36 | one per language |
| 7 | `audible` | `AudibleSoundE2eTest` in its own workflow `audible-sound.yml` (a windowed emulator, PulseAudio on the runner; see "Audible sound" in `e2e/README.md`), called by `big-run.yml` and judged like the others | 37.2 | one |
| 8 | `release` | the suite against the release build of the `play` variant, as `ReleaseSmokeTest` of `ci.yml` (`e2e/release-tests.sh`); and the case `update-to-minified` of `lifecycle.sh`: the update from a release without R8 to the APK as it ships | 36 | one per shard, and one |
| 9 | `shipped` | the APK of the `play` variant exactly as it ships, judged from outside: the cases of `lifecycle.sh` and a soak of one hour; and on builds with R8 and rules for the tests the wedge, the alarm whose tone does not play and the audible sound (see "Block 9, the shipped APK") | 36; the deaths under an alarm also 33 and 35; the audible sound 37.2 | four on 36, one each |
| 10 | `switches` | the tests that block 8 leaves out because they need a switch for tests or the empty activity, on a build with R8 that is debuggable by its finished manifest alone (see "Block 10, the tests with switches on a build with R8"); each once | 33, 36, 37.2 | one per version and shard |
| 11 | `hotspot` | `HotspotE2eTest` (`app/src/androidTestBigRun`, #426): a camera in the phone's own hotspot, its loss and its return, the search for it and the question for its streams (#430), finding it again at another address (#436), on an emulator of its own | 37.2 | one |
| – | `counter-proof` | builds broken on purpose; each must turn tests red | 36 | one per fault and target |

A block that needs a runner set up differently can be a workflow of its own with
`workflow_call`, like block 7: an entry of kind `called` in `plan.py`, a job in `big-run.yml` that
calls it, and a step in "Report" that judges its results with `verdict.py job`.

### Runners

GitHub runs 20 jobs of a public repository at once, for all workflows together, and the pull
requests need theirs: a pull request's CI holds 9 at its widest (eight shards and the release smoke
test). So the matrix runs at most 10 jobs at once by default (input `parallel`, 1 to 16; it sets
`max-parallel`), and block 7 one more: 11, which leaves 9 for one pull request (block 9's audible sound takes a twelfth for about an hour). With 7 at once the
full run took more than 9 hours (run 51431681826: 20 of 82 jobs in 3 hours); with 12 and
seven shards five and a half (run 52875686195: 147 jobs); expect about 6 with 11 and eight shards. Each
shard more is one job per Android version, one for block 8, one per Android version of block 10 and one per fault of the
counter-proof that runs the suite, each with about 5 minutes of its own beside the tests. Start one run of the big run at a time, and cancel a run you no longer need; while
it runs, start the CI of one pull request at a time.

Block 8 runs only the classes that need no switch of debug builds: the release build is not
debuggable, so every `…ForTests` switch of the app (also `…ForTestsMs`) is off, and it has no empty `ComponentActivity`
for `createComposeRule` or a test that launches one. `plan.py` finds the others in the sources (`NEEDS_DEBUG`) and names them in the
summary of "Plan". Those run in block 10.

The release build is made by R8 (issue #417). `e2e/release-tests.sh` keeps in it what the test APK
uses of the app, found by R8's own TraceReferences, and nothing else beyond the app's rules. So the suite
of block 8 runs optimised and renamed code, but it cannot see that R8 removed or renamed something the
tests use themselves. That is what `update-to-minified` is for: it runs the APK exactly as it ships and
looks at it from outside. The release build of v0.16.23, built without R8, monitors with a stored
camera and settings away from their defaults; the shipped APK is installed over it with `adb install -r`.
Then: the camera is read again (it asks for user name and password), the stored files are the same, the
notice names the update, the alarm rings after the stored detection time and grace period and can be
acknowledged, the camera comes back, the settings screen shows the stored values, and a setting changed there
leaves all others as they were.

Only blocks 8, 9 and 10 test what R8 made. Every other block, and every shard of a pull request, runs the
debug build; green there says nothing about R8.

### The job "Compile"

Between "Plan" and the matrix one job without an emulator builds the debug app with one fault of the
counter-proof and its test APK, and compiles the release build. Nothing else starts before it is
green, so new Kotlin that does not compile costs one runner and not one per job. One fault is enough:
it is only a value of `BuildConfig`, and every build compiles all switches. "Plan" refuses a fault
whose name the build would not accept or that no switch in `Faults.kt` reads.

### Adding a block

1. Write the test class in `app/src/androidTestBigRun/kotlin`. That folder is built only with
   `-PbigRun=true` (`app/build.gradle.kts`), so the pull request runs neither run nor skip its
   classes, and the shard of "all others" of the big run leaves them out by itself.
2. Add one `Block(...)` to `BLOCKS` in `plan.py`: its name, number, title, the Android versions and
   the Gradle arguments that pick its classes (`-Pandroid.testInstrumentationRunnerArguments.class=…`,
   plus arguments the class reads).
3. Add its line to the table above and to spec 13.4.

The workflow, the verdict, the summary and the issue take it from there. A block that is not
instrumented tests (as block 3) gets a `kind` of its own and a step in the job `run` of
`big-run.yml`; its script writes JUnit XML into `<out>/rep-<k>/results/` and its exit code into
`<out>/rep-<k>/status`, as `suite.sh` does, so that the verdict reads it alike.

## Block 3, the real lifecycle

What `ResumeAfterDeathTest` can only stand in for (it leaves behind what a dead run leaves and starts
the service itself), `lifecycle.sh` does for real, from the runner with adb, on the debug build. Each
case is a test case `Lifecycle.<case>` in `<out>/rep-<k>/results/TEST-lifecycle.xml`:

| Case | What the runner does | What must happen |
|---|---|---|
| `kill` | `kill -9` of the process while monitoring, as the low-memory killer does | Android starts the sticky service again; monitoring of the same stored camera with the stored settings is connected again; "Monitoring runs again" names the gap, no error, no update; no alarm (F41) |
| `crash` | `am crash` | the same, and the notice says "after an error", the log has the last crash (F41, F43) |
| `takeover` | `kill -9`, resumed, and `kill -9` again while "Monitoring runs again" (7) and the summary of its group (20) stand | the first new process, which finds neither, posts 20 before 7; the second new process posts the notice anew and takes the summary over: no post of 20 with its pid in the event log; both stand once at the end (issue #370) |
| `kill-under-alarm` | the test camera is stopped until the alarm sounds, the screen is switched off, then `kill -9` under the unacknowledged alarm | the outage keeps its clock: one alarm is heard again by itself within 30 s of the kill (the time is recorded); from 4 s after its start its notification, posted anew by the new process, and its screen stand at every look (100 ms) of at least 6 s; "acknowledge" ends the sound, the notification stays away for 4 s and monitoring goes on; only then the camera is started again, and it connects (F41, issue #370) |
| `give-up-under-alarm` | three `am crash` in a row, each less than 3 minutes after the start of the run, the third under the unacknowledged alarm of a stopped camera with the screen off; then the screen off again and `kill -9`. Android's growing wait before a restart is switched off for the app (`am service-restart-backoff disable`) | after each of the two last ends the app resumes nothing: the alarm "monitoring ended" is heard, the alarm screen opens within 5 s although the old alarm's notification stood, and for 6 s exactly one notification of an alarm stands (11), neither bundled nor silent, beside the quiet notice (7); "acknowledge" leaves only the notice, the service ends and nothing starts again (F41, issue #395) |
| `wedge` | a test hook holds the playback thread for good while monitoring; the alarm that follows is acknowledged | the app ends its own process for real (Android records signal 9 as the reason), announces the restart, Android starts the service again; the alarm sounds again and ends with the camera's sound, the notice says "after an error" (F41, issue #316). The summary of the notices (20) never stands alone for longer than the app's own 2 s, looked at throughout (issue #370) |
| `wedge-open` | the same with the app open in front from the beginning | the same |
| `wedge-off` | the same hook at a start, then Home | the start fails without an alarm; the process stays while the app is in front and ends once it is left; nothing restarts or is announced; the next start connects (F41, issue #316) |
| `force-stop` | `am force-stop`, 20 s, then the app is opened | nothing starts again; the home screen shows the hint of F42; the marker stays |
| `force-stop-reminder` | the same with the reminder of 14.3 On | no reminder of a restart is posted, not even for the moment until the app cancels it (the event log of the notification service, `notification_enqueue`): since Android 15 an app that leaves the stopped state gets `BOOT_COMPLETED`, though the phone did not restart; `reboot` checks that the event log shows a reminder that was posted |
| `reboot` | `adb reboot` with the reminder of 14.3 On | the reminder appears; monitoring does not start (section 7); opening the app takes it away and shows no hint of F42 |
| `reboot-off` | the same with the reminder Off, its default | no reminder |
| `update-same` | `adb install -r` of the same build while monitoring | resumed, the notice names the update and has no sound (F44) |
| `update-from-release` | the debug build of the newest release tag monitors, the current build is installed over it | camera and settings survive, resumed, the notice names the update (F44) |
| `update-to-minified` | in block 8 only, see above | camera, credentials and settings survive the update to the release build with R8, the alarm comes in the stored time |
| `doze` | screen off, unplugged, `deviceidle force-idle deep` for 90 s | still connected, no outage in the log (N6) |
| `app-standby` | the standby bucket `restricted`, screen off, unplugged, 90 s | recorded only, not judged (spec T4e); whether it should be able to fail is a question for the owner |
| `battery-saver` | battery saver on, screen off, unplugged, 90 s | recorded only, not judged (spec T4e); whether it should be able to fail is a question for the owner |

The app is driven by the steps of `LifecycleSteps` (`app/src/androidTestBigRun`): `prepare` stores a
camera of the test camera and a setting that is not the default, starts monitoring as the start
button does and leaves it running; `expectResumed`, `expectEndedHint`, `expectAfterReboot`, `mark`
and `expectContinued` look at what came of it. They are started with `am instrument --no-restart`,
which attaches to the running process and leaves it running; a plain `am instrument` force-stops the
app before and after. So the process must run: the script opens the app first, or it runs because
Android started the service again. Two things of the test runner do not fit a process it only
attaches to: it finishes the app's activities when a step ends (the script passes
`waitForActivitiesToComplete=false`), and it leaves the default handler of uncaught exceptions at
null, so that a crash would leave a process with a dead main thread and no crash note
(`LifecycleSteps` puts the app's handler back). `prepare` also runs against the build of the last
release, so it uses only what that build has too: no resource of the app, and stores and intents
that did not change since the tag.

Every case begins clean (`am force-stop`, `pm clear`, permissions granted again, the current build
installed) and puts the device back in a trap (Doze, battery, standby bucket, battery saver, Wi-Fi,
screen). A failed case does not stop the next. The evidence of each case is in
`<out>/rep-<k>/evidence/<case>/`: the output of every step, the services and notifications of the app
before and after, the window and a screenshot when a step failed, the logcat, the event log (`events.txt`; its
`input_interaction` lines say which window got a tap), and the app's log as
each step saw it (`app-log/`).

The workflow builds the current build with `-PappVersion=99.0.0` (it must have the higher
versionCode to be installed over the release) and the debug build of the newest tag in a worktree.
`LIFECYCLE_CASES` picks cases and `HOLD_S` sets the 90 s, for a run of the script by hand.

## Block 9, the shipped APK

No test can attach to an app that R8 has shrunk and renamed. So `lifecycle.sh` runs its cases with
`LIFECYCLE_BUILD=shipped`: the cases stay the same, and `shipped.sh` replaces every step of
`LifecycleSteps` by a look from outside. The results are named `LifecycleShipped.<case>`.

- **Setup:** the same commit built without R8 stores the camera and the settings (`storeOnly`). Then
  `shipped.apk` is installed over it, compared by its SHA-256, the test APK is uninstalled, and
  monitoring starts by a tap on "Start monitoring".
- **Judged by:** the emulator's connections to the test camera (`ss` on the runner), the players that
  Android lists as started, with their usage and process (`dumpsys audio`), the notifications by id and text,
  the screen in front and the process. "Acknowledge" is a tap.
- **Lost against block 3:** the app's own log and its inner state.
- **Taps and notifications:** while a heads-up notification closes, Android's own window takes every tap on
  the screen for about 70 to 200 ms, and the app never sees it (measured on API 36 in each of 8 closings,
  trial 53046669325). `heads_up_gone` waits for that before a tap that is made only once. `events.txt` says
  which window got a tap (`input_interaction`).
- **When adb loses the emulator** (issue #413; for the Gradle runs see `e2e/README.md`, "When adb loses the emulator"): a look (`dumpsys`, `pidof`, the phone's clock, what the root shell reads) counts only once its whole answer
  has come. Otherwise it is taken again, at most twice, and the case's output says so; without an answer
  the case is red. A process that is gone while adb answers is gone at the first look. Nothing that does
  something, such as a tap, is repeated.
- **Not on the shipped APK:** `wedge`, `wedge-open` and `wedge-off`. Only a switch for tests makes the
  playback thread stand still, and an app that is not debuggable ignores it. They run with
  `WedgedPlaybackE2eTest` and `StuckPlayerE2eTest` on a build with R8 and rules for what the tests use
  that is debuggable by its finished manifest alone (`LIFECYCLE_BUILD=r8-tests`, results `LifecycleR8.<case>`);
  `isDebuggable` in the build type would switch R8's optimisation off. One control of `StuckPlayerE2eTest`
  is missing there: that the player stood ready in the silence, which `PlayerProbe` reads and of which
  release builds have only a stub. `AlarmToneMissingE2eTest` runs there too
  (`alarm-tone-tests`): it makes the tone fail and a rewrite of the notification get lost by switches.
- **`soak`:** one hour with the screen off, an alarm or a hang of 6 s every five minutes. The root shell
  of the test image reads PSS, threads, players (by the name of their thread), open files and wake locks into
  `soak-samples.csv`. The Java heap is read after a collection asked for with SIGUSR1, and stands as "not
  measured" where ART does not log that it ran. Players and wake locks have bounds at
  every sample; the growth of the others is judged at the end (`soak_bounds.py`, with the measured values;
  about 9 MB of PSS stay after monitoring, which is unexplained),
  and a value it needs that was not measured is red. After a stop the service and one idle player stay as
  long as the main screen exists, which cannot be closed from outside; so "before" and "after" are both
  measured with that screen there, and a second player is a leak.
- **Audible sound:** `audible-sound.yml` with `build: release`, the build with rules for the tests.
- **Counter-proof:** `shipped-alarm-stripped` builds the shipped APK with one more rule that lets R8 take
  the calls of `Ringtone.play()` out (`shipped-faults/`); `check-shipped-fault.sh` reads in the finished code that
  they are gone, and in every other build that they are there.
- `play` only: the variants have no sources of their own, and their code differs in one constant.

## Block 11, the phone's own hotspot

The image of API 37.2 opens a real hotspot (`su 0 cmd wifi start-softap`), and Android has a network
for it; the image of API 36 starts the access point without an address (run 53128737920). No device
can join it, so the camera of `HotspotE2eTest` is an address of the hotspot's range on the phone's
own loopback interface, with a relay to the test camera behind it. The test shows the choice of the
way, the binding, the loss and the return, and that the search finds the camera by its port and by the
multicast question, which the camera (`OnvifCamera`) hears on the hotspot's interface alone. Beside a
VPN app of the test APK (`TunnelToNowhere`) that refuses the hotspot's network, it shows that the
search, the questions for the streams and the look for a camera that moved (F38) ask nobody there; with
the app excluded in that VPN app, that the binding is allowed and the search finds the camera (on the
owner's phone it was refused, #183); the check and monitoring beside a VPN are covered by unit tests alone. One stored camera is started at
home, in the hotspot and at home again, each time at another address (#436): at home it is an address
of the emulator's Wi-Fi range, on the loopback interface as well. Lines with "MEASURED" in the
device's log (`logcat.txt.gz`, tag `HotspotE2e`) give the times from start to sound, and of the
alarm with and without the look. It cannot show packets over the air or a hotspot beside
a Wi-Fi (the emulator has one Wi-Fi interface, and the hotspot takes it): device tests, spec 13.5. On 37.2 it fails where no hotspot opens, and is never skipped. At its end it
waits until the Wi-Fi is the default network again and the test camera answers over it.

The test switches the Wi-Fi off and waits until its interface stays without an address before it opens
the hotspot. Opened beside a connected Wi-Fi, Android's late clean-up after the Wi-Fi once took the
hotspot's address off the shared interface for good, while Android still named it (run 53160800007). A
test of its own makes that state on purpose: the alarm comes, and the app reconnects once the address is back.
Each hotspot leaves a new random hardware address on that interface, and the emulator's router has 16
addresses, one for each hardware address it has seen: the first connection and 15 returns used them up,
and at the 16th return the Wi-Fi got none (runs 53164048556, 53164446202 and 53168162524). So the test
puts the Wi-Fi's own hardware address back before it switches the Wi-Fi on again.

## Block 10, the tests with switches on a build with R8

Most tests need a switch for tests (`…ForTests`) or the empty `ComponentActivity` of Compose's test
library, and the release build has neither (issue #423). `release-tests.sh` with
`RELEASE_TESTS_DEBUGGABLE=true` builds the release build a third time, with R8 and rules for what the
tests use, and changes only its finished manifest: `android:debuggable="true"`, which the switches ask
for, and that activity (`e2e/release-smoke.gradle`). R8 optimises as in the release, except for what the tests use, which it keeps; `isDebuggable` in
the build type would switch that off altogether. In trial 53081624590 this build had 871 classes of the
app, 175 of them with their own name, against 781 and 15 in the APK as it ships; of their methods 1385 of
2424 kept their name, against 647 of 1921. Classes that the tests use directly, such as `AlarmPlayer`,
`CameraStore` and `MonitorMode`, keep their name and many of their members. So green here means: what
these tests check holds while most of the app is renamed and shrunk. Like block 8 it cannot see that R8
removed something the tests use themselves. The proof for the shipped app stays block 9.

- **Once, not three times:** R8 makes the same code in every run. What is red only now and then shows in
  the three runs of block 1.
- **Cost:** 24 jobs of 13 to 26 minutes, 45 minutes with 12 at once (run 53081624590).
- **Android 33, 36 and 37.2:** R8 also works on code that runs only on old or only on new versions.
- **Not here:** `StoreScreenshotsTest`, which runs in its own workflow.
- **Skipped:** a test that needs what only the debug build has in its code (`PlayerProbe`, the sentence
  about the alarm tone set by hand, `BuildConfig.DEBUG`) skips with that reason, and `allowed-skips.txt` lists it.
- **A failure that block 1 does not have** may be R8's; check first. `build/tests-mapping.txt` in the job's artifact turns the
  names of its stack trace back (`docs/releasing.md`).
- **Counter-proof:** `tone-check-blind` lets R8 believe that the alarm tone always plays. The alarm then
  sounds as ever, but a tone that stops is never started again. `AlarmPlayerTest` stops it by a
  switch. This stands for a call that R8 wrongly removes, not for a class or a name that is missing at run time.

The evidence holds the checksum, the resources and the mapping file of the build, not the APK
(spec 12.3, R4).

## The verdict

`verdict.py job` judges each job over its runs `rep-1` … `rep-N`; `verdict.py report` joins all jobs
into the summary of the run. A test is

- **failed** when it failed in every run (unless `known-failures.txt` lists it for its scope),
- **flaky** when it failed in some runs and passed in others,
- **skipped unexpectedly** when it was skipped and `allowed-skips.txt` does not allow it for its
  scope; an entry allows a test that skips in every run, or, if its reason begins with "at
  times:", one that skips in some runs and passes in the others,
- **missing in a run** when it did not run in a run in which others did: the run broke off.

A job is red as well when a test class it was told to run (its Gradle arguments, `planned_classes`)
left no result in a run: a class that is missing in every run is missing in none compared with the others.

**A boot without a Wi-Fi path to the host.** In some boots the emulator's Wi-Fi has no path to the host at all: Android never validates it,
DNS to 10.0.2.3 over wlan0 is refused, and every socket bound to wlan0 gets ENETUNREACH, while
sockets that are not bound still reach the host over eth0 (so the relay tests pass and the app's
direct connection to the camera fails). That is the environment, not the app: an unvalidated
Wi-Fi beside mobile data is a case the app handles (`WifiWithoutInternetE2eTest`, PR #355). It was
first taken for an app defect (#353, withdrawn).

`emulator.sh start` therefore checks after every boot that the Wi-Fi network routes the host for
a socket bound to it, as the app's is: `ip route get 10.0.2.2 mark <explicit bit + netId of the
Wi-Fi>`, after up to a minute for the Wi-Fi's address and network and 30 s to settle. In the bad
boots the Wi-Fi network's own table holds IPv6 routes only, and the lookup ends in "unreachable"
(big run 51656579230). A ping bound to wlan0 is not the same question: it got replies in that very
boot, so it is logged beside the result only. If the lookup fails, the emulator is booted again, cold, at most twice more. Every boot and its
check goes to `boots.txt`, the job's summary and the run's report (re-boots per Android version).
If the third boot has no path either, no test runs and the job ends as **environment failure**, a
red of its own, never green and never skipped quietly. A boot counts as without the path when
wlan0 got no IPv4 address within a minute or the lookup ends in "unreachable" or "prohibit"; a
lookup that cannot run (no Wi-Fi network in `dumpsys connectivity`) or gives nothing to judge is
written down as "unknown" and boots nothing again.

The owner decided the re-boot (issue #361, closed): the broken Wi-Fi is the test setup's, not the
app's, it may be checked before the tests, and the new boot does not count as repeating a test.
`REBOOT_ON_NO_ROUTE` in the env of the matrix job
of `big-run.yml` (default `true`) switches it: with `false` there is one boot, and a boot without
the path is an environment failure at once. It is an env and not an input because
`workflow_dispatch` takes at most ten inputs.

This is a precondition of the device, not a retry of a test: it is taken before the first test,
on a fresh emulator, and no test has run or is run again. A boot without the path cannot show
anything about the app, as a runner without an emulator could not; the tests' own rule (a flaky
test is a finding, never retried away) is untouched.

`suite.sh` checks the path again before each run (`rep-<k>/wifi-path.txt`). A failure with
ENETUNREACH ("no route") in its message or in the run's logcat, in a run whose check failed, is
named "environment: the Wi-Fi network's routing table has no IPv4 route in this boot (emulator)". It stays red.
Whether Android validated the Wi-Fi (`connectivity.txt`) is reported beside it only; it is not the
signature (in run 51618625443 every boot validated).

A run whose Gradle failed without a failed test (the instrumentation crashed), without any result,
or in which no test passed or failed (every one skipped, even if allowed) is red as well. The scope of a job is `<block>@<api>`, for example `versions@37.2`.

Two things in a run's logcat make it red even when every test passed, each named with the test it
fell in (or "between tests"):

- **SystemUI crashed** ("environment: SystemUI crashed during `Class.method`: <exception>"). SystemUI
  restarts, drops the lock screen and the notifications it showed, and the test then checks a phone
  it did not set up. The Google APIs images crash in `LowPowerWarningsController` at a faked battery
  level of 20 % or less ("Unknown authority com.google.android.flipendo.api"), seen on API 35 and 36.
- **Android dropped notification updates of the app** (NotificationManagerService: "Package enqueue
  rate is … Shedding 0|<the app>|<id>|…"): a lost ring, or a notification that keeps an old state.
  `e2e/shed-ids.txt`, shared with the pull requests' `e2e/shed-notifications.py`, lists the ids that
  do not fail: `ignore <id>` is never counted, `report <id>` is listed in the report only. Without
  the file every id of the app is red. Android logs at most one shed in 5 s for the whole phone.

`suite.sh` enlarges the log buffer to 64 MB, because the image's own buffer lost the start of longer
runs. A log that begins after its run's first test is red: these checks then saw only a part of it.

The summary counts, per run, the taps after typing that `tapAfterTyping` (`CameraPath.kt`) had to
repeat because the first brought no result ("tapping <tag> again" in logcat). The first tap waits
for the keyboard to come to rest, so a repeat is a finding: a button a user would tap twice, or a
test that taps too early. They are reported only until three full runs of all blocks are free of
them; then `TAP_REPEATS_FAIL` in `verdict.py` turns them red.

Skips: the pull requests' `e2e/expected-skips.txt` has no Android versions, and
`assumeOnPhonesRequireOnThePipeline` fails on API 36 but skips on the other versions. The big run
judges with `allowed-skips.txt` alone, which gives each entry a scope (for example `versions@37*
PermissionSettingsTest.*`); it does not read `e2e/expected-skips.txt`, whose entries would hold in
every block (block 8 would be green without `ReleaseSmokeTest`, block 7 without a test; review of
#275), and never runs `junit-summary.py`'s check of skips, which knows API 36 only.

`known-failures.txt` lists tests that fail for a reason outside the app, with the scope, a reason
and an expiry date. A listed test that passes is named in the summary so that its line can go; an
entry past its date turns the run red when a job of its scope ran.

`python3 -I e2e/big-run/test_verdict.py` checks the scripts on made-up results; "Plan" and the job
"CI scripts" of `ci.yml` run it.

A skip that only one image forces is allowed with a reason that begins with `image limit:` in
`allowed-skips.txt`. Such a test must still pass in another job of the same run; if it passed in
none, the run is red ("Skipped everywhere"), so that an allowed skip never hides a test for good.

**A connection lost inside the emulator.** Now and then the test camera on the host sees a
connection open and close seconds later with no request, while the app's connect or first request
in that very second times out (big runs 51656579230 and 51780678109, both API 33): the emulator's
network completed the handshake on the host's side and lost it on the way to the guest. A failure
is named "environment: a connection was lost inside the emulator" only when `camera.log` has such
a connection (open at least 5 s, no session, no request, closed by EOF) and the failing test's
own lines (its failure, `evidence/<Class>.<method>.diagnostic.txt`) show its connect within a
second of it and a timeout within 15 s. The owner decided (issue #361, closed): the test stays red
and is named, and its job may be restarted once by hand, which is stated wherever the run's result
is; because the cause is the test setup and not the app, that does not count as repeating a test.
The report lists these jobs under "May be restarted once by hand". A job with any other failure
beside it is a finding and is not restarted. Tests that hold a connection on purpose (`OutageE2eTest`'s hold of the
last packet, the soak's outages) also leave such connections in `camera.log`; they name nothing,
because no test of theirs failed with a timeout in that second.

**Wi-Fi scans in the guest.** All five lost connections known by 25 December 2026 had a Wi-Fi scan
complete 0.3 to 1.1 s after the connect, and four of them were the first connect after
`IdlePhoneE2eTest` switched location back on, which starts scans. Two gaps in the sound ("video not
ready", then "sound output ran dry", last fed about 600 ms before; run 51802830370, API 33 and 35)
had one 0.1 s before the output ran dry. That is a coincidence in time seen 7 of 7 times, not an
experiment. So `e2e/quiet-emulator.sh` keeps the emulator from scanning while it is connected, the
report counts the scans of every run (a separate diagnosis of three runs put it at about one harmful
scan in 40, and no gap in about 15,700 s of playing without one). A gap in the sound is named
"environment" only when the test itself proves it: a scan completed and the relay in front of the app
waited for the camera's data (`NetworkSpan.kt`, used by `SoundWatch`, `IdlePhoneE2eTest` and the ear
probe). It stays red, and the limit of one second stands. The label of a lost connection says "around a Wi-Fi scan in
the guest" when one completed from 1 s before to 2 s after the connect. A phone scans too: `WifiScanE2eTest`
(block 1) asks for full scans while the camera plays and expects the sound back by itself and no alarm;
a full scan stops everything for about 3.8 s on the images of API 33 to 36, so an outage is right there.

The ear probe (`EarDelayProbeTest`, `EarDelayProbeLastTest`, shard 1 of the versions block) may skip
"at times": on the API 35 and 36 images when their audio driver fails, and on every version when a
Wi-Fi scan of the emulator had stopped the camera's data before the probe's hold (both proven by the
probe itself; after a failure of the driver, and only then, the probe first tries once more in a new session; sound that stopped before the hold while the data went on fails it). A skipped probe
measured nothing. Each job says "ear probe measured in k of n probes" (bold at none), the run report lists
it per job under "Ear probe", and each Android version that ran the probe needs at least one
measured early and one measured late probe over the whole run, or the run is red ("Nothing
measured on API x"). Before it measures, the probe waits until the speaker plays the test's own
tone steadily and starts the app while that tone holds the output open, as block 7 does.

The counter-proof's expected texts in `faults.txt` are regular expressions, one for all expected
tests or one per test in their order; each names the wait that timed out, not only the state
("State ALARM" stands in every wait that times out during an alarm).

Some images decode an H.265 picture and some do not (the decoder of the API 33, 35 and 36 images
fails at its set-up, #180; the API 37.2 image decodes it). `StreamFormatsE2eTest` finds out at test
time and logs `H.265 picture branch: decodes|rests (<format>)`; the summary shows it per job under
"H.265 picture per image", so an image that stops decoding is seen. It is reported only.

## Evidence

Each job keeps the artifact `big-run-<n>-<block>-<api>[-shard-<s>][-<fault>]` for 14 days:

- `rep-<k>/results/`, `rep-<k>/report/`: JUnit XML with a logcat per test, the HTML report;
- `rep-<k>/logcat.txt.gz`: the whole logcat of the device during the run;
- `rep-<k>/evidence/`: per failed test the app's diagnostic log (it lives in memory and dies with
  the process) and a screenshot of the moment, written by `EvidenceListener` inside the app's
  process; the soak's samples (`soak-samples.csv`, `soak-events.txt`);
- `rep-<k>/recordings/`: the screen in pieces of three minutes, only for a run with a failure
  (`suite.sh` records all the time and keeps the last eight pieces on the device);
- `rep-<k>/connectivity.txt`, `rep-<k>/connectivity-after.txt`: the networks of the device before
  and after the run (`dumpsys connectivity`, `ip addr`, `ip rule`, `ip route show table all`);
- `rep-<k>/wifi-path.txt`, `rep-<k>/wifi-path-after.txt`: the Wi-Fi network's route to the host
  before and after the run (`emulator.sh wifi-path`, "ok", "failed" or "unknown", with the ping
  beside it);
- `boots.txt`: each boot of the job with its check of the route; `environment-failure`, only when
  the last boot had no route either and no test ran;
- `capture/camera.pcap0`…`4`: the connections to the test camera on the host (`tcpdump` on `lo`:
  handshakes, ends and what the app sends, not the camera's stream; a ring of at most 5 × 20 MB),
  kept only for a red job; `camera.log` is at debug level and logs each request with its
  connection;
- `ear/` (versions block, shard 1): the host ear's stretches around each ear probe
  (`tonestop-<n>.wav`), its marks (`marks.txt`) and its log (`host-ear.log`);
- `camera.log`, `emulator.log`, `device.txt` (emulator version, navigation and build fingerprint).

## Pinned emulator

`emulator.sh` installs the emulator and the system images of `images.txt`, checked by their SHA-1,
whatever Google publishes since, and creates the AVD as `reactivecircus/android-emulator-runner`
does for the pull requests (no device profile, two cores, the same options), with one difference:
`hw.mainKeys=no`, a phone without keys for back and home. Without it the images of Android 13 and 17
show no navigation bar at all, and `NavigationUiTest` has no bar to keep clear of (big run
51206797252); those of Android 15 and 16 show the launcher's bar either way. A newer image comes by
changing its line in a pull request and starting the big run on it.

## The counter-proof

Each fault of `faults.txt` is a debug build broken on purpose with `-PcounterProof=<fault>`:

| Fault | What breaks |
|---|---|
| `alarm-silent` | the alarm sound never plays: not at the alarm's start, and not when the tone check starts it again; the alarm itself runs and vibrates |
| `no-reconnect` | no reconnect attempt after an outage |
| `no-audio-watchdog` | the watchdog is told every second that sound arrived: a camera whose sound dies while its picture goes on stays connected |
| `no-wake-lock` | monitoring runs without its partial wake lock (N6) |
| `no-grace-period` | every outage that is seen is an alarm at once |
| `not-sticky` | the service does not ask Android to restart it after a process death (F41) |
| `lag-reconnect-restarts` | a reconnect because the sound is far behind (N3) is told to the watchdog as a stop and a new start instead of a renewal: a camera that dies at it raises no alarm (F22a) |
| `summary-posted-again` | the summary of the notices that a dead process left is not taken over but posted again after the restart (issue #370) |
| `quiet-by-update` | the acknowledgement posts the quiet notice over the ringing one instead of cancelling that first; Android drops the update in a burst (issue #370) |
| `no-held-sound` | sound the player holds without playing it, and a playback thread that stands still, are not told to the watchdog: with a format that may be silent the app stays "connected" (F19a, issue #312) |
| `library-stuck-detector` | Media3's own judgement of a stuck player stays on: a quiet camera becomes an outage (F19a, issue #312) |
| `alarm-notice-lost` | after a restart under an alarm the alarm sounds, but its notification is never posted, and the look 1 s later that would repair it is off as well (PR #392) |
| `alarm-guard-off` | only that look is off: a notification of the alarm that Android dropped does not come back (PR #392) |
| `connect-not-reported` | a connect to the camera is not told to the watch for a wedged playback: a silent network ends the process (F41, issue #316) |
| `restarting-notice-first` | after a restart "monitoring is restarting" (10) is cancelled before the service has decided and not after: the summary goes with it and is posted again in front of the ring (issue #370) |
| `ended-alarm-same-id` | the alarm that says monitoring ended is posted under the id of monitoring's alarm, over the one a dead process left: Android then opens no alarm screen for it (F41, issue #395) |
| `alarm-rewrite-lost` | the app does not compare the alarm notification Android lists with the one it wrote: a rewrite that Android lost is never written again (F23, issue #414) |
| `alarm-screen-closes-at-once` | the alarm screen does not wait for its first draw before it looks whether the alarm is over, and may close before its first frame (F24, issue #425) |
| `hotspot-loss-not-told` | that the phone's own hotspot went is not told as the loss of the way to the camera: with a long detection time the outage and its alarm come late (F21, issue #426); runs in block 11 |
| `hotspot-not-searched` | the camera search and the questions for the streams leave the phone's own hotspot out (F36, F37, issue #430); runs in block 11 |
| `not-found-again-in-hotspot` | a camera whose address changed is looked for in the home network only, not in the phone's own hotspot (F38, issue #436); runs in block 11 |

The watchdog has two clocks: the last packet from the network and the progress of the sound. Since
#302 a hang without data is caught by the network clock alone, whatever the sound does, so
`no-audio-watchdog` proves the other clock, the only one that sees a camera whose sound stops while
its picture keeps coming (G.711 and AAC). The soak has no such round, so this fault runs no soak.

A fault is **caught** only when each test that `faults.txt` expects for it ran in a job of the fault
and failed there, with the expected text in its failure message where `faults.txt` names one (after
` | `), and the test does not fail without the fault in the same run as well. Otherwise the row is

- **INCOMPLETE** when a job of the fault has a problem (no results, a run that broke off): nothing
  was shown, and that job is red itself;
- **NOT CAUGHT** when no test failed: a finding about the tests;
- **caught, but not as expected** when other tests failed, or the expected one failed with another
  text (the camera did not come up, the emulator broke) or has no result.

Each of these turns the run red. Only a run narrowed with `shards` or `tests` forgives an expected
test without a result, because it may not have been planned; report.md says at its top that the run
was narrowed, since its "caught" may rest on any failing test of the fault. A row of `faults.txt`
without a text is caught by any failure of its expected tests, and the summary says "caught by test
name only" for it. The summary lists which tests caught which fault.

The switches live in `app/src/debug/kotlin/…/Faults.kt` and are read from `BuildConfig.FAULT`,
which only debug builds have. The release build has its own `Faults.kt` in `app/src/release` with
the same switches as constants that are always false. `check-no-faults.sh release` proves on every
release APK of the big run and of the job "Release build smoke" of `ci.yml` that no fault name is in
its code; `check-no-faults.sh fault` proves that a counter-proof build has its fault.

A new fault: a switch in both `Faults.kt`, its use in the app, a line in `faults.txt` and in the
table above. `test_verdict.py` checks that the three agree.

## Soak bounds

`SoakE2eTest` samples once a minute: PSS and the Java heap after a collection, threads, players
(threads `ExoPlayer:Playback`), open files of the process, and the wake locks `dumpsys power` lists
for the app. The warm-up before the soak includes an alarm and its end, because the first alarm of a
process creates things that stay. The baseline is the sample after the first ten minutes, once
everything that is created once exists; heap, PSS and threads at the end are compared with it.

Open files are compared per full cycle of the script (every kind of outage once), the first with the
last (`SoakFiles`, checked by `SoakFilesTest`, which runs with the soak):

- The lowest count, bound 5: 169 and 170 in the first two runs with the screen off (52958083632,
  52958102523). One file left by each alarm shows here.
- The highest count, bound 20: it grew by 0 and 4 there. It comes from a sample right after an alarm
  (see below). What opens late in the last cycle, or only while the phone is awake, shows here alone.

A run shorter than two cycles (the counter-proof's short soak) does not judge them while monitoring,
only after the end. The bounds have their full power only at 120 minutes. What the open
files are is listed by kind (sockets, pipes, anon_inode kinds, memfd names, device nodes, files by
path) before and after the first alarm, at the end of monitoring and after it, in `soak-fds.txt` and
the job summary, with the changes in `soak-events.txt`, and for every sample in
`soak-fds-by-minute.txt`: files that should close with the alarm show there.

While monitoring, the monitor's wake lock `napreceiver:monitor` must be held at every sample. After
the end, no player and no wake lock of the app may be left, and threads and open files must be back
near the sample before the start (open files: at most 5 more). What broke while monitoring and what
is left after it are reported together.

Every alarm must wake the phone and open the alarm screen. The script then goes back to the home screen and switches the screen
off, and every sample checks both (issue #416): otherwise the picture plays on in the small window
for the rest of the run, which is not scenario 14. A sample taken right after an alarm still finds
the video decoder that the woken screen started: 200 to 236 open files, all of them the emulator's
graphics (`goldfish`, `dmabuf`, `ashmem`), and with the app's own input buffer (#407) about 6 MB more
Java heap. The samples of minute ten and of the end have none, so the heap bound keeps its room.

The small window has a job of its own, one hour with an outage every two minutes, three full cycles:
the screen stays on, and every sample checks that the picture is in the window. There the graphics
files swing (highest per cycle 256, 279, 289 in run 52937805354, 274, 270, 264 in run 52958121510), so
the lowest count has the bound 20, and the highest count of the files that are not graphics the
bound 5: without a leak it was 131, 130, 131 per cycle (run 52987138882), with one file left open by
each alarm 133, 136, 139 (run 52985895148). That growth of 6 is only 1 above the bound; a leak of this
size is caught more safely by the count after monitoring has ended.

The other bounds (constants at the end of the class) are the growth measured over the first full runs,
doubled and rounded up, so that a run that leaks shows while normal variation does not.

## The issue

A red scheduled run opens the issue "Big run failing" (label `big-run`) with the summary, or adds it
to the open one as a comment; the next green scheduled run closes it (`e2e/nightly-issue.sh`). Runs
started by hand never write to it; their log says what they would write.
