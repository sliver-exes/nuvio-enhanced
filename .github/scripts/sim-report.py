#!/usr/bin/env python3
"""Print one line per simulation test (pass, skip or fail) from the JUnit XML, then the counts per group.

Usage: sim-report.py <test-results dir> <group>=<class prefix> ...
Exit 1 when a test failed or a group ran no test at all (a filter that matched nothing must not look green).
The same table goes to the job summary.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def main(root, groups):
    rows = {name: [] for name, _ in groups}
    for path in sorted(glob.glob(os.path.join(root, "**", "*.xml"), recursive=True)):
        try:
            suite = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in suite.iter("testcase"):
            cls = case.get("classname", "")
            for name, prefix in groups:
                if cls.startswith(prefix):
                    if case.find("failure") is not None or case.find("error") is not None:
                        state = "fail"
                    elif case.find("skipped") is not None:
                        state = "skip"
                    else:
                        state = "pass"
                    rows[name].append((state, cls.rsplit(".", 1)[-1] + "." + case.get("name", "")))
    lines = []
    bad = False
    for name, _ in groups:
        tests = sorted(rows[name], key=lambda r: r[1])
        counts = {s: sum(1 for t in tests if t[0] == s) for s in ("pass", "skip", "fail")}
        lines.append(f"== {name}: {len(tests)} tests, {counts['pass']} pass, {counts['skip']} skip, {counts['fail']} fail")
        lines += [f"{state.upper():4} {test}" for state, test in tests]
        if not tests or counts["fail"]:
            bad = True
        if not tests:
            print(f"::error::simulation group {name} ran no test")
        if counts["skip"]:
            print(f"::warning::simulation group {name} skipped {counts['skip']} test(s)")
    print("\n".join(lines))
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### simulation results\n```\n" + "\n".join(lines) + "\n```\n")
    return 1 if bad else 0


if __name__ == "__main__":
    pairs = [a.split("=", 1) for a in sys.argv[2:]]
    sys.exit(main(sys.argv[1], [(n, p) for n, p in pairs]))
