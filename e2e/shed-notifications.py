#!/usr/bin/env python3
"""Fails a test run in which Android dropped an update of one of the app's notifications.

Usage: shed-notifications.py <title> <directory of watch-sheds.sh>

Issue #370. NotificationManagerService drops an update of a notification that stands or is still
queued while the app's package posts more than five notifications a second, and logs (Android 13
to 17, same wording, `checkDisqualifyingFeatures`, at most once in 5 s for the whole phone):

    E NotificationService: Package enqueue rate is 5.95. Shedding 0|<package>|<id>|<tag>|<uid>. package=<package>

A dropped update can be a lost ring or a notification that keeps an old state for good, and the
app cannot see it. The lines come from notification-service.txt, which watch-sheds.sh records from the
system log of the device during the run; the logcat that Gradle keeps per test is the buffer "main"
only and does not hold them.
A log that was read twice counts each line once.

Which ids do not fail the run is listed in shed-ids.txt next to this script, shared with the big
run's verdict:
- "ignore": never counted (9001: UpdateBurst in the tests holds the rate at the limit on purpose);
- "report": reported with a warning, the run does not fail (no id at present).
Any other shed of the app fails the run, with an error annotation; that includes id 1, the
monitoring notification, which NotificationPacer keeps below the limit. So does a run whose
recording could have missed one: without a line of NotificationService, without the note of
watch-sheds.sh --stop that the recorder lived to the end of the tests, or with its note that it gave up.
(A line naming the app is no condition: 2 of 55 tests with monitoring had none, and the release
smoke is one test. The number of such lines is printed.)

Android logs at most one shed in 5 s for the whole phone (MIN_PACKAGE_OVERRATE_LOG_INTERVAL), so
any logged shed, an ignored or reported one included, hides every other shed in the 5 s after it.
Prints what it found, the ignored sheds as well (the shard with UpdateBurst must show one, the proof
that the recording works), and, in GitHub Actions, adds it to the job summary. The files are read as
data only.
"""
import os
import re
import sys
from pathlib import Path

PACKAGE = "io.github.sanieldous.napreceiver"
LINE = re.compile(
    r"Package enqueue rate is [0-9.Ee+-]+\. Shedding (?P<user>-?\d+)\|(?P<package>[^|]+)\|(?P<id>-?\d+)\|"
)
SERVICE = re.compile(r" [VDIWEF] NotificationService *:")
COMPLETE = "recording complete"
GAVE_UP = "recorder gave up"
IDS = Path(__file__).with_name("shed-ids.txt")


def load_ids(path=IDS):
    """(ignored, report only) from shed-ids.txt."""
    kinds = {"ignore": set(), "report": set()}
    with open(path, encoding="utf-8") as text:
        for number, raw in enumerate(text, 1):
            entry = raw.split("#", 1)[0].split()
            if not entry:
                continue
            if len(entry) != 2 or entry[0] not in kinds or not entry[1].lstrip("-").isdigit():
                raise ValueError(f"{path.name}:{number}: expected '<ignore|report> <id>', got {raw.strip()!r}")
            kinds[entry[0]].add(int(entry[1]))
    return kinds["ignore"], kinds["report"]


IGNORED, REPORT_ONLY = load_ids()


def logs(directory):
    return sorted(Path(directory).rglob("notification-service.txt"))


def unseen(directory):
    """Why a shed could have been missed, or None if the recording is whole."""
    found = logs(directory)
    if not found:
        return f"no recording below {directory}"
    for log in found:
        text = log.read_text(encoding="utf-8", errors="replace")
        if not SERVICE.search(text):
            return f"no line of NotificationService in {log.name}"
        if GAVE_UP in text:
            return f"{log.name}: the recorder gave up during the tests"
        if COMPLETE not in text.splitlines():
            return f"{log.name} ends before the tests did"
    return None


def app_lines(directory):
    """How many lines of NotificationService name the app."""
    return sum(
        1 for log in logs(directory) for line in log.read_text(encoding="utf-8", errors="replace").splitlines()
        if SERVICE.search(line) and PACKAGE in line
    )


def sheds(directory):
    """The distinct shed lines of the app's package, with the id each one names."""
    found = {}
    for log in logs(directory):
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
    ignored = [entry for entry in found if entry[1] in IGNORED]
    return failing, reported, ignored


def main(arguments):
    if len(arguments) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    title, directory = arguments
    reason = unseen(directory)
    if reason:
        line = f"{title}: {reason}, so dropped notification updates could have been missed."
        print(line)
        print(f"::error title=No whole system log to check::{line} See e2e/watch-sheds.sh.")
        return 1
    failing, reported, ignored = classify(sheds(directory))
    line = (
        f"{title}: {len(failing)} dropped updates of the app's notifications"
        f" ({len(reported)} more reported only, ids {sorted(REPORT_ONLY)};"
        f" {len(ignored)} ignored, ids {sorted(IGNORED)}); {app_lines(directory)} lines name the app."
    )
    print(line)
    for text, number, name in failing + reported + ignored:
        print(f"  id {number} in {name}: {text}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(f"**Dropped notification updates** - {line}\n\n")
    if reported:
        print(f"::warning title=Notification update dropped, reported only::{line} See e2e/shed-ids.txt.")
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
