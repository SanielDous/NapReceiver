#!/usr/bin/env python3
"""Plans the jobs of the big run (.github/workflows/big-run.yml, e2e/big-run/README.md).

Usage: plan.py --blocks <list> --repeats <n> [--apis <list>] [--shards <list>] [--faults <list>]
               [--soak-minutes <n>] [--tests <list>] [--variants <sets>]

--tests narrows the sharded blocks to the named test classes or methods (Class or Class#method,
simple names): one job per Android version runs just those, instead of the shards. It is for a run
by hand that checks one finding many times, not for the weekly run. --variants runs each job of the
plan once per set of instrumentation arguments ("key=value key=value", sets separated by ";", an
empty set for the test's defaults), side by side, so that two settings can be compared in one run.

Prints lines for $GITHUB_OUTPUT: `matrix=<JSON>` with one entry per job, `blocks=<names>` and
`summary=<one line>`. Every job of the big run is an entry of the same matrix; the job "run" of
big-run.yml runs each, with e2e/big-run/suite.sh or lifecycle.sh by its kind.

A block is an entry of BLOCKS below. To add one (README, "Adding a block"):
- write its test class in app/src/androidTestBigRun (built only for the big run, so the pull request
  runs neither run nor skip it), or name existing classes;
- add a Block here with the Gradle arguments that pick its classes, and the Android versions.
That is all; the workflow, the summary and the issue take it from here.
"""

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = "io.github.sanieldous.napreceiver"
RUNNER_ARGUMENT = "-Pandroid.testInstrumentationRunnerArguments"

# The Android versions of the big run: the minimum (API 33, Android 13), the two before the target
# and the target (Android 17, API 37). The pull requests run API 36 (ci.yml). Android 17 runs on the
# image of 37.2: on the image of 37.0 the emulator's H.264 decoder fails (SELinux keeps mediacodec
# from the app's memfd, about 45 failing tests with a picture, trial run 51190748227); 37.2 has
# the same API level and decodes (trial run 51196642933). 37.0 stays pinned for a run by hand.
APIS = ["33", "35", "36", "37.2"]
NEWEST = "36"


@dataclass
class Block:
    name: str  # used in the input "blocks" and in the known failures
    number: str  # the number of the owner's list of 22 Dec 2026 (issue #264)
    title: str
    kind: str  # suite: instrumented tests; lifecycle: e2e/big-run/lifecycle.sh; called: its own workflow
    apis: list = field(default_factory=lambda: [NEWEST])
    sharded: bool = False  # the whole suite in the shards of e2e/shard-args.sh
    arguments: list = field(default_factory=list)  # Gradle arguments that pick the tests
    build: str = "debug"  # debug or release
    # Build release, sharded: the build is debuggable by its manifest alone, and the classes are those that
    # cannot run against the release build without that (release_classes).
    switches: bool = False
    repeats: bool = True  # each test runs --repeats times; False for the long ones
    timeout: int = 150  # minutes for the job
    # Classes of app/src/androidTestBigRun that run with a sharded block, in a job of their own
    # per Android version (the shards never run them, see without_big_run_classes).
    own_classes: list = field(default_factory=list)
    # A block that is not sharded but too long for one job: one job per part, each with the
    # block's arguments and its own (label, [arguments]).
    parts: list = field(default_factory=list)
    # Kind lifecycle: the cases that run on these other Android versions as well (lifecycle.sh,
    # LIFECYCLE_CASES); the versions of `apis` run every case.
    other_apis: list = field(default_factory=list)
    other_cases: str = ""
    # Kind suite: cases of lifecycle.sh that run with the block, in a job of their own per version.
    lifecycle_cases: str = ""
    # The shard whose job also runs the ear's probe of the real delay to the speaker, first and
    # last (EAR_CLASSES; e2e/README.md, "Images that report their play position late"); 0 for none.
    ear_shard: int = 0


