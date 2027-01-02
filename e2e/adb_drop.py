#!/usr/bin/env python3
"""Whether a test run broke off only because adb lost the emulator (issue #413), for run-shard.sh.

  adb_drop.py whole <work> <results>               exit 0 if the results are those of a whole run without a
                                                   failure, for a run that Gradle calls a success
  adb_drop.py suspected <work> <results>           exit 0 if the host's side shows a lost connection
  adb_drop.py judge <drop> <results> [...]         exit 0 if the run may be repeated; writes drop.json
  adb_drop.py repeated <drop> <exit code>          notes how the repeat ended
  adb_drop.py frequency <dir> [--limit N]          in how many jobs of a whole run a run was repeated;
                                                   exit 1 if in more than N

The rule (the owner's decision in issue #413, after the one in issue #361 that a fault of the set-up is
explained and the measurement taken again): a run is repeated once, by itself, only if ALL of this is
shown. Anything that cannot be read counts as not shown.

  1. The host lost the connection: adb or the adb server says so.
  2. The run broke off: "Test run failed to complete", and no test has a failure of its own. Gradle
     marks the test that was running with "Test failed with status -1" and no stack trace.
  3. The same emulator process ran before and after, on the host.
  4. The same boot: system_server and adbd have the same process ids, and the uptime went on.
  5. The emulator's log reaches back to the start of the run, and adbd names the end of the connection.
  6. That log has no crash, native crash, ANR or kill of a process of the app, and no failed test.
  7. The process that ran the tests was still alive after the drop.
  8. The running test was not hanging: the log's last start or end of a test lies at most
     LONGEST_TEST_SECONDS before the drop.
  9. No run of this job was repeated before.
"""

import argparse
import datetime
import gzip
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

HOST_LOST = re.compile(r"adb: device offline|adb: device '[^']*' not found|adb: no devices/emulators found"
                       r"|emulator-\d+: connection terminated.*")
BROKE_OFF = re.compile(r"Test run failed to complete\. Expected \d+ tests, received \d+")
RUNNING_TEST = "Test failed with status -1"
LINE = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+\d+ \w ([^:]*?)\s*: (.*)")
TITLE = "adb lost the emulator"
# A test that hangs is a finding, and a drop during the hang must not repeat it away.
# The slowest of about 10,500 passed tests (nights and big runs of December 2026) took 132 s.
LONGEST_TEST_SECONDS = 180
# More jobs than this with a repeat in one night or one big run are a finding about the set-up.
REPEATED_JOBS = 2


def read_state(path):
    if not path.is_file():
        return {}
    pairs = (line.split("=", 1) for line in path.read_text(encoding="utf-8", errors="replace").splitlines() if "=" in line)
    return {key: value.strip() for key, value in pairs}


def read_text(path):
    return path.read_text(encoding="utf-8", errors="replace") if path.is_file() else ""


def failures(results):
    """[(test, text)] of the failed tests, or None if there is no readable result."""
    files = sorted(results.rglob("TEST-*.xml")) if results.is_dir() else []
    found = []
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            return None
        for case in root.iter("testcase"):
            for failure in [*case.findall("failure"), *case.findall("error")]:
                text = (failure.text or failure.get("message") or "").strip()
                found.append((f"{case.get('classname')}#{case.get('name')}", text))
    return found if files else None


def not_whole(results):
    """Why the results are not those of a whole run without a failure, or None.

    The tests are not counted here: that some are missing is known only from Gradle's own entry
    "Expected N tests, received M", which counts as a failure."""
    found = failures(results)
    if found is None:
        return "no readable results"
    if found:
        return "; ".join(f"{test}: {text.splitlines()[0] if text else 'failed'}" for test, text in found[:5])
    if not any(True for path in results.rglob("TEST-*.xml") for _ in ET.parse(path).getroot().iter("testcase")):
        return "not one test in the results"
    return None


def host_lost(directory):
    match = HOST_LOST.search(read_text(directory / "gradle.log")) or HOST_LOST.search(read_text(directory / "adb.log"))
    return match.group(0) if match else None


