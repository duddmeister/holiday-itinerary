#!/usr/bin/env python3
"""Reads the text that tools/fetch_corpora.sh downloads, an utterance or sentence at a time.

Each source has a name, used to weight it:
  tm12    Taskmaster-1 and -2 dialogs (people asking an assistant for things)
  tm3     Taskmaster-3 (all movie tickets)
  topical Topical-Chat (two people chatting about news, sport, films, books)
  woz     MultiWOZ 2.2 (people asking about trains, hotels, restaurants in Cambridge)
  cv      Common Voice sentence collection (short everyday sentences people wrote to be read aloud)
  wiki    Common Voice's sentences from Wikipedia
"""
import json
import os

# Held back from the language model, for measuring it: every Nth utterance of these sources.
HELD_OUT_EVERY = 50


def _json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def taskmaster(root):
    for name in sorted(os.listdir(root)):
        source = "tm3" if name.startswith("tm3") else "tm12"
        for dialog in _json(os.path.join(root, name)):
            for utterance in dialog.get("utterances", []):
                yield source, utterance.get("text", "")


def topical(root, files=("train.json",)):
    for name in files:
        for conversation in _json(os.path.join(root, name)).values():
            for turn in conversation.get("content", []):
                yield "topical", turn.get("message", "")


def multiwoz(root):
    for name in sorted(os.listdir(root)):
        if not name.startswith("train"):
            continue
        for dialog in _json(os.path.join(root, name)):
            for turn in dialog.get("turns", []):
                yield "woz", turn.get("utterance", "")


def common_voice(root):
    for name, source in (("sentence-collector.txt", "cv"), ("wiki.en.txt", "wiki")):
        with open(os.path.join(root, name), encoding="utf-8") as f:
            for line in f:
                yield source, line.strip()


def utterances(root):
    """(source, text) for all the text under [root]."""
    yield from taskmaster(os.path.join(root, "taskmaster"))
    yield from topical(os.path.join(root, "topical-chat"))
    yield from multiwoz(os.path.join(root, "multiwoz"))
    yield from common_voice(os.path.join(root, "common-voice"))


def split(root):
    """(source, text, held_out) for all the text: one utterance in [HELD_OUT_EVERY] is held out."""
    counts = {}
    for source, text in utterances(root):
        n = counts.get(source, 0)
        counts[source] = n + 1
        yield source, text, n % HELD_OUT_EVERY == HELD_OUT_EVERY - 1


if __name__ == "__main__":
    import collections
    import re
    import sys
    word = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")
    sizes = collections.Counter()
    lines = collections.Counter()
    samples = collections.defaultdict(list)
    for source, text in utterances(sys.argv[1]):
        sizes[source] += len(word.findall(text))
        lines[source] += 1
        if lines[source] % 20011 == 7 and len(samples[source]) < 3:
            samples[source].append(text[:110])
    for source in sizes:
        print(f"{source:8s} {lines[source]:9d} utterances {sizes[source]:10d} words")
        for s in samples[source]:
            print("      " + s)
    print("total", sum(sizes.values()))
