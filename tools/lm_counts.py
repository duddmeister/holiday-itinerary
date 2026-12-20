#!/usr/bin/env python3
"""Counts the words and word pairs in the text tools/fetch_corpora.sh downloads, once, for
tools/build_dictionary.py and tools/build_bigrams.py to share.

Usage:  python3 tools/lm_counts.py path/to/corpora     (writes path/to/corpora/counts.pickle)
"""
import os
import pickle
import re
import sys
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import corpora  # noqa: E402

# How much each source counts towards word pairs. Chat between people counts most;
# Taskmaster-3 is all movie tickets, and the Wikipedia sentences are how an encyclopedia
# writes, not how people talk.
WEIGHTS = {"tm12": 1.0, "tm3": 0.3, "topical": 1.5, "woz": 0.6, "cv": 1.5, "wiki": 0.25}
# Kinds of text, for judging how common a word is: it should be common in more than one.
GROUPS = {"tm12": "tasks", "tm3": "tasks", "woz": "tasks", "topical": "chat", "cv": "prose", "wiki": "prose"}
START = "<s>"
WORD = re.compile(r"[a-z]+(?:'[a-z]+)*")
SENTENCE_END = re.compile(r"[.!?;:\n\"()\[\]]+")


# Much of the text was typed by people who leave apostrophes out. Counting "ill be there" as
# written would teach the keyboard that "ill" starts sentences and that "be" follows it. So
# the commonest contractions are put back: always where the bare form isn't a word, and where
# it is ("ill", "its", "were", "id", "lets") only where what's around it leaves no doubt.
LAZY = {
    "im": "i'm", "ive": "i've", "dont": "don't", "doesnt": "doesn't", "didnt": "didn't", "cant": "can't",
    "wont": "won't", "isnt": "isn't", "wasnt": "wasn't", "arent": "aren't", "werent": "weren't",
    "havent": "haven't", "hasnt": "hasn't", "hadnt": "hadn't", "wouldnt": "wouldn't", "couldnt": "couldn't",
    "shouldnt": "shouldn't", "thats": "that's", "whats": "what's", "theres": "there's", "heres": "here's",
    "youre": "you're", "theyre": "they're", "youll": "you'll", "theyll": "they'll", "youve": "you've",
    "theyve": "they've", "weve": "we've", "hes": "he's", "shes": "she's", "whos": "who's", "itll": "it'll",
    "thatll": "that'll", "wouldve": "would've", "couldve": "could've", "shouldve": "should've",
}
OPENERS = set("and but so because since if when then now well oh ok okay yes yeah no hi hello sorry thanks great sure alright cool".split())
ILL_BEFORE = set("feel feeling feels felt is was are were am be been being get gets got getting very so too really seriously mentally terminally critically became become fell fall taken look looks looked seem seems seemed an the of or not quite pretty that this how".split())
ID_AFTER = set("like love prefer rather say go be have recommend suggest want need appreciate also really probably definitely never always still just think imagine guess hate give take get pick choose try do book order".split())
WERE_AFTER = set("going gonna looking thinking planning trying hoping good ready not all both just also here done set having getting staying leaving coming flying celebrating out fine excited happy interested hungry running heading driving meeting taking doing talking still almost already really so very".split())
ITS_AFTER = set("a an the not been going gonna so just really very too okay ok fine good great nice hard like all about that this in on at called got also only more pretty kind hot cold raining time always never still actually probably definitely amazing awesome cool funny crazy interesting true because for from to my your our alright no kinda such worth weird sad possible important better best easy here there what how why where when me him her them you one quite almost already even either both basically literally super due located based available free open closed supposed said considered known made used getting coming happening working looking".split())
LETS_AFTER = set("go do see get try say start book make talk hope just not be have take check find look move call meet change keep stick switch think order plan".split())


def restore(tokens):
    """[tokens] with the apostrophes people left out put back."""
    for i, token in enumerate(tokens):
        if token in LAZY:
            tokens[i] = LAZY[token]
            continue
        before = tokens[i - 1] if i else START
        after = tokens[i + 1] if i + 1 < len(tokens) else None
        opening = before == START or before in OPENERS
        if token == "ill" and before not in ILL_BEFORE:
            tokens[i] = "i'll"
        elif token == "id" and after in ID_AFTER:
            tokens[i] = "i'd"
        elif token == "were" and opening and after in WERE_AFTER:
            tokens[i] = "we're"
        elif token == "its" and after in ITS_AFTER:
            tokens[i] = "it's"
        elif token == "lets" and opening and after in LETS_AFTER:
            tokens[i] = "let's"
    return tokens


def sentences(text):
    """The words of each sentence of [text], in lower case."""
    for sentence in SENTENCE_END.split(text.replace("’", "'").lower()):
        tokens = WORD.findall(sentence)
        if tokens:
            yield restore(tokens)


def count(root):
    words = {group: Counter() for group in set(GROUPS.values())}
    pairs = defaultdict(Counter)
    for source, text, held_out in corpora.split(root):
        if held_out:
            continue
        weight = WEIGHTS[source]
        seen = words[GROUPS[source]]
        for tokens in sentences(text):
            previous = START
            for token in tokens:
                seen[token] += 1
                pairs[previous][token] += weight
                previous = token
    return {"words": words, "pairs": pairs}


def load(root):
    with open(os.path.join(root, "counts.pickle"), "rb") as f:
        return pickle.load(f)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    counts = count(sys.argv[1])
    with open(os.path.join(sys.argv[1], "counts.pickle"), "wb") as f:
        pickle.dump({"words": counts["words"], "pairs": {k: dict(v) for k, v in counts["pairs"].items()}}, f, protocol=4)
    for group, seen in counts["words"].items():
        print(f"{group}: {sum(seen.values())} words, {len(seen)} different")
    print(f"{sum(len(v) for v in counts['pairs'].values())} different pairs")
