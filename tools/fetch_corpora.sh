#!/usr/bin/env bash
# Downloads the openly licensed English text that tools/build_lm.py and the typing
# benchmark (tools/typing-sim) read, into the directory given (about 1.3 GB).
#
#   tools/fetch_corpora.sh path/to/corpora
#
# Language model sources (see THIRD_PARTY_NOTICES.md for licences):
#   taskmaster/     Taskmaster-1, -2, -3 dialogs, Google LLC (CC BY 4.0)
#   topical-chat/   Topical-Chat conversations, Amazon (CDLA-Sharing-1.0)
#   multiwoz/       MultiWOZ 2.2 dialogs (MIT)
#   sgd/            Schema-Guided Dialogue, Google LLC (CC BY-SA 4.0)
#   common-voice/   Common Voice sentence collection, Mozilla (CC0)
# Evaluation only (never built into the app):
#   eval/           GoEmotions (Reddit comments), CLINC150 and Banking77 (queries),
#                   query-wellformedness (searches), SMS Spam Collection (texts)
set -euo pipefail
out="${1:?usage: fetch_corpora.sh path/to/corpora}"
raw=https://raw.githubusercontent.com
list=$(mktemp)
add() { echo "$1 $2" >> "$list"; }

tm=$raw/google-research-datasets/Taskmaster/master
add taskmaster/tm1-self.json $tm/TM-1-2019/self-dialogs.json
add taskmaster/tm1-woz.json $tm/TM-1-2019/woz-dialogs.json
for f in flights food-ordering hotels movies music restaurant-search sports; do add taskmaster/tm2-$f.json $tm/TM-2-2020/data/$f.json; done
for i in $(seq -w 0 19); do add taskmaster/tm3-$i.json $tm/TM-3-2020/data/data_$i.json; done
for f in train valid_freq valid_rare test_freq test_rare; do add topical-chat/$f.json $raw/alexa/Topical-Chat/master/conversations/$f.json; done
mw=$raw/budzianowski/multiwoz/master/data/MultiWOZ_2.2
for i in $(seq -w 1 17); do add multiwoz/train-$i.json $mw/train/dialogues_0$i.json; done
for i in 1 2; do add multiwoz/dev-$i.json $mw/dev/dialogues_00$i.json; add multiwoz/test-$i.json $mw/test/dialogues_00$i.json; done
sgd=$raw/google-research-datasets/dstc8-schema-guided-dialogue/master
for i in $(seq -f %03g 1 127); do add sgd/train-$i.json $sgd/train/dialogues_$i.json; done
for i in $(seq -f %03g 1 20); do add sgd/dev-$i.json $sgd/dev/dialogues_$i.json; done
for i in $(seq -f %03g 1 34); do add sgd/test-$i.json $sgd/test/dialogues_$i.json; done
cv=$raw/common-voice/common-voice/main/server/data/en
add common-voice/sentence-collector.txt $cv/sentence-collector.txt
add common-voice/wiki.en.txt $cv/wiki.en.txt
ge=$raw/google-research/google-research/master/goemotions/data
for f in train dev test; do add eval/goemotions-$f.tsv $ge/$f.tsv; done
add eval/clinc.json $raw/clinc/oos-eval/master/data/data_full.json
add eval/banking-train.csv $raw/PolyAI-LDN/task-specific-datasets/master/banking_data/train.csv
add eval/banking-test.csv $raw/PolyAI-LDN/task-specific-datasets/master/banking_data/test.csv
for f in train dev test; do add eval/queries-$f.tsv $raw/google-research-datasets/query-wellformedness/master/$f.tsv; done
add eval/sms.tsv $raw/justmarkham/pycon-2016-tutorial/master/data/sms.tsv
# The word lists the dictionaries start from (AOSP LatinIME, Apache 2.0), from LineageOS's copy.
aosp=$raw/LineageOS/android_packages_inputmethods_LatinIME/lineage-21.0/dictionaries
for l in en_US en_GB; do add aosp/${l}_wordlist.combined.gz $aosp/${l}_wordlist.combined.gz; done

fetch() {
    local path="$1" url="$2"
    mkdir -p "$(dirname "$out/$path")"
    [ -s "$out/$path" ] && return 0
    for attempt in 1 2 3 4; do
        if curl -fsSL --retry 2 -m 600 -o "$out/$path.part" "$url"; then mv "$out/$path.part" "$out/$path"; return 0; fi
        sleep $((attempt * 3))
    done
    echo "FAILED $path" >&2
}
export -f fetch; export out
xargs -P 4 -n 2 bash -c 'fetch "$0" "$1"' < "$list"
rm -f "$list"
du -sh "$out"/* | sed 's/^/  /'
