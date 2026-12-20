#!/usr/bin/env bash
# The standard benchmark: bench.sh LABEL OUT_DIR [EVAL_DIR]
#   messages typed by four kinds of typist, searches, and a typist who never misses
#   (anything that one gets wrong is the keyboard breaking words typed right).
# EVAL_DIR holds the sets made by scripts/make_eval_sets.py (optional).
set -euo pipefail
cd "$(dirname "$0")"
label="$1"; out="$2/$label"; ev="${3:-}"
mine="everyday=data/everyday.txt chat=data/chat.txt names=data/names.txt"
theirs=""
if [ -n "$ev" ]; then for s in reddit banking assistant sms topical; do theirs="$theirs $s=$ev/$s.txt"; done; fi
${GRADLE:-gradle} -q installDist > /dev/null 2>&1 || { echo "build failed"; exit 1; }
run() { build/install/typing-sim/bin/typing-sim "$@" > /dev/null 2>&1 || echo "run failed: $*"; }
run --limit 300 --out "$out/msg" $mine $theirs
run --limit 300 --careful-caps --out "$out/careful" $mine
run --limit 300 --field search --out "$out/search" searches=data/searches.txt
run --limit 300 --profiles perfect --careful-caps --out "$out/perfect" $mine $theirs
run --limit 300 --profiles perfect --out "$out/perfect-lazy" $mine
run --limit 300 --profiles perfect --careful-caps --field search --out "$out/perfect-search" searches=data/searches.txt
{
  echo "== $label"
  echo "messages, by typist (all sets):"; grep "^ALL" "$out/msg/report.txt" | cut -c12-150
  echo "messages, by set (all typists):"
  awk -F'\t' 'NR>1 && $1!="ALL" {w[$1]+=$3; raw[$1]+=$3*$4; e[$1]+=$3*$5; l[$1]+=$3*$6} END {for (c in w) printf "  %-10s words %6d  typed wrong %5.2f%%  still wrong %5.2f%% (loose %5.2f%%)\n", c, w[c], raw[c]/w[c], e[c]/w[c], l[c]/w[c]}' "$out/msg/summary.tsv" | sort
  echo "our own messages, typists who use shift and apostrophes:"; grep "^ALL" "$out/careful/report.txt" | cut -c12-150
  echo "searches:"; grep "^ALL" "$out/search/report.txt" | cut -c12-150
  echo "typed perfectly, with shift and apostrophes (by set):"; grep "perfect" "$out/perfect/report.txt" | cut -c1-118
  echo "typed perfectly, without shift or apostrophes (our own messages):"; grep "^ALL *all" "$out/perfect-lazy/report.txt" | cut -c21-200
  echo "typed perfectly, searches:"; grep "^ALL *all" "$out/perfect-search/report.txt" | cut -c21-200
} | tee "$out/summary.txt"
