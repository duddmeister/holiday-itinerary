#!/usr/bin/env python3
"""Builds Lumen's English dictionary assets from AOSP LatinIME word lists.

Input:  AOSP ".combined" word lists (optionally gzipped):
        dictionaries/en_US_wordlist.combined.gz and en_GB_wordlist.combined.gz
        from https://android.googlesource.com/platform/packages/inputmethods/LatinIME
        (Apache License 2.0).

Output: app/src/main/assets/dict/en_US.txt and en_GB.txt
            One entry per line: word<TAB>frequency[<TAB>flags]
            Sorted by UTF-16 code unit order so the app can build its trie in a
            single streaming pass. Frequency is AOSP's 0..255 log scale.
            Flags: "o" = possibly offensive (never offered as a suggestion).
        app/src/main/assets/dict/en_US_shortcuts.txt and en_GB_shortcuts.txt
            input<TAB>replacement<TAB>mode, taken from AOSP's shortcut entries.
            mode "a": the input is not a word, so it is auto-corrected.
            mode "s": the input is a real word, so the replacement is only
                      offered as a suggestion (e.g. "ill" -> "I'll").
        app/src/main/assets/dict/en_GB_predictions.txt
            The hand-written en_US_predictions.txt in British spelling.

English (UK) is the US list in British spelling rather than AOSP's en_GB list
as it stands: that has the British spellings, but it also leaves out everyday
words ("connections", "rigorous", "grams"). So the en_GB list adds the words the
US list lacks, and where one of those is the British spelling of a US word, the
American spelling makes way for it (see SPELLING_RULES and the lists after it).

Frequencies: AOSP's lists come from formal writing a decade old, so they undersell
everyday words ("app", "yeah", "okay") and oversell bookish ones. Given the text that
tools/fetch_corpora.sh downloads, counted by tools/lm_counts.py, a word moves to how
common it is in at least two of three kinds of text (people asking for things, people
chatting, prose), so that one kind's favourites (movie tickets) don't count; see
adjust_to_corpora. Run tools/build_bigrams.py afterwards.

Usage:  python3 tools/build_dictionary.py path/to/en_US_wordlist.combined.gz path/to/en_GB_wordlist.combined.gz \
            [path/to/corpora]
"""
import gzip
import math
import os
import sys
from collections import Counter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Real but rare words whose shortcut is what people nearly always mean.
ALWAYS_CORRECT = {"cant", "wont"}

