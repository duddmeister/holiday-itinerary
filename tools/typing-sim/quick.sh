#!/usr/bin/env bash
# A quicker check than bench.sh: quick.sh LABEL OUT_DIR [EVAL_DIR] — messages only.
set -euo pipefail
cd "$(dirname "$0")"
label="$1"; out="$2/$label"; ev="${3:-}"
sets="everyday=data/everyday.txt chat=data/chat.txt names=data/names.txt"
if [ -n "$ev" ]; then for s in reddit banking assistant sms topical; do sets="$sets $s=$ev/$s.txt"; done; fi
# SIM_BUILD=0 skips rebuilding (to run several settings side by side); JAVA_OPTS reaches the simulator.
if [ "${SIM_BUILD:-1}" = 1 ]; then ${GRADLE:-gradle} -q installDist > /dev/null 2>&1 || { echo "build failed"; exit 1; }; fi
build/install/typing-sim/bin/typing-sim --limit ${SIM_LIMIT:-300} --out "$out/msg" $sets > /dev/null 2>&1 || { echo "run failed"; exit 1; }
echo "== $label"; grep "^ALL" "$out/msg/report.txt" | cut -c12-142
