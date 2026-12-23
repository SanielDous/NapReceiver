#!/usr/bin/env python3
"""Self-test of compose-waits.py on sample sources. Run: python3 -I e2e/test_compose_waits.py"""

import contextlib
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ next to the scripts
spec = importlib.util.spec_from_file_location("compose_waits", Path(__file__).with_name("compose-waits.py"))
waits = importlib.util.module_from_spec(spec)
spec.loader.exec_module(waits)

HEAD = """
class SomeE2eTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val FRAME = "first video frame on the screen"
"""


def lines(source):
    return [number for number, _ in waits.findings(source)]


class Findings(unittest.TestCase):
    def test_a_sleep_in_a_while_loop_is_found(self):
        source = HEAD + """
    fun waitUntil(condition: () -> Boolean) {
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
    }
}
"""
        self.assertEqual([10], lines(source))

    def test_the_wait_of_variety_flow_before_its_fix_is_found(self):
        source = """
internal class VarietyFlow(private val compose: ComposeTestRule) {
    fun waitForPictureOnScreen() = waitUntil { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
    fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
    }
}
"""
        self.assertEqual([8], lines(source))

    def test_a_loop_header_with_its_body_on_the_same_line_is_found(self):
        source = HEAD + """
    fun keyboard() {
        while (SystemClock.elapsedRealtime() < shownBy && height() == 0) SystemClock.sleep(POLL_MS)
    }
}
"""
        self.assertEqual([8], lines(source))

    def test_do_for_and_repeat_count_as_loops(self):
        source = HEAD + """
    fun a() {
        do {
            Thread.sleep(10)
        } while (busy())
        for (i in 1..3) {
            SystemClock.sleep(10)
        }
        repeat(3) {
            SystemClock.sleep(10)
        }
    }
}
"""
        self.assertEqual([9, 12, 15], lines(source))

    def test_a_sleep_outside_a_loop_only_delays(self):
        source = HEAD + """
    fun listen() {
        while (busy()) {
            settle(POLL_MS)
        }
        SystemClock.sleep(TONE_LISTEN_MS)
    }
}
"""
        self.assertEqual([], lines(source))

    def test_the_wait_through_compose_passes(self):
        source = HEAD + """
    fun waitUntil(condition: () -> Boolean) {
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            runCatching { compose.waitUntil(POLL_MS) { false } }
        }
    }
}
"""
        self.assertEqual([], lines(source))

    def test_a_marked_loop_without_a_screen_passes(self):
        source = HEAD + """
    fun waitUntil(condition: () -> Boolean) {
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            // compose-waits: no screen in the else branch, the scenario is closed.
            if (scenario != null) settle(POLL_MS) else SystemClock.sleep(POLL_MS)
        }
    }
}
"""
        self.assertEqual([], lines(source))

    def test_a_class_without_a_compose_rule_is_left_alone(self):
        source = """
class ServiceE2eTest {
    private val FRAME = "first video frame on the screen"
    fun waitUntil() { while (busy()) { SystemClock.sleep(100) } }
}
"""
        self.assertEqual([], lines(source))

    def test_a_class_that_does_not_wait_for_the_picture_is_left_alone(self):
        source = """
class AlarmScreenE2eTest {
    val compose = createEmptyComposeRule()
    fun waitUntil() { while (busy()) { SystemClock.sleep(100) } }
}
"""
        self.assertEqual([], lines(source))

    def test_a_loop_ends_with_its_body(self):
        source = HEAD + """
    fun a() {
        while (busy()) {
            if (done()) {
                return
            }
        }
        SystemClock.sleep(100)
    }
}
"""
        self.assertEqual([], lines(source))

    def test_loop_words_in_strings_and_comments_do_not_count(self):
        source = HEAD + """
    fun a() {
        note("wait while (the camera starts) {")
        // for (each) {
        /* repeat( */
        SystemClock.sleep(100)
    }
}
"""
        self.assertEqual([], lines(source))


class Run(unittest.TestCase):
    def run_on(self, files):
        with tempfile.TemporaryDirectory() as root:
            for name, text in files.items():
                path = Path(root) / waits.TESTS / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = waits.main(["compose-waits.py", root])
            return code, out.getvalue()

    def test_a_finding_fails_and_names_the_place(self):
        code, out = self.run_on({"kotlin/A.kt": HEAD + "fun w() {\n while (x) {\n  SystemClock.sleep(1)\n }\n}\n}\n"})
        self.assertEqual(1, code)
        self.assertIn("app/src/androidTest/kotlin/A.kt:8: SystemClock.sleep(1)", out)

    def test_no_finding_passes(self):
        code, _ = self.run_on({"kotlin/A.kt": HEAD + "}\n"})
        self.assertEqual(0, code)

    def test_the_tests_of_the_repository_pass(self):
        root = Path(__file__).resolve().parent.parent
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = waits.main(["compose-waits.py", str(root)])
        self.assertEqual(0, code, out.getvalue())


if __name__ == "__main__":
    unittest.main()
