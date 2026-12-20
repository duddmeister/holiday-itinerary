#!/usr/bin/env python3
"""Sorts the joins of a simulator run (joins.tsv) into right and wrong.

A join is two words made one as the second ended ("belie e" to "believe"). It is right
when the one word is what was meant there, and wrong when it isn't: worst of all when
the two were both meant, typed right, and are now one. They are counted by how the
space between the two was read: as the letter above the space bar ("belie e"), as a tap
that meant nothing ("th e"), or as a letter typed twice ("t the").

Usage: joins.py path/to/joins.tsv [--examples N]
"""
import collections
import csv
import re
import sys

args = [a for a in sys.argv[1:] if not a.startswith("--")]
examples = int(sys.argv[sys.argv.index("--examples") + 1]) if "--examples" in sys.argv else 8
rows = list(csv.DictReader(open(args[0], encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE))


def words(text):
    return [w.strip("'") for w in re.findall(r"[a-z0-9']+", text.lower().replace("’", "'")) if w.strip("'")]


def kind(r):
    """Whether the join was right, and the two words as they stood, with what they became."""
    before, after, meant = words(r["before"]), words(r["after"]), words(r["meant"])
    if len(before) < 2 or not after:
        return "unclear", "", "", ""
    first, second, joined = before[-2], before[-1], after[-1]
    pairs = set(zip(meant, meant[1:]))
    if joined in meant and (first, second) not in pairs:
        return "right", first, second, joined
    if (first, second) in pairs:
        return "wrong: both words were meant", first, second, joined
    if first in meant or second in meant:
        return "wrong: one of the words was meant", first, second, joined
    return "wrong: neither was meant, nor the join", first, second, joined


def reading(r, joined):
    """How the space was read, going by the letters typed either side of it."""
    typed = len(r["first"].replace("'", "")) + len(r["second"].replace("'", ""))
    letters = len(joined.replace("'", ""))
    return "letter above" if letters == typed + 1 else "stray tap" if letters == typed else "letter twice" if letters < typed else "other"


table = collections.defaultdict(collections.Counter)
shown = collections.defaultdict(list)
for r in rows:
    k, first, second, joined = kind(r)
    a, b = len(r["first"]) == 1, len(r["second"]) == 1
    shape = "letter + letter" if a and b else "letter + word" if a else "word + letter" if b else "word + word"
    how = reading(r, joined)
    for column in (shape, "all"):
        table[(how, k)][column] += 1
    shown[(how, k)].append(f"{r['first']} {r['second']}→{joined}" + ("" if first == r["first"].lower() else f" (was {first})"))
shapes = ["word + letter", "letter + word", "letter + letter", "word + word", "all"]
print(f"{'':56}" + "".join(f"{s:>17}" for s in shapes))
for key in sorted(table, key=lambda key: (key[0], -table[key]["all"])):
    print(f"{key[0]:14}{key[1]:42}" + "".join(f"{table[key][s]:>17}" for s in shapes))
right = sum(table[key]["all"] for key in table if key[1] == "right")
total = sum(table[key]["all"] for key in table)
print(f"\n{total} joins, {right} right ({100 * right / max(total, 1):.0f}%), {total - right} wrong")
for key in sorted(shown, key=lambda key: (key[0], -len(shown[key]))):
    if examples:
        print(f"\n{key[0]}, {key[1]}:\n  " + ", ".join(shown[key][:examples]))
