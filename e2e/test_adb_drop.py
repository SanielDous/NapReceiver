#!/usr/bin/env python3
"""Checks of adb_drop.py and run-shard.sh: when a run that adb's lost connection broke off is repeated
(issue #413), and above all when it is not. Run: python3 -I e2e/test_adb_drop.py

The lines of the logs are those of a connection broken on purpose (nightly trial 53153579354).
"""

import gzip
import importlib.util
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("adb_drop", HERE / "adb_drop.py")
DROP = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DROP)

APP = "io.github.sanieldous.napreceiver.debug"
STATE = "app=3823\nsystem_server=624\nadbd=536\nuptime={}\nemulator=3421 Fri Jan 1 14:46:45 2027\n"
BEGIN = "01-01 14:48:27.100  3800  3800 I RunShard: begins 7-1"
START = f"01-01 14:48:38.493   624  1315 I ActivityManager: Force stopping {APP} appid=10216 user=0: start instr"
TEST = "01-01 14:48:55.903  3823  3841 I TestRunner: started: theTest(io.github.sanieldous.napreceiver.FlowTest)"
LOST = "01-01 14:48:59.051   536   573 I adbd    : host-17: connection terminated: read failed"
LOG = [BEGIN, START, TEST, LOST]
HUNG = f"no test was hanging (at most {DROP.LONGEST_TEST_SECONDS} s)"
OFFLINE = "Failed to uninstall package. Output:\n Error Output: adb: device offline\n"


def line(tag, text, pid=624):
    return f"01-01 14:48:59.600  {pid}  {pid} I {tag}: {text}"


def results_xml(running=True, more="", end="Test run failed to complete. Expected 76 tests, received 2"):
    test = '<testcase name="theTest" classname="a.FlowTest"><failure>Test failed with status -1</failure></testcase>' if running else ""
    return ('<testsuites><testsuite><testcase name="before" classname="a.FlowTest"/>' + test + more +
            f'<testcase name="testRunFailed" classname="android-test"><failure>{end}</failure></testcase></testsuite></testsuites>')


