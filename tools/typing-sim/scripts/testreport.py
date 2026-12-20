#!/usr/bin/env python3
"""Prints which unit tests failed, and why, from build/test-results."""
import glob, html, os, re
t = f = 0
here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
for x in sorted(glob.glob(os.path.join(here, "build/test-results/test/TEST-*.xml"))):
    s = open(x, encoding="utf-8").read()
    m = re.search(r'tests="(\d+)".*?failures="(\d+)" errors="(\d+)"', s)
    t += int(m.group(1)); f += int(m.group(2)) + int(m.group(3))
    for m in re.finditer(r'<testcase name="([^"]+)"[^>]*>\s*<(?:failure|error) message="([^"]*)"', s):
        print("FAIL", m.group(1), "::", html.unescape(m.group(2))[:260].replace("\n", " / "))
print("tests", t, "failures", f)
