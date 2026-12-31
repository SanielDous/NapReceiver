#!/usr/bin/env python3
"""Checks e2e/shard-args.sh: every test class of app/src/androidTest runs in exactly one of the eight
shards of the pull requests, apart from the classes only the big run runs.

Shards 1 to 5, 7 and 8 name their classes, shard 6 runs every class they do not name. So a class runs twice
if two shards name it, and the test runner fails on a named class it cannot load. Both are checked
here, together with shard 6: it leaves out exactly the named classes and those of the big run.
The jobs of .github/workflows/ci.yml and of the nightly run must be these shards: one missing there
would run nowhere. A test class is known by the name of its file, so a file holds one test class of
that name, in Kotlin: any other would run in shard 6 without being expected there.
Run: python3 -I e2e/test_shard_args.py

With --classes <shard> it only prints the classes of that shard, one per line, for
junit-summary.py --classes: a shard with a class that left no result fails.
"""

import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "e2e" / "shard-args.sh"
ANDROID_TEST = ROOT / "app" / "src" / "androidTest"
TESTS = ANDROID_TEST / "kotlin"
PACKAGE = "io.github.sanieldous.napreceiver"
WORKFLOW = ROOT / ".github" / "workflows" / "ci.yml"
NIGHTLY = ROOT / ".github" / "workflows" / "nightly.yml"
NIGHTLY_PLAN = ROOT / "e2e" / "nightly-plan.sh"
TEST = re.compile(r"^([ \t]*)@(?:org\.junit\.)?Test\b", re.M)
SHARDS = range(1, 9)
CATCH_ALL = 6
NAMED = [shard for shard in SHARDS if shard != CATCH_ALL]


def shard_argument(shard):
    return subprocess.run([shutil.which("bash") or "bash", str(SCRIPT), str(shard)], check=True, capture_output=True, text=True).stdout.strip()


def names(argument):
    """The kind (class or notClass) and the simple names of an argument of shard-args.sh."""
    match = re.fullmatch(r"-Pandroid\.testInstrumentationRunnerArguments\.(class|notClass)=(\S+)", argument)
    if not match:
        raise SystemExit(f"unexpected argument: {argument}")
    listed = match.group(2).split(",")
    wrong = [name for name in listed if not name.startswith(PACKAGE + ".")]
    if wrong:
        raise SystemExit(f"classes outside {PACKAGE}: {wrong}")
    return match.group(1), [name[len(PACKAGE) + 1:] for name in listed]


def test_classes():
    """The classes with at least one @Test, by the name of their file (see source_errors)."""
    return {path.stem for path in TESTS.rglob("*.kt") if TEST.search(path.read_text(encoding="utf-8"))}


def source_errors():
    """Test classes that test_classes() would not know, so that nobody would miss their results."""
    errors = []
    for path in sorted([*ANDROID_TEST.rglob("*.kt"), *ANDROID_TEST.rglob("*.java")]):
        text = path.read_text(encoding="utf-8")
        tests = list(TEST.finditer(text))
        where = path.relative_to(ROOT).as_posix()
        if not tests:
            if re.search(r"^@RunWith\b", text, re.M):
                errors.append(f"{where} has @RunWith and no @Test of its own")
            continue
        if path.suffix != ".kt" or TESTS not in path.parents:
            errors.append(f"{where} has a @Test: tests are Kotlin, in {TESTS.relative_to(ROOT).as_posix()}")
            continue
        # The class at the top of the file each @Test stands in; one of a nested class is indented further.
        classes = list(re.finditer(r"^(?:[a-z]+ )*(?:class|interface|object) (\w+)", text, re.M))
        owners = {next((c.group(1) for c in reversed(classes) if c.start() < test.start()), "no class") for test in tests}
        if owners != {path.stem}:
            errors.append(f"{where} has tests of {sorted(owners)}: one test class a file, named like it")
        if any(test.group(1) != "    " for test in tests):
            errors.append(f"{where} has a @Test that is not indented by 4 spaces: no nested test classes")
        if not re.search(rf"^package {re.escape(PACKAGE)}$", text, re.M):
            errors.append(f"{where} is not in the package {PACKAGE}")
    return errors


def big_run_only():
    text = SCRIPT.read_text(encoding="utf-8")
    match = re.search(r"^bigRunOnly=\(\n(.*?)^\)", text, re.S | re.M)
    if not match:
        raise SystemExit("no bigRunOnly list in shard-args.sh")
    return [line.strip() for line in match.group(1).splitlines() if line.strip() and not line.strip().startswith("#")]


