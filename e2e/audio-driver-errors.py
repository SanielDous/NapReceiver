#!/usr/bin/env python3
"""Counts the write errors of the emulator's audio driver in the logcat of a test run.

Usage: audio-driver-errors.py [--fail] <title> <results directory>

The emulator's audio HAL logs "pcm_writei failed ... I/O error" when its sound device fails a
write (see emulator-audio.sh). Each test has its own logcat (logcat-*.txt below the results
directory); their windows may overlap, so each line counts once. With several runs in the
directory (rep-1, rep-2, ... as written by repeat-tests.sh) the count is given per run.

Prints the count and, in GitHub Actions, adds it to the job summary. Without --fail it only
reports. With --fail it exits with 1 and an error annotation when there was any error: for the
audible-sound block, which must hear the speaker. The files are read as data only.
"""
import os
import re
import sys
from pathlib import Path

ERROR = "pcm_writei failed"


def count(directory):
    lines = set()
    for log in Path(directory).rglob("logcat-*.txt"):
        with open(log, encoding="utf-8", errors="replace") as text:
            lines.update(line for line in text if ERROR in line)
    return len(lines)


def runs(directory):
    found = sorted(
        (int(match.group(1)), path)
        for path in Path(directory).glob("rep-*")
        if path.is_dir() and (match := re.fullmatch(r"rep-(\d+)", path.name))
    )
    return [(f"run {number}", path) for number, path in found] or [("all", Path(directory))]


def main(arguments):
    fail = "--fail" in arguments
    arguments = [a for a in arguments if a != "--fail"]
    if len(arguments) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    title, directory = arguments
    counts = [(name, count(path)) for name, path in runs(directory)]
    total = sum(n for _, n in counts)
    text = ", ".join(f"{name}: {n}" for name, n in counts)
    line = f"{title}: {total} write errors of the emulator's audio driver (\"{ERROR}\"); {text}."
    print(line)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(f"**Audio driver** - {line}\n\n")
    if fail and total:
        print(f"::error title=Audio driver failed::{line} The emulator's speaker failed; see e2e/emulator-audio.sh.")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
