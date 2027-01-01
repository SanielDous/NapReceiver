#!/usr/bin/env python3
"""Reports the emulator's audio driver for the audible-sound tests and gives the verdict.

Usage: host-ear-report.py <results directory> <marks file> [--verdict NAME]

The results directory holds the runs rep-1, rep-2, ... (repeat-tests.sh). For each run:

- The write errors of the emulator's audio driver ("pcm_writei failed ... I/O error" in the
  logcat of the tests, each line once), split by when they came:
    listening  inside a span in which the ear recorded (from marks.txt of host-ear.py): these
               are the ones that matter, the speaker then played nothing;
    at close   within a second before Android closed the stream (standby): expected, counted only;
    other      the rest.
- The gaps of the alarm: the longest gap between loud quarter seconds the ear heard in each alarm
  test (the marks "alarm gap: longest N ms" of AudibleSoundE2eTest), and the restarts of the
  looping alarm player in the logcat: from the end of the file ("AudioTrack: stop(..): called with
  N frames delivered", N > 0) to the next loop ("pauseAndWait: timeout expired" on the same
  thread). A gap is the file's own silence plus that restart. The bound is AlarmGaps.MAX_GAP_MS.
- The failed tests, and of them the ones of the environment: marked "Host audio broken"
  (HostAudioBroken: the driver failed writes in that listening span, see HostAudioSpans) or
  "Harness: ear unreachable" (EarUnreachable: the ear on the host never answered a connection,
  nothing was measured). Any other failure is a finding about the app.
- The further tries of the connection to the ear ("the ear answered the connection only in try").

The verdict, written as NAME=<verdict> (with NAME_BROKEN, the number of failures of the
environment) to
$GITHUB_ENV:
    app         a failure that is not marked: never repeated
    nothing     no such failure, but a run in which no test ran (only skipped ones count as none), or
                no run at all: the job broke off before, which says nothing about the app; never
                repeated either
    environment only failures of the environment: the workflow repeats the class on a fresh
                emulator
    bound       a run whose tests all passed had more driver errors than BOUND: the driver got
                worse (a run with a marked failure is repeated instead)
    green       nothing failed

Writes the table to the log and the job summary. Exits with 0; the workflow decides. The files
are read as data only.
"""
import bisect
import json
import os
import re
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

MARKS = {"Host audio broken": "host audio", "Harness: ear unreachable": "ear unreachable"}
NO_TEST = "no test ran"
EXTRA_TRY = "the ear answered the connection only in try"
ERROR = "pcm_writei failed"
CLOSE = ("entering standby", "stopping PCM stream", "consumeThread: exiting")
CLOSE_WINDOW_S = 1.0
# The driver errors one run may have before the job fails: 3 x the worst run measured whose
# tests all passed, 62 errors (run 1 of PR run 51259374259, 2 cores, before the shared audio path).
WORST_PASSING_RUN = 62
BOUND = 3 * WORST_PASSING_RUN
GAP_MARK = re.compile(r"mark: alarm gap: longest (\d+) ms")
VOLUME_MARK = re.compile(r"mark: volume took effect: within (\d+) ms")
LOOP_END = re.compile(r"\s(\d+)\s+(\d+) D AudioTrack: stop\(\d+\): called with ([1-9]\d*) frames delivered")
LOOP_RESTART = re.compile(r"\s(\d+)\s+(\d+) W AudioTrack: pauseAndWait: timeout expired")
LOGCAT_TIME = re.compile(r"^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})")


def listening_spans(marks):
    """The spans (start, end) in Unix time in which the ear recorded."""
    spans = []
    if not marks or not Path(marks).is_file():
        return spans
    with open(marks, encoding="utf-8", errors="replace") as text:
        for line in text:
            _, found, answer = line.partition(" s: {")
            if " heard at " not in line or not found:
                continue
            try:
                heard = json.loads("{" + answer)
                spans.append((heard["endEpoch"] - heard["ms"] / 1000, heard["endEpoch"]))
            except (ValueError, KeyError):
                continue
    return sorted(spans)