# Everyday words newer than the AOSP list (chat, apps, brands), with frequencies
# on the same 0..255 scale. They are only added when missing.
EXTRA_WORDS = {
    "lol": 150, "omg": 130, "ok": 170, "btw": 110, "idk": 120, "tbh": 100, "imo": 90,
    "imho": 70, "brb": 90, "ttyl": 80, "lmao": 110, "lmfao": 70, "rofl": 60, "hahaha": 110,
    "hehe": 100, "thx": 100, "plz": 80, "u": 120, "ur": 100, "bc": 80, "cuz": 90, "nvm": 80,
    "jk": 90, "smh": 80, "fyi": 90, "irl": 70, "dm": 90, "dms": 70, "selfie": 110,
    "selfies": 90, "emojis": 100, "hashtag": 100, "hashtags": 80, "wifi": 120,
    "smartphones": 90, "TikTok": 110, "Uber": 110, "Lyft": 80, "Zoom": 120, "Venmo": 90,
    "Gmail": 100, "Reddit": 100, "Discord": 100, "Slack": 100, "Airbnb": 100,
    "ChatGPT": 100, "COVID": 120, "vax": 70, "livestream": 90, "unfollow": 80, "vlog": 80,
    "memes": 110, "gif": 100, "GIF": 90, "FaceTime": 100, "bluetooth": 120, "Siri": 90, "Bitcoin": 100,
    "crypto": 100, "NFT": 80, "bestie": 90, "besties": 70, "sus": 80, "woohoo": 90,
    "awww": 90, "aww": 100, "meh": 90, "mhm": 80, "hm": 90, "omw": 90, "tmrw": 80,
    "tmr": 60, "bday": 90, "gf": 80, "bff": 80, "hbd": 70, "lmk": 100, "np": 90, "ty": 100,
    "tysm": 80, "ily": 80, "wyd": 80, "hbu": 70, "wbu": 70, "idc": 80, "ikr": 80, "rn": 100,
    "ofc": 90, "vid": 90, "vids": 80,
    # Talking about the keyboard itself ("it autocorrected", not "it auto corrected").
    "autocorrected": 60, "autocorrecting": 55, "autocorrects": 45, "autocorrection": 60,
    "autocorrections": 35, "spellcheck": 60, "spellchecker": 40,
    # Apps, shops and slang newer than the list.
    "Wordle": 80, "Vinted": 80, "Depop": 70, "AirPods": 90, "Fortnite": 80, "Roblox": 80,
    "Klarna": 80, "Aldi": 100, "Lidl": 90, "rizz": 60, "delulu": 50, "situationship": 50,
    "ick": 60, "cringey": 60, "hangry": 70,
    # Names now given to many children that the list predates.
    "Jaxon": 60, "Kayden": 60, "Jayden": 70, "Nevaeh": 60, "Aaliyah": 70, "Zayn": 70,
    "Leilani": 60, "Arlo": 70,
    "nah": 120, "yea": 110, "ppl": 110, "rly": 70, "obv": 80, "obvs": 60, "iirc": 70,
    "convo": 90, "convos": 70, "lolol": 70, "lolz": 50, "hmu": 70, "ngl": 90, "istg": 60,
    "idek": 50, "imma": 90, "ima": 70, "tryna": 80, "finna": 60, "bruh": 100, "fam": 80,
    "lowkey": 90, "highkey": 60, "vibing": 70, "yeet": 50, "welp": 60, "ughh": 50,
    "hmmm": 70, "mmm": 70, "uhh": 60, "umm": 80, "ummm": 50, "ahh": 70, "ahhh": 50,
    "hahah": 60, "lmaoo": 70, "lmaooo": 50, "omgg": 40, "plss": 40, "thanx": 50, "nw": 60,
    "gn": 80, "gnight": 40, "tbf": 70, "tbt": 50, "ftw": 60, "smth": 80, "sth": 50,
    "atm": 90, "tmi": 60, "afk": 70, "gg": 80, "ez": 50, "txt": 80, "txting": 50,
    "insta": 80, "fb": 70, "tldr": 50, "srsly": 50, "cya": 80, "gtg": 70,
    "otw": 60, "wya": 70, "xoxo": 70, "xo": 60, "bae": 70, "hun": 70, "luv": 60,
    "aight": 70, "ight": 60, "alr": 60, "bcuz": 50, "kk": 80, "k": 80, "tyvm": 50,
    "ilysm": 50, "yh": 50, "dw": 50, "xd": 60, "mb": 60, "abt": 70, "res": 60,
}

# ("ik" and "gl" stay out: each is a slip away from "ok" or "go".)

# Everyday chat words that AOSP's list, built from formal writing, ranks as rare or
# flags by mistake: raised to at least this frequency, and offered again. Rare words
# can be taken for slips ("nope" for "hope"), so these need their real standing.
CHAT_WORDS = {
    "yeah": 140, "yep": 110, "yup": 100, "nope": 110, "haha": 120, "hehe": 100, "hmm": 100,
    "hah": 70, "pls": 110, "def": 80, "prob": 70, "probs": 60, "asap": 110, "cos": 70,
    "coz": 60, "hon": 70, "cmon": 70, "gonna": 120, "wanna": 115, "gotta": 100, "kinda": 110,
    "sorta": 80, "dunno": 90, "lemme": 90, "gimme": 80, "oof": 70, "yikes": 80, "okie": 60,
    "ugh": 90, "oops": 90, "whoops": 70, "yay": 100, "ooh": 80, "bro": 100, "sis": 80,
    "babe": 80, "aw": 100, "ya": 90, "ha": 90, "ow": 70, "hi": 130, "Hi": 120,
    # How people talk, not how they write reports.
    "okay": 150, "definitely": 140, "awesome": 130, "amazing": 135, "totally": 130,
    "seriously": 130, "basically": 125, "honestly": 125, "obviously": 125, "hopefully": 125,
    "brilliant": 125, "literally": 120, "annoying": 115, "ridiculous": 115, "gorgeous": 115,
    # Apps everyone names, which the list predates or undersells.
    "Instagram": 110, "WhatsApp": 110, "Spotify": 100, "Netflix": 100, "Facebook": 110,
    "Twitter": 100, "YouTube": 120, "Google": 120, "iPhone": 110, "Snapchat": 90,
    "Duolingo": 70, "Minecraft": 80, "autocorrect": 80,
}

