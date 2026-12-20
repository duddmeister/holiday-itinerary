#!/usr/bin/env python3
"""How a run coped with slips of the space bar: words typed run together, and words cut in two.

Usage: spaces.py path/to/run [--examples N]
"""
import collections
import csv
import os
import random
import re
import sys

run = sys.argv[1]
examples = int(sys.argv[sys.argv.index("--examples") + 1]) if "--examples" in sys.argv else 0
csv.field_size_limit(10**9)


def norm(text):
    return [w for w in (re.sub(r"^[^a-z0-9']+|[^a-z0-9']+$", "", t) for t in text.lower().replace("’", "'").split()) if w]


def edits(a, b):
    d = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(b) + 1):
            prev, d[j] = d[j], min(d[j] + 1, d[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
    return d[len(b)]


def segments(meant, raw):
    """Lines meant words up with typed tokens, letting one token cover up to three words and the other way round."""
    n, m = len(meant), len(raw)
    inf = 10**9
    best = [[inf] * (m + 1) for _ in range(n + 1)]
    back = [[None] * (m + 1) for _ in range(n + 1)]
    best[0][0] = 0
    for i in range(n + 1):
        for j in range(m + 1):
            if best[i][j] == inf:
                continue
            for di, dj in ((1, 1), (2, 1), (3, 1), (1, 2), (1, 3), (1, 0), (0, 1)):
                if i + di > n or j + dj > m:
                    continue
                a = "".join(meant[i:i + di]).replace("'", "")
                b = "".join(raw[j:j + dj]).replace("'", "")
                cost = edits(a, b) + 0.6 * (di + dj - 2 if di and dj else 0) + (len(a) + len(b)) * (0 if di and dj else 1)
                if best[i][j] + cost < best[i + di][j + dj]:
                    best[i + di][j + dj] = best[i][j] + cost
                    back[i + di][j + dj] = (di, dj)
    out = []
    i, j = n, m
    while i or j:
        di, dj = back[i][j]
        out.append((meant[i - di:i], raw[j - dj:j]))
        i -= di
        j -= dj
    return out[::-1]


commits = collections.defaultdict(list)
for c in csv.DictReader(open(os.path.join(run, "commits.tsv"), encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE):
    commits[(c["corpus"], c["profile"], c["sentence"])].append(c)

tally = collections.Counter()
shown = collections.defaultdict(list)
block = []
for line in open(os.path.join(run, "sentences.txt"), encoding="utf-8"):
    block.append(line.rstrip("\n"))
    if len(block) < 4:
        continue
    key = tuple(block[0].split("\t"))
    meant, raw, got = (norm(x.split(": ", 1)[1] if ": " in x else "") for x in block[1:])
    block = []
    got_text = " " + " ".join(got) + " "
    for ms, rs in segments(meant, raw):
        if len(ms) >= 2 and len(rs) == 1:
            want = " ".join(ms)
            c = next((c for c in commits[key] if c["typed"].lower().strip(".,?!") == rs[0]), None)
            names = [x.split(":")[0].lower().replace("_", " ") for x in (c["candidates"] if c else "").split(" ") if x]
            if f" {want} " in got_text:
                k = "run together: put right"
            elif want in names:
                k = "run together: right reading suggested, not taken"
            else:
                k = "run together: right reading not found"
            tally[k] += 1
            shown[k].append(f"[{rs[0]}] meant '{want}'" + (f" got '{c['auto'] or rs[0]}' ({' '.join(names[:3])})" if c else ""))
        elif len(ms) == 1 and len(rs) >= 2:
            k = "cut in two: put right" if f" {ms[0]} " in got_text else "cut in two: left wrong"
            tally[k] += 1
            shown[k].append(f"[{' '.join(rs)}] meant '{ms[0]}'")
for k, n in sorted(tally.items()):
    print(f"{n:6d}  {k}")
if examples:
    random.seed(4)
    for k in sorted(tally):
        print(f"\n== {k}")
        for e in random.sample(shown[k], min(examples, len(shown[k]))):
            print("   " + e)