def logcat_time(line, year):
    match = LOGCAT_TIME.match(line)
    if not match:
        return None
    month, day, hour, minute, second, ms = (int(x) for x in match.groups())
    stamp = datetime(year, month, day, hour, minute, second, ms * 1000, tzinfo=timezone.utc)
    return stamp.timestamp()


def driver_lines(run):
    """The lines of the audio HAL in all logcats of a run, each once, in order."""
    lines = set()
    for log in run.rglob("logcat-*.txt"):
        with open(log, encoding="utf-8", errors="replace") as text:
            lines.update(line.rstrip("\n") for line in text if ERROR in line or any(c in line for c in CLOSE))
    return sorted(lines)


def classify(run, spans, year):
    counts = {"listening": 0, "at close": 0, "other": 0}
    lines = [(logcat_time(line, year), line) for line in driver_lines(run)]
    closes = sorted(t for t, line in lines if t is not None and any(c in line for c in CLOSE))
    starts = [s for s, _ in spans]
    for t, line in lines:
        if ERROR not in line:
            continue
        if t is not None:
            i = bisect.bisect_right(starts, t) - 1
            if i >= 0 and spans[i][0] <= t <= spans[i][1]:
                counts["listening"] += 1
                continue
            j = bisect.bisect_left(closes, t)
            if j < len(closes) and closes[j] - t <= CLOSE_WINDOW_S:
                counts["at close"] += 1
                continue
        counts["other"] += 1
    return counts


def alarm_loops(run, year):
    """The longest alarm gaps the tests measured, and the restart times (s) of the looping player."""
    gaps, ends, restarts, volume = [], {}, [], []
    lines = set()
    for log in run.rglob("logcat-*.txt"):
        with open(log, encoding="utf-8", errors="replace") as text:
            lines.update(line.rstrip("\n") for line in text
                         if "alarm gap: longest" in line or "volume took effect" in line or "AudioTrack: stop(" in line or "pauseAndWait" in line)
    for line in sorted(lines):
        took = VOLUME_MARK.search(line)
        if took:
            volume.append(int(took.group(1)))
            continue
        gap = GAP_MARK.search(line)
        if gap:
            gaps.append(int(gap.group(1)))
            continue
        t = logcat_time(line, year)
        end = LOOP_END.search(line)
        if end and t is not None:
            ends[end.groups()[:2]] = t
            continue
        restart = LOOP_RESTART.search(line)
        if restart and t is not None and restart.groups() in ends:
            restarts.append(t - ends.pop(restart.groups()))
    return gaps, restarts, volume


def failures(run):
    found = []
    cases = 0
    for path in run.rglob("TEST-*.xml"):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            found.append(("unreadable " + path.name, None))
            cases += 1
            continue
        for case in root.iter("testcase"):
            if case.find("skipped") is None:
                cases += 1
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                text = ((problem.get("message") or "") + (problem.text or "")).strip()
                # The mark stands in the first line: "...HostAudioBroken: Host audio broken: ..."
                first = text.split("\n", 1)[0]
                found.append((case.get("name", "?"), next((kind for mark, kind in MARKS.items() if mark in first), None)))
    if not cases:
        # The run broke off before a test ended, or every test was skipped (AudibleSoundE2eTest
        # without audibleSound=true): nothing was heard, so nothing was proven.
        found.append((NO_TEST, None))
    return found


def extra_tries(run):
    """How often the connection to the ear needed a further try, each logcat line once."""
    lines = set()
    for log in run.rglob("logcat-*.txt"):
        with open(log, encoding="utf-8", errors="replace") as text:
            lines.update(line.rstrip("\n") for line in text if EXTRA_TRY in line)
    return len(lines)


def runs(results):
    found = []
    for path in Path(results).glob("rep-*"):
        match = re.fullmatch(r"rep-(\d+)", path.name)
        if match and path.is_dir():
            found.append((int(match.group(1)), path))
    return sorted(found)


