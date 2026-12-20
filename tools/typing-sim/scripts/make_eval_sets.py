#!/usr/bin/env python3
"""Makes sentence files for the simulator from text that other people really typed.

Usage: make_eval_sets.py path/to/corpora path/to/out [sentences per set]

Reads what tools/fetch_corpora.sh downloaded and writes, one sentence a line:
  reddit.txt    Reddit comments (GoEmotions test set)
  banking.txt   messages to a bank's help desk (Banking77 test set)
  assistant.txt things asked of a voice assistant (CLINC150 test set)
  queries.txt   web searches (query-wellformedness test set)
  sms.txt       text messages (SMS Spam Collection, the real ones)
  topical.txt   chat about news and films (Topical-Chat's rare test set, held back from the language model)
None of these are used to build Lumen's dictionary or language model.
"""
import csv
import json
import os
import random
import re
import sys

root, out = sys.argv[1], sys.argv[2]
per_set = int(sys.argv[3]) if len(sys.argv) > 3 else 500
os.makedirs(out, exist_ok=True)
ok = re.compile(r"^[A-Za-z][A-Za-z ,.?!'-]*$")


def clean(text, lower_ok=True, min_words=3, max_words=16):
    text = " ".join(text.replace("’", "'").replace("‘", "'").replace("“", "").replace("”", "").replace('"', "").split())
    text = text.strip(" -")
    words = text.split()
    if not (min_words <= len(words) <= max_words) or not ok.match(text):
        return None
    if "--" in text or ".." in text or " '" in text or "' " in text or " ," in text or " ." in text or " ?" in text or " !" in text:
        return None
    if re.search(r"[,.?!][A-Za-z]", text) or re.search(r"\b[A-Z]{2,}\b", text) and sum(c.isupper() for c in text) > 6:
        return None
    if any(len(w) > 18 for w in words):
        return None
    return text


def write(name, texts, **kw):
    seen = set()
    kept = []
    for t in texts:
        c = clean(t, **kw)
        if c and c.lower() not in seen:
            seen.add(c.lower())
            kept.append(c)
    random.Random(7).shuffle(kept)
    with open(os.path.join(out, name), "w", encoding="utf-8") as f:
        f.write("\n".join(kept[:per_set]) + "\n")
    print(f"{name}: {min(per_set, len(kept))} of {len(kept)}")


ev = os.path.join(root, "eval")
with open(os.path.join(ev, "goemotions-test.tsv"), encoding="utf-8") as f:
    write("reddit.txt", (line.split("\t")[0] for line in f if "[" not in line))
with open(os.path.join(ev, "banking-test.csv"), encoding="utf-8") as f:
    write("banking.txt", (row[0] for row in csv.reader(f)))
with open(os.path.join(ev, "clinc.json"), encoding="utf-8") as f:
    write("assistant.txt", (text for text, _ in json.load(f)["test"]))
with open(os.path.join(ev, "queries-test.tsv"), encoding="utf-8") as f:
    write("queries.txt", (line.split("\t")[0] for line in f), min_words=2)
with open(os.path.join(ev, "sms.tsv"), encoding="utf-8") as f:
    write("sms.txt", (line.split("\t", 1)[1] for line in f if line.startswith("ham\t")))
with open(os.path.join(root, "topical-chat", "test_rare.json"), encoding="utf-8") as f:
    turns = [turn["message"] for c in json.load(f).values() for turn in c["content"]]
    sentences = [s.strip() for t in turns for s in re.split(r"(?<=[.?!])\s+", t)]
    write("topical.txt", sentences)