# Words of English (UK) the lists lack or undersell: the shops, banks and chains people
# name every day ("at tesco" isn't "at fresco"), slang, and names, raised to at least
# this frequency. Lower-case typing finds them too ("tesco" becomes "Tesco").
BRITISH_WORDS = {
    "Tesco": 120, "Asda": 110, "Aldi": 110, "Lidl": 110, "Sainsbury's": 110, "Morrisons": 100,
    "Waitrose": 100, "Ocado": 80, "Primark": 100, "Greggs": 100, "Superdrug": 80, "Wilko": 70,
    "Poundland": 80, "Matalan": 70, "Halfords": 70, "Screwfix": 75, "Dunelm": 70,
    "Homebase": 70, "Nando's": 105, "Wetherspoons": 90, "Deliveroo": 100, "ASOS": 90,
    "Selfridges": 70, "Waterstones": 75, "Specsavers": 75, "Rightmove": 70, "Zoopla": 60,
    "Trainline": 70, "Monzo": 90, "Revolut": 90, "Barclays": 90, "Lloyds": 85,
    "innit": 100, "bruv": 80, "cuppa": 90, "brekkie": 70, "sesh": 70, "bevvy": 60,
    "bevvies": 50, "skint": 80, "minging": 60, "mandem": 50, "wagwan": 50, "deffo": 70,
    "defo": 70, "tomoz": 50, "brolly": 50, "sarnie": 60, "scran": 60, "bants": 70,
    "gobsmacked": 70, "summat": 50, "hiya": 90, "brill": 70, "roadman": 50, "tenner": 70,
    "fiver": 70, "knackered": 70, "chuffed": 70, "chippy": 60, "peckish": 55, "faff": 60,
    "faffing": 50, "grotty": 45, "naff": 55, "telly": 70, "footy": 75,
    "Isla": 80, "Aoife": 70, "Niamh": 70, "Saoirse": 60, "Oisin": 60, "Caoimhe": 50,
    "Ciara": 65, "Sinead": 60, "Grainne": 50, "Cillian": 60, "Eoin": 60, "Ffion": 55,
    "Gethin": 55, "Cerys": 60, "Bethan": 60, "Dafydd": 55,
}

# Contractions typed without the apostrophe, beyond those in AOSP's list. Where the
# typed form is a word too ("were"), the contraction is only offered, never forced.
EXTRA_SHORTCUTS = {
    "hes": "he's", "shes": "she's", "theyre": "they're", "theyll": "they'll", "theyve": "they've",
    "theyd": "they'd", "youll": "you'll", "youve": "you've", "youre": "you're", "whos": "who's",
    "weve": "we've", "werent": "weren't", "hasnt": "hasn't", "havent": "haven't", "hadnt": "hadn't",
    "doesnt": "doesn't", "didnt": "didn't", "isnt": "isn't", "wasnt": "wasn't", "wouldnt": "wouldn't",
    "couldnt": "couldn't", "shouldnt": "shouldn't", "wouldve": "would've", "couldve": "could've",
    "shouldve": "should've", "mightve": "might've", "mustve": "must've", "itll": "it'll",
    "thatll": "that'll", "theres": "there's", "thats": "that's", "mustnt": "mustn't",
    "neednt": "needn't", "shant": "shan't", "ive": "I've", "dont": "don't",
    "were": "we're", "wed": "we'd", "shell": "she'll", "hell": "he'll", "well": "we'll", "its": "it's",
    # Two words run together.
    "abit": "a bit", "alittle": "a little", "aswell": "as well", "atleast": "at least", "atall": "at all",
    "infact": "in fact", "incase": "in case", "infront": "in front", "inspite": "in spite",
    "eachother": "each other", "noone": "no one", "thankyou": "thank you", "ofcourse": "of course",
    "ontop": "on top", "everytime": "every time",
}