def broke_off(results):
    """(whether the run only broke off, the words for it, the test that was running)"""
    found = failures(results)
    if found is None:
        return False, "no readable results", None
    ends = [text for test, text in found if test == "android-test#testRunFailed" and BROKE_OFF.fullmatch(text)]
    running = [test for test, text in found if text == RUNNING_TEST]
    others = [test for test, text in found if text != RUNNING_TEST and not (test == "android-test#testRunFailed" and BROKE_OFF.fullmatch(text))]
    if others:
        return False, f"failed by itself: {', '.join(others[:5])}", None
    if len(ends) != 1 or len(running) > 1:
        return False, f"{len(ends)} run(s) broke off, {len(running)} test(s) were running", None
    return True, ends[0], running[0] if running else None


def crash_of_the_app(tag, text, package, test_pid):
    """The words of a line that says a process of the app crashed, hung or was killed, else None."""
    own = re.escape(package) + r"(?![\w])"
    if tag == "AndroidRuntime" and re.match(rf"Process: {own}", text):
        return text
    if tag == "DEBUG" and re.search(rf">>> {own}[\w.:]* <<<", text):
        return text
    if tag == "libc" and text.startswith("Fatal signal") and (f"pid {test_pid} " in text or re.search(own, text)):
        return text
    if tag == "ActivityManager":
        if re.match(rf"ANR in {own}", text) or re.match(rf"Process {own}.*has died", text) or re.match(rf"Process {own}.*has crashed", text):
            return text
        # "Killing 4711:<process>/u0a216 (adj 905): <reason>"
        killed = re.match(rf"Killing (\d+):({own}[\w.:]*)/\S+ \(adj (-?\d+)\): (.*)", text)
        if killed:
            # The test APK's own process only shows an empty activity; Android ends it once cached.
            spare = killed.group(2) == package + ".test" and killed.group(1) != test_pid and int(killed.group(3)) >= 900
            # What an earlier run or the installation left of the app ends where the tests begin.
            left_over = killed.group(1) != test_pid and killed.group(4).endswith("due to start instr")
            return None if spare or left_over else text
        if re.match(rf"Force stopping {own}", text):
            return text
    return None


def seconds_between(earlier, later):
    """Between two times of the emulator's log, which name no year."""
    try:
        first, second = (datetime.datetime.strptime("2000-" + time, "%Y-%m-%d %H:%M:%S.%f") for time in (earlier, later))
    except ValueError:
        return None
    return (second - first).total_seconds()


def read_log(directory, package, token):
    """What the emulator's log says: {"begins", "dropped", "crashes", "failed", "pids"}."""
    log = {"begins": False, "dropped": None, "since": None, "last": None, "crashes": [], "failed": [], "pids": []}
    try:
        with gzip.open(directory / "logcat.txt.gz", "rt", encoding="utf-8", errors="replace") as file:
            matches = [match for match in map(LINE.match, file) if match]
    except (OSError, EOFError):
        return log
    marked = [i for i, m in enumerate(matches) if m.group(3) == "RunShard" and m.group(4).strip() == f"begins {token}"]
    if not token or not marked:
        return log
    start = [i for i, m in enumerate(matches) if i > marked[-1] and m.group(3) == "ActivityManager"
             and re.match(rf"Force stopping {re.escape(package)} .*start instr", m.group(4))]
    if not start:
        return log
    log["begins"] = True
    window = [match.groups() for match in matches[start[-1] + 1:]]
    log["pids"] = sorted({pid for _, pid, tag, text in window if tag == "TestRunner" and text.startswith("started: ")})
    test_pid = log["pids"][0] if len(log["pids"]) == 1 else ""
    moved = None  # the last start or end of a test so far
    for time, _, tag, text in window:
        if tag == "adbd" and "connection terminated" in text:
            log["dropped"] = f"{time} {text.strip()}"
            log["since"], log["last"] = (seconds_between(moved[0], time), moved[1]) if moved else (None, None)
        elif tag == "TestRunner" and re.match(r"(started|finished): ", text):
            moved = time, text.strip()
        elif tag == "TestRunner" and text.startswith("failed: "):
            log["failed"].append(text.strip())
        else:
            crash = crash_of_the_app(tag, text, package, test_pid)
            if crash:
                log["crashes"].append(f"{time} {crash.strip()}")
    return log