class Judge(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)

    def judge(self, log=LOG, before=STATE.format("98.10"), after=STATE.format("143.95"), host=OFFLINE, xml=results_xml(), earlier=None):
        """What is not shown; empty when the run may be repeated."""
        drop, results = self.root / "adb-drops" / "2", self.root / "results"
        drop.mkdir(parents=True)
        results.mkdir()
        if xml:
            (results / "TEST-a.xml").write_text(xml, encoding="utf-8")
        for name, text in (("before.txt", before), ("after.txt", after), ("gradle.log", host), ("adb.log", ""), ("token", "7-1\n")):
            (drop / name).write_text(text, encoding="utf-8")
        with gzip.open(drop / "logcat.txt.gz", "wt", encoding="utf-8") as file:
            file.write("\n".join(log) + "\n")
        if earlier is not None:
            (drop.parent / "1").mkdir()
            (drop.parent / "1" / "drop.json").write_text(json.dumps({"label": "run 1", "repeat": earlier, "checks": []}), encoding="utf-8")
        with open(os.devnull, "w", encoding="utf-8") as quiet:
            stdout, sys.stdout = sys.stdout, quiet
            try:
                code = DROP.main(["judge", str(drop), str(results), "--label", "run 2"])
            finally:
                sys.stdout = stdout
        kept = json.loads((drop / "drop.json").read_text(encoding="utf-8"))
        missing = [what for what, shown, _ in kept["checks"] if not shown]
        self.assertEqual(code, 1 if missing else 0)
        self.assertEqual(kept["repeat"], not missing)
        return missing

    def test_only_the_connection_broke(self):
        self.assertEqual(self.judge(), [])

    def test_the_drop_came_between_two_tests(self):
        self.assertEqual(self.judge(xml=results_xml(running=False)), [])

    def test_an_earlier_drop_that_was_not_repeated_leaves_the_repeat(self):
        self.assertEqual(self.judge(earlier=False), [])

    def test_never_a_second_repeat(self):
        self.assertEqual(self.judge(earlier=True), ["the first repeat of this job"])

    def test_a_test_that_failed_by_itself(self):
        more = '<testcase name="other" classname="a.FlowTest"><failure>java.lang.AssertionError: no alarm</failure></testcase>'
        self.assertEqual(self.judge(xml=results_xml(more=more)), ["the run broke off and no test failed by itself"])

    def test_an_error_with_a_stack_trace_is_a_result(self):
        more = '<testcase name="other" classname="a.FlowTest"><failure>Test failed with status -1\n at a.b</failure></testcase>'
        self.assertEqual(self.judge(xml=results_xml(more=more)), ["the run broke off and no test failed by itself"])

    def test_the_process_crashed(self):
        end = "Test run failed to complete. Instrumentation run failed due to Process crashed."
        self.assertEqual(self.judge(xml=results_xml(end=end)), ["the run broke off and no test failed by itself"])

    def test_no_results(self):
        self.assertEqual(self.judge(xml=""), ["the run broke off and no test failed by itself"])

    def test_the_test_failed_on_the_device_after_the_drop(self):
        log = LOG + [line("TestRunner", "failed: theTest(a.FlowTest)", 3823)]
        self.assertEqual(self.judge(log=log), ["no crash, ANR or kill of the app, no failed test"])

    def test_every_end_of_the_app_is_trouble(self):
        for tag, text in (
            ("AndroidRuntime", f"Process: {APP}, PID: 3823"),
            ("DEBUG", f"pid: 3823, tid: 3850, name: x  >>> {APP} <<<"),
            ("libc", "Fatal signal 6 (SIGABRT), code -1 (SI_QUEUE) in tid 3850 (x), pid 3823 (napreceiver)"),
            ("ActivityManager", f"ANR in {APP}"),
            ("ActivityManager", f"Process {APP} (pid 3823) has died: fg  TOP"),
            ("ActivityManager", f"Killing 3823:{APP}/u0a216 (adj 0): crash"),
            ("ActivityManager", f"Killing 3823:{APP}/u0a216 (adj 905): empty"),
            ("ActivityManager", f"Killing 3984:{APP}.test/u0a217 (adj 0): bg anr"),
            ("ActivityManager", f"Force stopping {APP} appid=10216 user=0: from pid 4000"),
        ):
            with self.subTest(text=text):
                self.setUp()
                self.assertEqual(self.judge(log=LOG + [line(tag, text)]), ["no crash, ANR or kill of the app, no failed test"])

    def test_others_may_end(self):
        log = LOG + [line("ActivityManager", "Killing 4011:com.google.android.gm/u0a100 (adj 955): empty"),
                     line("ActivityManager", f"Killing 3984:{APP}.test/u0a217 (adj 905): cached"),
                     line("AndroidRuntime", "Process: com.example.other, PID: 9")]
        self.assertEqual(self.judge(log=log), [])

    def test_what_the_run_before_left_may_end_where_the_tests_begin(self):
        # Big run 53153510796, runs 2 and 3: after the line of the start.
        reason = f"stop {APP} due to start instr"
        self.assertEqual(self.judge(log=[BEGIN, START, line("ActivityManager", f"Killing 3700:{APP}/u0a216 (adj 905): {reason}"), TEST, LOST]), [])
        self.setUp()
        self.assertEqual(self.judge(log=LOG + [line("ActivityManager", f"Killing 3823:{APP}/u0a216 (adj 0): {reason}")]),
                         ["no crash, ANR or kill of the app, no failed test"])

    def test_the_trouble_of_an_earlier_run_does_not_count(self):
        self.assertEqual(self.judge(log=[line("ActivityManager", f"ANR in {APP}").replace("14:48:59", "14:40:00")] + LOG), [])

    def test_the_test_process_is_gone(self):
        self.assertEqual(self.judge(after=STATE.format("143.95").replace("app=3823", "app=")), ["the test process lived on"])
        self.setUp()
        self.assertEqual(self.judge(after=STATE.format("143.95").replace("app=3823", "app=4100")), ["the test process lived on"])

    def test_the_emulator_is_gone(self):
        missing = self.judge(after="no device\n", log=[])
        self.assertIn("the emulator's process ran on", missing)
        self.assertIn("the same boot", missing)
        self.assertIn("the test process lived on", missing)

    def test_another_emulator(self):
        self.assertEqual(self.judge(after=STATE.format("143.95").replace("3421", "9999")), ["the emulator's process ran on"])

    def test_another_boot(self):
        for changed in (STATE.format("20.00"), STATE.format("143.95").replace("=624", "=700"), STATE.format("143.95").replace("=536", "=537"),
                        STATE.format("")):
            with self.subTest(changed=changed):
                self.setUp()
                self.assertEqual(self.judge(after=changed), ["the same boot"])

    def test_nothing_read_is_nothing_shown(self):
        self.assertEqual(len(self.judge(before="", after="", log=[], host="", xml="")), 8)

    def test_the_log_lost_its_start(self):
        names = ["the emulator's log covers the run and names the drop", "no crash, ANR or kill of the app, no failed test", "the test process lived on", HUNG]
        self.assertEqual(self.judge(log=LOG[1:]), names)
        self.setUp()
        self.assertEqual(self.judge(log=[BEGIN, TEST, LOST]), names)

    def test_adbd_names_no_drop(self):
        self.assertEqual(self.judge(log=LOG[:-1]), ["the emulator's log covers the run and names the drop", HUNG])

    def at(self, text, clock):
        return text[:6] + clock + text[18:]

    def test_a_hanging_test_is_not_repeated_away(self):
        drop = self.at(LOST, "15:00:00.000")
        limit = DROP.LONGEST_TEST_SECONDS
        for started, missing in ((limit + 1, [HUNG]), (limit - 1, []), (660, [HUNG])):
            with self.subTest(started=started):
                self.setUp()
                clock = f"14:{(3600 - started) // 60:02}:{(3600 - started) % 60:02}.000"
                start, test = self.at(START, clock), self.at(TEST, clock)
                self.assertEqual(self.judge(log=[BEGIN.replace("14:48", "14:40"), start, test, drop]), missing)

    def test_a_hang_between_two_tests_counts_as_well(self):
        ended = self.at(TEST, "14:48:56.000").replace("started:", "finished:")
        self.assertEqual(self.judge(log=[BEGIN, START, TEST, ended, self.at(LOST, "15:00:00.000")], xml=results_xml(running=False)), [HUNG])

    def test_without_the_start_of_a_test_nothing_is_repeated(self):
        # Without it the process of the tests is not known either.
        self.assertEqual(self.judge(log=[BEGIN, START, LOST]), ["the test process lived on", HUNG])
        self.setUp()
        # A start after the drop says nothing about the test before it.
        self.assertEqual(self.judge(log=[BEGIN, START, LOST, self.at(TEST, "14:48:59.500")]), [HUNG])

    def test_a_time_that_runs_backwards_shows_nothing(self):
        self.assertEqual(self.judge(log=[BEGIN, START, TEST, self.at(LOST, "14:48:50.000")]), [HUNG])

    def test_no_word_from_the_host(self):
        self.assertEqual(self.judge(host="BUILD FAILED"), ["the host lost the connection"])


