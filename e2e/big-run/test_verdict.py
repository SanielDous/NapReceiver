#!/usr/bin/env python3
"""Self-test of verdict.py, plan.py and the ear's tonestop (e2e/host-ear.py) on made-up results. Run: python3 -I e2e/big-run/test_verdict.py"""

import contextlib
import datetime
import io
import importlib.util
import json
import math
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent


def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


verdict = load("verdict")
plan = load("plan")


def junit(path, cases):
    """cases: (Class, method, outcome) with outcome passed, failed or skipped."""
    path.mkdir(parents=True, exist_ok=True)
    body = []
    for classname, method, outcome in cases:
        inner = {"failed": "<failure>boom\nat line</failure>", "skipped": "<skipped/>", "passed": ""}[outcome]
        body.append(f'<testcase classname="io.example.{classname}" name="{method}">{inner}</testcase>')
    (path / "TEST-device.xml").write_text("<testsuite>" + "".join(body) + "</testsuite>", encoding="utf-8")


def runs(root, per_run, statuses=None):
    for k, cases in enumerate(per_run, 1):
        junit(root / f"rep-{k}" / "results", cases)
        status = (statuses or [None] * len(per_run))[k - 1]
        (root / f"rep-{k}" / "status").write_text(str(status if status is not None else (1 if any(c[2] == "failed" for c in cases) else 0)))


def judge(per_run, scope="versions@36", known=(), allowed=(), fault="", statuses=None):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, per_run, statuses)
        return verdict.judge_job(verdict.read_runs(root, len(per_run)), scope, list(known), list(allowed), fault)


FAILURES = 0


def check(what, condition):
    global FAILURES
    if not condition:
        FAILURES += 1
        print(f"FAILED: {what}")


A, B = ("A", "a", "passed"), ("B", "b", "passed")

# The environment: a run whose Wi-Fi had no path to the host (rep-k/wifi-path.txt, emulator.sh), with
# ENETUNREACH in its logcat; its failures are named after the environment and stay red. Android's
# validation (connectivity.txt, the lines of dumpsys connectivity) is reported beside it only.
UNVALIDATED = ("Active default network: 101\n"
               "  NetworkAgentInfo{network{100}  handle{1}  ni{WIFI CONNECTED extra: } created=x Score(Policies : "
               "TRANSPORT_PRIMARY&EVER_EVALUATED&IS_UNMETERED ; KeepConnected : 0)\n"
               "  NetworkAgentInfo{network{101}  handle{2}  ni{MOBILE[LTE] CONNECTED extra: x} created=x Score(Policies : "
               "EVER_EVALUATED&EVER_VALIDATED&IS_VALIDATED ; KeepConnected : 0)\n")
VALIDATED = UNVALIDATED.replace("default network: 101", "default network: 100").replace(
    "IS_UNMETERED ;", "IS_UNMETERED&EVER_VALIDATED&IS_VALIDATED ;")
NO_PATH_LINE = "failed: wlan0 192.0.2.16/24 does not reach 10.0.2.2: connect: Network is unreachable exit=2\n"
PATH_LINE = "ok: wlan0 192.0.2.16/24 reaches 10.0.2.2 (2 received)\n"
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    runs(root, [[A, ("B", "b", "failed")], [A, ("B", "b", "failed")]])
    (root / "rep-1" / "connectivity.txt").write_text(UNVALIDATED, encoding="utf-8")
    (root / "rep-1" / "wifi-path.txt").write_text(NO_PATH_LINE, encoding="utf-8")
    (root / "rep-1" / "logcat.txt").write_text("E TestRunner: connect failed: ENETUNREACH (Network is unreachable)\n", encoding="utf-8")
    (root / "rep-1" / "evidence").mkdir()
    (root / "rep-1" / "evidence" / "B.b.diagnostic.txt").write_text("failed to connect to /10.0.2.2 (port 8554): ENETUNREACH\n",
                                                                    encoding="utf-8")
    (root / "rep-2" / "connectivity.txt").write_text(VALIDATED, encoding="utf-8")
    (root / "rep-2" / "wifi-path.txt").write_text(PATH_LINE, encoding="utf-8")
    read = verdict.read_runs(root, 2)
    check("connectivity.txt tells a Wi-Fi that did not validate", read[1]["network"] == {"wifi_validated": False, "default": "MOBILE"})
    check("connectivity.txt tells a validated Wi-Fi", read[2]["network"] == {"wifi_validated": True, "default": "WIFI"})
    check("wifi-path.txt is read", read[1]["wifi_path"] == "failed" and read[2]["wifi_path"] == "ok")
    report = verdict.judge_job(read, "versions@33", [], [])
    check("a failure in a run without a Wi-Fi path is named after the environment and stays red",
          report["no_path_failures"] == ["B.b"] and report["failed"] == ["B.b"] and report["verdict"] == "red"
          and report["wifi_no_path"] == ["run 1"] and report["wifi_not_validated"] == ["run 1 (default network MOBILE)"])
    check("the job's summary names the environment", verdict.NO_PATH in "\n".join(verdict.job_markdown(
        {"name": "x", "runs": 2}, report)))
    # ENETUNREACH in another test's part of the run names nothing (review of #275, round 4, nit).
    (root / "rep-1" / "evidence" / "B.b.diagnostic.txt").rename(root / "rep-1" / "evidence" / "A.a.diagnostic.txt")
    report = verdict.judge_job(verdict.read_runs(root, 2), "versions@33", [], [])
    check("ENETUNREACH only in the whole logcat or another test's log names no failure after the environment",
          report["no_path_failures"] == [] and report["wifi_no_path"] == ["run 1"])
    logs = root / "rep-1" / "results" / "logcat-io.example.B-b.txt"
    logs.write_text("W Monitor: connect failed: ENETUNREACH\n", encoding="utf-8")
    report = verdict.judge_job(verdict.read_runs(root, 2), "versions@33", [], [])
    check("ENETUNREACH in the test's own logcat names it after the environment", report["no_path_failures"] == ["B.b"])
    (root / "rep-1" / "wifi-path.txt").write_text(PATH_LINE, encoding="utf-8")
    report = verdict.judge_job(verdict.read_runs(root, 2), "versions@33", [], [])
    check("not validated alone names no failure after the environment",
          report["no_path_failures"] == [] and report["wifi_no_path"] == [] and report["wifi_not_validated"] != [])
    # Booted again once, then the path was there: reported, not red by itself.
    (root / "boots.txt").write_text("boot 1: Wi-Fi path to the host: " + NO_PATH_LINE + "boot 2: Wi-Fi path to the host: "
                                    + PATH_LINE, encoding="utf-8")
    lines, failure = verdict.boots(root)
    check("boots.txt is read", len(lines) == 2 and not failure)

with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    (root / "boots.txt").write_text("".join(f"boot {n}: Wi-Fi path to the host: {NO_PATH_LINE}" for n in (1, 2, 3)), encoding="utf-8")
    (root / "environment-failure").write_text("environment failure\n", encoding="utf-8")
    lines, failure = verdict.boots(root)
    report = verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [], "", lines, failure)
    check("three boots without a path end as an environment failure, never green",
          report["verdict"] == verdict.ENVIRONMENT_FAILURE and report["reboots"] == 2 and len(report["problems"]) == 1)
    out = root / "verdict"
    out.mkdir()
    (out / "verdict.json").write_text(json.dumps({"meta": {"name": "1 Android versions, API 36, shard 1", "scope": "versions@36",
                                                          "fault": "", "runs": 1, "url": ""}, "report": report}), encoding="utf-8")
    with contextlib.redirect_stdout(io.StringIO()):
        code = verdict.command_report(type("A", (), {"directory": out, "out": str(root / "report.md"), "run_url": "", "today": "2026-12-24",
                                                     "narrowed": False, "expected_jobs": None, "audible_result": ""})())
    text = (root / "report.md").read_text(encoding="utf-8")
    check("the run report is red and counts the boots per Android version",
          code == 1 and "| 36 | 1 | 2 | 1 |" in text and verdict.ENVIRONMENT_FAILURE in text)

report = judge([[A, B]] * 3)
check("all passed is green", report["verdict"] == "green" and len(report["tests"]) == 2)

report = judge([[A, ("B", "b", "failed")], [A, B], [A, B]])
check("mixed results are flaky and red", report["flaky"] == ["B.b"] and report["verdict"] == "red")

report = judge([[A, ("B", "b", "failed")]] * 3)
check("failed in every run is failed", report["failed"] == ["B.b"] and report["verdict"] == "red")

known = [{"scope": "versions@37.0", "test": "B.*", "expires": datetime.date(2099, 1, 1), "reason": "x"}]
report = judge([[A, ("B", "b", "failed")]] * 2, scope="versions@37.0", known=known)
check("a known failure in its scope is not red", report["known"] == ["B.b"] and report["verdict"] == "green")
report = judge([[A, ("B", "b", "failed")]] * 2, scope="versions@36", known=known)
check("a known failure outside its scope is red", report["failed"] == ["B.b"])
report = judge([[A, B]] * 2, scope="versions@37.0", known=known)
check("a known failure that passes is listed", report["known_passing"] == ["B.b"] and report["verdict"] == "green")

