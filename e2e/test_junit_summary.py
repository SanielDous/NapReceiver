#!/usr/bin/env python3
"""Self-test of junit-summary.py on sample JUnit XML. Run: python3 -I e2e/test_junit_summary.py"""

import contextlib
import importlib.util
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("junit_summary", Path(__file__).with_name("junit-summary.py"))
summary = importlib.util.module_from_spec(spec)
spec.loader.exec_module(summary)

PACKAGE = "io.github.sanieldous.napreceiver"


def suite(*cases):
    """cases: (class, method, outcome[, message]) with outcome passed, failed, error or skipped."""
    body = []
    for case in cases:
        classname, method, outcome = case[:3]
        inner = ""
        if outcome in ("failed", "error"):
            tag = "failure" if outcome == "failed" else "error"
            inner = f"<{tag} message=\"short\">{case[3]}\n\tat {PACKAGE}.{classname}.{method}</{tag}>"
        elif outcome == "skipped":
            inner = "<skipped/>"
        body.append(f'<testcase classname="{PACKAGE}.{classname}" name="{method}">{inner}</testcase>')
    return f'<?xml version="1.0"?><testsuite>{"".join(body)}</testsuite>'


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


class JunitSummaryTest(unittest.TestCase):

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        os.environ.pop("GITHUB_STEP_SUMMARY", None)
        os.environ.pop("GITHUB_ACTIONS", None)

    def tearDown(self):
        self.directory.cleanup()

    def run_summary(self, *arguments, expected=("SetupUiTest.onlyOn37",)):
        """Runs the script with a list of expected skips that names [expected]; None: its own list."""
        if expected is not None:
            skips = self.root / "expected-skips.txt"
            skips.write_text("# sample\n" + "".join(f"{name}  why\n" for name in expected), encoding="utf-8")
            arguments = ("--expected-skips", str(skips)) + arguments
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            status = summary.main(list(arguments))
        return status, output.getvalue()

    def test_a_run_that_lost_adb_is_reported_and_not_counted(self):
        broken = suite(("OutageE2eTest", "ok", "failed", "Test failed with status -1"))
        drop = '{"label": "run 1", "repeat": true, "repeat_code": 0, "checks": [["the same boot", true, "adbd 536 -> 536"]]}'
        for top in ("nightly", "single"):
            write(self.root / top / "adb-drops" / "1" / "results" / "TEST-x.xml", broken)
            write(self.root / top / "adb-drops" / "1" / "drop.json", drop)
        write(self.root / "nightly" / "rep-1" / "TEST-x.xml", suite(("OutageE2eTest", "ok", "passed")))
        write(self.root / "results" / "TEST-x.xml", suite(("OutageE2eTest", "ok", "passed")))
        for arguments in (("--repeats", "N", str(self.root / "nightly")),
                          ("--drops", str(self.root / "single" / "adb-drops"), "S", str(self.root / "results"))):
            status, text = self.run_summary(*arguments)
            self.assertEqual(0, status)
            self.assertIn("1 tests: 1 passed, 0 failed, 0 skipped", text)
            self.assertIn("adb lost the emulator: 1 time(s) (issue #413)", text)
            self.assertIn("run 1: repeated once, the repeat passed", text)
            self.assertIn("the same boot (adbd 536 -> 536)", text)

    def test_a_single_run_lists_its_failures(self):
        write(self.root / "a" / "TEST-x.xml", suite(
            ("OutageE2eTest", "ok", "passed"),
            ("OutageE2eTest", "broken", "failed", "java.lang.AssertionError: expected ALARM"),
            ("SetupUiTest", "onlyOn37", "skipped"),
        ))
        status, text = self.run_summary("Shard 1", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("3 tests: 1 passed, 1 failed, 1 skipped", text)
        self.assertIn("#### Failed: `OutageE2eTest.broken`", text)
        self.assertIn("expected ALARM", text)
        # A test that skips itself is named, so that it cannot stop running unnoticed.
        self.assertIn("- Skipped: `SetupUiTest.onlyOn37`", text)

    def timed(self, *seconds):
        cases = "".join(f'<testcase classname="{PACKAGE}.OutageE2eTest" name="t{i}" time="{t}"/>' for i, t in enumerate(seconds))
        write(self.root / "a" / "TEST-x.xml", f'<?xml version="1.0"?><testsuite>{cases}</testsuite>')

    def test_a_shard_within_its_budget_passes_and_says_its_time(self):
        self.timed("600.5", "400")
        status, text = self.run_summary("--budget", "1140", "Shard 1", str(self.root))
        self.assertEqual(0, status)
        self.assertIn("The tests took 1000 s (budget 1140 s).", text)

    def test_a_shard_over_its_budget_fails(self):
        os.environ["GITHUB_ACTIONS"] = "true"
        self.timed("700", "441.2")
        status, text = self.run_summary("--budget", "1140", "Shard 6", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("more than the budget of 1140 s", text)
        self.assertIn("::error title=Shard over its time budget::", text)

    def test_without_a_budget_the_time_does_not_count(self):
        self.timed("5000")
        status, text = self.run_summary("Shard 1", str(self.root))
        self.assertEqual(0, status)
        self.assertNotIn("budget", text)

    def test_the_budget_is_refused_for_repeats(self):
        with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()):
            self.run_summary("--repeats", "--budget", "1140", "Night", str(self.root))

    def broken_off(self, message):
        """What the Android Gradle plugin writes for a run that did not complete; Gradle itself succeeds."""
        return ('<testcase name="testRunFailed" classname="android-test" time="0.000">'
                f"<failure>Test run failed to complete. {message}</failure></testcase>")

    def test_a_run_that_broke_off_before_its_first_test_fails(self):
        # Shard 6 of CI 52820365667: the emulator was gone, Gradle said BUILD SUCCESSFUL.
        write(self.root / "a" / "TEST-x.xml", f"<testsuites><testsuite>{self.broken_off('No test results')}</testsuite></testsuites>")
        status, text = self.run_summary("--budget", "1140", "Shard 6", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("1 tests: 0 passed, 1 failed, 0 skipped", text)
        self.assertIn("No test results", text)

    def test_a_run_that_broke_off_later_fails(self):
        passed = f'<testcase classname="{PACKAGE}.OutageE2eTest" name="ok"/>'
        write(self.root / "a" / "TEST-x.xml",
              f"<testsuite>{passed}{self.broken_off('Expected 285 tests, received 280')}</testsuite>")
        status, text = self.run_summary("Shard 4", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("Expected 285 tests, received 280", text)

    def test_a_run_of_the_repeats_that_broke_off_fails(self):
        for run in (1, 2):
            write(self.root / f"rep-{run}" / "TEST-a.xml", suite(("OutageE2eTest", "ok", "passed")))
        write(self.root / "rep-2" / "TEST-a.xml", f"<testsuite>{self.broken_off('No test results')}</testsuite>")
        status, _ = self.run_summary("--repeats", "API 36", str(self.root))
        self.assertEqual(1, status)

    def test_an_unreadable_result_fails(self):
        write(self.root / "a" / "TEST-x.xml", suite(("OutageE2eTest", "ok", "passed")))
        write(self.root / "a" / "TEST-y.xml", "<testsuite><testcase")
        status, text = self.run_summary("Shard 1", str(self.root / "a"))
        self.assertEqual(1, status)
        self.assertIn("Unreadable result file: `TEST-y.xml", text)

    def test_only_skipped_tests_fail_also_when_the_skips_are_expected(self):
        # The release smoke without its argument: its one test skips itself, as the list allows.
        write(self.root / "a" / "TEST-x.xml", suite(("ReleaseSmokeTest", "smoke", "skipped")))
        status, text = self.run_summary("Release build smoke", str(self.root / "a"), expected=("ReleaseSmokeTest.*",))
        self.assertEqual(1, status)
        self.assertIn("Every test was skipped", text)

    def classes(self, *names):
        path = self.root / "classes.txt"
        path.write_text("".join(f"{name}\n" for name in names), encoding="utf-8")
        return "--classes", str(path)

    def test_a_class_without_a_result_fails(self):
        os.environ["GITHUB_ACTIONS"] = "true"
        write(self.root / "a" / "TEST-x.xml", suite(("OutageE2eTest", "ok", "passed"), ("SetupUiTest", "onlyOn37", "skipped")))
        status, _ = self.run_summary(*self.classes("OutageE2eTest", "SetupUiTest"), "Shard 1", str(self.root / "a"))
        self.assertEqual(0, status)
        status, text = self.run_summary(*self.classes("OutageE2eTest", "SetupUiTest", "RtspsE2eTest"), "Shard 1", str(self.root / "a"))
        self.assertEqual(1, status)
        self.assertIn("1 of 3 test classes have no result", text)
        self.assertIn("::error title=Test classes without a result::", text)
        self.assertIn("RtspsE2eTest", text)

    def test_a_cancelled_job_says_how_many_tests_had_started(self):
        for test in ("one", "two"):
            write(self.root / "a" / f"logcat-x.OutageE2eTest-{test}.txt", "")
        cancelled = ("--job-status", "cancelled", *self.classes("OutageE2eTest"), "Shard 1", str(self.root / "a"))
        status, text = self.run_summary(*cancelled)
        self.assertEqual(1, status)
        self.assertIn("time limit or by a newer push. 2 tests had started", text)
        self.assertNotIn("have no result", text)
        status, text = self.run_summary("--job-status", "failure", *cancelled[2:])
        self.assertEqual(1, status)
        self.assertIn("1 of 1 test classes have no result", text)

    def test_a_class_missing_in_one_of_the_repeats_fails(self):
        write(self.root / "rep-1" / "TEST-a.xml", suite(("OutageE2eTest", "ok", "passed"), ("RtspsE2eTest", "ok", "passed")))
        write(self.root / "rep-2" / "TEST-a.xml", suite(("OutageE2eTest", "ok", "passed")))
        status, text = self.run_summary("--repeats", *self.classes("OutageE2eTest", "RtspsE2eTest"), "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("Test classes without a result in run 2", text)
        self.assertNotIn("in run 1", text)

    def test_an_empty_list_of_classes_is_refused(self):
        write(self.root / "a" / "TEST-x.xml", suite(("OutageE2eTest", "ok", "passed")))
        with self.assertRaises(SystemExit):
            self.run_summary(*self.classes(), "Shard 1", str(self.root / "a"))

    def test_no_results_fail(self):
        status, text = self.run_summary("Shard 1", str(self.root / "missing"))
        self.assertEqual(1, status)
        self.assertIn("No JUnit results found.", text)

    def test_repeats_tell_flaky_from_always_failing_across_shards(self):
        for run in (1, 2, 3):
            # Shard 1 of each run: one test fails in every run, one only in run 2.
            write(self.root / "nightly-results-36-shard-1" / f"rep-{run}" / "results" / "TEST-a.xml", suite(
                ("OutageE2eTest", "alwaysBroken", "failed", f"java.lang.AssertionError: run {run}"),
                ("OutageE2eTest", "sometimes", "error" if run == 2 else "passed", "timeout in run 2"),
                ("OutageE2eTest", "fine", "passed"),
            ))
            # Shard 3 of the same run, in another artifact.
            write(self.root / "nightly-results-36-shard-3" / f"rep-{run}" / "results" / "deep" / "TEST-b.xml", suite(
                ("SetupUiTest", "onlyOn37", "skipped"),
                ("HomeScreenUiTest", "shows", "passed"),
            ))
        out = self.root / "report.md"
        status, text = self.run_summary("--repeats", "--out", str(out), "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("3 runs of the same tests.", text)
        self.assertIn("- Run 2: 5 tests: 2 passed, 2 failed, 1 skipped", text)
        self.assertIn("Failed in every run: 1. Flaky, failed in some runs only: 1.", text)
        self.assertIn("#### Failed: `OutageE2eTest.alwaysBroken` (failed in run 1, 2, 3 of 3)", text)
        self.assertIn("run 1", text)  # the message of the first failure
        self.assertIn("#### Flaky: `OutageE2eTest.sometimes` (failed in run 2 of 3)", text)
        self.assertIn("timeout in run 2", text)
        self.assertNotIn("fine", text)
        self.assertIn("- Skipped: `SetupUiTest.onlyOn37` (in run 1, 2, 3)", text)
        self.assertEqual(text.strip(), out.read_text(encoding="utf-8").strip())

    def test_a_run_without_results_fails_the_summary(self):
        write(self.root / "rep-1" / "TEST-a.xml", suite(("OutageE2eTest", "fine", "passed")))
        (self.root / "rep-2").mkdir()
        status, text = self.run_summary("--repeats", "API 37.0", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("- Run 2: no results", text)
        self.assertIn("Failed in every run: 0. Flaky, failed in some runs only: 0.", text)

    def test_a_shard_that_broke_off_fails_the_summary_although_its_run_has_results(self):
        for shard in (1, 2):
            write(self.root / f"shard-{shard}" / "rep-1" / "TEST-a.xml", suite(("OutageE2eTest", "fine", "passed")))
        write(self.root / "shard-1" / "rep-2" / "TEST-a.xml", suite(("OutageE2eTest", "fine", "passed")))
        (self.root / "shard-2" / "rep-2" / "results").mkdir(parents=True)
        status, text = self.run_summary("--repeats", "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("- No results in `shard-2/rep-2`", text)

    def test_repeats_without_any_run_fail(self):
        status, text = self.run_summary("--repeats", "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("No JUnit results found.", text)

    def test_annotations_in_actions(self):
        write(self.root / "rep-1" / "TEST-a.xml", suite(("OutageE2eTest", "a", "failed", "50% done: x")))
        write(self.root / "rep-2" / "TEST-a.xml", suite(("OutageE2eTest", "a", "passed")))
        os.environ["GITHUB_ACTIONS"] = "true"
        status, text = self.run_summary("--repeats", "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("::error title=Flaky%3A OutageE2eTest.a::50%25 done: x", text)


    def test_an_unexpected_skip_fails_a_single_run(self):
        write(self.root / "a" / "TEST-x.xml", suite(
            ("OutageE2eTest", "ok", "passed"),
            ("SetupUiTest", "onlyOn37", "skipped"),
            ("WifiLossE2eTest", "noMobileData", "skipped"),
        ))
        os.environ["GITHUB_ACTIONS"] = "true"
        status, text = self.run_summary("Shard 1", str(self.root / "a"))
        self.assertEqual(1, status)
        self.assertIn("- Skipped: `WifiLossE2eTest.noMobileData`", text)
        self.assertIn("#### Skipped, not expected: `WifiLossE2eTest.noMobileData`", text)
        self.assertIn("::error title=Skipped%2C not expected%3A WifiLossE2eTest.noMobileData::", text)
        self.assertNotIn("not expected: `SetupUiTest.onlyOn37`", text)

    def test_a_whole_class_can_be_expected(self):
        write(self.root / "a" / "TEST-x.xml", suite(
            ("StoreScreenshotsTest", "one", "skipped"),
            ("StoreScreenshotsTest", "two", "skipped"),
            ("StoreScreenshotsTestOther", "three", "passed"),
        ))
        status, text = self.run_summary("Shard 1", str(self.root / "a"), expected=("StoreScreenshotsTest.*",))
        self.assertEqual(0, status)
        self.assertNotIn("not expected", text)

    def test_a_class_named_alike_is_not_expected(self):
        write(self.root / "a" / "TEST-x.xml", suite(("StoreScreenshotsTestOther", "three", "skipped")))
        status, text = self.run_summary("Shard 1", str(self.root / "a"), expected=("StoreScreenshotsTest.*",))
        self.assertEqual(1, status)
        self.assertIn("not expected: `StoreScreenshotsTestOther.three`", text)

    def test_an_unexpected_skip_fails_the_repeats(self):
        for run in (1, 2):
            write(self.root / f"rep-{run}" / "TEST-a.xml", suite(
                ("OutageE2eTest", "fine", "passed"),
                ("MonitoringE2eTest", "silent", "skipped" if run == 2 else "passed"),
            ))
        status, text = self.run_summary("--repeats", "API 36", str(self.root))
        self.assertEqual(1, status)
        self.assertIn("- Skipped: `MonitoringE2eTest.silent` (in run 2)", text)
        self.assertIn("#### Skipped, not expected: `MonitoringE2eTest.silent`", text)

    def test_the_own_list_names_the_two_skips_of_the_pipeline(self):
        # These are skipped on API 36 in the shards (review of 22 Dec 2026, the release smoke of #258 and the audible-sound tests of #272); the list is read
        # next to the script when no other is given.
        write(self.root / "a" / "TEST-x.xml", suite(
            ("SetupUiTest", "aRefusedLocalNetworkSaysSoAndCanBeSkipped", "skipped"),
            ("StoreScreenshotsTest", "theStorePictures", "skipped"),
            ("OutageE2eTest", "ok", "passed"),
        ))
        status, text = self.run_summary("Shard 1", str(self.root / "a"), expected=None)
        self.assertEqual(0, status)
        self.assertIn("3 tests: 1 passed, 0 failed, 2 skipped", text)
        names = summary.read_expected_skips(summary.EXPECTED_SKIPS)
        self.assertEqual(
            {"SetupUiTest.aRefusedLocalNetworkSaysSoAndCanBeSkipped", "StoreScreenshotsTest.*", "ReleaseSmokeTest.*",
             "AudibleSoundE2eTest.*", "FailedDecoderCrashE2eTest.writingIntoAHeldBufferWhileTheDecoderFails",
             "FailedDecoderCrashE2eTest.queueingWhileTheDecoderFails"}, names)


if __name__ == "__main__":
    unittest.main()