def classes_of(shard):
    """The simple names of the classes the shard runs."""
    kind, listed = names(shard_argument(shard))
    return sorted(listed if kind == "class" else test_classes() - set(listed))


def workflow_errors():
    """What does not fit the shards in ci.yml and the nightly run: the matrix, and the count in the names of the jobs."""
    text = WORKFLOW.read_text(encoding="utf-8")
    errors = []
    matrix = re.findall(r"^\s+shard: \[([\d, ]+)\]$", text, re.M)
    if [[int(shard) for shard in row.split(",")] for row in matrix] != [list(SHARDS)]:
        errors.append(f"the matrix of ci.yml is not the shards {list(SHARDS)}: {matrix}")
    counts = set(re.findall(r"matrix\.shard \}\} of (\d+)", text))
    if counts != {str(len(SHARDS))}:
        errors.append(f"the names in ci.yml do not say {len(SHARDS)} shards: {sorted(counts)}")
    # The names of the nightly jobs may leave the count out.
    counts = set(re.findall(r"matrix\.shard \}\} of (\d+)", NIGHTLY.read_text(encoding="utf-8")))
    if counts - {str(len(SHARDS))}:
        errors.append(f"the names in nightly.yml do not say {len(SHARDS)} shards: {sorted(counts)}")
    plan = subprocess.run([shutil.which("bash") or "bash", str(NIGHTLY_PLAN), "schedule", "37 2 * * 6", "false"], check=True, capture_output=True, text=True).stdout
    nightly = json.loads(re.search(r"^matrix=(.*)$", plan, re.M).group(1))["shard"]
    if nightly != list(SHARDS):
        errors.append(f"nightly-plan.sh does not start the shards {list(SHARDS)}: {nightly}")
    beyond = subprocess.run([shutil.which("bash") or "bash", str(SCRIPT), str(len(SHARDS) + 1)], capture_output=True)
    if beyond.returncode == 0:
        errors.append(f"shard-args.sh has more than {len(SHARDS)} shards")
    return errors


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--classes":
        print("\n".join(classes_of(int(sys.argv[2]))))
        return 0
    errors = workflow_errors() + source_errors()
    existing = test_classes()
    named = {}  # class -> shards that name it
    for shard in NAMED:
        kind, listed = names(shard_argument(shard))
        if kind != "class":
            errors.append(f"shard {shard} does not name its classes")
        for name in listed:
            named.setdefault(name, []).append(shard)
    twice = {name: shards for name, shards in named.items() if len(shards) > 1}
    errors += [f"{name} is named in shards {shards}: it would run twice" for name, shards in sorted(twice.items())]
    errors += [f"{name} (shard {named[name][0]}) is no test class in app/src/androidTest" for name in sorted(set(named) - existing)]

    only = big_run_only()
    errors += [f"{name} of bigRunOnly is no test class in app/src/androidTest" for name in only if name not in existing]
    errors += [f"{name} is in bigRunOnly and named in shard {named[name][0]}" for name in only if name in named]

    kind, left_out = names(shard_argument(CATCH_ALL))
    if kind != "notClass":
        errors.append("shard 6 does not run all other classes")
    if sorted(left_out) != sorted(set(named) | set(only)) or len(left_out) != len(set(left_out)):
        errors.append("shard 6 does not leave out exactly the classes of the other shards and bigRunOnly")

    catch_all = sorted(existing - set(named) - set(only))
    if not catch_all:
        errors.append(f"shard {CATCH_ALL} has no class left")
    if classes_of(CATCH_ALL) != catch_all:
        errors.append("--classes 6 does not print the classes of shard 6")
    for shard in NAMED:
        if classes_of(shard) != sorted(name for name, shards in named.items() if shard in shards):
            errors.append(f"--classes {shard} does not print the classes of shard {shard}")
        print(f"shard {shard}: {sorted(name for name, shards in named.items() if shard in shards)}")
    print(f"shard 6: {catch_all}")
    print(f"big run only: {only}")
    if errors:
        for error in errors:
            print(f"FAIL  {error}")
        return 1
    print(f"ok    {len(existing)} test classes, each in exactly one shard or in the big run only")
    return 0


if __name__ == "__main__":
    sys.exit(main())
