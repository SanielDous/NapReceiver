#!/usr/bin/env python3
"""Self-test of shed-notifications.py on sample logcats. Run: python3 -I e2e/test_shed_notifications.py"""

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("shed_notifications", Path(__file__).with_name("shed-notifications.py"))
shed = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shed)

APP = "io.github.sanieldous.napreceiver.debug"


def line(notification_id, package=APP, rate="5.95"):
    return (
        f"12-25 10:00:00.000   682   714 E NotificationService: Package enqueue rate is {rate}. "
        f"Shedding 0|{package}|{notification_id}|null|10209. package={package}\n"
    )


class ShedNotificationsTest(unittest.TestCase):
    def run_on(self, logs):
        with tempfile.TemporaryDirectory() as directory:
            for name, text in logs.items():
                path = Path(directory, "test(AVD) - 16", name)
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = shed.main(["Shard 1", directory])
            return code, out.getvalue()

    def test_nothing_shed_passes(self):
        code, _ = self.run_on({"logcat-A.txt": "nothing\n"})
        self.assertEqual(0, code)

    def test_a_shed_of_the_ended_notice_fails(self):
        code, out = self.run_on({"logcat-A.txt": line(7)})
        self.assertEqual(1, code)
        self.assertIn("::error", out)
        self.assertIn("[7]", out)

    def test_the_release_package_counts_too(self):
        code, _ = self.run_on({"logcat-A.txt": line(2, package="io.github.sanieldous.napreceiver", rate="1.0E1")})
        self.assertEqual(1, code)

    def test_another_package_does_not_count(self):
        code, _ = self.run_on({"logcat-A.txt": line(2, package="com.android.systemui")})
        self.assertEqual(0, code)

    def test_the_burst_of_a_test_is_ignored(self):
        code, out = self.run_on({"logcat-A.txt": line(9001)})
        self.assertEqual(0, code)
        self.assertNotIn("::", out)

    def test_the_monitoring_notification_is_reported_only(self):
        code, out = self.run_on({"logcat-A.txt": line(1)})
        self.assertEqual(0, code)
        self.assertIn("::warning", out)

    def test_no_logcat_fails(self):
        code, out = self.run_on({"junit.xml": "<testsuite/>"})
        self.assertEqual(1, code)
        self.assertIn("::error title=No logcat", out)

    def test_the_count_of_logcats_is_printed(self):
        _, out = self.run_on({"logcat-A.txt": "x\n", "logcat-B.txt": "y\n"})
        self.assertIn("in 2 logcats", out)

    def test_the_shared_list_holds_the_burst_and_the_monitoring_notification(self):
        self.assertEqual(({9001}, {1}), shed.load_ids())

    def test_a_wrong_line_in_the_list_is_an_error(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "shed-ids.txt")
            path.write_text("# comment\n\nignore 9001  # why\nskip 4\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                shed.load_ids(path)

    def test_overlapping_logcats_count_a_line_once(self):
        code, out = self.run_on({"logcat-A.txt": line(4), "logcat-B.txt": line(4)})
        self.assertEqual(1, code)
        self.assertIn(": 1 dropped", out)


if __name__ == "__main__":
    unittest.main()
