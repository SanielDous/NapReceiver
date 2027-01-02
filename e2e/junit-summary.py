#!/usr/bin/env python3
"""Summarises the JUnit results of the end-to-end tests (spec 13.4, T5).

Usage: junit-summary.py [--repeats] [--out FILE] [--expected-skips FILE] [--budget SECONDS] [--classes FILE] <title> <results directory>

Reads every TEST-*.xml below the directory and prints the counts, each skipped test by name and
each failed test (class, method, first lines of the message) to the log and, in GitHub Actions, to the job summary, with
an error annotation per failed test. The files are read as data only. Exits with 1 when no test
ran at all or every one was skipped, so that a shard that picked no class cannot pass unnoticed.

Exits with 1 as well when any test failed, or a result file cannot be read, whatever Gradle said:
the Android Gradle plugin reports a run that broke off as the failed pseudo test
android-test.testRunFailed ("Test run failed to complete. No test results", or "Expected 285 tests,
received 280") and still ends with BUILD SUCCESSFUL. In CI 52820365667 the emulator of shard 6 was
gone before its first test, and every check was green.

With --classes, FILE names the test classes the run must have results of, one per line
(test_shard_args.py --classes <shard>); a class without any result fails the summary.

Exits with 1 as well when a test was skipped that the list of expected skips does not name
(issue #183): an assumption that stops holding on the emulator would otherwise switch its test off
with every check green. The list is expected-skips.txt next to this script, or the file given with
--expected-skips: one test per line as the summary names it (Class.method, or Class.* for every
test of a class), then the reason; '#' starts a comment.

With --repeats, the directory holds several runs of the same tests (the nightly run): each file
belongs to the run named by the nearest directory rep-<k> above it, so the shards of one run may
lie side by side (any/rep-1, other/rep-1). A test that failed in every run it ran in is listed as
failed, one that failed in some runs only as flaky. Exits with 1 when a run has no results or a
failed test; --classes counts for each run.
A run that broke off because adb lost the emulator (run-shard.sh, issue #413) lies in adb-drops/:
it is reported with its evidence, here or from the directory given with --drops, and its results are
not counted.
--out appends the same text to FILE as well.

With --budget (a single run only), the summary names the seconds the tests of the shard took, and
exits with 1 when they took more than SECONDS: a shard that grows towards the time limit of its
job must be rebalanced (e2e/shard-args.sh) before the limit cancels it in the middle of a test.
"""

import argparse
import importlib.util
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MESSAGE_LINES = 8
EXPECTED_SKIPS = Path(__file__).with_name("expected-skips.txt")
RUN_DIRECTORY = re.compile(r"rep-(\d+)")