class Frequency(unittest.TestCase):
    def frequency(self, names, limit=2, layout="{}/adb-drops/1", repeat=True):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        for name in names:
            (root / layout.format(name)).mkdir(parents=True)
            (root / layout.format(name) / "drop.json").write_text(json.dumps({"label": "run 1", "repeat": repeat, "checks": []}), encoding="utf-8")
        out = root / "report.md"
        with open(os.devnull, "w", encoding="utf-8") as quiet:
            stdout, sys.stdout = sys.stdout, quiet
            try:
                code = DROP.main(["frequency", str(root), "--out", str(out)] + ([] if limit is None else ["--limit", str(limit)]))
            finally:
                sys.stdout = stdout
        return code, out.read_text(encoding="utf-8") if out.is_file() else "", root

    def test_up_to_two_jobs_are_named(self):
        code, text, root = self.frequency(["night-shard-1", "night-shard-7"])
        self.assertEqual(code, 0)
        self.assertIn("2 job(s) repeated", text)
        self.assertIn("night-shard-1, night-shard-7", text)
        self.assertNotIn("too often", text)
        # Each line of the night's report says whose drop it was (review of #439, S3).
        self.assertEqual([drop["label"] for drop in DROP.all_drops(root)], ["night-shard-1, run 1", "night-shard-7, run 1"])

    def test_more_are_red(self):
        code, text, _ = self.frequency(["a", "b", "c"])
        self.assertEqual(code, 1)
        self.assertIn("too often", text)

    def test_a_drop_that_was_not_repeated_is_red_by_itself(self):
        self.assertEqual(self.frequency(["a", "b", "c"], repeat=False)[:2], (0, ""))

    def test_nothing_is_said_without_a_drop(self):
        self.assertEqual(self.frequency([])[:2], (0, ""))

    def test_a_single_shard_of_a_pull_request_has_its_name(self):
        # GitHub unpacks a single artifact straight into the folder: lost/1/drop.json.
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        (root / "lost" / "1").mkdir(parents=True)
        (root / "lost" / "1" / "drop.json").write_text(json.dumps({"label": "the run", "job": "shard 4", "repeat": True, "checks": []}), encoding="utf-8")
        self.assertEqual(DROP.repeated_jobs(root / "lost"), ["shard 4"])

    def test_a_pull_request_only_says_it(self):
        code, text, _ = self.frequency(["adb-drops-shard-1", "adb-drops-shard-2", "adb-drops-shard-3"], limit=None, layout="{}/1")
        self.assertEqual(code, 0)
        self.assertIn("3 job(s) repeated", text)
        self.assertIn("adb-drops-shard-2", text)
        self.assertNotIn("too often", text)