report = judge([[A, ("B", "b", "skipped")]] * 2)
check("an unexpected skip is red", report["skipped"] == ["B.b"] and report["verdict"] == "red")
allowed = [{"scope": "*@*", "test": "B.b", "reason": "x"}]
report = judge([[A, ("B", "b", "skipped")]] * 2, allowed=allowed)
check("an allowed skip is green", report["allowed_skips"] == ["B.b"] and report["verdict"] == "green")
report = judge([[A, ("B", "b", "skipped")], [A, B]], allowed=allowed)
check("skipped in one run and run in another is red", report["skipped"] == ["B.b"])
at_times = [{"scope": "*@*", "test": "B.b", "reason": "at times: the instrument failed"}]
report = judge([[A, ("B", "b", "skipped")], [A, B]], allowed=at_times)
check("an entry \"at times:\" allows a skip beside a passing run", report["allowed_skips"] == ["B.b"] and report["verdict"] == "green")
report = judge([[A, ("B", "b", "skipped")], [A, ("B", "b", "failed")]], allowed=at_times)
check("an entry \"at times:\" does not allow a failure", report["failed"] == ["B.b"] and report["verdict"] == "red")

report = judge([[A, B], [A]])
check("a test missing in a run is incomplete", report["incomplete"] == ["B.b"] and report["verdict"] == "red")

report = judge([[A, B], [A, B]], statuses=[0, 1])
check("Gradle failing without a failed test is red", report["problems"] and report["verdict"] == "red")

with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    runs(root, [[A, B]])
    report = verdict.judge_job(verdict.read_runs(root, 3), "versions@36", [], [])
    check("a run without results is red", report["verdict"] == "red" and len(report["problems"]) >= 2)

with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A, B], [A, B]])
    with gzip.open(root / "rep-2" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
        log.write("12-23 W CameraPath: tapping camera_signin_next again (try 2): the tap before brought no result\n")
    report = verdict.judge_job(verdict.read_runs(root, 2), "versions@36", [], [])
    check("a repeated tap is counted per run", report["tap_repeats"] == ["run 2: `camera_signin_next` tapped again 1 time(s)"])
    check("a repeated tap is reported only, for now", report["verdict"] == ("red" if verdict.TAP_REPEATS_FAIL else "green"))
    check("the summary lists it", any("tapped again" in line for line in verdict.job_markdown({"name": "j", "runs": 2}, report)))

with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A], [A]])
    for k, branch in ((1, "decodes"), (2, "rests")):
        with gzip.open(root / f"rep-{k}" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
            log.write(f"12-24 00:10:41.700 I StreamFormatsE2eTest: H.265 picture branch: {branch} (H.265 closed GOP with G.711 A-law)\n")
    report = verdict.judge_job(verdict.read_runs(root, 2), "versions@37.2", [], [])
    check("the H.265 picture branch is read per run",
          report["picture_branches"] == {"H.265 closed GOP with G.711 A-law": ["decodes", "rests"]})
    check("the H.265 picture branch is reported only", report["verdict"] == "green")
    meta = {"name": "1 Android versions, API 37.2, shard 6", "scope": "versions@37.2", "fault": "", "runs": 2, "url": ""}
    (root / "v" / "j").mkdir(parents=True)
    (root / "v" / "j" / "verdict.json").write_text(json.dumps({"meta": meta, "report": report}), encoding="utf-8")
    import contextlib, io
    with contextlib.redirect_stdout(io.StringIO()):
        verdict.main(["report", str(root / "v"), "--out", str(root / "r.md")])
    check("the report shows the H.265 picture per image",
          "| 1 Android versions, API 37.2, shard 6 | H.265 closed GOP with G.711 A-law | decodes rests |" in (root / "r.md").read_text(encoding="utf-8"))

# Issue 336: a native crash of the app is named with its signature and is a problem.
with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A]])
    with gzip.open(root / "rep-1" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
        log.write(
            "12-24 01:50:37.522  4441 20989 F libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x7e in tid 20989 (ExoPlayer:Playb), pid 4441 (preceiver.debug)\n"
            # A crash of another process whose signal and tombstone interleave with the app's.
            "12-24 01:50:37.600   111   111 F libc    : Fatal signal 6 (SIGABRT), code -6 in tid 111 (other), pid 111 (other)\n"
            "12-24 01:50:38.248 21043 21043 F DEBUG   : Cmdline: io.github.sanieldous.napreceiver.debug\n"
            "12-24 01:50:38.249   112   112 F DEBUG   : Cmdline: /system/bin/other\n"
            "12-24 01:50:38.249 21043 21043 F DEBUG   : pid: 4441, tid: 20989, name: ExoPlayer:Playb  >>> io.github.sanieldous.napreceiver.debug <<<\n"
            "12-24 01:50:38.250   112   112 F DEBUG   : pid: 111, tid: 111, name: other  >>> /system/bin/other <<<\n"
            "12-24 01:50:38.250   112   112 F DEBUG   :       #00 pc 0000000000001111  /system/lib64/libother.so (abort+10) (BuildId: aa)\n"
            "12-24 01:50:38.251 21043 21043 F DEBUG   :       #00 pc 000000000008fdeb  /apex/com.android.runtime/lib64/bionic/libc.so (memmove+1019) (BuildId: fc)\n"
            "12-24 01:50:38.251 21043 21043 F DEBUG   :       #01 pc 000000000074c799  /apex/com.android.art/lib64/libart.so (art::JNI<true>::GetByteArrayRegion(_JNIEnv*, int)+889) (BuildId: 10)\n"
            "12-24 01:50:38.252   112   112 F DEBUG   :       #01 pc 0000000000002222  /system/lib64/libother.so (otherFrame+20) (BuildId: aa)\n"
            "12-24 01:50:38.252 21043 21043 F DEBUG   :       #05 pc 0000000000626d06  [anon_shmem:dalvik-jit-code-cache] (offset 0x2000000) (java.nio.DirectByteBuffer.put+358)\n"
            "12-24 01:50:38.252 21043 21043 F DEBUG   :       #06 pc 0000000000c6fa63  [anon_shmem:dalvik-jit-code-cache] (offset 0x2000000) (androidx.media3.exoplayer.source.SampleDataQueue.readData+275)\n")
    report = verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [])
    check("a native crash of the app is named with its signature",
          report["verdict"] == "red" and any("native crash of the app" in p and
              p.endswith("SIGSEGV in ExoPlayer:Playb at memmove <- GetByteArrayRegion <- DirectByteBuffer.put <- SampleDataQueue.readData")
              for p in report["problems"]))
    check("an interleaved crash of another process is not the app's and lends it no frames",
          sum("native crash" in p for p in report["problems"]) == 1 and not any("abort" in p or "otherFrame" in p for p in report["problems"]))

# A fatal signal without its tombstone (the dump was cut off): red, process unknown.
with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A]])
    with gzip.open(root / "rep-1" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
        log.write("12-24 01:50:37.522  4441 20989 F libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x7e in tid 20989 (ExoPlayer:Playb), pid 4441 (preceiver.debug)\n")
    report = verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [])
    check("a fatal signal without a tombstone is red as process unknown",
          report["verdict"] == "red" and any(p.startswith("run 1: fatal signal in pid 4441, process unknown") for p in report["problems"]))

# A crash of SystemUI (API 36 image at a low faked battery) is red and names the test it fell in.
with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A]])
    with gzip.open(root / "rep-1" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
        log.write(
            "12-25 13:50:16.000  4314  4329 I TestRunner: started: theRepeatOpensItsScreen(io.github.sanieldous.napreceiver.AlarmBesideBundleE2eTest)\n"
            "12-25 13:50:17.121  1025  1025 E AndroidRuntime: FATAL EXCEPTION: main\n"
            "12-25 13:50:17.121  1025  1025 E AndroidRuntime: Process: com.android.systemui, PID: 1025\n"
            "12-25 13:50:17.121  1025  1025 E AndroidRuntime: java.lang.IllegalArgumentException: Unknown authority com.google.android.flipendo.api\n"
            "12-25 13:50:17.300   556   600 I ActivityManager: Process com.android.systemui (pid 1025) has died: pers PER\n"
            "12-25 13:50:20.000  4314  4329 I TestRunner: finished: theRepeatOpensItsScreen(io.github.sanieldous.napreceiver.AlarmBesideBundleE2eTest)\n"
            "12-25 13:50:21.000   556   600 I ActivityManager: Process com.android.systemui (pid 2000) has died: pers PER\n")
    report = verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [])
    problems = [p for p in report["problems"] if verdict.SYSTEMUI_CRASH in p]
    check("a SystemUI crash during a passing test is red and names the test and the exception",
          report["verdict"] == "red" and any("`AlarmBesideBundleE2eTest.theRepeatOpensItsScreen`: java.lang.IllegalArgumentException: Unknown authority" in p
                                             for p in problems))
    check("a SystemUI death between tests is named so, each death once", len(problems) == 2 and "between tests: its process died" in problems[1])

