#!/usr/bin/env python3
"""Print one line per JUnit XML test class (tests, failures, errors, skipped) and a total.

A green host-test run then shows in its own log which test classes actually executed.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def main(root):
    files = sorted(glob.glob(os.path.join(root, "**", "TEST-*.xml"), recursive=True))
    if not files:
        print(f"test-summary: no JUnit XML under {root}")
        return
    totals = [0, 0, 0, 0]
    print("::group::host test summary (JUnit XML)")
    for path in files:
        suite = ET.parse(path).getroot()
        row = [int(suite.get(key, 0)) for key in ("tests", "failures", "errors", "skipped")]
        totals = [a + b for a, b in zip(totals, row)]
        print(f"TESTCLASS {suite.get('name')}: tests={row[0]} failures={row[1]} errors={row[2]} skipped={row[3]}")
    print("::endgroup::")
    print(f"TESTTOTAL classes={len(files)} tests={totals[0]} failures={totals[1]} errors={totals[2]} skipped={totals[3]}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "composeApp/build/test-results")
