#!/usr/bin/env python3
"""Self-test of the verdict of host-ear-report.py. Run: python3 -I e2e/test_host_ear_report.py"""

import contextlib
import importlib.util
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("host_ear_report", Path(__file__).with_name("host-ear-report.py"))
ear = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ear)

PASSED = '<testsuite><testcase name="a"/></testsuite>'
SKIPPED = '<testsuite><testcase name="a"><skipped/></testcase></testsuite>'
FAILED = '<testsuite><testcase name="a"><failure message="AssertionError: silent">at a</failure></testcase></testsuite>'
HOST = '<testsuite><testcase name="a"><failure message="HostAudioBroken: Host audio broken: x"/></testcase></testsuite>'


class Verdict(unittest.TestCase):
    def verdict(self, *runs):
        """runs: the XML of each run, None for a run without any."""
        os.environ.pop("GITHUB_STEP_SUMMARY", None)
        with tempfile.TemporaryDirectory() as folder:
            for number, xml in enumerate(runs, 1):
                run = Path(folder) / f"rep-{number}"
                run.mkdir()
                if xml is not None:
                    (run / "TEST-a.xml").write_text(xml, encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                return ear.report(folder, "no-marks.txt")[0]

    def test_all_passed(self):
        self.assertEqual("green", self.verdict(PASSED, PASSED))

    def test_a_failure_of_the_app(self):
        self.assertEqual("app", self.verdict(PASSED, FAILED))

    def test_a_failure_of_the_environment(self):
        self.assertEqual("environment", self.verdict(PASSED, HOST))

    def test_no_run_at_all(self):
        self.assertEqual("nothing", self.verdict())

    def test_a_run_without_results_is_not_green(self):
        self.assertEqual("nothing", self.verdict(PASSED, None))
        self.assertEqual("nothing", self.verdict("<testsuite/>"))
        self.assertEqual("app", self.verdict(FAILED, None))

    def test_a_run_of_skipped_tests_only_is_not_green(self):
        self.assertEqual("nothing", self.verdict(PASSED, SKIPPED))

    def test_a_skipped_test_beside_one_that_ran(self):
        self.assertEqual("green", self.verdict(PASSED.replace("<testcase", '<testcase name="b"><skipped/></testcase><testcase', 1)))

    def test_a_run_without_results_is_not_repeated_as_the_environments(self):
        self.assertEqual("nothing", self.verdict(HOST, None))

    def test_an_unreadable_result(self):
        self.assertEqual("app", self.verdict("<testsuite>"))


if __name__ == "__main__":
    unittest.main()
