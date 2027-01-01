#!/usr/bin/env python3
"""The verdict of the big run (e2e/big-run/README.md): strict, so that a green run can be trusted.

  verdict.py job <results directory> --name N --scope block@api [--fault F] --runs K --out DIR [--arguments=GRADLE_ARGUMENTS]
      Reads the runs rep-1 .. rep-K of one job (JUnit XML, the exit code of Gradle in rep-k/status),
      writes DIR/verdict.json and DIR/summary.md, prints the summary and exits with 1 when the job
      is red. A counter-proof job (--fault) never exits with 1: the report judges it.

  verdict.py report <directory with the verdict.json of every job> --out FILE [--run-url URL]
      Joins all jobs: a table per block, the failed, flaky and skipped tests, the known failures,
      and the table of the counter-proof. Exits with 1 when the run is red.

A test is
  failed      when it failed in every run it ran in (and is not a known failure of its scope),
  flaky       when it failed in some runs and passed in others: a finding to fix, never retried away,
  skipped     unexpectedly, when it was skipped and allowed-skips.txt does not allow it,
  incomplete  when it is missing in a run in which other tests ran: the run broke off.
A run whose Gradle failed without any failed test (the instrumentation crashed), that has no
results at all, or in which no test passed or failed (every one skipped) makes the job red as well. Entries of known-failures.txt past their date make the
run red when a job of their scope ran.
"""

import argparse
import datetime
import fnmatch
import gzip
import importlib.util
import json
import os
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
RUN_DIRECTORY = re.compile(r"rep-(\d+)")


