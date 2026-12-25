#!/usr/bin/env python3
"""Fails a test run in which Android dropped an update of one of the app's notifications.

Usage: shed-notifications.py <title> <results directory>

Issue #370. NotificationManagerService drops an update of a notification that stands or is still
queued while the app's package posts more than five notifications a second, and logs (Android 13
to 17, same wording, `checkDisqualifyingFeatures`, at most once in 5 s for the whole phone):

    E NotificationService: Package enqueue rate is 5.95. Shedding 0|<package>|<id>|<tag>|<uid>. package=<package>

A dropped update can be a lost ring or a notification that keeps an old state for good, and the
app cannot see it. Each test has its own logcat (logcat-*.txt below the results directory); their
windows may overlap, so each line counts once.

- A shed of UpdateBurst.ID (9001), the notification a test updates on purpose to hold the rate at
  the limit (androidTest UpdateBurst.kt), is ignored.
- A shed of the monitoring notification (id 1) is reported with a warning but does not fail the
  run yet: its pace is PR #310 (NotificationPacer); once that is merged, REPORT_ONLY becomes empty.
- Any other shed of the app fails the run, with an error annotation.

Because Android logs at most one shed in 5 s, a shed of id 1 can hide another one within 5 s.
Prints what it found and, in GitHub Actions, adds it to the job summary. The files are read as data
only.
"""
import os
import re
import sys
from pathlib import Path

PACKAGE = "io.github.sanieldous.napreceiver"
LINE = re.compile(
    r"Package enqueue rate is [0-9.Ee+-]+\. Shedding (?P<user>-?\d+)\|(?P<package>[^|]+)\|(?P<id>-?\d+)\|"
)
IGNORED = {9001}
REPORT_ONLY = {1}


def sheds(directory):
    """The distinct shed lines of the app's package, with the id each one names."""
    found = {}
    for log in sorted(Path(directory).rglob("logcat-*.txt")):
        with open(log, encoding="utf-8", errors="replace") as text:
            for line in text:
                match = LINE.search(line)
                if not match:
                    continue
                package = match.group("package")
                if package != PACKAGE and not package.startswith(PACKAGE + "."):
                    continue
                found.setdefault(line.strip(), (int(match.group("id")), log.name))
    return [(line, number, name) for line, (number, name) in found.items()]


def classify(found):
    failing = [entry for entry in found if entry[1] not in IGNORED | REPORT_ONLY]
    reported = [entry for entry in found if entry[1] in REPORT_ONLY]
    return failing, reported


def main(arguments):
    if len(arguments) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    title, directory = arguments
    failing, reported = classify(sheds(directory))
    line = (
        f"{title}: {len(failing)} dropped updates of the app's notifications"
        f" ({len(reported)} more of the monitoring notification, reported only)."
    )
    print(line)
    for text, number, name in failing + reported:
        print(f"  id {number} in {name}: {text}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(f"**Dropped notification updates** - {line}\n\n")
    if reported:
        print(f"::warning title=Monitoring notification shed::{line} See PR #310.")
    if failing:
        ids = sorted({number for _, number, _ in failing})
        print(
            f"::error title=Notification update dropped::{line} Ids {ids}. Android dropped an update "
            "of the app because it posted more than five notifications a second (issue #370)."
        )
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