# Android shedding the app's notification updates: red unless e2e/shed-ids.txt ignores or reports
# the id; another package's shedding is no problem; a malformed list is an error.
with tempfile.TemporaryDirectory() as folder:
    import gzip
    root = Path(folder)
    runs(root, [[A]])
    saved = verdict.SHED_IDS
    verdict.SHED_IDS = root / "shed-ids.txt"
    try:
        shed_line = ("12-25 15:29:58.{ms}   556  1566 E NotificationService: Package enqueue rate is 5.476292. "
                     "Shedding 0|io.github.sanieldous.napreceiver.debug|{id}|null|10209. package=io.github.sanieldous.napreceiver.debug\n")
        with gzip.open(root / "rep-1" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
            log.write(
                "12-25 15:29:57.000  5000  5010 I TestRunner: started: aMute(io.github.sanieldous.napreceiver.MonitoringE2eTest)\n"
                + shed_line.format(ms="034", id=1) + shed_line.format(ms="034", id=1)
                + shed_line.format(ms="100", id=4) + shed_line.format(ms="200", id=9001)
                + "12-25 15:29:58.300   556  1566 E NotificationService: Package enqueue rate is 7.1. Shedding 0|com.other|1|null|10300. package=com.other\n"
                "12-25 15:29:59.000  5000  5010 I TestRunner: finished: aMute(io.github.sanieldous.napreceiver.MonitoringE2eTest)\n")
        # Without the list every id of the app is red, each line once; other packages never count.
        report = verdict.judge_job(verdict.read_runs(root, 1), "versions@35", [], [])
        shed = sorted(p for p in report["problems"] if verdict.SHEDDING in p)
        check("without shed-ids.txt every shed of the app is red, once per line, other packages not",
              report["verdict"] == "red" and shed == [
                  f"run 1: {verdict.SHEDDING}: notification 1, 1 time(s) during `MonitoringE2eTest.aMute`",
                  f"run 1: {verdict.SHEDDING}: notification 4, 1 time(s) during `MonitoringE2eTest.aMute`",
                  f"run 1: {verdict.SHEDDING}: notification 9001, 1 time(s) during `MonitoringE2eTest.aMute`"])
        verdict.SHED_IDS.write_text("# x\n\nignore 9001  # burst\nreport 1     # paced later\n", encoding="utf-8")
        report = verdict.judge_job(verdict.read_runs(root, 1), "versions@35", [], [])
        shed = [p for p in report["problems"] if verdict.SHEDDING in p]
        check("an id the list ignores is not counted, one it reports is listed only, any other is red",
              shed == [f"run 1: {verdict.SHEDDING}: notification 4, 1 time(s) during `MonitoringE2eTest.aMute`"]
              and report["shed_reported"] == ["run 1: notification 1, 1 time(s) during `MonitoringE2eTest.aMute`"])
        check("the job's summary lists a reported shed",
              any("reports only: run 1: notification 1" in line for line in verdict.job_markdown(
                  {"name": "x", "runs": 1}, report)))
        with gzip.open(root / "rep-1" / "logcat.txt.gz", "wt", encoding="utf-8") as log:
            log.write(shed_line.format(ms="034", id=1) + shed_line.format(ms="200", id=9001))
        report = verdict.judge_job(verdict.read_runs(root, 1), "versions@35", [], [])
        check("reported and ignored sheds alone leave the job green", report["verdict"] == "green" and report["shed_reported"])
        for bad in ("fail 4\n", "ignore\n", "report one\n", "ignore 4 5\n"):
            verdict.SHED_IDS.write_text(bad, encoding="utf-8")
            try:
                verdict.shed_ids()
                check(f"shed-ids.txt: {bad.strip()!r} is an error", False)
            except ValueError:
                check(f"shed-ids.txt: {bad.strip()!r} is an error", True)
    finally:
        verdict.SHED_IDS = saved

report = judge([[A, ("B", "b", "failed")]], fault="alarm-silent")
check("a counter-proof job lists its failures as failed", report["failed"] == ["B.b"])
# Run 51456837247: a crashed test process is a problem, so the fault's row is INCOMPLETE, not caught.
crashed = judge([[A, ("android-test", "testRunFailed", "failed")]], fault="alarm-silent")
check("a crashed test process is a problem", crashed["verdict"] == "red" and any("crashed" in p for p in crashed["problems"]))
rows = {row["fault"]: row for row in verdict.counter_proof([{"meta": {"fault": "alarm-silent"}, "report": crashed}], {"alarm-silent": (["suite"], [])})}
check("a crash in a fault job does not count as a catch", rows["alarm-silent"]["verdict"] == "INCOMPLETE")
# CI 52820365667, shard 6: the emulator vanished, no test ran, and Gradle ended with BUILD SUCCESSFUL.
# This one entry was all there was. It is red here whatever Gradle says, and catches no fault.
vanished = [("android-test", "testRunFailed", "failed")]
for per_run in ([vanished], [vanished] * 3, [[A], vanished, [A]]):
    report = judge(per_run, statuses=[0] * len(per_run))
    check(f"an emulator that vanished is red ({len(per_run)} runs)", report["verdict"] == "red" and report["problems"])

# A planned class without a result in every run: no "missing in a run", all the same red.
def judge_planned(per_run, planned):
    with tempfile.TemporaryDirectory() as folder:
        runs(Path(folder), per_run)
        return verdict.judge_job(verdict.read_runs(Path(folder), len(per_run)), "versions@36", [], [], planned=planned)


check("a planned class that left no result in any run is red",
      any("1 of 2 planned test classes left no result: Gone" in p for p in judge_planned([[A], [A]], {"A", "Gone"})["problems"]))
check("all planned classes there is green", judge_planned([[A], [A]], {"A"})["verdict"] == "green")
prefix = f"-Pandroid.testInstrumentationRunnerArguments"
check("class= names the planned classes",
      verdict.planned_classes(f"{prefix}.class=io.x.A,io.x.B#one {prefix}.networkFaults=all") == {"A", "B"})
check("a job without a class argument plans none", verdict.planned_classes("-PappVersion=1") == set() == verdict.planned_classes(""))

# The report: the counter-proof table.
jobs = [
    {"meta": {"fault": "alarm-silent"}, "report": judge([[A, ("B", "b", "failed")]], fault="alarm-silent")},
    {"meta": {"fault": "no-reconnect"}, "report": judge([[A, B]], fault="no-reconnect")},
]
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*"]), "no-reconnect": (["suite"], ["A.a"]), "unused": (["suite"], [])})}
check("a fault that turns its expected test red is caught", rows["alarm-silent"]["verdict"] == "caught")
check("a fault that no test notices is NOT CAUGHT", rows["no-reconnect"]["verdict"] == "NOT CAUGHT")
check("a fault without jobs is left out", "unused" not in rows)
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*", "Z.notRun"])}, narrowed=True)}
check("in a narrowed run, an expected test that did not run is not missing", rows["alarm-silent"]["verdict"] == "caught")
# Review of #275, M2: without a result the expected test caught nothing.
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*", "Z.notRun"])})}
check("in a full run, an expected test without a result is not caught",
      rows["alarm-silent"]["verdict"] != "caught" and rows["alarm-silent"]["missing"] == ["Z.notRun (no result)"])
jobs.append({"meta": {"fault": ""}, "report": judge([[A, ("B", "b", "failed")]])})
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*"])})}
check("a test that is red without the fault too catches nothing",
      rows["alarm-silent"]["verdict"] == "NOT CAUGHT" and rows["alarm-silent"]["red_anyway"] == ["B.b"])

# Review of #275, M2: the shard that holds the expected test left no results, another shard of the
# same fault has a failing test. Before: "caught", the run green.
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    broken = {"meta": {"fault": "alarm-silent"}, "report": verdict.judge_job(verdict.read_runs(root / "none", 1), "counter-proof@36", [], [], "alarm-silent")}
other = {"meta": {"fault": "alarm-silent"}, "report": judge([[("C", "c", "failed")]], scope="counter-proof@36", fault="alarm-silent")}
rows = {row["fault"]: row for row in verdict.counter_proof([broken, other], {"alarm-silent": (["suite"], ["Outage.alarm"])})}
check("a fault job without results makes the fault INCOMPLETE, not caught", rows["alarm-silent"]["verdict"] == "INCOMPLETE")

# Review of #275, S1: the expected test failed, but for another reason than the fault.
def failing(message):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "rep-1" / "results"
        path.mkdir(parents=True)
        (path / "TEST-device.xml").write_text(
            f'<testsuite><testcase classname="io.example.Lifecycle" name="kill"><failure>{message}</failure></testcase></testsuite>',
            encoding="utf-8")
        (Path(folder) / "rep-1" / "status").write_text("1")
        return {"meta": {"fault": "not-sticky"}, "report": verdict.judge_job(verdict.read_runs(Path(folder), 1), "counter-proof@36", [], [], "not-sticky")}
expected = {"not-sticky": (["lifecycle"], ["Lifecycle.kill"], "did not start the service again")}
rows = {row["fault"]: row for row in verdict.counter_proof([failing("prepare: the camera did not come up")], expected)}
check("an expected test that failed with another text did not catch the fault", rows["not-sticky"]["verdict"] != "caught")
rows = {row["fault"]: row for row in verdict.counter_proof([failing("Android did not start the service again within 60 s")], expected)}
check("an expected test that failed with the expected text caught the fault", rows["not-sticky"]["verdict"] == "caught")

check("a catch with the expected text is not by name only", not rows["not-sticky"]["by_name"])
rows = {row["fault"]: row for row in verdict.counter_proof([failing("prepare: the camera did not come up")],
                                                          {"not-sticky": (["lifecycle"], ["Lifecycle.kill"], "")})}
check("without an expected text any failure catches, by test name only",
      rows["not-sticky"]["verdict"] == "caught" and rows["not-sticky"]["by_name"])

# Review of #275, round 2: the report says "caught by test name only" and marks a narrowed run.
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    (root / "v" / "f").mkdir(parents=True)
    job_entry = failing("prepare: the camera did not come up")
    job_entry["meta"].update({"name": "Counter-proof not-sticky, API 36", "scope": "counter-proof@36", "runs": 1, "url": ""})
    (root / "v" / "f" / "verdict.json").write_text(json.dumps(job_entry), encoding="utf-8")
    real_faults = verdict.read_faults
    verdict.read_faults = lambda: {"not-sticky": (["lifecycle"], ["Lifecycle.kill"], "")}
    import contextlib, io
    try:
        with contextlib.redirect_stdout(io.StringIO()):
            verdict.main(["report", str(root / "v"), "--out", str(root / "r.md")])
            plain = (root / "r.md").read_text(encoding="utf-8")
            verdict.main(["report", str(root / "v"), "--out", str(root / "r.md"), "--narrowed"])
            narrowed = (root / "r.md").read_text(encoding="utf-8")
    finally:
        verdict.read_faults = real_faults
    check("the report marks a catch without a text", "| not-sticky | caught by test name only |" in plain)
    check("a full run is not marked narrowed", "Narrowed run" not in plain)
    check("a narrowed run is marked in the report", "**Narrowed run**" in narrowed)

# Review of #275, M1: the scopes of allowed-skips.txt hold; the list of the pull requests does not
# allow its skips everywhere. Each of these was green before.
listed = verdict.allowed_skips()
report = judge([[A, ("SetupUiTest", "aRefusedLocalNetworkSaysSoAndCanBeSkipped", "skipped")]] * 3, scope="versions@37.2", allowed=listed)
check("the local network test skipped on API 37.2, where it must run, is red", report["verdict"] == "red")
report = judge([[A, ("ReleaseSmokeTest", "smoke", "skipped")]] * 3, scope="release@36", allowed=listed)
check("ReleaseSmokeTest skipped in block 8 is red", report["verdict"] == "red")
report = judge([[("AudibleSoundE2eTest", "tone", "skipped"), ("AudibleSoundE2eTest", "alarm", "skipped")]] * 3,
               scope="audible@37.2", allowed=listed)
check("block 7 with every test skipped is red", report["verdict"] == "red")
report = judge([[("StoreScreenshotsTest", "shots", "skipped")]] * 3, scope="versions@36", allowed=listed)
check("a job in which every test is an allowed skip is red", report["verdict"] == "red" and report["problems"])
report = judge([[A, ("StoreScreenshotsTest", "shots", "skipped")]] * 3, scope="versions@36", allowed=listed)
check("an allowed skip beside a test that ran is green", report["verdict"] == "green")

# Review of #275, S4: the red of audible-sound.yml counts in the report.
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    (root / "verdicts" / "audible").mkdir(parents=True)
    (root / "verdicts" / "audible" / "verdict.json").write_text(json.dumps(
        {"meta": {"name": "7 Audible sound, API 37.2", "scope": "audible@37.2", "fault": "", "runs": 3, "url": ""},
         "report": judge([[A]] * 3, scope="audible@37.2")}), encoding="utf-8")
    import contextlib, io
    with contextlib.redirect_stdout(io.StringIO()):
        green = verdict.main(["report", str(root / "verdicts"), "--out", str(root / "r.md"), "--audible-result", "success"])
        red = verdict.main(["report", str(root / "verdicts"), "--out", str(root / "r.md"), "--audible-result", "failure"])
        release_red = verdict.main(["report", str(root / "verdicts"), "--out", str(root / "r9.md"), "--audible-release-result", "failure"])
        release_green = verdict.main(["report", str(root / "verdicts"), "--out", str(root / "r9g.md"), "--audible-release-result", "success"])
    check("the audible sound on the release build counts", release_red == 1 and release_green == 0)
    check("block 7 green in both is green", green == 0)
    check("block 7 red in audible-sound.yml is red in the report", red == 1 and "audible-sound.yml" in (root / "r.md").read_text(encoding="utf-8"))

# An image limit hides a test only where another job runs it.
allowed = [{"scope": "versions@35", "test": "W.*", "reason": "image limit: no mobile data"}]
w35 = {"meta": {"scope": "versions@35", "fault": ""}, "report": judge([[A, ("W", "w", "skipped")]], scope="versions@35", allowed=allowed)}
w36 = {"meta": {"scope": "versions@36", "fault": ""}, "report": judge([[A, ("W", "w", "passed")]], scope="versions@36", allowed=allowed)}
out = []
check("an image limit with a pass elsewhere is fine", not verdict.image_limits([w35, w36], allowed, out) and not out)
check("an image limit that passed nowhere is red", verdict.image_limits([w35], allowed, out) and "W.w" in out[0])

# The lists of the repository parse, and the faults have their switches in both Faults.kt.
verdict.known_failures()
verdict.allowed_skips()
faults = verdict.read_faults()
root = HERE.parent.parent
debug = (root / "app/src/debug/kotlin/io/github/sanieldous/napreceiver/Faults.kt").read_text(encoding="utf-8")
release = (root / "app/src/release/kotlin/io/github/sanieldous/napreceiver/Faults.kt").read_text(encoding="utf-8")
for fault in faults:
    if faults[fault][0][0] in plan.RULES:
        check(f"the rules for R8 of {fault} exist", (HERE / "shipped-faults" / f"{fault}.pro").is_file())
    else:
        check(f"the debug Faults.kt knows {fault}", f'"counterproof:{fault}"' in debug)
for line in debug.splitlines():
    if line.strip().startswith("val ") and "counterproof:" in line:
        name = line.split()[1].rstrip(":")
        check(f"the release Faults.kt has {name} as false", f"const val {name}: Boolean = false" in release)
check("faults.txt and plan.py agree", set(plan.faults(root)) == set(faults))
with tempfile.TemporaryDirectory() as folder:
    path = Path(folder) / "faults.txt"
    path.write_text("# x\nnot-sticky  lifecycle  Lifecycle.kill | did not start the service again\nalarm-silent suite A.a B.b\n", encoding="utf-8")
    parsed = verdict.read_faults(path)
    check("faults.txt: an expected text after |", parsed["not-sticky"] == (["lifecycle"], ["Lifecycle.kill"], "did not start the service again"))
    check("faults.txt: no text", parsed["alarm-silent"] == (["suite"], ["A.a", "B.b"], ""))
with tempfile.TemporaryDirectory() as folder:
    (Path(folder) / "e2e/big-run").mkdir(parents=True)
    (Path(folder) / "e2e/big-run/faults.txt").write_text(
        "# x\nnot-sticky  lifecycle  Lifecycle.kill | did not start the service again\n", encoding="utf-8")
    switches = Path(folder) / "app/src/debug/kotlin/io/github/sanieldous/napreceiver/Faults.kt"
    switches.parent.mkdir(parents=True)
    switches.write_text('fault == "counterproof:not-sticky"', encoding="utf-8")
    check("plan.py reads no words of the expected text as tests",
          plan.faults(Path(folder)) == {"not-sticky": (["lifecycle"], ["Lifecycle.kill"])})
    for bad, why in (("media3-off", "only small letters"), ("no-such-switch", "no switch in Faults.kt")):
        (Path(folder) / "e2e/big-run/faults.txt").write_text(f"{bad} suite A.a\n", encoding="utf-8")
        try:
            plan.faults(Path(folder))
            refused = ""
        except SystemExit as stop:
            refused = str(stop)
        check(f"plan.py refuses the fault {bad}", why in refused)
check("the release Faults.kt names no fault", "counterproof:" not in release)

# The plan: every block plans, a block is found by number, and the shard of "all others" leaves the
# big run's own classes out.
class Arguments:
    blocks = "all"
    repeats = 3
    apis = ""
    shards = ""
    faults = ""
    soak_minutes = 120


chosen, jobs = plan.plan(Arguments())
check("all blocks are planned", set(chosen) == {block.name for block in plan.BLOCKS} | {"counter-proof"})
check("every job has a scope and a timeout", all(job["scope"] and job["test_timeout"] > 0 for job in jobs))
check("job names are unique", len({job["name"] for job in jobs}) == len(jobs))
own = plan.test_classes(root / "app/src/androidTestBigRun")
for job in jobs:
    if job["block"] == "versions" and ".notClass=" in job["arguments"]:
        check("the shard of all others leaves out the big run's classes", all(f".{name}" in job["arguments"] for name in own))
        others = set(plan.shard_classes(int(job["shard"]), root))
        check(f"plan.py and verdict.py expect the same classes there: {sorted(others ^ verdict.planned_classes(job['arguments']))}",
              others == verdict.planned_classes(job["arguments"]))
ear_jobs = [job for job in jobs if job["ear"]]
check("the ear's probe runs in shard 1 of each Android version",
      sorted((job["block"], job["shard"], job["api"]) for job in ear_jobs) == [("versions", "1", api) for api in plan.APIS])
for job in ear_jobs:
    listed = job["arguments"].split(".class=", 1)[1].split()[0].split(",")
    check("the ear's probe comes first and last", [listed[0], listed[-1]] == [f"{plan.PACKAGE}.{name}" for name in plan.EAR_CLASSES])
check("the ear's probe is one of the big run's own classes", set(plan.EAR_CLASSES) <= set(own))
runnable, left_out = plan.release_classes(root)
check("a class with a switch for tests that carries a unit stays out of the release build",
      {"OutageE2eTest", "IdlePhoneE2eTest"} <= set(left_out) and "ReleaseSmokeTest" in runnable)
switch = re.compile(r"\b\w+ForTests\w*\b")
check("no class run against the release build names a switch for tests",
      [name for name in runnable if switch.search(plan.code_of(plan.test_classes(root / "app/src/androidTest")[name]))] == [])
Arguments.blocks = "8"
_, jobs = plan.plan(Arguments())
check("block 8 also updates a release without R8 to the build as it ships, in one job (issue #417)",
      [(job["kind"], job["build"], job["api"]) for job in jobs if job["cases"] == "update-to-minified"] == [("lifecycle", "release", "36")]
      and all(job["kind"] == "suite" for job in jobs if not job["cases"]))
Arguments.blocks = "9"
_, jobs = plan.plan(Arguments())
script = (HERE / "lifecycle.sh").read_text(encoding="utf-8") + (HERE / "shipped.sh").read_text(encoding="utf-8")
check("block 9 runs the shipped APK, the deaths under an alarm also on 33 and 35 (issue #417)",
      {job["api"] for job in jobs if "give-up-under-alarm" in job["cases"].split()} == {"33", "35", "36"}
      and all(job["build"] == "release" and job["kind"] == "lifecycle" for job in jobs))
check("every case of block 9 exists", [case for job in jobs for case in job["cases"].split() if f"case_{case}() {{" not in script] == [])
check("no case that needs a switch for tests runs on the shipped APK",
      not any(case.startswith("wedge") or case.endswith("-tests") for job in jobs if job["lifecycle_build"] == "shipped" for case in job["cases"].split()))
# Issue #413: adb loses the emulator now and then. A look of shipped.sh is taken again then, and only then:
# a process that is gone while adb answers stays gone.
FAKE_ADB = """#!/usr/bin/env bash
[[ $1 == wait-for-device ]] && exit 0
shift
n=$(cat calls 2> /dev/null || echo 0)
echo $((n + 1)) > calls
if ((n < LOST)); then printf '%s' "$HALF"; echo "adb: device offline" >&2; exit "$CODE"; fi
pidof() { [[ $PIDS == none ]] && return 1; echo "$PIDS"; }
dumpsys() { [[ $1 == nothing ]] && { echo "Can't find service: nothing"; return 0; }; [[ $1 == slow ]] && { echo half; echo "*** SERVICE 'slow' DUMP TIMEOUT (10000ms) EXPIRED ***"; return 0; }; [[ $1 == empty ]] && return 0; [[ $1 == long ]] && { yes 'uid=10216 userId=0 pkg=some.thing key=0 tag=null' | head -n 9000; return 0; }; [[ $1 == broken ]] && { echo some; return 1; }; printf 'one\\r\\ntwo\\r\\n'; }
input() { echo tapped; }
date() { echo "$CLOCK"; }
su() { printf 'ExoPlayer:Playb'; }
eval "$*"
"""


def look(command, lost=0, pids="4738", half="", folder_of="dir", code=1, call="sh", clock="0"):
    """What `sh <command>` of shipped.sh answers: the answer, the exit code, the calls of adb, the failure."""
    with tempfile.TemporaryDirectory() as folder:
        Path(folder, "adb").write_text(FAKE_ADB, encoding="utf-8", newline="\n")
        Path(folder, "adb").chmod(0o755)
        guard = "".join(re.search(rf"^{name}\(\) \{{\n.*?^\}}\n", (HERE / "shipped.sh").read_text(encoding="utf-8"), re.M | re.S).group(0) for name in ("sh", "since_phone"))
        Path(folder, "look.sh").write_text(f"set -uo pipefail\nPATH=$PWD:$PATH\n{folder_of}=.\n{guard}{call} {command}\n", encoding="utf-8", newline="\n")
        done = subprocess.run(["bash", "look.sh"], cwd=folder, capture_output=True, text=True,
                              env={**os.environ, "LOST": str(lost), "PIDS": pids, "HALF": half, "CODE": str(code), "CLOCK": clock})
        failure = Path(folder, "failure.txt")
        return (done.stdout.strip(), done.returncode, int(Path(folder, "calls").read_text()),
                failure.read_text(encoding="utf-8").strip() if failure.is_file() else "")


check("a look of shipped.sh gives the answer and the exit code", look("pidof app") == ("4738", 0, 1, "") and look("dumpsys audio") == ("one\ntwo", 0, 1, ""))
check("what the root shell reads in /proc is a look too (players, threads, files of the soak)",
      look("\"su 0 sh -c 'cat /proc/1/task/*/comm'\"", lost=1) == ("ExoPlayer:Playb", 0, 2, "")
      and "no whole answer" in look("\"su 0 ls /proc/1/task\"", lost=9)[3])
check("a process that is gone while adb answers is gone at the first look", look("pidof app", pids="none") == ("", 1, 1, ""))
check("a look is taken again when adb lost the emulator, also in the middle of the answer",
      look("pidof app", lost=1) == ("4738", 0, 2, "") and look("dumpsys audio", lost=1, half="on") == ("one\ntwo", 0, 2, ""))
check("a process that died or was replaced during the loss is seen",
      look("pidof app", lost=1, pids="none") == ("", 1, 2, "") and look("pidof app", lost=1, pids="9999") == ("9999", 0, 2, ""))
check("an answer that is cut off is none, whatever adb says of it, also inside the mark of its end",
      all(look("pidof app", lost=1, half=half, code=code) == ("4738", 0, 2, "") for code in (0, 1) for half in ("47", "4738\n", "4738\n\nend-of-lo", "4738\n\nend-of-look ")))
check("a look that ran into its time limit is not taken again", (lambda a: a[:3] == ("", 1, 1) and "exit 124" in a[3])(look("dumpsys audio", lost=1, code=124)))
check("the time since a death is the phone's, also when adb lost the emulator once", look("1000", lost=1, call="since_phone", clock="5000")[:3] == ("4000", 0, 2))
check("without the phone's clock, or without the time of the death, a limit is over and not endless",
      look("1000", lost=9, call="since_phone")[0] == look("''", call="since_phone", clock="5000")[0] == "3600000"
      and "no whole answer" in look("1000", lost=9, call="since_phone")[3])
check("no answer at all is a failure, not \"none\"", (lambda a: a[:3] == ("", 1, 3) and "no whole answer" in a[3])(look("dumpsys notification", lost=9)))
check("a dumpsys without its service, without an answer in time or without any text is a failure, though it ends with 0, and is not repeated",
      all(a[:3] == ("", 1, 1) and "no whole answer" in a[3] for a in (look(f"dumpsys {what}") for what in ("nothing", "slow", "empty", "broken"))))
began = time.monotonic()
check("a long dump is read at once, as a case has only seconds for it (run 53090480184)",
      look("dumpsys long")[1:] == (0, 1, "") and time.monotonic() - began < 8)
check("what is no look is never repeated", all(look(command, lost=1) == ("", 1, 1, "") for command in ("input tap 1 1", "dumpsys battery reset")))
check("the clean-up after the last case looks too, outside any case", look("dumpsys power", lost=1, folder_of="out") == ("one\ntwo", 0, 2, ""))
bounds_spec = importlib.util.spec_from_file_location("soak_bounds", HERE / "soak_bounds.py")
soak_bounds = importlib.util.module_from_spec(bounds_spec)
bounds_spec.loader.exec_module(soak_bounds)


def soak_rows(minutes=61, leak=0, **after):
    """Samples of a soak near those of run 53058147870, with PSS growing by `leak` kB a minute."""
    names = ("label", "minute", "pss_kb", "heap_kb", "threads", "fds", "fds_without_graphics")
    rows = [("before", 1, 36678, 4266, 37, 130, 105)]
    rows += [("monitoring", minute, 45255 + leak * minute, 5108, 45, 153, 110) for minute in range(2, minutes + 1)]
    rows = [dict(zip(names, map(str, row))) for row in rows + [("after", minutes + 1, 45680, 4450, 38, 128, 105)]]
    rows[-1].update(after)
    return rows


check("the soak of the shipped APK is bounded, and what was measured is within",
      soak_bounds.judge(soak_rows())[0] and soak_bounds.judge(soak_rows(minutes=16))[0])
check("a leak during the hour is found", soak_bounds.judge(soak_rows(leak=150))[1].startswith("the app grew too much, pss_kb while monitoring:"))
check("what stays after the stop is bounded", all(not soak_bounds.judge(soak_rows(**{name: value}))[0] for name, value in
                                                  {"pss_kb": "52000", "heap_kb": "5300", "threads": "43", "fds": "136"}.items()))
check("a value that was not measured is no pass",
      not soak_bounds.judge(soak_rows(heap_kb="not measured"))[0] and not soak_bounds.judge(soak_rows()[:-1])[0])
check("the counter-proof of the shipped APK is a job on it",
      [(job["build"], job["lifecycle_build"], job["cases"]) for job in plan.plan(type("A", (Arguments,), {"blocks": "counter-proof", "faults": "shipped-alarm-stripped"})())[1]]
      == [("release", "shipped", "kill-under-alarm")])
Arguments.blocks = "10"
_, jobs = plan.plan(Arguments())
of_block = {api: [name for job in jobs if job["api"] == api for name in verdict.planned_classes(job["arguments"])] for api in ("33", "36", "37.2")}
check("block 10 runs each class that block 8 leaves out, once, on a build that is debuggable by its manifest (issue #423)",
      all(sorted(names) == sorted(set(left_out) - {"StoreScreenshotsTest"}) for names in of_block.values())
      and all((job["kind"], job["build"], job["lifecycle_build"], job["runs"]) == ("suite", "release", "r8-tests", 1) for job in jobs))
check("the counter-proof of block 10 is a job on its build",
      [(job["build"], job["lifecycle_build"], verdict.planned_classes(job["arguments"])) for job in
       plan.plan(type("A", (Arguments,), {"blocks": "counter-proof", "faults": "tone-check-blind"})())[1]]
      == [("release", "r8-tests", {"AlarmPlayerTest"})])
Arguments.blocks = "2"
chosen, jobs = plan.plan(Arguments())
check("a block by number", chosen == ["soak"] and len(jobs) == 2 and "soakMinutes=120" in jobs[0]["arguments"])
check("the soak in the small window is a job of its own, an hour long",
      "SmallWindow" in jobs[1]["arguments"] and "soakMinutes=60" in jobs[1]["arguments"] and "120" not in jobs[1]["arguments"])
json.dumps(jobs)

# Review of #275, round 4, S4: what only the run report and the job's exit code decide. A helper
# writes verdicts, runs the report with the lists given, and returns its exit code and text.
def run_report(entries, expected_jobs=None, allowed=(), known=(), fault_list=None, today="2026-12-25"):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        for n, entry in enumerate(entries):
            (root / "v" / str(n)).mkdir(parents=True)
            (root / "v" / str(n) / "verdict.json").write_text(json.dumps(entry), encoding="utf-8")
        saved = verdict.allowed_skips, verdict.known_failures, verdict.read_faults
        verdict.allowed_skips = lambda: list(allowed)
        verdict.known_failures = lambda: list(known)
        verdict.read_faults = lambda: dict(fault_list or {})
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                code = verdict.command_report(type("R", (), {"directory": root / "v", "out": str(root / "r.md"), "run_url": "",
                                                             "today": today, "narrowed": False, "expected_jobs": expected_jobs,
                                                             "audible_result": ""})())
        finally:
            verdict.allowed_skips, verdict.known_failures, verdict.read_faults = saved
        return code, (root / "r.md").read_text(encoding="utf-8")


def entry(report, scope="versions@36", fault="", name=None):
    return {"meta": {"name": name or f"job {scope} {fault}", "scope": scope, "fault": fault, "runs": 1, "url": ""}, "report": report}


green_job = entry(judge([[A, B]]))
code, text = run_report([green_job])
check("a report of green jobs is green", code == 0 and "## Big run: green" in text)

code, text = run_report([green_job], expected_jobs=2)
check("fewer verdicts than --expected-jobs turn the report red", code == 1 and "1 of 2 jobs left no verdict" in text)

code, text = run_report([entry(w35["report"], "versions@35")], allowed=allowed)
check("an image limit skipped everywhere turns the report red", code == 1 and "Skipped everywhere" in text)
code, text = run_report([entry(w35["report"], "versions@35"), entry(w36["report"])], allowed=allowed)
check("an image limit that passed elsewhere leaves the report green", code == 0)

past = [{"scope": "versions@36", "test": "B.*", "expires": datetime.date(2026, 12, 1), "reason": "x"}]
code, text = run_report([green_job], known=past)
check("a known failure past its date turns the report red", code == 1 and "past its date" in text)
code, text = run_report([green_job], known=past, today="2026-11-30")
check("a known failure before its date leaves the report green", code == 0)

caught_job = entry(judge([[("A", "a", "failed")]], scope="counter-proof@36", fault="no-reconnect"), "counter-proof@36", "no-reconnect")
code, text = run_report([green_job, caught_job], fault_list={"no-reconnect": (["suite"], ["A.a"], "boom")})
check("a caught counter-proof row leaves the report green", code == 0 and "| no-reconnect | caught |" in text)
code, text = run_report([green_job, caught_job], fault_list={"no-reconnect": (["suite"], ["A.a", "Z.z"], "boom")})
check("a counter-proof row caught, but not as expected, turns the report red", code == 1 and "caught, but not as expected" in text)
missed = entry(judge([[A]], scope="counter-proof@36", fault="no-reconnect"), "counter-proof@36", "no-reconnect")
code, text = run_report([green_job, missed], fault_list={"no-reconnect": (["suite"], ["A.a"], "")})
check("a counter-proof row NOT CAUGHT turns the report red", code == 1 and "**NOT CAUGHT**" in text)

# The job's exit code: an environment failure is not green and fails the job.
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    (root / "boots.txt").write_text("".join(f"boot {n}: Wi-Fi path to the host: {NO_PATH_LINE}" for n in (1, 2, 3)), encoding="utf-8")
    (root / "environment-failure").write_text("environment failure\n", encoding="utf-8")
    with contextlib.redirect_stdout(io.StringIO()):
        code = verdict.main(["job", str(root), "--name", "1 Android versions, API 36, shard 1", "--scope", "versions@36",
                             "--runs", "1", "--out", str(root / "out")])
    check("a job that ends as an environment failure exits 1", code == 1)
    with contextlib.redirect_stdout(io.StringIO()):
        code = verdict.main(["job", str(root), "--name", "Counter-proof x", "--scope", "counter-proof@36", "--fault", "x",
                             "--runs", "1", "--out", str(root / "out")])
    check("a fault job that ends as an environment failure exits 1", code == 1)

# Full run 52875686195, no-held-sound, shard 6: the adb connection dropped and the test run broke off
# after 10 of 228 tests. The job was green and only the report said INCOMPLETE.
def fault_job(cases):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [cases])
        out = io.StringIO()
        with mock.patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), contextlib.redirect_stdout(out):
            os.environ.pop("GITHUB_STEP_SUMMARY", None)
            code = verdict.main(["job", str(root), "--name", "Counter-proof x", "--scope", "counter-proof@36", "--fault", "x",
                                 "--runs", "1", "--out", str(root / "out")])
        return code, out.getvalue(), json.loads((root / "out" / "verdict.json").read_text(encoding="utf-8"))


