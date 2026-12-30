#!/usr/bin/env python3
"""Self-test of shed-notifications.py on sample logs. Run: python3 -I e2e/test_shed_notifications.py"""

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("shed_notifications", Path(__file__).with_name("shed-notifications.py"))
shed = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shed)

SYSTEM = (
    "--------- beginning of system\n12-25 09:59:59.000   682   714 I NotificationService: "
    "Cannot find enqueued record for key: 0|io.github.sanieldous.napreceiver.debug|1|null|10209\n"
)
END = "recording complete\n"
APP = "io.github.sanieldous.napreceiver.debug"


def line(notification_id, package=APP, rate="5.95"):
    return (
        f"12-25 10:00:00.000   682   714 E NotificationService: Package enqueue rate is {rate}. "
        f"Shedding 0|{package}|{notification_id}|null|10209. package={package}\n"
    )


class ShedNotificationsTest(unittest.TestCase):
    def run_on(self, logs, system=True, end=True):
        with tempfile.TemporaryDirectory() as directory:
            for name, text in logs.items():
                path = Path(directory, name)
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text((SYSTEM if system else "") + text + (END if end else ""), encoding="utf-8")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = shed.main(["Shard 1", directory])
            return code, out.getvalue()

    def test_nothing_shed_passes(self):
        code, _ = self.run_on({"run/notification-service.txt": "nothing\n"})
        self.assertEqual(0, code)

    def test_a_shed_of_the_ended_notice_fails(self):
        code, out = self.run_on({"run/notification-service.txt": line(7)})
        self.assertEqual(1, code)
        self.assertIn("::error", out)
        self.assertIn("[7]", out)

    def test_the_release_package_counts_too(self):
        code, _ = self.run_on({"run/notification-service.txt": line(2, package="io.github.sanieldous.napreceiver", rate="1.0E1")})
        self.assertEqual(1, code)

    def test_another_package_does_not_count(self):
        code, _ = self.run_on({"run/notification-service.txt": line(2, package="com.android.systemui")})
        self.assertEqual(0, code)

    def test_the_burst_of_a_test_is_ignored(self):
        code, out = self.run_on({"run/notification-service.txt": line(9001)})
        self.assertEqual(0, code)
        self.assertNotIn("::", out)

    def test_a_shed_of_the_monitoring_notification_fails(self):
        code, out = self.run_on({"run/notification-service.txt": line(1)})
        self.assertEqual(1, code)
        self.assertIn("::error title=Notification update dropped", out)
        self.assertIn("[1]", out)

    def test_an_id_listed_as_report_warns_only(self):
        with mock.patch.object(shed, "REPORT_ONLY", {4}):
            code, out = self.run_on({"run/notification-service.txt": line(4)})
        self.assertEqual(0, code)
        self.assertIn("::warning", out)
        self.assertNotIn("::error", out)

    def test_no_log_fails(self):
        code, out = self.run_on({"junit.xml": "<testsuite/>"})
        self.assertEqual(1, code)
        self.assertIn("::error title=No whole system log", out)

    def test_a_log_without_a_line_of_the_service_fails(self):
        code, out = self.run_on({"run/notification-service.txt": "--------- beginning of system\n"}, system=False)
        self.assertEqual(1, code)
        self.assertIn("::error title=No whole system log", out)

    def test_a_recording_that_ends_early_fails(self):
        code, out = self.run_on({"run/notification-service.txt": line(9001)}, end=False)
        self.assertEqual(1, code)
        self.assertIn("ends before the tests did", out)

    def test_a_recorder_that_gave_up_fails(self):
        code, out = self.run_on({"run/notification-service.txt": "recorder gave up: no device\n"})
        self.assertEqual(1, code)
        self.assertIn("gave up", out)

    def test_one_broken_recording_of_two_fails(self):
        code, _ = self.run_on({"a/notification-service.txt": "", "b/notification-service.txt": "recorder gave up: no device\n"})
        self.assertEqual(1, code)

    def test_the_ignored_sheds_are_printed(self):
        _, out = self.run_on({"run/notification-service.txt": line(9001)})
        self.assertIn("1 ignored", out)
        self.assertIn("id 9001", out)

    def test_the_shared_list_holds_only_the_bursts_of_the_tests(self):
        self.assertEqual(({40, 9001}, set()), shed.load_ids())

    def test_the_burst_of_the_channels_test_is_ignored(self):
        code, out = self.run_on({"run/notification-service.txt": line(40)})
        self.assertEqual(0, code)
        self.assertNotIn("::", out)

    def test_a_wrong_line_in_the_list_is_an_error(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "shed-ids.txt")
            path.write_text("# comment\n\nignore 9001  # why\nskip 4\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                shed.load_ids(path)

    def test_a_log_read_twice_counts_a_line_once(self):
        code, out = self.run_on({"run/notification-service.txt": line(4), "again/notification-service.txt": line(4)})
        self.assertEqual(1, code)
        self.assertIn(": 1 dropped", out)


if __name__ == "__main__":
    unittest.main()
