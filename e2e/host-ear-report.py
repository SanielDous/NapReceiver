#!/usr/bin/env python3
"""Says per run of the audible-sound tests how the emulator's audio driver did.

Usage: host-ear-report.py <results directory with rep-1, rep-2, ...>

Counts the write errors of the emulator's audio driver ("pcm_writei failed ... I/O error" in the
logcat of each test) and lists the failed tests, telling apart those the tests marked "Host audio
broken" (HostEar.HostAudioCheck): they failed while the driver failed, so they are the
instrument's and not findings about the app. A failure without the mark is a finding about the
app. Writes to the log and, in GitHub Actions, to the job summary, with an error annotation when
a failure was the host audio's. Never fails itself; the tests decide whether the job is red.
The files are read as data only.
"""
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MARK = "Host audio broken"


def runs(results):
    found = []
    for path in Path(results).glob("rep-*"):
        match = re.fullmatch(r"rep-(\d+)", path.name)
        if match and path.is_dir():
            found.append((int(match.group(1)), path))
    return sorted(found)


def driver_errors(run):
    # Each test has its own logcat; the windows of two tests may overlap, so count lines once.
    lines = set()
    for log in run.rglob("logcat-*.txt"):
        with open(log, encoding="utf-8", errors="replace") as text:
            lines.update(line for line in text if "pcm_writei failed" in line)
    return len(lines)


def failures(run):
    found = []
    for path in run.rglob("TEST-*.xml"):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                text = (problem.get("message") or "") + (problem.text or "")
                # The mark stands in the first line: "java.lang.AssertionError: Host audio broken: ..."
                found.append((case.get("name", "?"), MARK in text.strip().split("\n", 1)[0]))
    return found


def report(results):
    lines = [
        "### The emulator's audio driver",
        "",
        "| Run | Driver write errors | Failed tests | Of them host audio broken |",
        "|---|---|---|---|",
    ]
    broken_total = 0
    app_total = 0
    for number, run in runs(results):
        errors = driver_errors(run)
        failed = failures(run)
        broken = [name for name, host in failed if host]
        broken_total += len(broken)
        app_total += len(failed) - len(broken)
        print(f"Run {number}: {errors} driver write errors, {len(failed)} failed tests, "
              f"{len(broken)} of them host audio broken {broken or ''}".rstrip())
        lines.append(f"| {number} | {errors} | {len(failed)} | {len(broken)} |")
    lines.append("")
    if broken_total:
        print(f"::error title={MARK}::{broken_total} failed tests failed while the emulator's audio driver "
              "failed (pcm_writei): the instrument's failure, not a finding about the app. "
              "See e2e/README.md, Audible sound.")
        lines.append(f"{broken_total} failures came while the emulator's audio driver failed; "
                     f"{app_total} without a driver error.")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    report(sys.argv[1])