code, text, broke_off = fault_job([A, ("B", "b", "failed"), ("android-test", "testRunFailed", "failed")])
check("a fault job whose test run broke off exits 1 and says why", code == 1 and "::error title=Counter-proof x::run 1: the test process crashed" in text)
code, text, whole = fault_job([A, ("B", "b", "failed")])
check("a fault job with failed tests and no problem exits 0 (the report judges it)", code == 0 and "::error" not in text)
code, text, _ = fault_job([A])
check("a fault job where nothing failed exits 0 (another job of the fault may catch it)", code == 0)
caught_elsewhere = {"no-held-sound": (["suite"], ["B.b"], "")}
code, text = run_report([green_job, entry(whole["report"], "counter-proof@36", "no-held-sound", "one"),
                         entry(broke_off["report"], "counter-proof@36", "no-held-sound", "two")], fault_list=caught_elsewhere)
check("a fault caught in one job and broken off in another turns the report red", code == 1 and "| no-held-sound | **INCOMPLETE** |" in text)

# S1: the ear probe. A job says how many probes measured; each Android version that ran the probe
# needs a measured early and a measured late probe over the run.
EARLY, LATE = "EarDelayProbeTest", "EarDelayProbeLastTest"
probe = "theCamerasSoundReachesTheSpeakerInTime"
ear_allowed = [{"scope": "versions@35", "test": f"{EARLY}.*", "reason": "at times: driver"},
               {"scope": "versions@35", "test": f"{LATE}.*", "reason": "at times: driver"}]
