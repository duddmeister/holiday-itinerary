# Lumen's typing simulator

A keyboard can't be tuned on a handful of examples: fixing one word breaks another.
This types whole sentences the way people's thumbs do and measures what comes out.

It is a small Gradle project of its own (not part of the app build) that compiles the
app's real engine, input logic and key layout from `app/src/main`, and replaces the few
Android classes they need (a clock, a message loop) with stand-ins.

## What it does

- **Typists** (`Typist.kt`): each tap lands a little off its key, roughly normally
  spread around a point slightly below the centre, as studies of thumb typing report;
  the odd tap is far sloppier; letters are missed, doubled and swapped, and the space
  bar is missed. Four typists differ in how much: `careful`, `normal`, `fast` and
  `drift` (whose taps lean right and low). `perfect` never misses: anything it gets
  wrong is the keyboard changing words typed right. By default typists never reach for
  shift or the apostrophe; `--careful-caps` makes them.
- **The phone** (`SimIme.kt`, `FakeEditor.kt`): a touch is looked up on the real layout,
  so a tap aimed at `m` can hit the full stop and one aimed at the space bar can hit
  `b`. Keys go through `InputLogic` into a text field that behaves as Android's do,
  reporting cursor moves back late.
- **The score** (`Score.kt`, `Main.kt`): what came out against what was meant, word by
  word: typed wrong and put right, left wrong, made into another word, or typed right
  and changed. `words.tsv` lists every word that went wrong, `commits.tsv` what the
  engine was offered for each word, `joins.tsv` every two words that were made one, and
  `scripts/` sorts them into kinds of mistake.
- **A month of use** (`--month N`): one phone types N sentences with learning on, and a
  fixed set of sentences is scored before and after, to show whether learning helps or
  harms.

## Running it

```sh
cd tools/typing-sim
gradle installDist test                 # builds it; runs the app's engine tests and the keyboard's own
./bench.sh mylabel /tmp/out             # the standard benchmark, on data/*.txt
./quick.sh mylabel /tmp/out             # messages only
build/install/typing-sim/bin/typing-sim --probe "to|he;I think|wjich^cxards"
gradle test -Dsim.probe="i belie_ve you;where r u <"    # what the whole keyboard makes of each
```

`--probe` asks the engine about single words. `-Dsim.probe` types on the whole keyboard,
as `src/test/kotlin/sim/KeyboardTest.kt` does for what the engine's tests can't see
(edits to text already written): each character is tapped squarely on its key, `_x` is
a tap on the space bar just under the key of `x`, and `<` is backspace.

`data/` holds sentences written for the benchmark (everyday messages, casual chat,
searches, and messages full of names and slang). They are never used to build the
dictionary. To measure on text other people typed as well (Reddit comments, messages to
a bank, texts), fetch it with `tools/fetch_corpora.sh DIR`, make sentence files with
`scripts/make_eval_sets.py DIR OUT`, and pass `OUT` as the third argument to
`bench.sh`. That text is not in this repository.

`scripts/breakdown.py`, `oracle.py`, `spaces.py` and `joins.py` read a run's output and
say what kinds of mistake are left, whether the engine had the right word among its
suggestions, how slips of the space bar were handled, and which of the words it put
together were really one.