FAKE_ADB = r"""#!/usr/bin/env bash
# As the real one: a shell command reads the input to its end.
[[ "$1" == shell ]] && cat > /dev/null
case "$*" in
  *"log -t RunShard begins"*) echo "01-01 14:48:27.100  3800  3800 I RunShard: ${!#}" > "$FAKE/marker" ;;
  *"settings get global animator_duration_scale") echo 0.0 ;;
  *"settings get system screen_off_timeout") echo 2147483647 ;;
  *"settings get secure wifi_apm_state") echo null ;;
  *"settings get system alarm_alert") echo content://tone ;;
  # 5 before the run, 1 after the break, then what was set. As on API 36, only "cmd audio" sets it.
  *"volume --stream "*"--get")
    level=5; [[ -f "$FAKE/reset" ]] && level=1; [[ -f "$FAKE/volume" ]] && level=$(cat "$FAKE/volume")
    echo "volume is $level in range [0..7]" ;;
  *"cmd audio set-volume "*) [[ -n "${STUCK:-}" ]] || echo "${!#}" > "$FAKE/volume"; echo "$*" >> "$FAKE/reset" ;;
  *"pm path "*) [[ -n "${STUCK:-}" ]] && echo package:/data/app ;;
  *"airplane-mode disable"|*"set_dnd off"|*"settings put"*|*"settings delete"*|*"--set "*|*"set-wifi-enabled enabled"|*"battery reset"|*"deviceidle unforce")
    echo "$*" >> "$FAKE/reset" ;;
  *"pidof system_server") echo 624 ;;
  *"pidof adbd") echo 536 ;;
  *"pidof "*) echo "$APP_PID" ;;
  *uptime) echo x >> "$FAKE/up"; echo "$(wc -l < "$FAKE/up" | tr -d ' ').00 1.00" ;;
  uninstall*) echo "$2" >> "$FAKE/removed" ;;
  *"logcat -d"*) cat "$FAKE/marker" "$FAKE/log" ;;
esac
exit 0
"""
# Breaks off in the runs named by BREAKS, as Gradle does when adb is gone; the rest pass.
FAKE_GRADLE = r"""#!/usr/bin/env bash
echo "$*" >> "$FAKE/runs"
n=$(wc -l < "$FAKE/runs" | tr -d ' ')
out=app/build/outputs/androidTest-results
mkdir -p "$out"
case " $BREAKS " in
  *" $n "*) cp "$FAKE/broken.xml" "$out/TEST-a.xml"; echo "adb: device offline"; exit 1 ;;
esac
# Between two tests Gradle calls a broken-off run a success.
case " $QUIET " in
  *" $n "*) cp "$FAKE/between.xml" "$out/TEST-a.xml"; [[ -n "$HOST_SAYS" ]] && echo "$HOST_SAYS"; echo "BUILD SUCCESSFUL"; exit 0 ;;
esac
[[ -n "$EMPTY" ]] && { rm -f "$out"/*; [[ "$EMPTY" == none ]] || echo "$EMPTY" > "$out/TEST-a.xml"; exit 0; }
if [[ "$n" == "$FAILS" ]]; then echo "AssertionError"; exit 1; fi
if [[ -n "$LATE" ]]; then echo "<testsuite><testcase name='whole' classname='a.FlowTest'/></testsuite>" > "$out/TEST-a.xml"; exit 1; fi
echo "<testsuite><testcase name='whole' classname='a.FlowTest'/></testsuite>" > "$out/TEST-a.xml"
"""