measured = judge([[(EARLY, probe, "passed"), A, (LATE, probe, "skipped")], [(EARLY, probe, "skipped"), A, (LATE, probe, "passed")]],
                 scope="versions@35", allowed=ear_allowed)
check("the job counts the measured probes", measured["ear"] == {"early": [1, 2], "late": [1, 2]} and measured["verdict"] == "green")
check("the job's summary says how many probes measured",
      "ear probe measured in 2 of 4 probes (early 1 of 2, late 1 of 2)" in "\n".join(verdict.job_markdown(
          {"name": "x", "runs": 2}, measured)))
nothing = judge([[(EARLY, probe, "skipped"), A, (LATE, probe, "skipped")]] * 3, scope="versions@35", allowed=ear_allowed)
check("a job whose probes all skipped stays green, its line in bold",
      nothing["verdict"] == "green" and "**The ear probe measured in 0 of 6 probes" in "\n".join(verdict.job_markdown(
          {"name": "x", "runs": 3}, nothing)))
code, text = run_report([entry(nothing, "versions@35")], allowed=ear_allowed)
check("an Android version without a measured probe turns the report red",
      code == 1 and "Nothing measured on API 35" in text and "no early and no late" in text)
code, text = run_report([entry(measured, "versions@35")], allowed=ear_allowed)
check("one measured early and one measured late probe are enough", code == 0 and "| ear probe measured in 2 of 4" in text)
only_early = judge([[(EARLY, probe, "passed"), A, (LATE, probe, "skipped")]] * 3, scope="versions@35", allowed=ear_allowed)
code, text = run_report([entry(only_early, "versions@35")], allowed=ear_allowed)
check("no measured late probe is red", code == 1 and "no late ear probe" in text)
code, text = run_report([green_job])
check("a run without the probe has no ear section", code == 0 and "### Ear probe" not in text)

