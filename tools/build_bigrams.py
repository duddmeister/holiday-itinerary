#!/usr/bin/env python3
"""Builds Lumen's word-pair model: how much likelier a word is after another.

Input: the counts tools/lm_counts.py makes of the openly licensed English text that
tools/fetch_corpora.sh downloads (see tools/corpora.py for what each source is): people
asking an assistant for things, two people chatting, and short sentences written to be
read aloud. About 30 million words. Run tools/build_dictionary.py first: scores are
measured against its frequencies.

Output: app/src/main/assets/dict/en_US_bigrams.txt and en_GB_bigrams.txt
  Lines starting "#" are comments. Then one line per first word:
      word<TAB>others<TAB>seen<TAB>next score next score ...
  A score is how much likelier the next word is after the first than its frequency in
  the dictionary says: log2(P(next | word) / P(next)), in half bits.
  "others" is that score for a next word not listed: what the listed ones leave, shared
  out by how common words are. A common word that never followed the first, though the
  first was seen often enough for it to have, gets less than "others": "seen" is log2 of
  how often the first word was seen, in half bits, and an unlisted word is taken to have
  followed it fewer than UNLISTED times (see WordPairs.kt).
  "<s>" stands for the start of a sentence. Words are lower case and spelt as in
  that locale's dictionary.

Usage:  python3 tools/build_bigrams.py path/to/corpora
"""
import math
import os
import sys
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_dictionary import POINTS_PER_BIT, american_forms  # noqa: E402
import lm_counts  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DICT_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "dict")

START = "<s>"
DISCOUNT = 0.75
# A first word needs this much text after it to have a line...
MIN_FIRST = 30.0
# ...and a pair has to have been seen this often to be listed (WordPairs.kt takes an
# unlisted pair to have been seen less), and to say something its line's "others" doesn't.
UNLISTED = 3.0
MAX_PER_WORD = 4000
# Scores are kept within these bounds, in half bits.
LOWEST, HIGHEST = -24, 30


def vocabulary(locale):
    """{lower-case word: its frequency} for every word in the locale's dictionary (the commonest spelling's)."""
    words = {}
    with open(os.path.join(DICT_DIR, f"{locale}.txt"), encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or "\t" not in line:
                continue
            fields = line.rstrip("\n").split("\t")
            word = fields[0].lower()
            words[word] = max(words.get(word, 0), int(fields[1]))
    return words


def respellings(vocab, other):
    """Words of the other spelling that this dictionary spells another way."""
    out = {}
    for word in vocab:
        for form in american_forms(word):
            if form not in vocab and form in other:
                out[form] = word
    for word in other:
        if word in vocab:
            continue
        for form in american_forms(word):
            if form in vocab:
                out[word] = form
    return out


def count(counts, vocab, respelled):
    """{first: {next: count}} over the dictionary's words, and how often each first word was seen at all."""
    pairs = defaultdict(Counter)
    seen = Counter()
    for first, nexts in counts["pairs"].items():
        word = first if first == START else vocab_word(first, vocab, respelled)
        total = sum(nexts.values())
        if word is None:
            continue
        seen[word] += total
        mine = pairs[word]
        for token, n in nexts.items():
            following = vocab_word(token, vocab, respelled)
            if following is not None:
                mine[following] += n
    return pairs, seen


def vocab_word(token, vocab, respelled):
    return token if token in vocab else respelled.get(token)


def half_bits(x):
    return max(LOWEST, min(HIGHEST, round(2 * math.log2(x))))


def write(locale, vocab, pairs, seen, sizes):
    def p(word):
        return 2 ** ((vocab[word] - 255) / POINTS_PER_BIT)
    everything = sum(p(word) for word in vocab if vocab[word] > 0)
    lines = []
    entries = 0
    for first in sorted(pairs):
        nexts = pairs[first]
        after = seen[first]
        if after < MIN_FIRST:
            continue
        reach = round(2 * math.log2(after))
        scored = []
        given = 0.0
        alone = 0.0
        for word, c in nexts.most_common():
            if c < UNLISTED:
                break
            if vocab[word] <= 0:
                continue
            q = (c - DISCOUNT) / after
            given += q
            alone += p(word)
            scored.append((word, half_bits(q / p(word))))
        left = DISCOUNT * len(nexts) / after
        others = half_bits(max(1e-6, min(1.0 - given, left)) / max(1e-6, everything - alone))
        listed = []
        for word, score in scored:
            # What WordPairs.kt would make of the pair if it weren't listed.
            unlisted = min(others, round(2 * (math.log2(UNLISTED) - math.log2(after * p(word)))))
            if abs(score - max(LOWEST, unlisted)) >= 2:
                listed.append(f"{word} {score}")
            if len(listed) == MAX_PER_WORD:
                break
        entries += len(listed)
        lines.append(f"{first}\t{others}\t{reach}\t{' '.join(listed)}")
    path = os.path.join(DICT_DIR, f"{locale}_bigrams.txt")
    with open(path, "w", encoding="utf-8", newline="\n") as out:
        out.write("# Lumen word pairs for English. Built by tools/build_bigrams.py from Taskmaster (CC BY 4.0,\n")
        out.write("# Google LLC), Topical-Chat (CDLA-Sharing-1.0, Amazon), MultiWOZ (MIT) and Common Voice (CC0).\n")
        out.write("# word<TAB>others<TAB>seen<TAB>next score ...; scores are log2(P(next|word)/P(next)) in half bits.\n")
        out.write("\n".join(lines) + "\n")
    sizes[locale] = (len(lines), entries, os.path.getsize(path))


def main(root):
    counts = lm_counts.load(root)
    us = vocabulary("en_US")
    gb = vocabulary("en_GB")
    sizes = {}
    for locale, vocab, other in (("en_US", us, gb), ("en_GB", gb, us)):
        pairs, seen = count(counts, vocab, respellings(vocab, other))
        write(locale, vocab, pairs, seen, sizes)
    for locale, (words, entries, size) in sizes.items():
        print(f"{locale}: {words} first words, {entries} pairs, {size // 1024} KB")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