# The probe of the real delay from the relay to the emulator's speaker (app/src/androidTestBigRun):
# the first runs before the shard's classes, the second after them, on the same emulator. The job
# starts the host's ear (e2e/host-ear.py) for them.
EAR_CLASSES = ("EarDelayProbeTest", "EarDelayProbeLastTest")


BLOCKS = [
    # The sequences of a user on the screen (start, stop, turn, language, picture in picture, back
    # and reopen, ended from the notification, ...) with the picture checked after each (#315),
    # about two minutes, too long for the pull requests. The two further sessions of the short holds
    # of the stream (#290, ShortHoldAllSessionsE2eTest in app/src/androidTest, which bigRunOnly of
    # e2e/shard-args.sh keeps out of the shards) run beside them.
    # Shard 1 (about 14 minutes of tests a run, three runs) also runs the ear's probe, early and late.
    Block("versions", "1", "Android versions", "suite", apis=APIS, sharded=True,
          own_classes=["ScreenPictureSequencesE2eTest", "ShortHoldAllSessionsE2eTest", "WifiScanE2eTest"], ear_shard=1),
    Block(
        "soak", "2", "Soak, two hours", "suite",
        # SoakFilesTest: the arithmetic of its bounds on made-up samples, in a second.
        arguments=[f"{RUNNER_ARGUMENT}.class={PACKAGE}.SoakFilesTest,{PACKAGE}.SoakE2eTest#twoHoursOfMonitoringWithOutagesLeaveNothingBehind"],
        repeats=False, timeout=200,
    ),
    # The deaths under an alarm also on the versions that handle its notification differently (PR #392, #405).
    Block("lifecycle", "3", "Real lifecycle", "lifecycle", timeout=110, other_apis=["33", "35"], other_cases="kill-under-alarm give-up-under-alarm"),
    # Block 4: every network fault on the camera's leg (scenario 11, #298); the pull requests run a
    # sample of three cases. WifiWithoutInternetE2eTest (app/src/androidTestBigRun, #353): the camera
    # over a Wi-Fi without internet beside mobile data, about 130 s and two Wi-Fi toggles, too long
    # for every pull request.
    Block(
        "network", "4", "Network faults", "suite",
        arguments=[
            f"{RUNNER_ARGUMENT}.class={PACKAGE}.NetworkFaultsE2eTest,{PACKAGE}.WifiWithoutInternetE2eTest",
            f"{RUNNER_ARGUMENT}.networkFaults=all",
        ],
        timeout=90,
    ),
    # Block 5: the cameras of a household. The formats of sound and picture (StreamFormatsE2eTest,
    # #269, with H.265 open GOP pinned to the open defect #280), rtsps:// and several cameras, on the
    # oldest, the pull requests' and the newest Android. What a later change adds for the variety
    # of cameras joins this list. The cameras of a household on the user's way (scenario 31, #299)
    # run their full set here (cameraVariety=all), a sample in the pull requests.
    Block(
        "cameras", "5", "Camera variety", "suite", apis=["33", "36", "37.2"],
        arguments=[f"{RUNNER_ARGUMENT}.class=" + ",".join(f"{PACKAGE}.{name}" for name in (
            "StreamFormatsE2eTest", "RtspsE2eTest", "SeveralCamerasE2eTest", "SeveralCamerasUiTest",
            "StreamProofE2eTest", "CameraVarietyE2eTest", "CameraRestartE2eTest", "CameraCredentialsE2eTest",
        )), f"{RUNNER_ARGUMENT}.cameraVariety=all"],
    ),
    # Block 6: every screen in the eight languages, three font scales and seven windows
    # (ScreenMatrixTest, #296: 168 configurations of 39 screens); the pull requests run a sample.
    # One job per language, so that each job stays short and a finding names its language.
    Block(
        "screens", "6", "Screens", "suite",
        arguments=[f"{RUNNER_ARGUMENT}.class={PACKAGE}.ScreenMatrixTest", f"{RUNNER_ARGUMENT}.screens=all"],
        parts=[(language, [f"{RUNNER_ARGUMENT}.screensLanguages={language}"])
               for language in ("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR")],
    ),
    # Block 7 is a workflow of its own (it needs a windowed emulator and PulseAudio on the runner):
    # big-run.yml calls it and judges its results like a job of the matrix.
    Block("audible", "7", "Audible sound", "called", repeats=True),
    Block(
        "release", "8", "Release build", "suite", sharded=True, build="release",
        arguments=[f"{RUNNER_ARGUMENT}.releaseSmoke=true"],
        lifecycle_cases="update-to-minified",
    ),
    # Block 9: the APK exactly as it ships (issue #417). R8 has renamed it, so no test attaches to it;
    # the cases of block 3 judge it from outside (e2e/big-run/shipped.sh). The jobs are in SHIPPED.
    Block("shipped", "9", "Shipped APK", "shipped", build="release"),
    # Block 10: what block 8 leaves out, the tests that need a switch for tests or the empty activity, on
    # a build with R8 that is debuggable by its manifest alone (issue #423). Once: what R8 does is the same
    # in every run, and what is only sometimes red shows in the three runs of block 1. The oldest and
    # the newest Android as well, since R8 also works on code that runs only there.
    Block("switches", "10", "Release build with switches", "suite", apis=["33", "36", "37.2"], sharded=True,
          build="release", switches=True, repeats=False),
    # Block 11: a camera in the phone's own hotspot (issue #426). On 37.2 alone, the only image that
    # opens one Android has a network for. An emulator of its own: the hotspot takes its one Wi-Fi.
    Block("hotspot", "11", "Own hotspot", "suite", apis=["37.2"], arguments=[f"{RUNNER_ARGUMENT}.class={PACKAGE}.HotspotE2eTest"], timeout=60),
]


