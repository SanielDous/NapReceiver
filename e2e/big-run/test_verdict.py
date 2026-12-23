#!/usr/bin/env python3
"""Self-test of verdict.py and plan.py on made-up results. Run: python3 -I e2e/big-run/test_verdict.py"""

import datetime
import importlib.util
import json
import sys
import tempfile
from pathlib import Path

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

report = judge([[A, ("B", "b", "failed")]], fault="alarm-silent")
check("a counter-proof job lists its failures as failed", report["failed"] == ["B.b"])

# The report: the counter-proof table.
jobs = [
    {"meta": {"fault": "alarm-silent"}, "report": judge([[A, ("B", "b", "failed")]], fault="alarm-silent")},
    {"meta": {"fault": "no-reconnect"}, "report": judge([[A, B]], fault="no-reconnect")},
]
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*"]), "no-reconnect": (["suite"], ["A.a"]), "unused": (["suite"], [])})}
check("a fault that turns its expected test red is caught", rows["alarm-silent"]["verdict"] == "caught")
check("a fault that no test notices is NOT CAUGHT", rows["no-reconnect"]["verdict"] == "NOT CAUGHT")
check("a fault without jobs is left out", "unused" not in rows)
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*", "Z.notRun"])})}
check("an expected test that did not run is not missing", rows["alarm-silent"]["verdict"] == "caught")
jobs.append({"meta": {"fault": ""}, "report": judge([[A, ("B", "b", "failed")]])})
rows = {row["fault"]: row for row in verdict.counter_proof(jobs, {"alarm-silent": (["suite"], ["B.*"])})}
check("a test that is red without the fault too catches nothing",
      rows["alarm-silent"]["verdict"] == "NOT CAUGHT" and rows["alarm-silent"]["red_anyway"] == ["B.b"])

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
    check(f"the debug Faults.kt knows {fault}", f'"counterproof:{fault}"' in debug)
for line in debug.splitlines():
    if line.strip().startswith("val ") and "counterproof:" in line:
        name = line.split()[1].rstrip(":")
        check(f"the release Faults.kt has {name} as false", f"const val {name}: Boolean = false" in release)
check("faults.txt and plan.py agree", set(plan.faults(root)) == set(faults))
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
        check("the last shard leaves out the big run's classes", all(f".{name}" in job["arguments"] for name in own))
Arguments.blocks = "2"
chosen, jobs = plan.plan(Arguments())
check("a block by number", chosen == ["soak"] and len(jobs) == 1 and "soakMinutes=120" in jobs[0]["arguments"])
json.dumps(jobs)

if FAILURES:
    print(f"{FAILURES} check(s) failed")
    sys.exit(1)
print("all checks passed")
