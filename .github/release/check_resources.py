#!/usr/bin/env python3
"""Checks that a release APK still has the resources that must survive R8's resource shrinking (issue
#417, spec R11): a screen shows a missing one only when it is opened, in the language it is missing in.

    check_resources.py <apk> [--dump <file>]

What must be there is read from the sources: every language of app/src/main/res/values-*, with the words
of the alarm in each; the drawables that notifications name; every layout; the list of languages for
Android's settings. aapt2 of the newest build tools lists what the APK has; --dump keeps that list."""
import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

RES = Path("app/src/main/res")
# What a person must be able to read when the connection is lost.
WORDS = ["alarm_title", "action_acknowledge", "alarm_title_ended", "cause_ended_repeated", "notice_resumed_title"]


def expected(res=RES, sources=Path("app/src/main/kotlin")):
    """(languages as the folder names spell them, resources as "type/name")."""
    languages = sorted(folder.name[len("values-"):] for folder in res.glob("values-*") if (folder / "strings.xml").is_file())
    icons = set()
    for source in sources.rglob("*.kt"):
        icons |= set(re.findall(r"setSmallIcon\(R\.drawable\.(\w+)\)", source.read_text(encoding="utf-8")))
    names = [f"drawable/{icon}" for icon in sorted(icons)]
    names += [f"layout/{layout.stem}" for layout in sorted(res.glob("layout/*.xml"))]
    names += [f"string/{word}" for word in WORDS]
    return languages, names


def resources(dump):
    """What `aapt2 dump resources` lists: "type/name" -> the configurations it has a value for."""
    found, current = {}, None
    for line in dump.splitlines():
        entry = re.match(r"\s*resource 0x[0-9a-f]+ (?:[\w.]+:)?(\w+/[\w.]+)", line)
        if entry:
            current = found.setdefault(entry.group(1), set())
            continue
        value = re.match(r"\s*\(([^)]*)\) ", line)
        if value and current is not None:
            current.add(value.group(1))
    return found


def missing(found, languages, names):
    problems = [f"{name} is missing" for name in names if not found.get(name)]
    for name in (name for name in names if name.startswith("string/") and found.get(name)):
        problems += [f"{name} has no text for {language or 'the default language'}"
                     for language in ["", *languages] if language not in found[name]]
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("apk")
    parser.add_argument("--dump", type=Path)
    arguments = parser.parse_args(argv)
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools"
    newest = max(tools.iterdir(), key=lambda path: [int(part) for part in re.findall(r"\d+", path.name)])
    dump = subprocess.run([newest / "aapt2", "dump", "resources", arguments.apk],
                          capture_output=True, text=True, encoding="utf-8", check=True).stdout
    if arguments.dump:
        arguments.dump.write_text(dump, encoding="utf-8")
    languages, names = expected()
    if len(languages) < 2 or not any(name.startswith("drawable/") for name in names):
        print("::error::The sources name no languages or no icon of a notification: the check reads the wrong place.")
        return 1
    problems = missing(resources(dump), languages, names)
    for problem in problems:
        print(f"::error::{arguments.apk}: {problem}")
    if not problems:
        print(f"{arguments.apk}: {len(names)} resources are there, the words of the alarm in {len(languages) + 1} languages.")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