@dataclass
class ShippedJob:
    """One job of block 9."""
    label: str
    lifecycle_build: str  # LIFECYCLE_BUILD of lifecycle.sh
    cases: str
    apis: list = field(default_factory=lambda: [NEWEST])
    repeats: bool = True
    timeout: int = 150
    soak_minutes: int = 0


SHIPPED = [
    # Not here: wedge, wedge-open and wedge-off (the next but one), update-from-release (block 8's
    # update-to-minified), app-standby and battery-saver, which block 3 only records.
    ShippedJob("lifecycle", "shipped", "kill crash takeover kill-under-alarm kill-camera-gone give-up-under-alarm "
               "force-stop force-stop-reminder reboot reboot-off update-same doze"),
    # The deaths under an alarm also on the versions that handle its notification differently, as in block 3.
    ShippedJob("deaths under an alarm", "shipped", "kill-under-alarm give-up-under-alarm", apis=["33", "35"]),
    # What only a switch for tests can cause, on a build with R8 that is debuggable by its manifest.
    ShippedJob("wedge and alarm tone, on the build for tests", "r8-tests", "wedge wedge-open wedge-off wedge-tests alarm-tone-tests"),
    ShippedJob("soak of one hour", "shipped", "soak", repeats=False, soak_minutes=60),
]

# Classes that cannot run against the release build: it is not debuggable, so the switches for tests
# (`…ForTests`, also with a unit such as `backgroundDelayForTestsMs`) are off, and it has no empty
# ComponentActivity for createComposeRule or createAndroidComposeRule<ComponentActivity>
# (ui-test-manifest is a debug dependency; trial run 51197277843: "Unable to resolve activity ...
# androidx.activity.ComponentActivity"). Run 51618625443: OutageE2eTest ran against the release
# build because `ForTests\b` missed `backgroundDelayForTestsMs`; the release build waited its own
# 10 s instead of the test's 3 s and raced the camera's slow first sound.
# release_classes() finds them in the sources.
NEEDS_DEBUG = re.compile(r"ForTests(?:Ms)?\b|createComposeRule\(|\bComponentActivity\b|\bStoreScreenshotsTest\b")


