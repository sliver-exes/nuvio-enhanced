#!/usr/bin/env python3
"""The total check of the sharded simulation run (sim.yml, job "total").

Usage: sim-total.py <dir with one <shard>.txt per shard, written by sim-report.py via SIM_IDS_OUT>

Fails (exit 1) when
  - a sim test class on disk is in no shard of sim-shards.txt, or twice, or a listed class has no file;
  - a shard's list is missing or a shard ran a test more than once, or another shard ran it too;
  - a test did not pass (a skip counts: the sim tests skip when their fixtures are missing);
  - the number of tests that ran differs from the number of @Test methods in the sim sources.
Prints the count of every shard and the total.
"""
import glob
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SRC = os.path.join(ROOT, "composeApp/src/androidHostTest/kotlin/com/nuvio/app/features")
DIRS = ["rclone/sim", "sim/dl", "sim/svc", "sim/pinfo"]


def static_classes():
    """Test classes by name with their @Test count. A file may hold more than one (RcloneCloudCardsSimTest sits in
    RcloneCloudMetaSimTest.kt), so the file is cut at every top-level `class` line."""
    found = {}
    for d in DIRS:
        for path in sorted(glob.glob(os.path.join(SRC, d, "*.kt"))):
            text = open(path, encoding="utf-8").read()
            marks = list(re.finditer(r"^class (\w+)", text, re.M))
            for i, m in enumerate(marks):
                end = marks[i + 1].start() if i + 1 < len(marks) else len(text)
                n = len(re.findall(r"^\s*@Test\b", text[m.end():end], re.M))
                if n:
                    found[d.replace("/", ".") + "." + m.group(1)] = n
    return found


def main(results):
    errors = []
    listed = {}
    for line in open(os.path.join(ROOT, ".github/scripts/sim-shards.txt"), encoding="utf-8"):
        parts = line.split()
        if not parts or parts[0].startswith("#"):
            continue
        shard, cls = parts
        if cls in listed:
            errors.append(f"class {cls} is in two shards: {listed[cls]} and {shard}")
        listed[cls] = shard
    found = static_classes()
    for cls in sorted(set(found) - set(listed)):
        errors.append(f"class {cls} has {found[cls]} tests and is in no shard (add it to sim-shards.txt)")
    for cls in sorted(set(listed) - set(found)):
        errors.append(f"class {cls} is in sim-shards.txt but has no tests on disk")
    expected = sum(found.values())
    shards = sorted(set(listed.values()))

    seen = {}
    counts = {}
    for shard in shards:
        path = os.path.join(results, shard + ".txt")
        if not os.path.exists(path):
            errors.append(f"shard {shard} left no result list ({path})")
            continue
        rows = [r.strip() for r in open(path, encoding="utf-8") if r.strip()]
        counts[shard] = len(rows)
        for row in rows:
            state, test = row.split(" ", 1)
            if state != "pass":
                errors.append(f"{state}: {test} (shard {shard})")
            if test in seen:
                errors.append(f"ran twice: {test} (shards {seen[test]} and {shard})")
            seen[test] = shard
    for shard in shards:
        want = sum(found.get(c, 0) for c, s in listed.items() if s == shard)
        print(f"shard {shard:10s} ran {counts.get(shard, 0):4d} tests, sources have {want}")
        if counts.get(shard, 0) != want:
            errors.append(f"shard {shard} ran {counts.get(shard, 0)} tests but its classes have {want}")
    total = sum(counts.values())
    print(f"total ran {total}, sources have {expected}")
    if total != expected:
        errors.append(f"{total} tests ran, the sim sources have {expected}")
    for e in errors:
        print(f"::error::{e}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### simulation shards\n```\n")
            for shard in shards:
                out.write(f"{shard}: {counts.get(shard, 0)}\n")
            out.write(f"total: {total} of {expected}\n```\n")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