def number(text):
    try:
        return float(text)
    except (TypeError, ValueError):
        return None


def judge(directory, results, package, repeated_before):
    """[[what must be shown, whether it is, the evidence]]"""
    before, after = read_state(directory / "before.txt"), read_state(directory / "after.txt")
    log = read_log(directory, package, read_text(directory / "token").strip())
    lost = host_lost(directory)
    only_broke_off, words, running = broke_off(results)

    def same(key):
        return bool(before.get(key)) and before.get(key) == after.get(key)

    up = number(before.get("uptime")), number(after.get("uptime"))
    went_on = None not in up and up[1] > up[0]
    alive = len(log["pids"]) == 1 and log["pids"][0] in after.get("app", "").split()
    trouble = log["crashes"] + log["failed"]
    return [
        ["the host lost the connection", lost is not None, lost or "no word of it from adb"],
        ["the run broke off and no test failed by itself", only_broke_off, words + (f"; running: {running}" if running else "")],
        ["the emulator's process ran on", same("emulator"), f"before {before.get('emulator') or '?'}, after {after.get('emulator') or '?'}"],
        ["the same boot", same("system_server") and same("adbd") and went_on,
         ", ".join(f"{key} {before.get(key) or '?'} -> {after.get(key) or '?'}" for key in ("system_server", "adbd", "uptime"))],
        ["the emulator's log covers the run and names the drop", log["begins"] and log["dropped"] is not None,
         log["dropped"] or ("no such line of adbd" if log["begins"] else "the log does not reach back to the start of the run")],
        ["no crash, ANR or kill of the app, no failed test", log["begins"] and not trouble,
         "; ".join(trouble[:5]) or ("none in the log" if log["begins"] else "unknown")],
        ["the test process lived on", alive, f"process {', '.join(log['pids']) or '?'}, after the drop {after.get('app') or 'none'}"],
        [f"no test was hanging (at most {LONGEST_TEST_SECONDS} s)", log["since"] is not None and 0 <= log["since"] <= LONGEST_TEST_SECONDS,
         f"{log['since']:.1f} s from \"{log['last']}\" to the drop" if log["since"] is not None else "no start of a test before the drop in the log"],
        ["the first repeat of this job", not repeated_before, "a run was repeated already" if repeated_before else "none before"],
    ]


def all_drops(directory):
    """The drop.json of every drop below a directory, in order."""
    directory = Path(directory)
    found = []
    for path in sorted(directory.glob("*/drop.json") if directory.name == "adb-drops" else directory.rglob("adb-drops/*/drop.json")):
        drop = read_drop(path)
        # Over several jobs (the night) each drop says whose it was.
        above = path.parent.parent.parent
        if directory.name != "adb-drops" and above != directory:
            drop["label"] = f"{above.name}, {drop['label']}"
        found.append(drop)
    return found