def load_adb_drop():
    # By its path: Python runs isolated (-I) and does not look next to this script.
    spec = importlib.util.spec_from_file_location("adb_drop", Path(__file__).with_name("adb_drop.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


ADB_DROP = load_adb_drop()


def result_files(directory):
    """The result files of the tests, without those of a run that adb's lost connection broke off."""
    if not directory.is_dir():
        return []
    return sorted(path for path in directory.rglob("TEST-*.xml") if "adb-drops" not in path.relative_to(directory).parts)


def first_lines(text, count=MESSAGE_LINES):
    lines = [line.rstrip() for line in (text or "").strip().splitlines()]
    if len(lines) > count:
        lines = lines[:count] + ["..."]
    return lines


def annotation(text):
    # Escaping for workflow commands, so that the text cannot end the command or start another.
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def short_name(classname, method):
    return f"{classname.rsplit('.', 1)[-1]}.{method}"


def read_cases(files, unreadable):
    """Yields (classname, method, outcome, message lines) per test case; outcome is one of
    passed, failed, skipped."""
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as error:
            unreadable.append(f"{path.name}: {error}")
            continue
        for case in root.iter("testcase"):
            classname, method = case.get("classname", "?"), case.get("name", "?")
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                # The text holds the stack trace with its line breaks; the attribute has none.
                text = (problem.text or "").strip() or problem.get("message") or problem.tag
                yield classname, method, "failed", first_lines(text)
            elif case.find("skipped") is not None:
                yield classname, method, "skipped", []
            else:
                yield classname, method, "passed", []


def test_seconds(files):
    """The seconds of all test cases in the files, by their time attribute; unreadable files count
    nothing (read_cases names them)."""
    total = 0.0
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            try:
                total += float(case.get("time") or 0)
            except ValueError:
                pass
    return total


def budget_report(seconds, budget):
    """The line on the time of the shard and, over the budget, the error."""
    line = f"The tests took {seconds:.0f} s (budget {budget} s)."
    if seconds <= budget:
        return [line, ""], []
    lines = [f"The tests of this shard took {seconds:.0f} s, more than the budget of {budget} s.",
             "Rebalance e2e/shard-args.sh with the times of this run, before the shard reaches the time limit of its job."]
    return [line, ""] + message_block(lines), [("Shard over its time budget", lines)]


def read_expected_skips(path):
    """The names of the expected skips in the file at path: Class.method or Class.*."""
    names = set()
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if line:
            names.add(line.split()[0])
    return names


def read_classes(path):
    """The class names in the file at path, one per line; an empty list would check nothing."""
    names = {line.strip() for line in Path(path).read_text(encoding="utf-8").splitlines() if line.strip()}
    if not names:
        raise SystemExit(f"{path} names no test class")
    return names


def missing_classes_report(classes, cases, where=""):
    """The lines and the error for the classes without any result among the cases."""
    seen = {classname.rsplit(".", 1)[-1] for classname, *_ in cases}
    missing = sorted(classes - seen)
    if not missing:
        return [], []
    title = f"Test classes without a result{where}"
    lines = [f"{len(missing)} of {len(classes)} test classes have no result: the run broke off or left them out."]
    lines += missing
    return [f"#### {title}", ""] + message_block(lines), [(title, lines)]


def is_expected(name, expected):
    return name in expected or f"{name.split('.', 1)[0]}.*" in expected


def unexpected_skips_report(names):
    """The lines and errors for skipped tests that are not expected, in the order given."""
    report, errors = [], []
    for name in names:
        report.append(f"#### Skipped, not expected: `{name}`")
        report.append("")
        lines = ["The test was skipped (an assumption did not hold), but e2e/expected-skips.txt does not name it.",
                 "Make the emulator provide what it assumes, or list it there with the reason."]
        report += message_block(lines)
        errors.append((f"Skipped, not expected: {name}", lines))
    return report, errors


def message_block(lines):
    return ["```text"] + [line.replace("```", "'''") for line in lines] + ["```", ""]


def started_tests(directory):
    """How many tests had started: Android's Gradle plugin keeps a logcat-<class>-<method>.txt for each
    from its start, while the result files come only at the end of the whole run."""
    return len({path.name for path in directory.rglob("logcat-*.txt")}) if directory.is_dir() else 0


def single_report(title, directory, expected, budget=None, classes=None, cancelled=False):
    files = result_files(directory)
    unreadable = []
    cases = list(read_cases(files, unreadable))
    failed = [(c, m, lines) for c, m, outcome, lines in cases if outcome == "failed"]
    skipped = sum(1 for case in cases if case[2] == "skipped")
    total = len(cases)

    passed = total - skipped - len(failed)
    counts = f"{total} tests: {passed} passed, {len(failed)} failed, {skipped} skipped"
    report = [f"### {title}", "", counts if files else "No JUnit results found.", ""]
    report += [f"- Unreadable result file: `{item}`" for item in unreadable]
    # By name: a test that skips itself (an assumption that does not hold on this emulator) must
    # not stop running unnoticed.
    skipped_names = [short_name(c, m) for c, m, outcome, _ in cases if outcome == "skipped"]
    report += [f"- Skipped: `{name}`" for name in skipped_names]
    if skipped_names:
        report.append("")
    for classname, method, lines in failed:
        report.append(f"#### Failed: `{short_name(classname, method)}`")
        report.append("")
        report += message_block(lines)
    errors = [(short_name(c, m), lines) for c, m, lines in failed]
    unexpected = [name for name in skipped_names if not is_expected(name, expected)]
    skip_report, skip_errors = unexpected_skips_report(unexpected)
    report += skip_report
    errors += skip_errors
    over = False
    if budget is not None and files:
        budget_lines, budget_errors = budget_report(test_seconds(files), budget)
        report += budget_lines
        errors += budget_errors
        over = bool(budget_errors)
    missing_report, missing_errors = missing_classes_report(classes or set(), cases)
    if cancelled and not files:
        # Every class is missing then, which names no cause.
        lines = [f"The job was cancelled, at its time limit or by a newer push. {started_tests(directory)} tests had started; "
                 "their results are written only at the end of the run."]
        missing_report = ["#### Cancelled before the end of the tests", ""] + message_block(lines)
        missing_errors = [("Cancelled before the end of the tests", lines)]
    report += missing_report
    errors += missing_errors
    if total and total == skipped:
        report += ["Every test was skipped, so nothing was tested.", ""]
        errors.append(("Every test was skipped", ["Nothing was tested."]))
    bad = total == skipped or failed or unreadable or unexpected or over or missing_errors
    return report, errors, 1 if bad else 0


def run_of(path, root):
    for part in reversed(path.relative_to(root).parts[:-1]):
        match = RUN_DIRECTORY.fullmatch(part)
        if match:
            return int(match.group(1))
    return None


def repeats_report(title, directory, expected, classes=None):
    files = result_files(directory)
    unreadable = []
    runs = {}  # run -> list of cases
    outside = []
    for path in files:
        run = run_of(path, directory)
        if run is None:
            outside.append(path.name)
            continue
        runs.setdefault(run, []).extend(read_cases([path], unreadable))
    # The runs found by their directories, also those without any result file in them: a shard
    # whose run broke off leaves its directory empty while the other shards fill theirs.
    empty = []
    for path in sorted(directory.rglob("rep-*")) if directory.is_dir() else []:
        match = RUN_DIRECTORY.fullmatch(path.name)
        if path.is_dir() and match:
            runs.setdefault(int(match.group(1)), [])
            if not any(path.rglob("TEST-*.xml")):
                empty.append(path.relative_to(directory).as_posix())

    report = [f"### {title}", ""]
    if not runs:
        report += ["No JUnit results found.", ""]
        return report, [], 1

    # Per test: the runs it ran in, the runs it failed in and the message of its first failure.
    tests = {}
    for run in sorted(runs):
        for classname, method, outcome, lines in runs[run]:
            test = tests.setdefault((classname, method), {"ran": set(), "failed": [], "message": None, "skipped": []})
            if outcome == "skipped":
                test["skipped"].append(run)
                continue
            test["ran"].add(run)
            if outcome == "failed":
                test["failed"].append(run)
                test["message"] = test["message"] or lines

    report.append(f"{len(runs)} runs of the same tests.")
    report.append("")
    for run in sorted(runs):
        cases = runs[run]
        failed = sum(1 for case in cases if case[2] == "failed")
        skipped = sum(1 for case in cases if case[2] == "skipped")
        passed = len(cases) - failed - skipped
        counts = f"{len(cases)} tests: {passed} passed, {failed} failed, {skipped} skipped"
        report.append(f"- Run {run}: {counts if cases else 'no results'}")
    report.append("")
    report += [f"- Unreadable result file: `{item}`" for item in unreadable]
    report += [f"- Result file outside a run directory, not counted: `{item}`" for item in outside]
    report += [f"- No results in `{item}`: the run broke off before any test ended" for item in empty]
    for (classname, method), test in sorted(tests.items()):
        if test["skipped"]:
            runs_text = ", ".join(str(run) for run in test["skipped"])
            report.append(f"- Skipped: `{short_name(classname, method)}` (in run {runs_text})")
    report.append("")

    always = [(key, t) for key, t in sorted(tests.items()) if t["failed"] and len(t["failed"]) == len(t["ran"])]
    flaky = [(key, t) for key, t in sorted(tests.items()) if t["failed"] and len(t["failed"]) < len(t["ran"])]
    report.append(f"Failed in every run: {len(always)}. Flaky, failed in some runs only: {len(flaky)}.")
    report.append("")
    errors = []
    for heading, group in (("Failed", always), ("Flaky", flaky)):
        for (classname, method), test in group:
            name = short_name(classname, method)
            runs_text = ", ".join(str(run) for run in test["failed"])
            report.append(f"#### {heading}: `{name}` (failed in run {runs_text} of {len(test['ran'])})")
            report.append("")
            report += message_block(test["message"])
            errors.append((f"{heading}: {name}", test["message"]))
    unexpected = [short_name(c, m) for (c, m), t in sorted(tests.items())
                  if t["skipped"] and not is_expected(short_name(c, m), expected)]
    skip_report, skip_errors = unexpected_skips_report(unexpected)
    report += skip_report
    errors += skip_errors
    missing = []
    for run in sorted(runs):
        missing_report, missing_errors = missing_classes_report(classes or set(), runs[run], f" in run {run}")
        report += missing_report
        missing += missing_errors
    errors += missing
    nothing_ran = any(all(outcome == "skipped" for _, _, outcome, _ in cases) for cases in runs.values())
    status = 1 if empty or unexpected or always or flaky or unreadable or missing or nothing_ran else 0
    return report, errors, status


def main(arguments=None):
    parser = argparse.ArgumentParser(description="Summarises JUnit results of the end-to-end tests.")
    parser.add_argument("--repeats", action="store_true", help="the directory holds several runs (rep-<k>)")
    parser.add_argument("--out", help="also append the summary to this file")
    parser.add_argument("--expected-skips", type=Path, default=EXPECTED_SKIPS,
                        help="the tests that may be skipped (default: expected-skips.txt next to this script)")
    parser.add_argument("--budget", type=int, help="fail when the tests took more seconds than this (single run only)")
    parser.add_argument("--classes", type=Path, help="fail when a test class named in this file has no result")
    parser.add_argument("--job-status", default="", help="job.status of the workflow; \"cancelled\" explains missing results (single run only)")
    parser.add_argument("--drops", type=Path, help="where run-shard.sh kept the runs that lost adb (default: below the directory)")
    parser.add_argument("title")
    parser.add_argument("directory", type=Path)
    args = parser.parse_args(arguments)

    if args.repeats and args.budget is not None:
        parser.error("--budget is for a single run")
    expected = read_expected_skips(args.expected_skips)
    classes = read_classes(args.classes) if args.classes else None
    if args.repeats:
        report, errors, status = repeats_report(args.title, args.directory, expected, classes)
    else:
        report, errors, status = single_report(args.title, args.directory, expected, args.budget, classes,
                                               args.job_status == "cancelled")

    report += ADB_DROP.drops_report(ADB_DROP.all_drops(args.drops or args.directory))
    text = "\n".join(report)
    print(text)
    targets = [os.environ.get("GITHUB_STEP_SUMMARY"), args.out]
    for target in filter(None, targets):
        with open(target, "a", encoding="utf-8") as out:
            out.write(text + "\n")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        for name, lines in errors:
            print(f"::error title={annotation(name).replace(',', '%2C').replace(':', '%3A')}::"
                  f"{annotation(chr(10).join(lines))}")
    return status


if __name__ == "__main__":
    sys.exit(main())
