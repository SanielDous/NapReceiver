#!/usr/bin/env python3
"""Summarises the JUnit results of the end-to-end tests (spec 13.4, T5).

Usage: junit-summary.py <title> <results directory>

Reads every TEST-*.xml below the directory and prints the counts and each failed test (class,
method, first lines of the message) to the log and, in GitHub Actions, to the job summary, with
an error annotation per failed test. The files are read as data only. Exits with 1 when no test
ran at all, so that a shard that picked no class cannot pass unnoticed.
"""

import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MESSAGE_LINES = 8


def first_lines(text, count=MESSAGE_LINES):
    lines = [line.rstrip() for line in (text or "").strip().splitlines()]
    if len(lines) > count:
        lines = lines[:count] + ["..."]
    return lines


def annotation(text):
    # Escaping for workflow commands, so that the text cannot end the command or start another.
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main():
    if len(sys.argv) != 3:
        print(__doc__.strip().splitlines()[2], file=sys.stderr)
        return 2
    title, directory = sys.argv[1], Path(sys.argv[2])

    files = sorted(directory.rglob("TEST-*.xml")) if directory.is_dir() else []
    total = skipped = 0
    failed = []
    unreadable = []
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as error:
            unreadable.append(f"{path.name}: {error}")
            continue
        for case in root.iter("testcase"):
            total += 1
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                # The text holds the stack trace with its line breaks; the attribute has none.
                text = (problem.text or "").strip() or problem.get("message") or problem.tag
                failed.append((case.get("classname", "?"), case.get("name", "?"), first_lines(text)))
            elif case.find("skipped") is not None:
                skipped += 1

    passed = total - skipped - len(failed)
    counts = f"{total} tests: {passed} passed, {len(failed)} failed, {skipped} skipped"
    report = [f"### {title}", "", counts if files else "No JUnit results found.", ""]
    report += [f"- Unreadable result file: `{item}`" for item in unreadable]
    for classname, method, lines in failed:
        report.append(f"#### Failed: `{classname.rsplit('.', 1)[-1]}.{method}`")
        report.append("")
        report.append("```text")
        report += [line.replace("```", "'''") for line in lines]
        report.append("```")
        report.append("")

    text = "\n".join(report)
    print(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(text + "\n")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        for classname, method, lines in failed:
            name = f"{classname.rsplit('.', 1)[-1]}.{method}"
            print(f"::error title={annotation(name).replace(',', '%2C').replace(':', '%3A')}::"
                  f"{annotation(chr(10).join(lines))}")

    return 1 if total == 0 else 0


if __name__ == "__main__":
    sys.exit(main())