# Recognised, so never "corrected" into something else, but never offered either.
EXTRA_OFFENSIVE = {"wtf": 90, "stfu": 50, "ffs": 50, "fml": 50, "omfg": 40, "idgaf": 40, "tf": 50}
OUT_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "dict")

# British spellings and their American forms, as rules on whole words: a word in the
# en_GB list whose American form is in the US list, one of them missing from the
# other list, is the same word spelled two ways.
SPELLING_RULES = [
    ("our", "or"), ("ise", "ize"), ("ised", "ized"), ("ises", "izes"), ("ising", "izing"),
    ("isation", "ization"), ("isations", "izations"), ("iser", "izer"), ("isers", "izers"),
    ("yse", "yze"), ("ysed", "yzed"), ("yses", "yzes"), ("ysing", "yzing"),
    ("lled", "led"), ("lling", "ling"), ("ller", "ler"), ("llers", "lers"),
    ("tre", "ter"), ("tres", "ters"), ("tred", "tered"), ("ogue", "og"), ("ogues", "ogs"),
    ("ence", "ense"), ("ences", "enses"), ("grey", "gray"),
]

# Words the rules would pair that are different words.
NOT_SPELLINGS = {("bourn", "born"), ("licenced", "licensed")}

# American forms British English uses too: they stay, ranked under the British one.
# (A program runs on a computer, a meter measures gas, and to license is the verb.)
KEEP_AMERICAN = {
    "program", "programs", "meter", "meters", "micrometer", "micrometers", "license", "licenses",
    "dialog", "dialogs", "analog",
}

# Pairs British English has both of, the second first: (American, British).
BRITISH_FIRST = [
    ("mom", "mum"), ("moms", "mums"), ("math", "maths"), ("cozy", "cosy"), ("fulfill", "fulfil"),
    ("enroll", "enrol"), ("enrollment", "enrolment"), ("skillful", "skilful"), ("willful", "wilful"),
    ("installment", "instalment"), ("airplane", "aeroplane"), ("airplanes", "aeroplanes"),
    ("pajamas", "pyjamas"), ("aluminum", "aluminium"), ("jewelry", "jewellery"), ("plow", "plough"),
    ("mustache", "moustache"), ("donut", "doughnut"), ("donuts", "doughnuts"),
    ("skeptical", "sceptical"), ("skeptic", "sceptic"), ("skepticism", "scepticism"),
    ("mold", "mould"), ("molds", "moulds"), ("moldy", "mouldy"), ("program", "programme"),
    ("programs", "programmes"), ("judgment", "judgement"), ("judgments", "judgements"),
    ("pediatric", "paediatric"), ("anesthetic", "anaesthetic"), ("tire", "tyre"),
    ("tires", "tyres"), ("curb", "kerb"), ("aging", "ageing"), ("labeled", "labelled"),
    ("labeling", "labelling"), ("signaled", "signalled"), ("signaling", "signalling"),
    ("fueled", "fuelled"), ("fueling", "fuelling"), ("counseling", "counselling"), ("grueling", "gruelling"),
]

# How far below its British form an American spelling that stays is ranked.
BRITISH_LEAD = 15


def parse_attrs(line):
    attrs = {}
    for part in line.strip().split(","):
        if "=" in part:
            key, value = part.split("=", 1)
            attrs[key] = value
    return attrs


def utf16_key(s):
    return s.encode("utf-16-be")