# S6: one text per expected test, as a regular expression.
with tempfile.TemporaryDirectory() as folder:
    path = Path(folder) / "faults.txt"
    path.write_text("no-reconnect suite,soak O.back S.soak | back without a tap\\. State ALARM | back to connected after .*\\. State ALARM\n",
                    encoding="utf-8")
    parsed = verdict.read_faults(path)
    check("faults.txt: one text per test", parsed["no-reconnect"][2] == ["back without a tap\\. State ALARM",
                                                                      "back to connected after .*\\. State ALARM"])
    path.write_text("x suite O.a O.b O.c | one | two\n", encoding="utf-8")
    try:
        verdict.read_faults(path)
        check("faults.txt: two texts for three tests are refused", False)
    except ValueError:
        pass


def failed_with(fault, name, message):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "rep-1" / "results"
        path.mkdir(parents=True)
        classname, method = name.split(".")
        (path / "TEST-device.xml").write_text(f'<testsuite><testcase classname="io.example.{classname}" name="{method}">'
                                              f'<failure>{message}</failure></testcase></testsuite>', encoding="utf-8")
        (Path(folder) / "rep-1" / "status").write_text("1")
        return {"meta": {"fault": fault}, "report": verdict.judge_job(verdict.read_runs(Path(folder), 1), "counter-proof@36", [], [], fault)}


