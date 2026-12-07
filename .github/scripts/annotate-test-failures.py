#!/usr/bin/env python3
"""Turn failed JUnit XML results into ::error annotations (class.method + first message line).

The check-runs annotations API shows these without logging in, so a red host-test run
can be read without downloading the report artifact.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

MAX_ANNOTATIONS = 40


def escape(text):
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(text):
    return escape(text).replace(":", "%3A").replace(",", "%2C")


def first_line(text):
    for line in (text or "").splitlines():
        if line.strip():
            return line.strip()[:300]
    return ""


def main(root):
    failures = []
    for path in sorted(glob.glob(os.path.join(root, "**", "*.xml"), recursive=True)):
        try:
            tree = ET.parse(path)
        except ET.ParseError:
            continue
        for case in tree.iter("testcase"):
            for kind in ("failure", "error"):
                node = case.find(kind)
                if node is not None:
                    message = first_line(node.get("message")) or first_line(node.text)
                    failures.append((case.get("classname", "?"), case.get("name", "?"), message))
                    break
    if not failures:
        print("No failed test cases found in the XML results.")
        print("::error title=Host tests::Gradle failed without a failed test case; see the log.")
        return
    for classname, name, message in failures[:MAX_ANNOTATIONS]:
        print(f"::error title={escape_property(classname + "." + name)}::{escape(message)}")
    if len(failures) > MAX_ANNOTATIONS:
        print(f"::error title=Host tests::{len(failures) - MAX_ANNOTATIONS} more failed tests not annotated")
    print(f"{len(failures)} failed test case(s)")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "composeApp/build/test-results")
