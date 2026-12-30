#!/usr/bin/env python3
"""Checks e2e/shard-args.sh: every test class of app/src/androidTest runs in exactly one of the six
shards of the pull requests, apart from the classes only the big run runs.

Shards 1 to 5 name their classes, shard 6 runs every class they do not name. So a class runs twice
if two shards name it, and the test runner fails on a named class it cannot load. Both are checked
here, together with shard 6: it leaves out exactly the named classes and those of the big run.
Run: python3 -I e2e/test_shard_args.py

With --classes <shard> it only prints the classes of that shard, one per line, for
junit-summary.py --classes: a shard with a class that left no result fails.
"""

import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "e2e" / "shard-args.sh"
TESTS = ROOT / "app" / "src" / "androidTest" / "kotlin"
PACKAGE = "io.github.sanieldous.napreceiver"
SHARDS = range(1, 7)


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
    """The classes with at least one @Test, by the name of their file."""
    return {path.stem for path in TESTS.rglob("*.kt") if "@Test" in path.read_text(encoding="utf-8")}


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


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--classes":
        print("\n".join(classes_of(int(sys.argv[2]))))
        return 0
    errors = []
    existing = test_classes()
    named = {}  # class -> shards that name it
    for shard in SHARDS[:-1]:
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

    kind, left_out = names(shard_argument(6))
    if kind != "notClass":
        errors.append("shard 6 does not run all other classes")
    if sorted(left_out) != sorted(set(named) | set(only)) or len(left_out) != len(set(left_out)):
        errors.append("shard 6 does not leave out exactly the classes of shards 1 to 5 and bigRunOnly")

    catch_all = sorted(existing - set(named) - set(only))
    if classes_of(6) != catch_all:
        errors.append("--classes 6 does not print the classes of shard 6")
    for shard in SHARDS[:-1]:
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