texts = {"no-reconnect": (["suite", "soak"], ["O.back", "S.soak"],
                          ["waiting until the camera is back without a tap\\. State ALARM", "waiting until back to connected after .*\\. State ALARM"])}
jobs = [failed_with("no-reconnect", "O.back", "Timed out after 60000 ms waiting until the camera is back without a tap. State ALARM, x"),
        failed_with("no-reconnect", "S.soak", "Timed out after 60000 ms waiting until back to connected after the camera away for 50 s. State ALARM")]
check("each expected test caught with its own text", verdict.counter_proof(jobs, texts)[0]["verdict"] == "caught")
jobs[0] = failed_with("no-reconnect", "O.back", "Timed out after 5000 ms waiting until the alarm sound plays. State ALARM, x")
row = verdict.counter_proof(jobs, texts)[0]
check("State ALARM in another wait does not catch the fault", row["verdict"] != "caught" and "O.back" in row["missing"][0])

# A connection lost inside the emulator: named only when the camera saw a silent connection and the
# failing test's own connect in that second timed out (the owner's decision in issue #361).
CAMERA_SILENT = ("2026/12/25 12:33:09 INF [RTSP] [conn 127.0.0.1:43364] opened\n"
                 "2026/12/25 12:33:15 INF [RTSP] [conn 127.0.0.1:55088] opened\n"
                 "2026/12/25 12:33:16 INF [RTSP] [conn 127.0.0.1:43364] closed: EOF\n"
                 "2026/12/25 12:33:16 INF [RTSP] [session a516952e] created by 127.0.0.1:55088\n")
OWN_LOG = ("12:33:09.705 Monitor: connecting to main stream\n12:33:09.716 RtspClient: OPTIONS rtsp://127.0.0.1:43097/cam RTSP/1.0\n"
           "12:33:12.723 Watchdog: CONNECTING -> INTERRUPTED, cause CONNECT_TIMEOUT\n")


def lost_job(camera, own, outcome="failed"):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [[A, ("S", "s", outcome)]])
        (root / "camera.log").write_text(camera, encoding="utf-8")
        (root / "rep-1" / "evidence").mkdir()
        (root / "rep-1" / "evidence" / "S.s.diagnostic.txt").write_text(own, encoding="utf-8")
        return verdict.judge_job(verdict.read_runs(root, 1), "versions@33", [], [], "", (), False,
                                 verdict.silent_connections(root))


report = lost_job(CAMERA_SILENT, OWN_LOG)
check("a failure whose own connect timed out in the second of a silent connection is named after it and stays red",
      report["lost_connection_failures"] == ["S.s"] and report["verdict"] == "red")
check("the job's summary names the lost connection and the restart rule",
      verdict.LOST_CONNECTION in "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, report)))
check("a connection with a session is not silent",
      lost_job(CAMERA_SILENT.replace("created by 127.0.0.1:55088", "created by 127.0.0.1:43364"), OWN_LOG)["lost_connection_failures"] == [])
check("a connection open less than 5 s is not silent",
      lost_job(CAMERA_SILENT.replace("12:33:16 INF [RTSP] [conn 127.0.0.1:43364]", "12:33:11 INF [RTSP] [conn 127.0.0.1:43364]"),
               OWN_LOG)["lost_connection_failures"] == [])
check("a connection whose request the camera logged is not silent",
      lost_job(CAMERA_SILENT + "2026/12/25 12:33:10 DEB [RTSP] [conn 127.0.0.1:43364] [c->s] OPTIONS rtsp://x RTSP/1.0\n",
               OWN_LOG)["lost_connection_failures"] == [])
check("a connect ten seconds away from the silent connection names nothing",
      lost_job(CAMERA_SILENT, OWN_LOG.replace("12:33:09.", "12:33:19.").replace("12:33:12.", "12:33:22."))["lost_connection_failures"] == [])
check("without a timeout nothing is named",
      lost_job(CAMERA_SILENT, OWN_LOG.replace("cause CONNECT_TIMEOUT", "cause SOUND_MISSING"))["lost_connection_failures"] == [])
check("a timeout long after the connect names nothing",
      lost_job(CAMERA_SILENT, OWN_LOG.replace("12:33:12.723", "12:34:30.723"))["lost_connection_failures"] == [])
check("a line in that second that is no connect names nothing",
      lost_job(CAMERA_SILENT, "12:33:09.700 Monitor: playback state 2\n12:33:12.723 Watchdog: cause CONNECT_TIMEOUT\n")
      ["lost_connection_failures"] == [])


def lost_with_scan(clock):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [[A, ("S", "s", "failed")]])
        (root / "camera.log").write_text(CAMERA_SILENT, encoding="utf-8")
        (root / "rep-1" / "evidence").mkdir()
        (root / "rep-1" / "evidence" / "S.s.diagnostic.txt").write_text(OWN_LOG, encoding="utf-8")
        (root / "rep-1" / "logcat.txt").write_text(
            f"12-25 {clock}   483   501 D WifiNl80211Manager: Scan result ready event\n"
            f"12-25 {clock}   483   501 D WifiNative: Scan result ready event\n", encoding="utf-8")
        return verdict.judge_job(verdict.read_runs(root, 1), "versions@33", [], [], "", (), False, verdict.silent_connections(root))


beside, apart = lost_with_scan("12:33:09.974"), lost_with_scan("12:33:14.000")
check("a connection lost beside a completed Wi-Fi scan says so, one apart from it does not",
      beside["lost_at_scan"] == ["S.s"] and apart["lost_at_scan"] == [] and apart["lost_connection_failures"] == ["S.s"]
      and "around a Wi-Fi scan in the guest" in "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, beside))
      and "around a Wi-Fi scan in the guest" not in "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, apart)))
check("the scans of a run are counted once each and reported only",
      beside["wifi_scans"] == [1] and "per run: 1 (reported only)" in "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, beside)))

gap = verdict.judge_job({1: {"status": 1, "present": True, "unreadable": [], "cases": {"S.s": ("failed", [f"no sound for 1020 ms; Wi-Fi scans completed 1: {verdict.GAP_AROUND_SCAN}"]),
                                                                    "S.t": ("failed", ["no sound for 1020 ms; Wi-Fi scans completed 0: a finding"])}}},
                        "versions@35", [], [])
text = "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, gap))
check("a gap the test itself proved to come from a scan is named so and stays red, another gap is not named",
      gap["verdict"] == "red" and f"`S.s` (failed), {verdict.GAP_AROUND_SCAN}" in text and "`S.t` (failed)\n" in text)
kotlin = (HERE.parent.parent / "app/src/androidTest/kotlin/io/github/sanieldous/napreceiver/NetworkSpan.kt")
check("the words are those of NetworkSpan.kt", f'"{verdict.GAP_AROUND_SCAN}"' in kotlin.read_text(encoding="utf-8"))


def log_report(lines):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [[A]])
        (root / "rep-1" / "logcat.txt").write_text("".join(f"12-25 12:00:00.000  1  2 I {line}\n" for line in lines), encoding="utf-8")
        return verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [])