def read_list(path):
    """An AOSP word list: its locale, {word: (frequency, offensive)} and shortcuts."""
    opener = gzip.open if path.endswith(".gz") else open
    words = {}
    shortcuts = []
    current = None
    locale = None
    with opener(path, "rt", encoding="utf-8") as f:
        for raw in f:
            if raw.startswith("dictionary="):
                locale = parse_attrs(raw).get("locale")
            elif raw.startswith(" word="):
                attrs = parse_attrs(raw)
                word = attrs["word"]
                current = attrs
                if attrs.get("not_a_word") == "true":
                    continue
                if any(ch in word for ch in "\t\n\r"):
                    continue
                freq = max(0, min(255, int(attrs.get("f", "0"))))
                offensive = attrs.get("possibly_offensive") == "true" or "offensive" in attrs.get("flags", "")
                previous = words.get(word)
                if previous is None or previous[0] < freq:
                    words[word] = (freq, offensive)
            elif raw.startswith("  shortcut=") and current is not None:
                attrs = parse_attrs(raw)
                # AOSP also whitelists some real words ("hid" -> "his"); those stay
                # suggestions so that deliberately typed words are never replaced.
                auto = (
                    current.get("not_a_word") == "true"
                    or "nonword" in current.get("flags", "")
                    or current["word"] in ALWAYS_CORRECT
                )
                mode = "a" if auto else "s"
                shortcuts.append((current["word"], attrs["shortcut"], mode))
    for word, freq in EXTRA_WORDS.items():
        words.setdefault(word, (freq, False))
    for word, freq in CHAT_WORDS.items():
        words[word] = (max(words.get(word, (0, False))[0], freq), False)
    for word, freq in EXTRA_OFFENSIVE.items():
        words.setdefault(word, (freq, True))
    have = {source for source, _, _ in shortcuts}
    for source, replacement in EXTRA_SHORTCUTS.items():
        if source not in have:
            shortcuts.append((source, replacement, "s" if source in words else "a"))
    return locale, words, shortcuts


# The lists' frequencies rise by about this much each time a word is twice as common: so a
# word seen [count] times in [total] sits at about 255 + POINTS_PER_BIT * log2(count / total).
POINTS_PER_BIT = 8.6
# A word rises at most this far towards where everyday text puts it, and falls at most this
# far when everyday text of every kind has less of it than the list says.
CORPUS_RISE = 70
CORPUS_FALL = 15
# A word has to turn up this often in two kinds of text to rise.
CORPUS_MIN_COUNT = 3


def frequency_of(count, total):
    """Where [count] uses in [total] words puts a word on the lists' scale."""
    return 255 + POINTS_PER_BIT * math.log2((count + 0.5) / total)


def adjust_to_corpora(words, other, counts):
    """Moves frequencies in [words] toward how common the words are in everyday text."""
    from build_bigrams import respellings  # it imports this module
    vocab = {word.lower(): word.lower() for word in words}
    respelled = respellings(vocab, {word.lower(): word.lower() for word in other})
    seen = {}
    totals = {}
    for kind, tokens in counts["words"].items():
        totals[kind] = sum(tokens.values())
        mine = seen[kind] = Counter()
        for token, n in tokens.items():
            word = vocab.get(token) or respelled.get(token)
            if word is not None:
                mine[word] += n
    # Counts can't tell "will" from "Will": they go to whichever the list has as commoner.
    # "I'm" and the like have their capital only for "I".
    listed = {}
    for word, (freq, _) in words.items():
        key = word.lower()
        if key not in listed or freq > words[listed[key]][0]:
            listed[key] = word
    moved = 0
    for key, word in listed.items():
        freq, offensive = words[word]
        if freq <= 0 or word in CHAT_WORDS or word in EXTRA_WORDS or word in BRITISH_WORDS:
            continue
        sightings = sorted(seen[kind][key] for kind in totals)
        low, middle, high = sorted(frequency_of(seen[kind][key], totals[kind]) for kind in totals)
        if middle > freq + 2 and sightings[1] >= CORPUS_MIN_COUNT:
            target = min(middle, freq + CORPUS_RISE)
        elif high < freq - 2 * CORPUS_FALL:
            target = freq - CORPUS_FALL
        else:
            continue
        words[word] = (max(1, min(255, round(target))), offensive)
        moved += 1
    return moved


