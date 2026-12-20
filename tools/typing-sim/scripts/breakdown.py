#!/usr/bin/env python3
"""Sorts the words a simulator run got wrong (words.tsv) into kinds of mistake.

Usage: breakdown.py path/to/words.tsv [path/to/dictionary.txt] [--examples N]
"""
import collections
import csv
import sys

args = [a for a in sys.argv[1:] if not a.startswith("--")]
examples = int(sys.argv[sys.argv.index("--examples") + 1]) if "--examples" in sys.argv else 0
rows = list(csv.DictReader(open(args[0], encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE))
dictionary = set()
if len(args) > 1:
    for line in open(args[1], encoding="utf-8"):
        dictionary.add(line.split("\t")[0].lower())

by_sentence = collections.defaultdict(list)
for r in rows:
    by_sentence[(r["corpus"], r["profile"], r["sentence"])].append(r)


def strip(w):
    return w.replace("'", "")


def kind(r, others):
    meant, typed, got, k = r["meant"], r["typed"], r["got"], r["kind"]
    if k == "fixed":
        return None
    if k == "broken":
        return "changed a word typed right"
    if k == "extra":
        return "space hit mid-word"
    if got != meant and strip(got) == strip(meant):
        return "apostrophe left out"
    if any(c in typed for c in ".,?!") or any(c in got for c in ".,?!"):
        return "punctuation key hit mid-word"
    extra = any(o["kind"] == "extra" for o in others)
    if extra and typed and len(typed) < len(meant) and (meant.startswith(typed) or meant.endswith(typed)):
        return "space hit mid-word"
    if typed == "" or (len(typed) > len(meant) + 1 and meant[:2] in typed) or any(o["typed"] == "" for o in others if o is not r) and len(typed) > len(meant):
        return "words run together"
    if k == "kept":
        return "slip onto a real word, kept" if typed in dictionary else "slip left as typed"
    return "corrected to the wrong word"


total = collections.Counter()
table = collections.defaultdict(collections.Counter)
shown = collections.defaultdict(list)
for key, group in by_sentence.items():
    for r in group:
        c = kind(r, group)
        if c is None:
            continue
        table[r["profile"]][c] += 1
        total[c] += 1
        shown[c].append(f"{r['meant']}←{r['typed']}→{r['got']}")
profiles = sorted(table)
print("%-34s" % "kind" + "".join("%9s" % p for p in profiles) + "%9s" % "all")
for c, n in total.most_common():
    print("%-34s" % c + "".join("%9d" % table[p][c] for p in profiles) + "%9d" % n)
print("%-34s" % "total" + "".join("%9d" % sum(table[p].values()) for p in profiles) + "%9d" % sum(total.values()))
if examples:
    import random
    random.seed(1)
    for c, _ in total.most_common():
        print(f"\n== {c}\n  " + "  |  ".join(random.sample(shown[c], min(examples, len(shown[c])))))