def report(results, marks):
    spans = listening_spans(marks)
    year = datetime.fromtimestamp(spans[0][1] if spans else time.time(), timezone.utc).year
    lines = [
        f"### The emulator's audio driver: {results}",
        "",
        f"| Run | Driver write errors | while the ear listened | at a stream's close | other "
        f"| Failed tests | host audio | ear unreachable | further connection tries |",
        "|---|---|---|---|---|---|---|---|---|",
    ]
    app = broken = silent = 0
    over = []
    loops = []
    found = runs(results)
    for number, run in found:
        counts = classify(run, spans, year)
        total = sum(counts.values())
        failed = failures(run)
        marked = [name for name, kind in failed if kind]
        host = sum(1 for _, kind in failed if kind == "host audio")
        unreachable = sum(1 for _, kind in failed if kind == "ear unreachable")
        tries = extra_tries(run)
        broken += len(marked)
        without = sum(1 for name, kind in failed if name == NO_TEST and not kind)
        silent += without
        app += len(failed) - len(marked) - without
        # A run with a marked failure is repeated anyway; the bound watches the runs that passed,
        # where a driver that got worse would otherwise go unnoticed.
        if total > BOUND and not failed:
            over.append(number)
        print(f"Run {number}: {total} driver write errors ({counts['listening']} while the ear listened, "
              f"{counts['at close']} at a stream's close, {counts['other']} other); {len(failed)} failed tests, "
              f"{host} of them host audio, {unreachable} ear unreachable{(' ' + str(marked)) if marked else ''}; "
              f"{tries} further connection tries to the ear")
        gaps, restarts, volume = alarm_loops(run, year)
        loops.append((number, gaps, restarts, volume))
        lines.append(f"| {number} | {total} | {counts['listening']} | {counts['at close']} | {counts['other']} "
                     f"| {len(failed)} | {host} | {unreachable} | {tries} |")
    if app:
        verdict = "app"
    elif silent or not found:
        verdict = "nothing"
    elif broken:
        verdict = "environment"
    elif over:
        verdict = "bound"
    else:
        verdict = "green"
    objects = [(number, (run / "audio-objects.txt").read_text(encoding="utf-8", errors="replace").strip())
               for number, run in found if (run / "audio-objects.txt").is_file()]
    if objects:
        lines += ["", "Android's audio objects after each run (e2e/audio-objects.sh):", ""]
        lines += [f"- Run {number}: {text}" for number, text in objects]
        lines += [""]
    lines += ["", "#### The gaps of the alarm", "",
              "Longest stretch without a loud quarter second in each alarm test (bound: AlarmGaps.MAX_GAP_MS, "
              "3500 ms, because of Android's looping player; issue #292), and the looping player's restart "
              "from the end of the file to the next loop. The rest of a gap is the file's own silence.", "",
              "| Run | Longest gaps (ms) | Loop restarts (s) | New alarm volume heard within (ms) |",
              "|---|---|---|---|"]
    every_gap = []
    for number, gaps, restarts, volume in loops:
        every_gap += gaps
        shown = ", ".join(f"{r:.2f}" for r in restarts) or "none in the log"
        lines.append(f"| {number} | {', '.join(map(str, gaps)) or '-'} | {shown} | {', '.join(map(str, volume)) or '-'} |")
        print(f"Run {number}: longest alarm gaps {gaps or '-'} ms; loop restarts "
              f"{[round(r, 2) for r in restarts] or '-'} s; new alarm volume heard within {volume or '-'} ms")
    if every_gap:
        print(f"Longest alarm gap of all runs: {max(every_gap)} ms")
        lines += ["", f"Longest alarm gap of all runs: **{max(every_gap)} ms**."]
    lines += ["", f"Bound: {BOUND} driver errors per run (3 x {WORST_PASSING_RUN}, the worst passing run "
                  "measured: run 1 of 51259374259). Verdict: **" + verdict + "**.", ""]
    if over:
        print(f"::error title=Audio driver worse::runs {over} had more than {BOUND} driver write errors "
              f"(3 x the worst passing run measured, {WORST_PASSING_RUN}).")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("\n".join(lines) + "\n")
    return verdict, broken


def main(arguments):
    name = None
    if "--verdict" in arguments:
        i = arguments.index("--verdict")
        name = arguments[i + 1]
        arguments = arguments[:i] + arguments[i + 2:]
    if len(arguments) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    verdict, broken = report(*arguments)
    print(f"Verdict: {verdict}")
    if name and os.environ.get("GITHUB_ENV"):
        with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
            env.write(f"{name}={verdict}\n{name}_BROKEN={broken}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