def american_forms(word):
    """Every way SPELLING_RULES can respell [word] in American."""
    forms = set()
    for british, american in SPELLING_RULES:
        i = word.find(british)
        while i >= 0:
            forms.add(word[:i] + american + word[i + len(british):])
            i = word.find(british, i + 1)
    return forms


def british(us, gb):
    """English (UK) words, and {American: British} for the spellings that changed."""
    words = dict(us)
    for word, entry in gb.items():
        words.setdefault(word, entry)
    respelled = {}
    for word in sorted(gb):
        if not word.islower():
            continue
        for american in sorted(american_forms(word)):
            # A regional pair: one of the two is missing from the other list
            # (unlike "four" and "for", both everywhere).
            regional = word not in us or american not in gb
            if american in us and regional and (word, american) not in NOT_SPELLINGS:
                respelled[american] = word
    for american, word in BRITISH_FIRST:
        if american in words and word in words:
            respelled[american] = word
    both = KEEP_AMERICAN | {american for american, _ in BRITISH_FIRST}
    for american, word in respelled.items():
        freq = max(words[american][0], words[word][0])
        words[word] = (freq, words[word][1])
        if american in both:
            words[american] = (min(words[american][0], max(0, freq - BRITISH_LEAD)), words[american][1])
        else:
            del words[american]
    return words, respelled


def write_dictionary(locale, words, shortcuts):
    os.makedirs(OUT_DIR, exist_ok=True)
    with open(os.path.join(OUT_DIR, f"{locale}.txt"), "w", encoding="utf-8", newline="\n") as out:
        for word in sorted(words, key=utf16_key):
            freq, offensive = words[word]
            out.write(f"{word}\t{freq}\to\n" if offensive else f"{word}\t{freq}\n")
    with open(os.path.join(OUT_DIR, f"{locale}_shortcuts.txt"), "w", encoding="utf-8", newline="\n") as out:
        for source, replacement, mode in sorted(set(shortcuts)):
            out.write(f"{source}\t{replacement}\t{mode}\n")
    print(f"{locale}: {len(words)} words, {len(shortcuts)} shortcuts written to {OUT_DIR}")


def write_british_predictions(respelled):
    """en_US_predictions.txt with every word in British spelling."""
    def respell(token):
        word = respelled.get(token.lower())
        if word is None:
            return token
        return word[0].upper() + word[1:] if token[0].isupper() else word

    source = os.path.join(OUT_DIR, "en_US_predictions.txt")
    with open(source, encoding="utf-8") as f, \
            open(os.path.join(OUT_DIR, "en_GB_predictions.txt"), "w", encoding="utf-8", newline="\n") as out:
        for line in f:
            if line.startswith("#"):
                out.write(line.replace("for English.", "for English (UK), from en_US_predictions.txt."))
                continue
            out.write("\t".join(" ".join(respell(t) for t in part.split(" ")) for part in line.rstrip("\n").split("\t")) + "\n")


def main(us_path, gb_path, corpora=None):
    _, us, us_shortcuts = read_list(us_path)
    _, gb, gb_shortcuts = read_list(gb_path)
    if corpora:
        import lm_counts
        counts = lm_counts.load(corpora)
        moved = adjust_to_corpora(us, gb, counts), adjust_to_corpora(gb, us, counts)
        print(f"Frequencies moved toward everyday text: {moved[0]} (en_US list), {moved[1]} (en_GB list)")
    write_dictionary("en_US", us, us_shortcuts)
    words, respelled = british(us, gb)
    for word, freq in BRITISH_WORDS.items():
        words[word] = (max(words.get(word, (0, False))[0], freq), False)
    write_dictionary("en_GB", words, gb_shortcuts)
    write_british_predictions(respelled)
    print(f"en_GB: {len(respelled)} American spellings ranked under or replaced by British ones")


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    main(*sys.argv[1:])
