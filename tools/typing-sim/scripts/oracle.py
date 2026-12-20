#!/usr/bin/env python3
"""For words a run left wrong, says whether the engine had the right word among its suggestions.

Usage: oracle.py path/to/run (the directory with words.tsv and commits.tsv) [--examples N]
"""
import collections
import csv
import os
import random
import sys

run = sys.argv[1]
examples = int(sys.argv[sys.argv.index("--examples") + 1]) if "--examples" in sys.argv else 0
csv.field_size_limit(10**9)
words = list(csv.DictReader(open(os.path.join(run, "words.tsv"), encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE))
commits = collections.defaultdict(list)
for c in csv.DictReader(open(os.path.join(run, "commits.tsv"), encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE):
    commits[(c["corpus"], c["profile"], c["sentence"], c["typed"].lower().strip(".,?!"))].append(c)

tally = collections.Counter()
shown = collections.defaultdict(list)
for r in words:
    if r["kind"] not in ("kept", "wrong") or not r["typed"]:
        continue
    found = commits.get((r["corpus"], r["profile"], r["sentence"], r["typed"]))
    if not found:
        tally["(typed over more than one word)"] += 1
        continue
    c = found[0]
    cands = [x.split(":") for x in (c["candidates"] or "").split(" ") if x]
    names = [x[0].lower().replace("_", " ") for x in cands]
    meant = r["meant"]
    real = c["word"] == "true"
    if meant in names:
        rank = names.index(meant)
        where = "first suggestion, not taken" if rank == 0 else "a lower suggestion"
    else:
        where = "not suggested"
    key = f"{'real word' if real else 'not a word'}, {r['kind']}: right word {where}"
    tally[key] += 1
    shown[key].append(f"{c['before'][-12:]}[{r['typed']}]→{r['got']} (meant {meant}; {' '.join(x[0] + ':' + x[2] for x in cands[:3])})")
for k, n in tally.most_common():
    print(f"{n:6d}  {k}")
if examples:
    random.seed(2)
    for k, _ in tally.most_common():
        if shown[k]:
            print(f"\n== {k}")
            for e in random.sample(shown[k], min(examples, len(shown[k]))):
                print("   " + e)
