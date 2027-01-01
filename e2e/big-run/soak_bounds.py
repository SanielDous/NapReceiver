#!/usr/bin/env python3
"""Whether the shipped APK grew during its soak: soak_bounds.py <soak-samples.csv>.

The bounds come from four full hours, one of 51 minutes and a soak of 15 minutes (runs 53027491445,
53054662163, 53058147870, 53068088814, 53046673016, 53055296312, December 2026). From before monitoring to after it, PSS
grew by 8.4 to 9.3 MB, already after 15 minutes, which is unexplained; the Java heap by 0.2 MB, threads by 0 to 2, open files by
at most 2. Prints one line and exits 1 if a value grew more than its bound or was not measured.
"""
import csv
import sys

# What may grow at most: during monitoring (the mean of the last eight samples against that of the first
# eight from minute 10 on), and from before monitoring to after it.
DURING = {"pss_kb": 3000, "heap_kb": 1000, "threads": 3, "fds_without_graphics": 5}
AFTER = {"pss_kb": 15000, "heap_kb": 1000, "threads": 5, "fds": 5}
SAMPLES = 8


def mean(rows, name):
    return sum(int(row[name]) for row in rows) / len(rows)


def judge(rows):
    """(whether all is within the bounds, the line that says so)."""
    before, after = ([row for row in rows if row["label"] == label] for label in ("before", "after"))
    steady = [row for row in rows if row["label"] == "monitoring" and int(row["minute"]) >= 10]
    if len(before) != 1 or len(after) != 1:
        return False, "the soak has no sample before or after monitoring"
    try:
        grown = [("after the stop", name, mean(after, name) - mean(before, name), bound) for name, bound in AFTER.items()]
        # A short soak has no two separate stretches to compare.
        if len(steady) >= 2 * SAMPLES:
            grown += [("while monitoring", name, mean(steady[-SAMPLES:], name) - mean(steady[:SAMPLES], name), bound)
                      for name, bound in DURING.items()]
    except ValueError as error:
        return False, f"a value of the soak was not measured: {error}"
    over = [f"{name} {when}" for when, name, by, bound in grown if by > bound]
    words = ", ".join(f"{name} {when} {by:+.0f} (bound {bound})" for when, name, by, bound in grown)
    return not over, (f"the app grew too much, {', '.join(over)}: " if over else "growth of the app: ") + words


if __name__ == "__main__":
    with open(sys.argv[1], encoding="utf-8", newline="") as file:
        fine, line = judge(list(csv.DictReader(file)))
    print(line)
    sys.exit(0 if fine else 1)
