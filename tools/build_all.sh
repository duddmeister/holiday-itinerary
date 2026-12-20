#!/usr/bin/env bash
# Rebuilds the dictionaries and word pairs from scratch: tools/build_all.sh path/to/corpora
# (run tools/fetch_corpora.sh first; add "count" to recount the text after changing tools/lm_counts.py)
set -euo pipefail
root="${1:?usage: build_all.sh path/to/corpora [count]}"
here="$(dirname "$0")"
if [ "${2:-}" = count ] || [ ! -f "$root/counts.pickle" ]; then python3 "$here/lm_counts.py" "$root"; fi
python3 "$here/build_dictionary.py" "$root/aosp/en_US_wordlist.combined.gz" "$root/aosp/en_GB_wordlist.combined.gz" "$root"
python3 "$here/build_bigrams.py" "$root"
