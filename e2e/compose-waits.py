#!/usr/bin/env python3
"""Flags waits that hold the screens of the app in end-to-end tests with a Compose rule.

A test class with a Compose rule takes over the frame clock of every screen of the app: the screens
recompose only while the test synchronizes with Compose. A wait loop that only sleeps holds every
change of state on the screen meanwhile; a picture that waits for such a change never comes, in the
test only (e2e/README.md, "Waiting with a Compose rule"). This check finds `SystemClock.sleep` or
`Thread.sleep` inside a loop (while, do, for, repeat) in a Kotlin file of app/src/androidTest that
uses a Compose rule and waits for the picture on the screen (the log's "first video frame on the
screen", the count of shown frames, the PlayerView). Those signals come from the screen without a
node of Compose to ask, so nothing in such a loop lets the screens work. A wait for a node of
Compose synchronizes by itself, and a sleep outside a loop only delays: the next wait through
Compose catches up.

A sleep in a loop that runs while no screen of the app is open may stay; the line, or the line
above it, then says so with the comment `compose-waits: no screen` and the reason.

Run: python3 -I e2e/compose-waits.py [root]   (exit 1 with a list of the places, 0 if none)
"""

import re
import sys
from pathlib import Path

COMPOSE_RULE = re.compile(r"\b(createEmptyComposeRule|createAndroidComposeRule|createComposeRule|ComposeTestRule)\b")
LOOP = re.compile(r"(?<![\w.])(while\s*\(|do\s*\{|for\s*\(|repeat\s*\()")
PICTURE = re.compile(r"first video frame on|FIRST_FRAME_ON_SCREEN|shownVideoFrames|PlayerView")
SLEEP = re.compile(r"\b(SystemClock\.sleep|Thread\.sleep)\s*\(")
ALLOWED = "compose-waits: no screen"
TESTS = Path("app/src/androidTest")


def strip(line):
    """The code of a line without its string literals and its line comment."""
    line = re.sub(r'"(?:\\.|[^"\\])*"', '""', line)
    return line.split("//", 1)[0]


def findings(text):
    """(line number, line) of each sleep inside a loop of a Kotlin source with a Compose rule and the picture."""
    if not COMPOSE_RULE.search(text) or not PICTURE.search(text):
        return []
    lines = text.splitlines()
    found = []
    depth = 0
    loops = []  # brace depths at which an open loop body began
    pending = False  # a loop header was seen, its body has not opened yet
    in_block_comment = False
    for number, raw in enumerate(lines, start=1):
        code = raw
        if in_block_comment:
            if "*/" not in code:
                continue
            code = code.split("*/", 1)[1]
            in_block_comment = False
        code = re.sub(r"/\*.*?\*/", "", strip(code))
        if "/*" in code:
            code = code.split("/*", 1)[0]
            in_block_comment = True
        if LOOP.search(code):
            pending = True
        if SLEEP.search(code) and (loops or pending):
            here = raw + (lines[number - 2] if number > 1 else "")
            if ALLOWED not in here:
                found.append((number, raw.strip()))
        for char in code:
            if char == "{":
                depth += 1
                if pending:
                    loops.append(depth)
                    pending = False
            elif char == "}":
                if loops and loops[-1] == depth:
                    loops.pop()
                depth -= 1
        # A loop whose body is one statement on the same line ends with that line.
        if pending and not code.rstrip().endswith(("(", "{", ")")):
            pending = False
    return found


def main(argv):
    root = Path(argv[1]) if len(argv) > 1 else Path(".")
    places = []
    for path in sorted((root / TESTS).rglob("*.kt")):
        for number, line in findings(path.read_text(encoding="utf-8")):
            places.append(f"{path.relative_to(root).as_posix()}:{number}: {line}")
    if places:
        print("A sleep in a wait loop holds the screens of a test with a Compose rule (e2e/README.md,")
        print('"Waiting with a Compose rule"). Let the time pass through the rule, for example')
        print("runCatching { compose.waitUntil(ms) { false } }, or mark a loop that runs without a")
        print(f"screen with the comment '{ALLOWED}' and the reason:")
        for place in places:
            print(f"  {place}")
        return 1
    print("No sleep in a wait loop of a test with a Compose rule that waits for the picture.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