def shard_count():
    count = 0
    while subprocess.run(["bash", "shard-args.sh", str(count + 1)],
                         capture_output=True, cwd=HERE.parent).returncode == 0:
        count += 1
    return count


def shard_argument(shard):
    return subprocess.run(["bash", "shard-args.sh", str(shard)],
                          capture_output=True, text=True, check=True, cwd=HERE.parent).stdout.strip()


def test_classes(source_root):
    """The test classes (files with @Test, or with @RunWith for a class that inherits its tests,
    such as EarDelayProbeLastTest) of a source folder, by simple name."""
    classes = {}
    for path in sorted(source_root.rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        if "@Test" in text or "@RunWith" in text:
            classes[path.stem] = text
    return classes


def code_of(text):
    """Kotlin source without its comments, so that a comment naming a switch does not count."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def release_classes(root):
    """The classes of app/src/androidTest that can run against the release build, and the others."""
    classes = test_classes(root / "app/src/androidTest")
    runnable = sorted(name for name, text in classes.items() if not NEEDS_DEBUG.search(code_of(text)))
    left_out = sorted(set(classes) - set(runnable))
    return runnable, left_out


# The targets of the counter-proof whose faults are rules for R8.
RULES = ("shipped", "switches")


def faults(root):
    """The faults of the counter-proof: name -> (targets, expected catchers). The expected text after
    " | " is verdict.py's business; its words are no test names. A fault of the targets of RULES is no
    switch of the debug build but a file of rules for R8 (e2e/big-run/shipped-faults)."""
    result = {}
    switches = (root / "app/src/debug/kotlin/io/github/sanieldous/napreceiver/Faults.kt").read_text(encoding="utf-8")
    for line in (root / "e2e/big-run/faults.txt").read_text(encoding="utf-8").splitlines():
        line = "" if line.lstrip().startswith("#") else line.strip()
        if not line:
            continue
        name, targets, *expected = line.partition(" | ")[0].split()
        if not re.fullmatch(r"[a-z-]+", name):  # what app/build.gradle.kts and check-no-faults.sh accept
            raise SystemExit(f"faults.txt: a fault name has only small letters and hyphens, not {name!r}")
        if targets in RULES:
            if not (root / f"e2e/big-run/shipped-faults/{name}.pro").is_file():
                raise SystemExit(f"faults.txt: no rules for the fault {name!r} in e2e/big-run/shipped-faults")
        elif f'"counterproof:{name}"' not in switches:
            raise SystemExit(f"faults.txt: no switch in Faults.kt reads the fault {name!r}")
        result[name] = (targets.split(","), expected)
    return result


def split(value):
    return [item for item in re.split(r"[\s,]+", value or "") if item]


def job(block, api, shard, arguments, runs, fault="", label="", ear=False):
    name = f"{block.number} {block.title}"
    if fault:
        name = f"Counter-proof {fault}"
    name += f", API {api}"
    if shard:
        name += f", shard {shard}"
    if label:
        name += f", {label}"
    return {
        "name": name,
        "block": block.name if not fault else "counter-proof",
        "kind": block.kind,
        "api": api,
        "shard": str(shard or ""),
        "build": block.build,
        "fault": fault,
        "runs": runs,
        "arguments": " ".join(arguments),
        "timeout": block.timeout,
        "scope": f"{block.name if not fault else 'counter-proof'}@{api}",
        "ear": "true" if ear else "",
        "cases": "",
        # Which build lifecycle.sh drives (LIFECYCLE_BUILD), and the length of the soak among its cases.
        # r8-tests: R8 with rules for the tests, debuggable by its manifest; block 10 runs the suite on it.
        "lifecycle_build": "r8-tests" if block.switches else "debug",
        "soak_minutes": 0,
    }


def variant_sets(value):
    """The sets of --variants as lists of runner arguments; [[]] without the option."""
    sets = []
    for chunk in (value or "").split(";"):
        pairs = split(chunk)
        for pair in pairs:
            if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*=[A-Za-z0-9_.:-]+", pair):
                raise SystemExit(f"--variants: {pair!r} is not key=value")
        sets.append(pairs)
    return sets if any(sets) else [[]]


def selected_argument(tests):
    """The runner argument that picks the named classes or methods (simple names)."""
    names = []
    for item in tests:
        if not re.fullmatch(r"[A-Z][A-Za-z0-9_]*(#[a-z][A-Za-z0-9_]*)?", item):
            raise SystemExit(f"--tests: {item!r} is not a class or Class#method by simple name")
        names.append(f"{PACKAGE}.{item}")
    return f"{RUNNER_ARGUMENT}.class=" + ",".join(names)


def suite_jobs(block, apis, shards, runs, root, fault="", tests=()):
    jobs = []
    for api in apis:
        if block.sharded and tests:
            jobs.append(job(block, api, "", [selected_argument(tests)] + block.arguments, runs, fault,
                            "selected tests"))
        elif block.sharded:
            for shard in shards:
                arguments = [without_big_run_classes(shard_argument(shard), root)]
                if block.build == "release":
                    runnable, left_out = release_classes(root)
                    of_build = set(left_out) - set(WORKFLOW_CLASSES) if block.switches else set(runnable)
                    picked = of_build & set(shard_classes(shard, root))
                    if not picked:
                        continue
                    arguments = [f"{RUNNER_ARGUMENT}.class=" + ",".join(f"{PACKAGE}.{name}" for name in sorted(picked))]
                ear = shard == block.ear_shard and not fault
                if ear:
                    arguments = [with_ear_probe(arguments[0])]
                jobs.append(job(block, api, shard, arguments + block.arguments, runs, fault, ear=ear))
            if block.own_classes and not fault:
                jobs.append(job(block, api, "", [selected_argument(block.own_classes)] + block.arguments, runs, fault,
                                "own classes"))
        elif block.parts:
            for label, extra in block.parts:
                jobs.append(job(block, api, "", block.arguments + extra, runs, fault, label))
        else:
            jobs.append(job(block, api, "", block.arguments, runs, fault))
    return jobs


# Test classes of app/src/androidTest that only a called block runs (block 7, audible-sound.yml).
CALLED_CLASSES = ["AudibleSoundE2eTest"]
# Those that only another workflow runs (the store screenshots): they skip everywhere else.
WORKFLOW_CLASSES = ["StoreScreenshotsTest"]


def without_big_run_classes(argument, root):
    """The shard that runs "all others" (notClass) must not run the classes of the big run's own
    blocks (app/src/androidTestBigRun): they come in their own block, with their own arguments."""
    if ".notClass=" not in argument:
        return argument
    own = sorted(test_classes(root / "app/src/androidTestBigRun"))
    # Block 7's class runs in its own workflow. In the shards it skips in @BeforeClass, which leaves
    # its tests unreported ("Test run failed to complete. Expected 193 tests, received 188", trial
    # run 51234775766), so the shards leave it out.
    own += [name for name in CALLED_CLASSES if name not in own]
    return argument + "".join(f",{PACKAGE}.{name}" for name in own)


def with_ear_probe(argument):
    """A shard's class list with the ear's probe first and last."""
    if ".class=" not in argument:
        raise SystemExit(f"the ear's probe needs a shard that names its classes: {argument}")
    first, last = (f"{PACKAGE}.{name}" for name in EAR_CLASSES)
    return argument.replace(".class=", f".class={first},", 1) + f",{last}"


def shard_classes(shard, root):
    """The classes a shard of e2e/shard-args.sh runs, by simple name."""
    argument = shard_argument(shard)
    named = [name.rsplit(".", 1)[-1] for name in argument.split("=", 1)[1].split(",")]
    if ".notClass=" in argument:
        return sorted(set(test_classes(root / "app/src/androidTest")) - set(named) - set(CALLED_CLASSES))
    return named


def plan(arguments, root=HERE.parent.parent):
    wanted = set(split(arguments.blocks)) or {"all"}
    by_name = {block.name: block for block in BLOCKS}
    by_number = {block.number: block for block in BLOCKS}
    if "all" in wanted:
        wanted = {block.name for block in BLOCKS} | {"counter-proof"}
    chosen = []
    for item in sorted(wanted):
        if item in by_name or item == "counter-proof":
            chosen.append(item)
        elif item in by_number:
            chosen.append(by_number[item].name)
        else:
            raise SystemExit(f"unknown block {item!r}; known: {', '.join(list(by_name) + ['counter-proof'])}")
    chosen = sorted(set(chosen), key=lambda name: [b.name for b in BLOCKS].index(name) if name in by_name else 99)

    count = shard_count()
    shards = [int(item) for item in split(arguments.shards)] or list(range(1, count + 1))
    for shard in shards:
        if not 1 <= shard <= count:
            raise SystemExit(f"shard {shard} does not exist; e2e/shard-args.sh has {count}")
    apis_override = split(arguments.apis)
    jobs = []
    for name in chosen:
        if name == "counter-proof":
            continue
        block = by_name[name]
        if block.kind == "called":
            continue
        apis = apis_override or block.apis
        runs = arguments.repeats if block.repeats else 1
        if block.kind == "lifecycle":
            for api in apis_override or block.apis + block.other_apis:
                some = "" if api in block.apis else block.other_cases
                jobs.append(dict(job(block, api, "", [], runs, label=some), cases=some))
        elif block.kind == "shipped":
            for item in SHIPPED:
                jobs += [dict(job(block, api, "", [], runs if item.repeats else 1, label=item.label), kind="lifecycle",
                              cases=item.cases, lifecycle_build=item.lifecycle_build, timeout=item.timeout,
                              soak_minutes=item.soak_minutes)
                         for api in item.apis if api in (apis_override or item.apis)]
        else:
            extra = []
            if name == "soak":
                extra = [f"{RUNNER_ARGUMENT}.soakMinutes={arguments.soak_minutes}",
                         f"{RUNNER_ARGUMENT}.soakEventMinutes={getattr(arguments, 'soak_event_minutes', 5)}"]
            jobs += [dict(item, arguments=(item["arguments"] + " " + " ".join(extra)).strip())
                     for item in suite_jobs(block, apis, shards, runs, root,
                                            tests=split(getattr(arguments, "tests", "")))]
            if name == "soak":
                # Issue #416: the same script with the screen on and the picture in the small window.
                # An hour with an outage every two minutes holds three full cycles of the script.
                jobs += [dict(item, name=item["name"].replace("two hours", "one hour in the small window"), arguments=" ".join([
                    f"{RUNNER_ARGUMENT}.class={PACKAGE}.SoakE2eTest#anHourWithThePictureInTheSmallWindowLeavesNothingBehind",
                    f"{RUNNER_ARGUMENT}.soakMinutes=60", f"{RUNNER_ARGUMENT}.soakEventMinutes=2"]))
                    for item in suite_jobs(block, apis, shards, runs, root)]
            # Not in a run narrowed to some tests or shards: it checks one finding.
            if block.lifecycle_cases and not split(getattr(arguments, "tests", "")) and not split(arguments.shards):
                jobs += [dict(job(block, api, "", [], runs, label=block.lifecycle_cases),
                              kind="lifecycle", cases=block.lifecycle_cases, lifecycle_build="update") for api in apis]

    if "counter-proof" in chosen:
        known = faults(root)
        picked = split(arguments.faults) or list(known)
        for fault in picked:
            if fault not in known:
                raise SystemExit(f"unknown fault {fault!r}; known: {', '.join(known)}")
            targets, _ = known[fault]
            for target in targets:
                if target == "suite":
                    suite = Block("versions", "1", "Android versions", "suite", sharded=True, timeout=150)
                    jobs += suite_jobs(suite, [NEWEST], shards, 1, root, fault)
                elif target == "soak":
                    soak = by_name["soak"]
                    jobs.append(job(soak, NEWEST, "", soak.arguments + [f"{RUNNER_ARGUMENT}.soakMinutes=10", f"{RUNNER_ARGUMENT}.soakEventMinutes=1"], 1, fault, "short soak"))
                elif target == "lifecycle":
                    lifecycle = by_name["lifecycle"]
                    jobs.append(job(lifecycle, NEWEST, "", [], 1, fault))
                elif target == "shipped":
                    jobs.append(dict(job(by_name["shipped"], NEWEST, "", [], 1, fault), kind="lifecycle",
                                     cases="kill-under-alarm", lifecycle_build="shipped"))
                elif target == "hotspot":
                    hotspot = by_name["hotspot"]
                    jobs += suite_jobs(hotspot, hotspot.apis, [], 1, root, fault)
                elif target == "switches":
                    classes = sorted({name.split(".")[0] for name in known[fault][1]})
                    jobs += suite_jobs(by_name["switches"], [NEWEST], [], 1, root, fault, classes)
                else:
                    raise SystemExit(f"fault {fault}: unknown target {target!r}")
    variants = variant_sets(getattr(arguments, "variants", ""))
    if variants != [[]]:
        jobs = [dict(item,
                     name=item["name"] + (", " + " ".join(pairs) if pairs else ", defaults"),
                     arguments=(item["arguments"] + "".join(f" {RUNNER_ARGUMENT}.{pair}" for pair in pairs)).strip())
                for item in jobs for pairs in variants]
    for item in jobs:
        if item["fault"]:
            item["timeout"] = min(item["timeout"], 120)
        # The tests get less than the job, so that it still judges and uploads what it has.
        item["test_timeout"] = item["timeout"] - 25
    return chosen, jobs


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--blocks", default="all")
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--apis", default="")
    parser.add_argument("--shards", default="")
    parser.add_argument("--faults", default="")
    parser.add_argument("--soak-minutes", type=int, default=120)
    parser.add_argument("--soak-event-minutes", type=int, default=5)
    parser.add_argument("--tests", default="")
    parser.add_argument("--variants", default="")
    arguments = parser.parse_args(argv)
    if arguments.repeats < 1:
        raise SystemExit("--repeats must be 1 or more")
    chosen, jobs = plan(arguments)
    called = [name for name in chosen if name in {b.name for b in BLOCKS if b.kind == "called"}]
    if not jobs and not called:
        raise SystemExit("the choice leaves no job to run")
    print(f"blocks={' '.join(chosen)}")
    print("matrix=" + json.dumps({"include": jobs}, separators=(",", ":")))
    print(f"audible={'true' if 'audible' in called else 'false'}")
    # Block 9 also hears the release build with R8 (audible-sound.yml, build release), on its one version.
    heard = "shipped" in chosen and split(arguments.apis) in ([], ["37.2"])
    print(f"audible_release={'true' if heard else 'false'}")
    # The fault the job "Compile" builds with: one of the debug build that the run picked, else the newest.
    picked = ([item["fault"] for item in jobs if item["fault"] and item["build"] == "debug"]
              or [name for name, (targets, _) in faults(HERE.parent.parent).items() if targets[0] not in RULES])
    print(f"fault={picked[-1]}")
    print(f"summary=Blocks: {', '.join(chosen)}; {len(jobs)} jobs; each test {arguments.repeats} times "
          "(the soak and the counter-proof once).")
    _, left_out = release_classes(HERE.parent.parent)
    print("release_left_out=" + " ".join(left_out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