def read_drop(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except ValueError:
        return {"label": str(path), "repeat": False, "checks": [["drop.json can be read", False, "it cannot"]]}


def repeated_jobs(directory):
    """The jobs below a directory that repeated a run: as drop.json names them (DROP_JOB), else by the
    folder, <job>/adb-drops/<n>/drop.json. Folders alone do not do for a pull request: GitHub unpacks a
    single artifact without its name."""
    jobs = set()
    for path in Path(directory).rglob("drop.json"):
        top = path.parent.parent
        drop = read_drop(path)
        if drop["repeat"]:
            jobs.add(drop.get("job") or (top.parent.name if top.name == "adb-drops" else top.name))
    return sorted(jobs)


def frequency_line(jobs, limit=REPEATED_JOBS):
    """How often runs were repeated, as one line of a report; "" without a repeat."""
    if not jobs:
        return ""
    line = f"{len(jobs)} job(s) repeated a run because {TITLE} (issue #413): {', '.join(jobs)}."
    return line + (f" **More than {limit}: too often. This run is red, so that the cause is looked for.**" if len(jobs) > limit else "")


def outcome(drop):
    if not drop["repeat"]:
        return "not repeated, stays red"
    code = drop.get("repeat_code")
    return "repeated once, " + ("the repeat did not end" if code is None else "the repeat passed" if code == 0 else "the repeat failed")


def drops_report(drops):
    """Markdown lines about the drops, none without a drop."""
    if not drops:
        return []
    lines = [f"#### {TITLE}: {len(drops)} time(s) (issue #413)", "",
             "A fault of the test set-up, not of a test. The broken-off run is repeated once if the evidence shows that only the "
             "connection broke (the owner's rule of issue #361); its results count from the repeat alone.", ""]
    for drop in drops:
        lines.append(f"- {drop['label']}: {outcome(drop)}")
        lines += [f"  - {'shown' if shown else '**not shown**'}: {what} ({evidence})" for what, shown, evidence in drop["checks"]]
    return lines + [""]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=["whole", "suspected", "judge", "repeated", "frequency"])
    parser.add_argument("directory", type=Path)
    parser.add_argument("argument", nargs="?", help="the directory of the results, or the exit code of the repeat")
    parser.add_argument("--app", default="io.github.sanieldous.napreceiver.debug")
    parser.add_argument("--label", default="the run")
    parser.add_argument("--limit", type=int, default=None, help="frequency: exit 1 if more jobs than this repeated a run")
    parser.add_argument("--out", type=Path, help="frequency: also append the line to this file")
    arguments = parser.parse_args(argv)
    if arguments.command == "frequency":
        jobs = repeated_jobs(arguments.directory)
        # Without a limit (a pull request) it is only said.
        line = frequency_line(jobs, len(jobs) if arguments.limit is None else arguments.limit)
        if line:
            print(line)
            if os.environ.get("GITHUB_ACTIONS") == "true":
                print(f"::warning title={TITLE} (issue 413)::{line}")
            if arguments.out:
                with open(arguments.out, "a", encoding="utf-8") as out:
                    out.write(line + "\n\n")
        return 1 if arguments.limit is not None and len(jobs) > arguments.limit else 0
    path = arguments.directory / "drop.json"

    if arguments.command == "whole":
        why = not_whole(Path(arguments.argument))
        if why:
            print(f"::warning title=Not a whole run::Gradle reports success, but the run counts as failed: {why}")
        return 1 if why else 0
    if arguments.command == "suspected":
        return 0 if host_lost(arguments.directory) else 1
    if arguments.command == "repeated":
        drop = json.loads(path.read_text(encoding="utf-8"))
        drop["repeat_code"] = int(arguments.argument)
        path.write_text(json.dumps(drop, indent=1), encoding="utf-8")
        print(f"{TITLE}, {drop['label']}: {outcome(drop)}.")
        return 0
    earlier = [json.loads(other.read_text(encoding="utf-8")) for other in arguments.directory.parent.glob("*/drop.json") if other != path]
    checks = judge(arguments.directory, Path(arguments.argument), arguments.app, any(drop["repeat"] for drop in earlier))
    repeat = all(shown for _, shown, _ in checks)
    drop = {"label": arguments.label, "job": os.environ.get("DROP_JOB", ""), "repeat": repeat, "checks": checks}
    path.write_text(json.dumps(drop, indent=1), encoding="utf-8")
    print("\n".join(drops_report([drop])).replace("the repeat did not end", "the repeat starts now"))
    if os.environ.get("GITHUB_ACTIONS") == "true":
        missing = "; ".join(what for what, shown, _ in checks if not shown)
        print(f"::warning title={TITLE} (issue 413)::{arguments.label}: "
              + ("only the connection broke; the run is repeated once." if repeat else f"not repeated, not shown: {missing}."))
    return 0 if repeat else 1


if __name__ == "__main__":
    sys.exit(main())