late = log_report(["TestRunner: finished: b(io.example.B)", "TestRunner: run started: 3 tests"])
whole = log_report(["TestRunner: run started: 3 tests", "TestRunner: started: b(io.example.B)"])
check("a log that lost the start of its run is red, a whole one and one that names no test are not",
      late["verdict"] == "red" and any("lost its start" in p for p in late["problems"])
      and whole["verdict"] == "green" and log_report(["Other: line"])["verdict"] == "green")
check("a passing test is never named", lost_job(CAMERA_SILENT, OWN_LOG, "passed")["lost_connection_failures"] == [])
check("without camera.log nothing is named", lost_job("", OWN_LOG)["lost_connection_failures"] == [])
named = entry(lost_job(CAMERA_SILENT, OWN_LOG), "versions@33", name="1 Android versions, API 33, shard 1")
code, text = run_report([named])
check("the report lists the job as one that may be restarted once by hand, and stays red",
      code == 1 and "May be restarted once by hand (decided in issue #361)" in text and "| 1 Android versions, API 33, shard 1 | `S.s` | none |" in text)
crashed_too = lost_job(CAMERA_SILENT, OWN_LOG)
crashed_too["problems"].append("run 1: SystemUI crashed")
code, text = run_report([entry(crashed_too, "versions@33", name="1 Android versions, API 33, shard 1")])
check("a problem beside it stands under other failures, so the job is not restarted unseen",
      "| 1 Android versions, API 33, shard 1 | `S.s` | 1 problem(s) |" in text)
code, text = run_report([green_job])
check("a run without such a failure has no restart section", "May be restarted" not in text)

# The measurement of janky animations: SystemUI's lines count, those of the app and the launcher do not.
def jank_report(states, lines, steps=""):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [[A]])
        (root / "rep-1" / "jank.txt").write_text(states, encoding="utf-8")
        if steps:
            (root / "rep-1" / "restarted-steps.txt").write_text(steps, encoding="utf-8")
        (root / "rep-1" / "logcat.txt").write_text(
            "".join(f"12-31 06:52:02.199  {pid}  1153 E FrameTracker: force finish cuj\n" for pid in lines), encoding="utf-8")
        return verdict.judge_job(verdict.read_runs(root, 1), "versions@36", [], [])


OFF = "systemui=1017 enabled=false\n"
quiet = jank_report(OFF + OFF, [4572, 1265])
text = "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, quiet))
check("lines of other processes are no measurement of SystemUI", quiet["jank_measured"] == [[1, 0, "false"]] and "stayed off in SystemUI" in text)
ran = jank_report(OFF + "systemui=2044 enabled=false\n", [1017, 2044, 4572])
check("lines of SystemUI count, also of one that was started anew", ran["jank_measured"] == [[1, 2, "false"]] and ran["verdict"] == "green")
turned = jank_report(OFF + "systemui=1017 enabled=true\n", [])
code, text = run_report([entry(quiet, name="held"), entry(ran, name="ran"), entry(turned, name="turned")])
check("the report names the jobs where it did not stay off, and stays green",
      code == 0 and "stayed off in 1 of 3 jobs" in text and "- ran: **" in text and "- turned: **" in text and "- held:" not in text)
check("without jank.txt nothing is said", log_report([])["jank_measured"] == [])

# Issue 413: adb lost the emulator. Counted from the log of a run and from those of the lifecycle cases.
def drop_report(whole, case):
    line = "12-31 06:51:55.376   537   565 I adbd    : host-17: connection terminated: write failed\n"
    other = "12-31 06:51:55.904   537   537 I adbd    : authentication not required\n12-31 06:51:56.000  1  1 E libprocessgroup: set_timerslack_ns write failed\n"
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        runs(root, [[A]])
        (root / "rep-1" / "evidence" / "wedge-open").mkdir(parents=True)
        (root / "rep-1" / "logcat.txt").write_text(other + line * whole, encoding="utf-8")
        (root / "rep-1" / "evidence" / "wedge-open" / "logcat.txt").write_text(other + line * case, encoding="utf-8")
        return verdict.judge_job(verdict.read_runs(root, 1), "lifecycle@36", [], [])


code, text = run_report([entry(drop_report(1, 0), name="suite"), entry(drop_report(0, 2), name="cases"), entry(drop_report(0, 0), name="none")])
check("the report counts how often adb lost the emulator, and stays green",
      code == 0 and "3 time(s) in 2 of 3 jobs" in text
      and "- suite (green): run 1, 06:51:55.376 host-17: connection terminated: write failed" in text and "- none" not in text)
check("a report without such a drop says nothing of it", "adb lost" not in run_report([entry(drop_report(0, 0))])[1])

# The same for a Gradle run that e2e/run-shard.sh repeated, or did not.
with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    runs(root, [[A]])
    for n, repeated in ((1, True), (2, False)):
        (root / "adb-drops" / str(n)).mkdir(parents=True)
        (root / "adb-drops" / str(n) / "drop.json").write_text(json.dumps(
            {"label": f"run {n}", "repeat": repeated, "repeat_code": 0, "checks": [["the same boot", repeated, "adbd 536"]]}), encoding="utf-8")
    with contextlib.redirect_stdout(io.StringIO()):
        verdict.main(["job", str(root), "--name", "s", "--scope", "versions@36", "--runs", "1", "--out", str(root / "verdict")])
    kept = json.loads((root / "verdict" / "verdict.json").read_text(encoding="utf-8"))["report"]
code, text = run_report([entry(kept, name="suite")])
check("the report names a run that lost adb, with its evidence and how the repeat ended",
      "run 1: repeated once, the repeat passed (issue 413). shown: the same boot (adbd 536)" in text
      and "run 2: not repeated, stays red (issue 413). NOT shown: the same boot" in text)

# One repeat is set-up noise, many are a finding (review of #439): more than two jobs make the run red.
check("the verdict of a job says that it repeated a run", kept.get("adb_repeated") is True)
code, text = run_report([entry(kept, name=f"suite {n}") for n in range(2)])
check("two jobs that repeated a run are counted and named", "2 job(s) repeated" in text and "suite 0, suite 1" in text and "too often" not in text)
two = code
code, text = run_report([entry(kept, name=f"suite {n}") for n in range(3)])
check("three jobs that repeated a run make the big run red", two == 0 and code == 1 and "too often" in text)
code, text = run_report([entry(dict(kept, adb_repeated=False), name=f"suite {n}") for n in range(3)])
check("drops that were not repeated do not count as repeats", code == 0 and "job(s) repeated" not in text)

# Repeat 52917252981: a step started once more, and the report said plain green.
again = jank_report(OFF, [], steps="wedge-open: step wedge\n")
code, text = run_report([entry(again, name="3 Real lifecycle, API 36")])
check("a step that was started once more stands in the job's summary and in a green report",
      code == 0 and "- 3 Real lifecycle, API 36: run 1, wedge-open: step wedge" in text
      and "run 1, wedge-open: step wedge" in "\n".join(verdict.job_markdown({"name": "x", "runs": 1}, again)))

# The ear's "tonestop" (e2e/host-ear.py), on a made-up recording: the camera's tone, which stops
# 800 ms after the mark and comes back 1.5 s later.
spec = importlib.util.spec_from_file_location("host_ear", HERE.parent / "host-ear.py")
host_ear = importlib.util.module_from_spec(spec)
spec.loader.exec_module(host_ear)


def tone(seconds, amplitude=4096):
    return [round(amplitude * math.sin(2 * math.pi * 1000 * i / host_ear.RATE)) for i in range(round(seconds * host_ear.RATE))]


recording = tone(1.0) + tone(0.8) + [0] * round(1.5 * host_ear.RATE) + tone(1.0)
before, control, stop = host_ear.tone_stop(recording, host_ear.RATE)
check("the ear hears the tone before the mark", before > -30 and control < before - 20)
check("the ear finds where the tone stops", stop is not None and 780 <= stop <= 800)
_, _, stop = host_ear.tone_stop(tone(1.0) + tone(3.0), host_ear.RATE)
check("a tone that never stops has no stop", stop is None)
before, _, stop = host_ear.tone_stop([0] * (3 * host_ear.RATE), host_ear.RATE)
check("silence before the mark is no tone", before == host_ear.SILENCE_DBFS and stop == 0)

if FAILURES:
    print(f"{FAILURES} check(s) failed")
    sys.exit(1)
print("all checks passed")