def load_summary_module():
    # junit-summary.py has a hyphen in its name; its reader of the JUnit XML is the one of the pull
    # requests, so both read the results alike.
    spec = importlib.util.spec_from_file_location("junit_summary", HERE.parent / "junit-summary.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SUMMARY = load_summary_module()

TEST_CLASS = re.compile(r"^[ \t]*@Test\b|^@RunWith\b", re.M)
CLASS_ARGUMENT = re.compile(r"-Pandroid\.testInstrumentationRunnerArguments\.(class|notClass)=(\S+)")


def planned_classes(arguments, root=HERE.parent.parent):
    """The simple names of the test classes a job was told to run, from its Gradle arguments: those
    of class=, or with notClass= every other one of app/src/androidTest and app/src/androidTestBigRun.
    Empty without such an argument (block 3, block 7)."""
    match = CLASS_ARGUMENT.search(arguments or "")
    if not match:
        return set()
    listed = {item.split("#", 1)[0].rsplit(".", 1)[-1] for item in match.group(2).split(",") if item}
    if match.group(1) == "class":
        return listed
    sources = [path for folder in ("androidTest", "androidTestBigRun") for path in (root / "app/src" / folder).rglob("*.kt")]
    return {path.stem for path in sources if TEST_CLASS.search(path.read_text(encoding="utf-8"))} - listed


# --- the lists ---------------------------------------------------------------------------------

def read_list(path, columns):
    """Lines of a list file, split into at most `columns` fields (the last takes the rest)."""
    entries = []
    if not path.is_file():
        return entries
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        text = "" if line.lstrip().startswith("#") else line.strip()
        if not text:
            continue
        fields = text.split(None, columns - 1)
        if len(fields) < columns:
            raise SystemExit(f"{path.name}, line {number}: needs {columns} fields: {line!r}")
        entries.append(fields)
    return entries


def known_failures(path=HERE / "known-failures.txt"):
    result = []
    for scope, test, expires, reason in read_list(path, 4):
        try:
            date = datetime.date.fromisoformat(expires)
        except ValueError:
            raise SystemExit(f"{path.name}: {expires!r} is no date (YYYY-MM-DD)")
        result.append({"scope": scope, "test": test, "expires": date, "reason": reason})
    return result


def allowed_skips(path=HERE / "allowed-skips.txt"):
    # Only this list, each entry for its scopes. The list of the pull requests
    # (e2e/expected-skips.txt) is not read: it allows its skips everywhere, which voided the scopes
    # here (review of #275, M1: block 8 green without ReleaseSmokeTest, block 7 without a test).
    return [{"scope": scope, "test": test, "reason": reason} for scope, test, reason in read_list(path, 3)]


# The beginning of a reason in allowed-skips.txt for a test that may skip in some runs and run in others.
AT_TIMES = "at times:"

# The ear probe (EarDelayProbeTest early in shard 1, EarDelayProbeLastTest late): a probe that
# measured passed; a skip (the image's audio driver failed, "at times:") measured nothing. Review
# of #275, round 4, S1: say per job how many probes measured, and over the whole run each Android
# version that ran the probe needs at least one measured early and one measured late probe.
EAR_PROBES = (("early", "EarDelayProbeTest."), ("late", "EarDelayProbeLastTest."))


def ear_counts(tests):
    """{"early": [measured, probes], "late": [...]} of a job's tests; empty without probes."""
    counts = {}
    for name, test in tests.items():
        for kind, prefix in EAR_PROBES:
            if name.startswith(prefix):
                outcomes = [o for o in test["outcomes"] if o != "missing"]
                count = counts.setdefault(kind, [0, 0])
                count[0] += outcomes.count("passed")
                count[1] += len(outcomes)
    return counts


def ear_line(counts):
    measured = sum(c[0] for c in counts.values())
    probes = sum(c[1] for c in counts.values())
    parts = ", ".join(f"{kind} {counts[kind][0]} of {counts[kind][1]}" for kind, _ in EAR_PROBES if kind in counts)
    text = f"ear probe measured in {measured} of {probes} probes ({parts})"
    return f"**{text}**" if measured == 0 else text


def matches(entry, scope, test):
    return fnmatch.fnmatchcase(scope, entry["scope"]) and fnmatch.fnmatchcase(test, entry["test"])


# --- one job -----------------------------------------------------------------------------------

# A tap after typing that brought no result and was repeated (tapAfterTyping in CameraPath.kt,
# "tapping <tag> again"). Since the first tap waits for the keyboard to come to rest, a repeat is a
# finding: a button a user would have to tap twice, or a test that taps too early. Counted per run
# and listed in the summary. Report only until three full runs of all blocks were free of them;
# then TAP_REPEATS_FAIL turns a repeat red (decision on PR #275, from #266's review, U3).
TAP_REPEAT = re.compile(r"tapping (\S+) again \(try (\d+)\)")
TAP_REPEATS_FAIL = False


# StreamFormatsE2eTest says which way an H.265 picture went on this image: decoded, or the decoder
# failed and rests (#180). Shown per job, so that an image that stops decoding is seen, not hidden.
PICTURE_BRANCH = re.compile(r"H\.265 picture branch: (decodes|rests) \((.+?)\)\s*$")


def logcat_lines(run):
    """The lines of the logcat files of one run (rep-k/logcat.txt, .gz or plain)."""
    for path in sorted(run.glob("logcat*.txt*")) if run.is_dir() else []:
        opener = gzip.open if path.suffix == ".gz" else open
        try:
            with opener(path, "rt", encoding="utf-8", errors="replace") as text:
                yield from text
        except OSError:
            continue


# A completed Wi-Fi scan of the guest. On the virtual Wi-Fi it can lose a packet (e2e/quiet-emulator.sh,
# "Wi-Fi scans"), so the report counts them and a lost connection beside one says so.
SCAN_READY = re.compile(r"^\d\d-\d\d (\d\d):(\d\d):(\d\d)\.(\d{3}) .*WifiNative: Scan result ready")


def wifi_scans(run):
    """Seconds of the day at which a Wi-Fi scan completed, from the logcat files of one run."""
    return [seconds(*match.groups()) for match in map(SCAN_READY.match, logcat_lines(run)) if match]


# Android's measurement of janky animations, which e2e/quiet-emulator.sh switches off because it can end
# SystemUI. The switch once did not last, unseen: so the lines SystemUI writes while it measures are
# counted. Other processes write them too, so SystemUI's process is needed (jank.txt of suite.sh).
FRAME_TRACKER = re.compile(r"^\S+\s+\S+\s+(\d+)\s+\d+ [A-Z] FrameTracker\s*:")


def jank_measured(run):
    """None without jank.txt, else [lines of SystemUI's measurement, the switch at the end of the run]."""
    path = run / "jank.txt"
    if not path.is_file():
        return None
    states = re.findall(r"^systemui=([\d ]*) enabled=(.*)$", path.read_text(encoding="utf-8", errors="replace"), re.M)
    pids = {pid for found, _ in states for pid in found.split()}
    if not pids:
        return None
    count = sum(1 for match in map(FRAME_TRACKER.match, logcat_lines(run)) if match and match.group(1) in pids)
    return [count, states[-1][1].strip()]


# The end of adb's connection to the emulator, as the emulator's adbd writes it: a step or a whole test
# run breaks off with it, though neither the app nor a test failed (issue 413). Counted, to find the cause.
ADB_DROP = re.compile(r"^\d\d-\d\d (\S+) .* I adbd\s*: (\S+: connection terminated.*)")


def adb_drops(run):
    """["<time> <adbd's words>"] from the log of a run, or from the logs of its lifecycle cases."""
    found = [match for match in map(ADB_DROP.match, logcat_lines(run)) if match]
    for path in sorted(run.glob("evidence/*/logcat.txt")):
        found += [m for m in map(ADB_DROP.match, path.read_text(encoding="utf-8", errors="replace").splitlines()) if m]
    return [f"{match.group(1)} {match.group(2).strip()}" for match in found]


def restarted_steps(run):
    """The steps lifecycle.sh started once more, because adb had lost the emulator before they began."""
    path = run / "restarted-steps.txt"
    return path.read_text(encoding="utf-8", errors="replace").splitlines() if path.is_file() else []


def log_begins_late(run):
    """Whether the run's log names tests and has lost the start of the run: what is looked for in it
    (crashes, dropped notifications, scans) was then looked for in a part only."""
    for line in logcat_lines(run):
        if "TestRunner: run started" in line:
            return False
        if "TestRunner: started: " in line or "TestRunner: finished: " in line:
            return True
    return False


def tap_repeats(run):
    """{tag: repeats} from the logcat files of one run."""
    counts = {}
    for line in logcat_lines(run):
        match = TAP_REPEAT.search(line)
        if match:
            counts[match.group(1)] = counts.get(match.group(1), 0) + 1
    return counts


# A native crash of the app: the signal line of libc, then the tombstone of debuggerd ("Cmdline:" names
# the process, "#NN pc …" the frames). Issue 336: a fatal codec error frees the codec's input buffer
# under the playback thread (SIGSEGV in ExoPlayer:Playb, memmove <- DirectByteBuffer.put <-
# SampleDataQueue.readData). Always red: the app died.
#
# Lines are matched by pid, not by their order: the signal line carries the pid of the crashed process,
# the tombstone's "pid: N, tid: …" line the same pid, and every line of one tombstone comes from the
# same crash_dump process (the writer's pid in logcat's third column). Two crashes whose lines
# interleave stay apart; a signal without a tombstone is red as "process unknown".
FATAL_SIGNAL = re.compile(r"F libc\s*: Fatal signal \d+ \((SIG\w+)\).*? in tid \d+ \(([^)]*)\), pid (\d+) \(([^)]*)\)")
WRITER = re.compile(r"^\S+\s+\S+\s+(\d+)\s+\d+\s+F DEBUG\s*:")
CMDLINE = re.compile(r"F DEBUG\s*: Cmdline: (\S+)")
TOMBSTONE_PID = re.compile(r"F DEBUG\s*: pid: (\d+), tid: \d+, name: .*?>>> (\S+) <<<")
FRAME = re.compile(r"F DEBUG\s*:\s+#\d+ pc \S+\s+\S+(?: \(offset [^)]*\))? \((.+?)(?:\+\d+)?\)")
APP_PROCESS = "io.github.sanieldous.napreceiver"
UNKNOWN_PROCESS = "fatal signal in pid"


SKIPPED_FRAMES = ("art_", "Execute", "DoCall", "artQuick", "Invoke", "GetPrimitiveArrayRegion")


def frame_name(text):
    """"memmove", "GetByteArrayRegion", "DirectByteBuffer.put" from a frame's symbol."""
    text = text.split("(")[0].strip()
    if "::" in text:
        return text.split("::")[-1]
    parts = text.split(".")
    return ".".join(parts[-2:]) if len(parts) >= 2 else text


def native_crashes(run):
    """["SIGSEGV in ExoPlayer:Playb at memmove <- … <- SampleDataQueue.readData", …] for the app's process,
    and "fatal signal in pid N, process unknown …" for a signal whose tombstone is missing."""
    signals = {}  # crashed pid -> (signal, thread, short name from the signal line), in order
    tombstones = {}  # crash_dump's pid -> {"pid", "process", "frames"}
    for line in logcat_lines(run):
        match = FATAL_SIGNAL.search(line)
        if match:
            signals.setdefault(match.group(3), (match.group(1), match.group(2), match.group(4)))
            continue
        writer = WRITER.search(line)
        if not writer:
            continue
        tombstone = tombstones.setdefault(writer.group(1), {"pid": None, "process": None, "frames": []})
        match = CMDLINE.search(line)
        if match:
            tombstone["process"] = match.group(1)
            continue
        match = TOMBSTONE_PID.search(line)
        if match:
            tombstone["pid"] = match.group(1)
            tombstone["process"] = tombstone["process"] or match.group(2)
            continue
        match = FRAME.search(line)
        if match:
            name = frame_name(match.group(1))
            if name and name not in tombstone["frames"] and not name.startswith(SKIPPED_FRAMES):
                tombstone["frames"].append(name)
    by_pid = {tombstone["pid"]: tombstone for tombstone in tombstones.values() if tombstone["pid"]}
    crashes = []
    for pid, (signal, thread, short) in signals.items():
        tombstone = by_pid.get(pid)
        if tombstone is None:
            crashes.append(f"{UNKNOWN_PROCESS} {pid}, process unknown (no tombstone; {signal} in {thread}, "
                           f"the signal line names \"{short}\")")
        elif (tombstone["process"] or "").startswith(APP_PROCESS):
            frames = tombstone["frames"]
            crashes.append(f"{signal} in {thread}" + (" at " + " <- ".join(frames[:6]) if frames else ""))
    return crashes


# SystemUI that crashes during a test restarts and drops the lock screen, the notifications it
# showed and the heads-up state; a test after that checks a phone that is not the one it set up.
# Seen on the Google APIs image of API 36 at a faked battery level of 20 % or less
# ("Unknown authority com.google.android.flipendo.api" in LowPowerWarningsController). Never
# silent: each crash is a problem of its run, named with the test it happened in.
SYSTEMUI_CRASH = "environment: SystemUI crashed"
FATAL_EXCEPTION_PROCESS = re.compile(r"E AndroidRuntime: Process: com\.android\.systemui, PID: (\d+)")
SYSTEMUI_DIED = re.compile(r"Process com\.android\.systemui \(pid (\d+)\) has died")
EXCEPTION_LINE = re.compile(r"E AndroidRuntime: ((?:[\w$]+\.)+[\w$]*(?:Exception|Error)\b.*)")
TEST_STARTED = re.compile(r"TestRunner: started: (\w+)\((?:[\w.]+\.)?(\w+)\)")
TEST_FINISHED = re.compile(r"TestRunner: finished: ")
# Android drops a notification update of an app that posts too often (NotificationManagerService,
# "Package enqueue rate is 5.47. Shedding 0|<package>|<id>|<tag>|<uid>. package=<package>"): a lost
# ring or a notification that keeps an old state. Never silent (review of #366, issue #370). The ids
# that do not fail come from e2e/shed-ids.txt, shared with e2e/shed-notifications.py of the pull
# requests: "ignore" is never counted, "report" is listed in the report only; any other id is red.
SHEDDING = "Android dropped notification updates of the app (enqueue rate)"
SHEDDING_LINE = re.compile(r"Package enqueue rate is [0-9.Ee+-]+\. Shedding (-?\d+)\|(io\.github\.sanieldous\.napreceiver(?:\.[\w.]+)?)\|(-?\d+)\|")
SHED_IDS = HERE.parent / "shed-ids.txt"


def systemui_crashes(run):
    """["`Class.method`: java.lang.IllegalArgumentException: Unknown authority …", …] for each
    SystemUI process that died in one run, named with the test that was running ("between tests"
    otherwise) and the exception where AndroidRuntime logged one."""
    crashes, seen, current, pending = [], set(), None, None
    for line in logcat_lines(run):
        started = TEST_STARTED.search(line)
        if started:
            current = f"{started.group(2)}.{started.group(1)}"
            continue
        if TEST_FINISHED.search(line):
            current = None
            continue
        match = FATAL_EXCEPTION_PROCESS.search(line)
        if match:
            pending = [match.group(1), current, None]
            continue
        if pending and pending[2] is None:
            exception = EXCEPTION_LINE.search(line)
            if exception:
                pending[2] = exception.group(1).strip()[:200]
        died = SYSTEMUI_DIED.search(line)
        if died and died.group(1) not in seen:
            seen.add(died.group(1))
            test, reason = current, "its process died"
            if pending and pending[0] == died.group(1):
                test, reason = pending[1] or current, pending[2] or reason
            crashes.append(f"{'`' + test + '`' if test else 'between tests'}: {reason}")
            pending = None
    if pending and pending[0] not in seen:
        crashes.append(f"{'`' + pending[1] + '`' if pending[1] else 'between tests'}: {pending[2] or 'a fatal exception'}")
    return crashes


def shed_ids(path=None):
    """(ignored, report only) ids from e2e/shed-ids.txt; both empty where the file does not exist."""
    path = Path(path) if path else SHED_IDS
    kinds = {"ignore": set(), "report": set()}
    if not path.is_file():
        return kinds["ignore"], kinds["report"]
    for number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        entry = raw.split("#", 1)[0].split()
        if not entry:
            continue
        if len(entry) != 2 or entry[0] not in kinds or not entry[1].lstrip("-").isdigit():
            raise ValueError(f"{path.name}:{number}: expected '<ignore|report> <id>', got {raw.strip()!r}")
        kinds[entry[0]].add(int(entry[1]))
    return kinds["ignore"], kinds["report"]


def shed_notifications(run, ids=None):
    """{"failing" | "reported": {("`Class.method`" or "between tests", id): count}} of
    NotificationManagerService's shedding lines for the app's package in one run, each line once."""
    ignored, reported = ids if ids is not None else shed_ids()
    shed, current, seen = {"failing": {}, "reported": {}}, None, set()
    for line in logcat_lines(run):
        started = TEST_STARTED.search(line)
        if started:
            current = f"`{started.group(2)}.{started.group(1)}`"
        elif TEST_FINISHED.search(line):
            current = None
        else:
            match = SHEDDING_LINE.search(line)
            if not match or line.strip() in seen:
                continue
            seen.add(line.strip())
            number = int(match.group(3))
            if number in ignored:
                continue
            kind = "reported" if number in reported else "failing"
            key = (current or "between tests", number)
            shed[kind][key] = shed[kind].get(key, 0) + 1
    return shed


def picture_branches(run):
    """{format: "decodes" or "rests"} from the logcat files of one run, the last line per format."""
    branches = {}
    for line in logcat_lines(run):
        match = PICTURE_BRANCH.search(line)
        if match:
            branches[match.group(2)] = match.group(1)
    return branches


# The environment: in some boots the emulator's Wi-Fi has no path to the host at all (DNS over
# wlan0 refused, every socket bound to wlan0 gets ENETUNREACH; sockets that are not bound still
# reach the host over eth0). The app's camera socket is bound to the Wi-Fi, so its tests fail there.
# Not a defect of the app (PR #355 makes the case of an unvalidated Wi-Fi on purpose, and the app
# connects). emulator.sh boots again when its check after the boot fails (boots.txt; at most three
# boots, then environment-failure and no test runs). suite.sh checks again before each run
# (rep-k/wifi-path.txt); a failure with ENETUNREACH ("no route") in its message or in the run's logcat,
# in a run whose check failed, is named after the environment. It stays red. connectivity.txt tells
# besides whether Android validated the Wi-Fi, which is reported only: it is not the signature.
NETWORK_AGENT = re.compile(r"NetworkAgentInfo\{network\{(\d+)\}.*?ni\{([A-Z_]+)[^ ]* (\w+).*?Score\(Policies : ([^ ;]*)")
DEFAULT_NETWORK = re.compile(r"Active default network: (\d+)")
UNREACHABLE = re.compile(r"ENETUNREACH|no route")
NO_PATH = "environment: the Wi-Fi network's routing table has no IPv4 route in this boot (emulator)"
ENVIRONMENT_FAILURE = "environment failure"


def wifi_path(run):
    """"ok", "failed", "unknown" or None (no check) from rep-k/wifi-path.txt."""
    path = run / "wifi-path.txt"
    if not path.is_file():
        return None
    word = path.read_text(encoding="utf-8", errors="replace").strip().split(":", 1)[0].strip()
    return word if word in ("ok", "failed", "unknown") else "unknown"


def boots(directory):
    """The lines of boots.txt (emulator.sh start) and whether the job ended as an environment failure."""
    path = directory / "boots.txt"
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines() if path.is_file() else []
    return [line.strip() for line in lines if line.strip()], (directory / "environment-failure").is_file()


def network_state(run):
    """{"wifi_validated": True, False or None (no Wi-Fi found), "default": "WIFI", "MOBILE", … or None}
    from rep-k/connectivity.txt."""
    path = run / "connectivity.txt"
    state = {"wifi_validated": None, "default": None}
    if not path.is_file():
        return state
    text = path.read_text(encoding="utf-8", errors="replace")
    transports = {}
    for match in NETWORK_AGENT.finditer(text):
        transports.setdefault(match.group(1), (match.group(2), "IS_VALIDATED" in match.group(4).split("&")))
    wifi = [validated for transport, validated in transports.values() if transport == "WIFI"]
    state["wifi_validated"] = wifi[0] if wifi else None
    default = DEFAULT_NETWORK.search(text)
    if default and default.group(1) in transports:
        state["default"] = transports[default.group(1)][0]
    return state


def unreachable_tests(run):
    """The tests (Class.method) whose own part of the run says ENETUNREACH: the logcat of the test
    (results/.../logcat-<package.Class>-<method>.txt) or the app's diagnostic log kept for it
    (evidence/<Class>.<method>.diagnostic.txt). Review of #275, round 4: a run-wide search named
    every failure of the run after the environment, an unrelated one too."""
    names = set()
    if not run.is_dir():
        return names
    for path in run.rglob("logcat-*.txt"):
        classname, _, method = path.name[len("logcat-"):-len(".txt")].partition("-")
        if method and "ENETUNREACH" in path.read_text(encoding="utf-8", errors="replace"):
            names.add(f"{classname.rsplit('.', 1)[-1]}.{method}")
    for path in (run / "evidence").glob("*.diagnostic.txt") if (run / "evidence").is_dir() else []:
        if "ENETUNREACH" in path.read_text(encoding="utf-8", errors="replace"):
            names.add(path.name[:-len(".diagnostic.txt")])
    return names


# A connection lost inside the emulator (big runs 51656579230 and 51780678109): the test camera on
# the host saw a connection open and close with no request (camera.log), while the guest's connect
# or first request in that very second timed out. The emulator's network passed the handshake on
# the host's side and lost it on the way to the guest. Label only: the test stays red, and by the
# owner's decision in issue #361 the job may be restarted once by hand, said so in the report.
LOST_CONNECTION = "environment: a connection was lost inside the emulator"
CAMERA_LINE = re.compile(r"^(\d{4}/\d\d/\d\d) (\d\d:\d\d:\d\d) (\w+) \[RTSP\] \[(conn|session) ([^\]]+)\] (.*)$")
SILENT_MIN_S = 5
# The words of NetworkSpan.kt: a gap in the sound with a completed scan and a pause of the relay's
# reads from the camera, proven by the test itself. A label only; no restart rule goes with it.
GAP_AROUND_SCAN = "environment: the camera's data stopped on the emulator's Wi-Fi around a scan"
# A scan is beside a lost connect when it completed this long before or after it (0.3 to 1.1 s after
# it in the five cases of 24 and 25 December 2026).
SCAN_BEFORE_S, SCAN_AFTER_S = 1, 2
CONNECT_MARKS = ("Network: way to the camera", "connecting to", "RtspClient: OPTIONS", "failed to connect to")
TIMEOUT_MARKS = re.compile(r"ConnectTimeoutException|SocketTimeoutException|CONNECT_TIMEOUT|no answer from|[Tt]imed out")
STAMP = re.compile(r"(?:^|\s|log: )(\d\d):(\d\d):(\d\d)\.(\d{3}) ")


def seconds(hh, mm, ss, ms="0"):
    return int(hh) * 3600 + int(mm) * 60 + int(ss) + int(ms) / 1000


def silent_connections(directory):
    """Seconds of the day at which the camera saw a connection open that closed (EOF) at least
    SILENT_MIN_S later without a session and, where the log is at debug level, without a request."""
    path = directory / "camera.log"
    if not path.is_file():
        return []
    opened, talked, sessions, found = {}, set(), set(), []
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        match = CAMERA_LINE.match(line.strip())
        if not match:
            continue
        _, clock, _, kind, who, rest = match.groups()
        at = seconds(*clock.split(":"))
        if kind == "session":
            created = re.search(r"created by (\S+)", rest)
            if created:
                sessions.add(created.group(1))
        elif rest == "opened":
            opened[who] = at
        elif rest.startswith("[c->s]"):
            talked.add(who)
        elif rest.startswith("closed") and who in opened:
            began = opened.pop(who)
            if (at - began) % 86400 >= SILENT_MIN_S and "EOF" in rest:
                found.append((began, who))
    # A session or a request of the connection may stand anywhere in the log.
    return [began for began, who in found if who not in sessions and who not in talked]


def lost_connection(texts, silent):
    """The second of the day at which a test's own lines (its failure, its diagnostic log) show a
    connect or first request within a second of a silent connection of the camera and a timeout after
    it, or None."""
    if not silent:
        return None
    lines = [line for text in texts for line in text.splitlines()]
    for line in lines:
        stamp = STAMP.search(line)
        if not stamp or not any(mark in line for mark in CONNECT_MARKS):
            continue
        at = seconds(*stamp.groups())
        for began in silent:
            # camera.log counts whole seconds: the connection opened in [began, began + 1).
            if began - 1 <= at < began + 2:
                for later in lines:
                    other = STAMP.search(later)
                    if other and TIMEOUT_MARKS.search(later) and 0 <= seconds(*other.groups()) - at <= 15:
                        return at
                if any(TIMEOUT_MARKS.search(line) for line in lines[:3]):
                    return at
    return None


def own_texts(run, name):
    """A failed test's own diagnostic log (evidence/<Class>.<method>.diagnostic.txt)."""
    path = run / "evidence" / f"{name}.diagnostic.txt"
    return [path.read_text(encoding="utf-8", errors="replace")] if path.is_file() else []


def read_runs(directory, runs):
    """Per run k (1..runs): {"status": exit code or None, "cases": {test: (outcome, lines)}}."""
    result = {}
    for k in range(1, runs + 1):
        run = directory / f"rep-{k}"
        status = None
        if (run / "status").is_file():
            text = (run / "status").read_text(encoding="utf-8").strip()
            status = int(text) if text.lstrip("-").isdigit() else None
        cases = {}
        unreadable = []
        files = sorted(run.rglob("TEST-*.xml")) if run.is_dir() else []
        for classname, method, outcome, lines in SUMMARY.read_cases(files, unreadable):
            name = SUMMARY.short_name(classname, method)
            # A test that ran twice in one run (two devices) counts as failed if it failed once,
            # otherwise by its later result.
            previous = cases.get(name)
            if previous is None or previous[0] != "failed":
                cases[name] = (outcome, lines)
        result[k] = {"status": status, "cases": cases, "unreadable": unreadable, "present": run.is_dir(),
                     "tap_repeats": tap_repeats(run), "picture_branches": picture_branches(run),
                     "native_crashes": native_crashes(run), "systemui_crashes": systemui_crashes(run),
                     "shed_notifications": shed_notifications(run), "wifi_scans": wifi_scans(run),
                     "jank_measured": jank_measured(run), "restarted_steps": restarted_steps(run),
                     "adb_drops": adb_drops(run),
                     "log_begins_late": log_begins_late(run), "network": network_state(run),
                     "wifi_path": wifi_path(run), "unreachable": unreachable_tests(run),
                     "own_texts": {name: own_texts(run, name) for name, (outcome, _) in cases.items() if outcome == "failed"}}
    return result


CRASH_PREFIX = "android-test.testRunFailed"
MISSING_CLASSES_NAMED = 10


def judge_job(runs, scope, known, allowed, fault="", boot_lines=(), environment_failure=False, silent=(), planned=()):
    tests = sorted({name for run in runs.values() for name in run["cases"]})
    report = {"failed": [], "flaky": [], "skipped": [], "incomplete": [], "known": [], "known_passing": [],
              "allowed_skips": [], "problems": [], "tests": {}, "tap_repeats": [], "picture_branches": {},
              "wifi_not_validated": [], "wifi_no_path": [], "no_path_failures": [], "lost_connection_failures": [], "lost_at_scan": [], "wifi_scans": [],
              "shed_reported": [], "jank_measured": [], "restarted_steps": [], "adb_drops": [], "boots": list(boot_lines), "reboots": max(len(boot_lines) - 1, 0),
              "environment_failure": environment_failure}
    if environment_failure:
        # emulator.sh found no Wi-Fi path to the host in any boot and ran no test: a red of its own.
        report["problems"].append(f"{ENVIRONMENT_FAILURE}: the emulator's Wi-Fi had no path to the host in "
                                  f"{len(boot_lines)} boot(s); no test ran")
    for k, run in sorted(runs.items()):
        if environment_failure:
            continue
        if not run["present"]:
            report["problems"].append(f"run {k}: no results at all (the job broke off before it)")
        elif not run["cases"]:
            report["problems"].append(f"run {k}: no test ran (Gradle exit code {run['status']})")
        elif not any(outcome in ("passed", "failed") for outcome, _ in run["cases"].values()):
            report["problems"].append(f"run {k}: no test passed or failed, every one was skipped")
        # A class that is missing in every run is no "incomplete" test: no run knows its tests.
        silent_classes = sorted(set(planned) - {name.split(".", 1)[0] for name in run["cases"]}) if run["cases"] else []
        if silent_classes:
            report["problems"].append(f"run {k}: {len(silent_classes)} of {len(planned)} planned test classes left no result: "
                                      f"{', '.join(silent_classes[:MISSING_CLASSES_NAMED])}{', ...' if len(silent_classes) > MISSING_CLASSES_NAMED else ''}")
        for item in run["unreadable"]:
            report["problems"].append(f"run {k}: unreadable result file {item}")
        failures = [name for name, (outcome, _) in run["cases"].items() if outcome == "failed"]
        # The instrumentation reports a crashed process as a failed pseudo test; the tests after the
        # crash did not run. A problem, not a catch of the counter-proof (run 51456837247: a native
        # crash of Media3 in a shard of alarm-silent counted as "caught by").
        for crash in run.get("native_crashes", []):
            if crash.startswith(UNKNOWN_PROCESS):
                report["problems"].append(f"run {k}: {crash}")
            else:
                report["problems"].append(f"run {k}: native crash of the app (issue 336 if it is the codec one): {crash}")
        if run.get("log_begins_late"):
            report["problems"].append(f"run {k}: the log of the run has lost its start (the log buffer was too small), "
                                      "so crashes and dropped notifications were looked for in a part of it only")
        if run["cases"]:
            report["wifi_scans"].append(len(run.get("wifi_scans", [])))
        report["restarted_steps"] += [f"run {k}, {step}" for step in run.get("restarted_steps", [])]
        report["adb_drops"] += [f"run {k}, {drop}" for drop in run.get("adb_drops", [])]
        if run.get("jank_measured") is not None:
            report["jank_measured"].append([k, *run["jank_measured"]])
        for crash in run.get("systemui_crashes", []):
            report["problems"].append(f"run {k}: {SYSTEMUI_CRASH} during {crash}")
        shed = run.get("shed_notifications") or {}
        for (where, number), count in sorted(shed.get("failing", {}).items()):
            report["problems"].append(f"run {k}: {SHEDDING}: notification {number}, {count} time(s) during {where}")
        for (where, number), count in sorted(shed.get("reported", {}).items()):
            report["shed_reported"].append(f"run {k}: notification {number}, {count} time(s) during {where}")
        for name in failures:
            if name.startswith(CRASH_PREFIX):
                lines = run["cases"][name][1]
                report["problems"].append(f"run {k}: the test process crashed, the tests after it did not run"
                                          f" ({(lines[0] if lines else name).strip()[:160]})")
        if run["cases"] and run["status"] not in (0, None) and not failures:
            report["problems"].append(
                f"run {k}: Gradle failed (exit code {run['status']}) though no test failed: the instrumentation may have crashed")
    for name in tests:
        outcomes = []
        message = []
        for k, run in sorted(runs.items()):
            outcome, lines = run["cases"].get(name, ("missing", []))
            if not run["cases"]:
                outcome = "missing"
            outcomes.append(outcome)
            if outcome == "failed" and not message:
                message = lines
        report["tests"][name] = {"outcomes": outcomes, "message": message}
        ran = [o for o in outcomes if o in ("passed", "failed")]
        failed = outcomes.count("failed")
        skipped = outcomes.count("skipped")
        known_entry = next((entry for entry in known if matches(entry, scope, name)), None)
        if "missing" in outcomes and any(run["cases"] for run in runs.values()):
            if any(o != "missing" for o in outcomes):
                report["incomplete"].append(name)
        if skipped:
            allowed_entry = next((entry for entry in allowed if matches(entry, scope, name)), None)
            # An entry allows a test that never runs in that scope. One whose reason begins with
            # "at times:" allows a skip beside passing runs too: a probe that skips when the
            # instrument fails meanwhile (EarDelayProbeTest on the API 35 and 36 images).
            if allowed_entry and (not ran or allowed_entry["reason"].startswith(AT_TIMES)):
                report["allowed_skips"].append(name)
            else:
                report["skipped"].append(name)
        if failed and failed < len(ran):
            report["flaky"].append(name)
        elif failed and failed == len(ran):
            (report["known"] if known_entry and not fault else report["failed"]).append(name)
        elif ran and known_entry and not fault:
            report["known_passing"].append(name)
    for k, run in sorted(runs.items()):
        network = run.get("network") or {}
        if network.get("wifi_validated") is False:
            report["wifi_not_validated"].append(f"run {k} (default network {network.get('default') or 'unknown'})")
        if run.get("wifi_path") == "failed":
            report["wifi_no_path"].append(f"run {k}")
    for name in report["failed"] + report["flaky"]:
        for k, run in sorted(runs.items()):
            outcome, lines = run["cases"].get(name, ("missing", []))
            if outcome == "failed" and run.get("wifi_path") == "failed" and (
                    UNREACHABLE.search("\n".join(lines)) or name in run.get("unreachable", ())):
                report["no_path_failures"].append(name)
                break
    for name in report["failed"] + report["flaky"]:
        for k, run in sorted(runs.items()):
            outcome, lines = run["cases"].get(name, ("missing", []))
            if outcome != "failed":
                continue
            at = lost_connection(["\n".join(lines)] + run.get("own_texts", {}).get(name, []), list(silent))
            if at is not None:
                report["lost_connection_failures"].append(name)
                if any(at - SCAN_BEFORE_S <= scan <= at + SCAN_AFTER_S for scan in run.get("wifi_scans", [])):
                    report["lost_at_scan"].append(name)
                break
    for k, run in sorted(runs.items()):
        for name, branch in sorted(run.get("picture_branches", {}).items()):
            report["picture_branches"].setdefault(name, []).append(branch)
        for tag, count in sorted(run.get("tap_repeats", {}).items()):
            report["tap_repeats"].append(f"run {k}: `{tag}` tapped again {count} time(s)")
    red = any(report[key] for key in ("failed", "flaky", "skipped", "incomplete", "problems"))
    red = red or (TAP_REPEATS_FAIL and bool(report["tap_repeats"]))
    report["ear"] = ear_counts(report["tests"])
    report["verdict"] = ENVIRONMENT_FAILURE if environment_failure else ("red" if red else "green")
    return report


RESTARTED = "Started once more, because adb had lost the emulator before the step began"


def jank_held(measured):
    return all(count == 0 and switch == "false" for _, count, switch in measured)


def jank_line(measured):
    if jank_held(measured):
        return "Android's measurement of janky animations stayed off in SystemUI."
    runs = "; ".join(f"run {k}: {count} line(s) of FrameTracker, switch at the end: {switch}" for k, count, switch in measured)
    return f"**Android's measurement of janky animations ran in SystemUI**, though quiet-emulator.sh switches it off (reported only): {runs}."


def job_markdown(meta, report):
    lines = [f"### {meta['name']}: {report['verdict']}", ""]
    counts = {key: len(report[key]) for key in ("failed", "flaky", "skipped", "incomplete", "known", "known_passing")}
    lines.append(f"{len(report['tests'])} tests, {meta['runs']} run(s) each. Failed {counts['failed']}, flaky "
                 f"{counts['flaky']}, skipped unexpectedly {counts['skipped']}, incomplete {counts['incomplete']}, "
                 f"known failures {counts['known']}.")
    lines.append("")
    lines += [f"- Problem: {problem}" for problem in report["problems"]]
    if report.get("ear"):
        lines.append(f"- The {ear_line(report['ear'])}".replace("The **ear", "**The ear"))
    if report.get("reboots"):
        lines.append(f"- Booted again before the tests (no Wi-Fi path to the host, a precondition): "
                     f"{report['reboots']} time(s): " + "; ".join(report.get("boots", [])))
    if any(report.get("wifi_scans", [])):
        lines.append(f"- Wi-Fi scans completed in the guest, per run: {', '.join(map(str, report['wifi_scans']))} (reported only).")
    if report.get("restarted_steps"):
        lines.append(f"- {RESTARTED}: {'; '.join(report['restarted_steps'])}.")
    lines += report.get("adb_repeats", [])
    if report.get("adb_drops"):
        lines.append(f"- adb lost the emulator (reported only, issue 413): {'; '.join(report['adb_drops'])}.")
    if report.get("jank_measured"):
        lines.append(f"- {jank_line(report['jank_measured'])}")
    if report.get("wifi_no_path"):
        lines.append(f"- No Wi-Fi path to the host before {', '.join(report['wifi_no_path'])}: a socket bound to "
                     "the Wi-Fi did not reach the host.")
    if report.get("wifi_not_validated"):
        lines.append(f"- Wi-Fi not validated by Android: {', '.join(report['wifi_not_validated'])} (reported only).")
    lines += [f"- {SHEDDING}, an id that shed-ids.txt reports only: {item}" for item in report.get("shed_reported", [])]
    lines += [f"- Tap after typing repeated{'' if TAP_REPEATS_FAIL else ' (reported only)'}: {item}"
              for item in report.get("tap_repeats", [])]
    for key, heading in (("failed", "Failed"), ("flaky", "Flaky"), ("skipped", "Skipped unexpectedly"),
                         ("incomplete", "Missing in a run"), ("known", "Known failure"),
                         ("known_passing", "Known failure that passes now, remove its line"),
                         ("allowed_skips", "Skipped as allowed")):
        for name in report[key]:
            outcomes = " ".join(report["tests"][name]["outcomes"])
            cause = f", {NO_PATH}" if key in ("failed", "flaky") and name in report.get("no_path_failures", []) else ""
            if key in ("failed", "flaky") and name in report.get("lost_connection_failures", []):
                around = " around a Wi-Fi scan in the guest" if name in report.get("lost_at_scan", []) else ""
                cause += f", {LOST_CONNECTION}{around} (may be restarted once by hand, decided in issue #361)"
            if key in ("failed", "flaky") and GAP_AROUND_SCAN in "\n".join(report["tests"][name]["message"]):
                cause += f", {GAP_AROUND_SCAN}"
            lines.append(f"- {heading}: `{name}` ({outcomes}){cause}")
    lines.append("")
    for name in report["failed"] + report["flaky"]:
        lines.append(f"<details><summary><code>{name}</code></summary>")
        lines.append("")
        lines += SUMMARY.message_block(report["tests"][name]["message"])
        lines.append("</details>")
        lines.append("")
    return lines


def command_job(arguments):
    runs = read_runs(arguments.directory, arguments.runs)
    meta = {"name": arguments.name, "scope": arguments.scope, "fault": arguments.fault or "", "runs": arguments.runs,
            "url": arguments.job_url or ""}
    boot_lines, environment_failure = boots(Path(arguments.directory))
    report = judge_job(runs, arguments.scope, known_failures(), allowed_skips(), arguments.fault or "",
                       boot_lines, environment_failure, silent_connections(Path(arguments.directory)),
                       planned_classes(arguments.arguments))
    # e2e/run-shard.sh repeated a run that only lost adb's connection, or says why it did not.
    drops = SUMMARY.ADB_DROP.all_drops(Path(arguments.directory))
    report["adb_repeats"] = [f"- {SUMMARY.ADB_DROP.TITLE}, {drop['label']}: {SUMMARY.ADB_DROP.outcome(drop)} (issue 413). "
                             + "; ".join(f"{'shown' if shown else 'NOT shown'}: {what} ({evidence})" for what, shown, evidence in drop["checks"])
                             for drop in drops]
    report["adb_repeated"] = any(drop["repeat"] for drop in drops)
    out = Path(arguments.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "verdict.json").write_text(json.dumps({"meta": meta, "report": report}, indent=1), encoding="utf-8")
    text = "\n".join(job_markdown(meta, report))
    (out / "summary.md").write_text(text + "\n", encoding="utf-8")
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(text + "\n")
    if os.environ.get("GITHUB_ACTIONS") == "true" and not meta["fault"]:
        for key in ("failed", "flaky", "skipped", "incomplete"):
            for name in report[key]:
                message = "\n".join(report["tests"][name]["message"]) or key
                print(f"::error title={SUMMARY.annotation(key + ': ' + name).replace(',', '%2C').replace(':', '%3A')}::"
                      f"{SUMMARY.annotation(message)}")
    # A fault's failed tests are its purpose, and the report judges them. A problem is not: a run that
    # broke off shows nothing about the fault, so its own job says so and is red.
    if meta["fault"]:
        if os.environ.get("GITHUB_ACTIONS") == "true":
            for problem in report["problems"]:
                print(f"::error title={SUMMARY.annotation(meta['name']).replace(',', '%2C').replace(':', '%3A')}::"
                      f"{SUMMARY.annotation(problem)}")
        return 1 if report["problems"] else 0
    return 1 if report["verdict"] != "green" else 0


# --- the whole run -----------------------------------------------------------------------------

def image_limits(jobs, allowed, lines):
    """Tests skipped under an "image limit" entry that passed in no job; adds a line each."""
    limited = {}
    for job in jobs:
        for name in job["report"]["allowed_skips"]:
            entry = next((e for e in allowed if matches(e, job["meta"]["scope"], name)), None)
            if entry and entry["reason"].startswith("image limit"):
                limited.setdefault(name, []).append(job["meta"]["scope"])
    red = False
    for name, scopes in sorted(limited.items()):
        passed = any("passed" in job["report"]["tests"].get(name, {}).get("outcomes", []) for job in jobs)
        if not passed:
            lines.append(f"- **Skipped everywhere**: `{name}` is allowed to skip as an image limit "
                         f"({', '.join(sorted(set(scopes)))}), but it passed in no job of this run.")
            red = True
    return red


def caught_by(pattern, text, names, tests):
    """Whether a test of `names` that matches `pattern` failed with a message that the regular
    expression `text` finds (any message when it is empty)."""
    for name in names:
        if fnmatch.fnmatchcase(name, pattern):
            message = "\n".join(tests.get(name, {}).get("message", []))
            if not text or re.search(text, message):
                return True
    return False


def text_for(text, expected, index):
    """The expected text of the index-th expected test: one text for all, or one per test."""
    texts = text if isinstance(text, list) else [text]
    return texts[index] if len(texts) == len(expected) else texts[0]


def counter_proof(jobs, fault_list, narrowed=False):
    """Per fault of faults.txt: the tests that caught it, and whether the expected ones did.

    A fault is caught only when each of its expected tests ran in a job of the fault and failed (with
    the expected text of faults.txt, where it names one). An expected test without a result is not
    caught, unless the run was narrowed (inputs shards or tests) and so may not have run it. A job
    of the fault with a problem (no results, a run that broke off) makes the row INCOMPLETE: the
    fault was not shown to be caught (review of #275, M2)."""
    # A test that fails without any fault as well proves nothing about a fault (trial run
    # 51194999996: a broken warm-up of the soak "caught" three faults).
    red_anyway = {name for job in jobs if not job["meta"]["fault"]
                  for name, test in job["report"]["tests"].items() if "failed" in test["outcomes"]}
    rows = []
    for fault, entry in fault_list.items():
        targets, expected = entry[0], entry[1]
        text = entry[2] if len(entry) > 2 else ""
        own = [job for job in jobs if job["meta"]["fault"] == fault]
        if not own:
            continue
        tests = {}
        for job in own:
            for name, test in job["report"]["tests"].items():
                if "failed" in test["outcomes"] and name not in tests:
                    tests[name] = test
        failed = set(tests)
        real = sorted(failed - red_anyway)
        problems = [f"(problem) {problem}" for job in own for problem in job["report"]["problems"]]
        ran = {name for job in own for name in job["report"]["tests"]}
        missing = []
        for index, pattern in enumerate(expected):
            wanted = text_for(text, expected, index)
            if not any(fnmatch.fnmatchcase(name, pattern) for name in ran):
                if not narrowed:
                    missing.append(f"{pattern} (no result)")
            elif not caught_by(pattern, wanted, real, tests):
                missing.append(pattern if not wanted else f"{pattern} (not failed with \"{wanted}\")")
        if problems:
            verdict = "INCOMPLETE"
        elif not real:
            verdict = "NOT CAUGHT"
        elif missing:
            verdict = "caught, but not as expected"
        else:
            verdict = "caught"
        # Without an expected text any failure of the expected tests counted (review of #275, S1).
        rows.append({"fault": fault, "targets": targets, "expected": expected, "text": text,
                     "by_name": verdict == "caught" and not text,
                     "caught": real + problems, "missing": missing, "verdict": verdict,
                     "red_anyway": sorted(failed & red_anyway)})
    return rows


def command_report(arguments):
    jobs = []
    for path in sorted(Path(arguments.directory).rglob("verdict.json")):
        jobs.append(json.loads(path.read_text(encoding="utf-8")))
    today = datetime.date.fromisoformat(arguments.today) if arguments.today else datetime.date.today()
    lines = [f"## Big run: {{verdict}}", ""]
    if arguments.run_url:
        lines += [f"Run: {arguments.run_url}. Evidence (JUnit XML, logcat, diagnostic logs, screenshots, screen "
                  "recordings of failed runs) in the artifacts `big-run-<job>`.", ""]
    if arguments.narrowed:
        # Review of #275, round 2: a narrowed run does not show that the expected tests failed.
        lines += ["**Narrowed run** (inputs shards or tests): not every test ran. In the counter-proof an expected "
                  "test that was not planned is not counted as missing, so its \"caught\" may rest on any failing "
                  "test of the fault.", ""]
    red = False
    if arguments.expected_jobs is not None and len(jobs) < arguments.expected_jobs:
        lines += [f"- **{arguments.expected_jobs - len(jobs)} of {arguments.expected_jobs} jobs left no verdict** "
                  "(cancelled, timed out or broke off before the summary).", ""]
        red = True

    # Block 7 is judged here from its JUnit XML, and audible-sound.yml judges it too, also by the
    # driver errors of passing runs (bound) and with its one repeat (review of #275, S4): its red
    # counts as well.
    if arguments.audible_result not in ("", "success", "skipped"):
        lines += [f"- **Block 7: `audible-sound.yml` ended `{arguments.audible_result}`** (see its job; for example "
                  "more audio driver errors than the bound in a passing run, or a test that failed while the ear listened).", ""]
        red = True

    # The same tests on the release build with R8 (block 9), judged by audible-sound.yml alone.
    release_heard = getattr(arguments, "audible_release_result", "")
    if release_heard == "success":
        lines += ["- Block 9: the audible sound on the release build with R8 passed (`audible-sound.yml`).", ""]
    elif release_heard not in ("", "skipped"):
        lines += [f"- **Block 9: the audible sound on the release build with R8 ended `{release_heard}`** "
                  "(see its job).", ""]
        red = True

    # Per block.
    normal = [job for job in jobs if not job["meta"]["fault"]]
    lines += ["| Job | Verdict | Tests | Failed | Flaky | Skipped | Incomplete | Known failures |",
              "|---|---|---|---|---|---|---|---|"]
    for job in sorted(normal, key=lambda j: j["meta"]["name"]):
        report = job["report"]
        name = job["meta"]["name"]
        if job["meta"].get("url"):
            name = f"[{name}]({job['meta']['url']})"
        lines.append(f"| {name} | {report['verdict']} | {len(report['tests'])} | {len(report['failed'])} | "
                     f"{len(report['flaky'])} | {len(report['skipped'])} | {len(report['incomplete'])} | {len(report['known'])} |")
        red = red or report["verdict"] != "green"
    lines.append("")
    for job in sorted(normal, key=lambda j: j["meta"]["name"]):
        if job["report"]["verdict"] != "green" or job["report"]["known_passing"]:
            lines += job_markdown(job["meta"], job["report"])

    # A skip allowed as a limit of one image ("image limit: ..." in allowed-skips.txt) must not hide
    # a test that runs nowhere: it has to pass in some job of the run that ran it.
    red = red or image_limits(normal, allowed_skips(), lines)

    # Known failures past their date, for the scopes that ran.
    scopes = {job["meta"]["scope"] for job in jobs}
    for entry in known_failures():
        if entry["expires"] < today and any(fnmatch.fnmatchcase(scope, entry["scope"]) for scope in scopes):
            lines.append(f"- **Known failure past its date** ({entry['expires']}): `{entry['scope']} {entry['test']}`, "
                         f"{entry['reason']}. Look again, then remove the line or give it a new date.")
            red = True
    lines.append("")

    # The ear probe: per job how many probes measured, and per Android version at least one
    # measured early and one measured late probe over the whole run, or the run is red.
    for job in normal:
        job["report"].setdefault("ear", ear_counts(job["report"]["tests"]))
    probed = [job for job in sorted(normal, key=lambda j: j["meta"]["name"]) if job["report"]["ear"]]
    if probed:
        lines += ["### Ear probe", "",
                  "The real delay from the camera to the emulator's speaker, heard by the host (N3, bound 2 s). A probe "
                  "skipped because the image's audio driver failed measured nothing.", "",
                  "| Job | Measured |", "|---|---|"]
        per_api = {}
        for job in probed:
            lines.append(f"| {job['meta']['name']} | {ear_line(job['report']['ear'])} |")
            api = job["meta"]["scope"].split("@", 1)[-1]
            for kind, count in job["report"]["ear"].items():
                per_api.setdefault(api, {}).setdefault(kind, 0)
                per_api[api][kind] += count[0]
        lines.append("")
        for api, kinds in sorted(per_api.items()):
            short = [kind for kind, _ in EAR_PROBES if not kinds.get(kind)]
            if short:
                lines.append(f"- **Nothing measured on API {api}**: no {' and no '.join(short)} ear probe measured in "
                             "this run, so the delay to the speaker is unknown there.")
                red = True
        lines.append("")

    # The environment: boots without a Wi-Fi path to the host (booted again before the tests, per
    # Android version), runs without it, and the failures named after it (reported; red above).
    reboots = {}
    for job in jobs:
        api = job["meta"]["scope"].split("@", 1)[-1]
        reboots.setdefault(api, [0, 0, 0])
        reboots[api][0] += 1
        reboots[api][1] += job["report"].get("reboots", 0)
        reboots[api][2] += 1 if job["report"].get("environment_failure") else 0
    if any(count[1] or count[2] for count in reboots.values()):
        lines += ["### Boots without a Wi-Fi path to the host", "",
                  "In some boots the emulator's Wi-Fi does not reach the host at all; emulator.sh then boots again "
                  "before any test (a precondition of the device, at most three boots). A job whose three boots all "
                  f"failed ends as \"{ENVIRONMENT_FAILURE}\", red.", "",
                  "| Android | Jobs | Booted again | Environment failures |", "|---|---|---|---|"]
        lines += [f"| {api} | {count[0]} | {count[1]} | {count[2]} |" for api, count in sorted(reboots.items())]
        lines.append("")
    without = [job for job in sorted(normal, key=lambda j: j["meta"]["name"])
               if job["report"].get("wifi_no_path") or job["report"].get("wifi_not_validated")]
    if without:
        lines += ["### Runs without a Wi-Fi path to the host, or with the Wi-Fi not validated", "",
                  "Before each run suite.sh checks that a socket bound to the Wi-Fi reaches the host. Failures with "
                  f"ENETUNREACH in a run without that path are named \"{NO_PATH}\"; they stay red. "
                  "Android's validation of the Wi-Fi is reported beside it only.", "",
                  "| Job | No path before | Not validated | Failures named after the environment |", "|---|---|---|---|"]
        lines += [f"| {job['meta']['name']} | {', '.join(job['report'].get('wifi_no_path', [])) or '–'} | "
                  f"{', '.join(job['report'].get('wifi_not_validated', [])) or '–'} | "
                  f"{', '.join(f'`{name}`' for name in job['report'].get('no_path_failures', [])) or 'none'} |"
                  for job in without]
        lines.append("")

    # What was done twice, or was not as the set-up says, stands in the report of a green run as well.
    restarted = [f"- {job['meta']['name']}: {'; '.join(job['report']['restarted_steps'])}"
                 for job in sorted(jobs, key=lambda j: j["meta"]["name"]) if job["report"].get("restarted_steps")]
    if restarted:
        lines += ["### Lifecycle steps started once more", "",
                  f"{RESTARTED}. adb or the emulator's adbd said so within ten seconds of the start, the app's process was the same and the step had not begun.", "",
                  *restarted, ""]
    dropped = [job for job in sorted(jobs, key=lambda j: j["meta"]["name"]) if job["report"].get("adb_drops")]
    if dropped:
        count = sum(len(job["report"]["adb_drops"]) for job in dropped)
        lines += ["### adb lost the emulator", "",
                  f"{count} time(s) in {len(dropped)} of {len(jobs)} jobs (issue 413). A step or a test run that breaks off "
                  "with it is red though neither the app nor a test failed. Times are the emulator's; adb.log and "
                  "emulator.log are in the job's evidence. Reported only.", ""]
        lines += [f"- {job['meta']['name']} ({job['report']['verdict']}): {'; '.join(job['report']['adb_drops'])}" for job in dropped]
        lines.append("")
    repeated = [job for job in sorted(jobs, key=lambda j: j["meta"]["name"]) if job["report"].get("adb_repeats")]
    if repeated:
        lines += ["### Test runs that adb's lost connection broke off", "",
                  "Repeated once per job, and only with the evidence that nothing but the connection broke (the owner's rule of "
                  "issue 361). Not a retry of a failed test: the results of the broken-off run are not counted.", ""]
        again = [job["meta"]["name"] for job in repeated if job["report"].get("adb_repeated")]
        if again:
            lines += [SUMMARY.ADB_DROP.frequency_line(again).replace("#413", "413"), ""]
            red = red or len(again) > SUMMARY.ADB_DROP.REPEATED_JOBS
        for job in repeated:
            lines += [f"- **{job['meta']['name']}** ({job['report']['verdict']})", *[f"  {line}" for line in job["report"]["adb_repeats"]]]
        lines.append("")
    judged = [job for job in sorted(jobs, key=lambda j: j["meta"]["name"]) if job["report"].get("jank_measured")]
    if judged:
        ran = [job for job in judged if not jank_held(job["report"]["jank_measured"])]
        lines += ["### Android's measurement of janky animations", "",
                  "It can end SystemUI in the middle of a test, so quiet-emulator.sh switches it off. Reported only. "
                  f"It stayed off in {len(judged) - len(ran)} of {len(judged)} jobs.", ""]
        lines += [f"- {job['meta']['name']}: {jank_line(job['report']['jank_measured'])}" for job in ran]
        lines += [""] if ran else []

    # Jobs with a failure that carries the label of a connection lost inside the emulator: by the
    # owner's decision (issue #361) such a job may be restarted once by hand where it has no other
    # failure; the run stays red.
    lost = [job for job in sorted(normal, key=lambda j: j["meta"]["name"]) if job["report"].get("lost_connection_failures")]
    if lost:
        lines += ["### May be restarted once by hand (decided in issue #361)", "",
                  f"Failures named \"{LOST_CONNECTION}\": the test camera saw the connection open and close with no "
                  "request while the test's own connect timed out. The cause is the test setup, not the app. The run "
                  "stays red; a job without other failures may be restarted once by hand, which is stated and "
                  "does not count as repeating a test.", "",
                  "| Job | Failures named so | Other failures |", "|---|---|---|"]
        for job in lost:
            named = job["report"]["lost_connection_failures"]
            other = [f"`{n}`" for key in ("failed", "flaky", "skipped", "incomplete")
                     for n in job["report"].get(key, []) if n not in named]
            other += [f"{len(job['report']['problems'])} problem(s)"] if job["report"].get("problems") else []
            lines.append(f"| {job['meta']['name']} | {', '.join(f'`{n}`' for n in named)} | {', '.join(other) or 'none'} |")
        lines.append("")

    # Which way H.265 pictures went, per job and so per image (reported only).
    branches = [(job["meta"]["name"], name, runs) for job in sorted(normal, key=lambda j: j["meta"]["name"])
                for name, runs in sorted(job["report"].get("picture_branches", {}).items())]
    if branches:
        lines += ["### H.265 picture per image", "",
                  "Whether the emulator decoded the H.265 picture or its decoder failed and rested (#180), per run "
                  "of the job. Reported only.", "", "| Job | Format | Runs |", "|---|---|---|"]
        lines += [f"| {job} | {name} | {' '.join(runs)} |" for job, name, runs in branches]
        lines.append("")

    # The counter-proof.
    rows = counter_proof(jobs, read_faults(), arguments.narrowed)
    if rows:
        lines += ["### Counter-proof", "",
                  "Each fault is a debug build broken on purpose (Faults.kt). It must turn tests red.", "",
                  "| Fault | Verdict | Caught by | Expected | Not caught as expected |", "|---|---|---|---|---|"]
        for row in rows:
            caught = "<br>".join(f"`{name}`" for name in row["caught"][:25]) or "nothing"
            if len(row["caught"]) > 25:
                caught += f"<br>and {len(row['caught']) - 25} more"
            if row["red_anyway"]:
                caught += "<br>(not counted, red without the fault too: " + ", ".join(f"`{name}`" for name in row["red_anyway"]) + ")"
            if row["verdict"] != "caught":
                verdict = f"**{row['verdict']}**"
            elif row.get("by_name"):
                verdict = "caught by test name only"
            else:
                verdict = "caught"
            expected = ", ".join(f"`{e}`" for e in row["expected"])
            if row.get("text"):
                texts = row["text"] if isinstance(row["text"], list) else [row["text"]]
                expected += " with " + " / ".join(f"\"{t}\"" for t in texts)
            missing = ", ".join(f"`{m}`" for m in row["missing"]) or "–"
            lines.append(f"| {row['fault']} | {verdict} | {caught} | {expected} | {missing} |")
            red = red or row["verdict"] != "caught"
        lines.append("")
        for row in rows:
            if row["verdict"] == "NOT CAUGHT":
                lines.append(f"- **Finding: no test notices the fault `{row['fault']}`.**")
        lines.append("")

    verdict = "red" if red else "green"
    text = "\n".join(lines).replace("{verdict}", verdict)
    Path(arguments.out).write_text(text + "\n", encoding="utf-8")
    print(text)
    return 1 if red else 0


def read_faults(path=HERE / "faults.txt"):
    """{fault: (targets, expected tests, expected text)}. The text follows a " | " and may be empty;
    several texts, each after its own " | ", go to the expected tests in their order. A text is a
    regular expression."""
    result = {}
    for fields in read_list(path, 2):
        name, rest = fields
        rest, *texts = rest.split(" | ")
        targets, *expected = rest.split()
        texts = [text.strip() for text in texts]
        if len(texts) > 1 and len(texts) != len(expected):
            raise ValueError(f"faults.txt, {name}: {len(texts)} texts for {len(expected)} tests")
        result[name] = (targets.split(","), expected, texts if len(texts) > 1 else (texts[0] if texts else ""))
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    job = commands.add_parser("job")
    job.add_argument("directory", type=Path)
    job.add_argument("--name", required=True)
    job.add_argument("--scope", required=True)
    job.add_argument("--fault", default="")
    job.add_argument("--runs", type=int, required=True)
    job.add_argument("--out", required=True)
    job.add_argument("--job-url", default="")
    # The Gradle arguments that picked the job's tests, given as --arguments=...: every class they
    # name must have left a result in each run.
    job.add_argument("--arguments", default="")
    report = commands.add_parser("report")
    report.add_argument("directory", type=Path)
    report.add_argument("--out", required=True)
    report.add_argument("--run-url", default="")
    report.add_argument("--expected-jobs", type=int)
    report.add_argument("--today", default="")
    # The run was narrowed to some shards or tests: an expected test of the counter-proof that has
    # no result may simply not have been planned.
    report.add_argument("--narrowed", action="store_true")
    # needs.audible.result of big-run.yml, when block 7 was planned.
    report.add_argument("--audible-result", default="")
    # needs.audible-release.result, when block 9 was planned.
    report.add_argument("--audible-release-result", default="")
    arguments = parser.parse_args(argv)
    return command_job(arguments) if arguments.command == "job" else command_report(arguments)


if __name__ == "__main__":
    sys.exit(main())