class RunShard(unittest.TestCase):
    def run_shard(self, breaks="", fails="", app_pid="3823", times=1, arguments="task", stuck="", quiet="", host_says="adb: device offline", empty="", late=""):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        tools = root / "bin"
        tools.mkdir()
        python = Path(sys.executable).as_posix()
        for path, text in ((tools / "adb", FAKE_ADB), (root / "gradlew", FAKE_GRADLE),
                           (tools / "python3", f'#!/usr/bin/env bash\nexec "{python}" "$@"\n'),
                           (tools / "sleep", "#!/usr/bin/env bash\nexit 0\n"),
                           (tools / "pgrep", "#!/usr/bin/env bash\necho 3421\n"),
                           (tools / "ps", "#!/usr/bin/env bash\necho ' 3421 Fri Jan  1 14:46:45 2027'\n")):
            path.write_text(text, encoding="utf-8", newline="\n")
            path.chmod(0o755)
        (root / "log").write_text("\n".join(LOG[1:]) + "\n", encoding="utf-8", newline="\n")
        (root / "broken.xml").write_text(results_xml(), encoding="utf-8")
        (root / "between.xml").write_text(results_xml(running=False), encoding="utf-8")
        environment = {**os.environ, "FAKE": root.as_posix(), "BREAKS": breaks, "FAILS": fails, "APP_PID": app_pid, "STUCK": stuck, "DROP_JOB": "shard 7",
                       "QUIET": quiet, "HOST_SAYS": host_says, "EMPTY": empty, "LATE": late}
        environment.pop("GITHUB_ACTIONS", None)
        script = f'PATH="$(cd "$FAKE/bin" && pwd):$PATH"; export PATH; bash "{(HERE / "run-shard.sh").as_posix()}" adb-drops {arguments}'
        ended = [subprocess.run(["bash", "-c", script], cwd=root, env=environment, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE) for _ in range(times)]
        codes, self.said = [run.returncode for run in ended], b"".join(run.stdout for run in ended).decode("utf-8", "replace")
        runs = len((root / "runs").read_text().splitlines())
        return codes, runs, DROP.all_drops(root), root

    def test_a_green_run_runs_once(self):
        self.assertEqual(self.run_shard()[:3], ([0], 1, []))

    def test_gradle_leaves_the_app_and_the_script_removes_it(self):
        stay = "-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true"
        for arguments, breaks, fails, removals in (("task", "", "", 1), ("task", "", "1", 1), ("task", "1", "", 2), (f"task {stay}", "", "", 0), (f"task {stay}", "1", "", 1)):
            with self.subTest(arguments=arguments, breaks=breaks, fails=fails):
                root = self.run_shard(breaks=breaks, fails=fails, arguments=arguments)[3]
                self.assertEqual({line.count(stay) for line in (root / "runs").read_text().splitlines()}, {1})
                removed = (root / "removed").read_text().split() if (root / "removed").is_file() else []
                self.assertEqual(removed, [f"{APP}.test", APP] * removals)

    def test_an_app_that_stays_behind_is_said(self):
        self.run_shard(breaks="1", stuck="yes")
        self.assertIn(f"::warning::{APP} could not be removed", self.said)
        self.assertIn("volume of stream 4 is 1, was 5", self.said)
        self.run_shard()
        self.assertNotIn("could not be removed", self.said)

    def test_a_failed_test_is_not_repeated(self):
        self.assertEqual(self.run_shard(fails="1")[:3], ([1], 1, []))

    def test_a_failure_of_gradle_after_tests_that_passed_stays_red(self):
        self.assertEqual(self.run_shard(late="1")[:3], ([1], 1, []))

    def test_a_broken_off_run_is_repeated_once(self):
        codes, runs, drops, root = self.run_shard(breaks="1")
        self.assertEqual((codes, runs, [(d["repeat"], d["repeat_code"]) for d in drops]), ([0], 2, [(True, 0)]))
        self.assertIn("whole", (root / "app/build/outputs/androidTest-results/TEST-a.xml").read_text())
        self.assertTrue((root / "adb-drops/1/results/TEST-a.xml").is_file())
        self.assertEqual(DROP.repeated_jobs(root / "adb-drops"), ["shard 7"])
        report = "\n".join(DROP.drops_report(drops))
        self.assertIn("1 time(s) (issue #413)", report)
        self.assertIn("repeated once, the repeat passed", report)

    def test_a_run_that_broke_off_between_two_tests_is_repeated_though_gradle_says_success(self):
        codes, runs, drops, _ = self.run_shard(quiet="1")
        self.assertEqual((codes, runs, [(d["repeat"], d["repeat_code"]) for d in drops]), ([0], 2, [(True, 0)]))

    def test_a_success_of_gradle_with_a_broken_off_run_never_ends_green(self):
        for name, options, runs in (("no word from the host", {"quiet": "1", "host_says": ""}, 1),
                                    ("the emulator or the app is gone", {"quiet": "1", "app_pid": ""}, 1),
                                    ("the repeat breaks off too", {"quiet": "1 2"}, 2),
                                    ("no results", {"empty": "none"}, 1),
                                    ("results that cannot be read", {"empty": "<testsuite>"}, 1),
                                    ("not one test", {"empty": "<testsuite/>"}, 1)):
            with self.subTest(name):
                codes, ran = self.run_shard(**options)[:2]
                self.assertEqual((codes, ran), ([1], runs))
                self.assertIn("Gradle reports success, but the run counts as failed", self.said)

    def test_the_phone_is_put_back_before_the_repeat(self):
        root = self.run_shard(breaks="1")[3]
        reset = (root / "reset").read_text()
        for command in ("cmd connectivity airplane-mode disable", "cmd notification set_dnd off", "cmd wifi set-wifi-enabled enabled",
                        "dumpsys battery reset", "dumpsys deviceidle unforce", "settings put global animator_duration_scale 0.0",
                        "settings put system screen_off_timeout 2147483647", "settings delete secure wifi_apm_state",
                        "cmd audio set-volume 3 5"):
            self.assertIn(command, reset)
        self.assertIn("volume of stream 4 5", self.said)
        self.assertFalse((self.run_shard(fails="1")[3] / "reset").is_file())

    def test_a_repeat_that_fails_is_red(self):
        codes, runs, drops, _ = self.run_shard(breaks="1", fails="2")
        self.assertEqual((codes, runs, drops[0]["repeat_code"]), ([1], 2, 1))

    def test_a_repeat_that_breaks_off_is_red(self):
        self.assertEqual(self.run_shard(breaks="1 2")[:2], ([1], 2))

    def test_one_repeat_per_job(self):
        codes, runs, drops, _ = self.run_shard(breaks="1 3", times=2)
        self.assertEqual((codes, runs, [d["repeat"] for d in drops]), ([0, 1], 3, [True, False]))

    def test_without_the_test_process_it_stays_red(self):
        codes, runs, drops, _ = self.run_shard(breaks="1", app_pid="")
        self.assertEqual((codes, runs, [d["repeat"] for d in drops]), ([1], 1, [False]))


if __name__ == "__main__":
    unittest.main()
