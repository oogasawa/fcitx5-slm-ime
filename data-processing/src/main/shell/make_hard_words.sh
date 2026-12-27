#!/bin/sh
# Makes the table of hard words (reading TAB word TAB kind [TAB field]) that the training with hints takes its hints from.
#
# Only the training with hints needs this table, and it is made anew for each training. The input method does not read
# it, no package holds it, and it is not to be loaded into the user dictionary: hints work with a small dictionary of
# the user's own words. The table is experimental, and is not a dictionary of a special field.
#
# Do not publish the table. The page of JMED-DICT mini names no licence; its card on Hugging Face says CC BY 4.0, but
# also says that the rights of the sources have to be checked with their makers before the data is redistributed.
#
# Usage: make_hard_words.sh --jmed-dir DIR [--jmdict FILE] --out FILE
#   --jmed-dir DIR  directory with DISEASE_mini.csv, MEDICATION_mini.csv, BODY_mini.csv and TEST_mini.csv, obtained
#                   with the form "JMED-DICT mini data download" on https://sip3-d2.naist.jp/jmed-dict.html
#   --jmdict FILE   JMdict_e (XML, or .gz); fetched from the EDRDG server when it is not given
#   --out FILE      the table to write
#
# Sources: JMdict (CC BY-SA 4.0, EDRDG, https://www.edrdg.org/edrdg/licence.html) and JMED-DICT mini (Nagai et al.,
# Journal of Natural Language Processing 33(1), 2026, https://doi.org/10.5715/jnlp.33.3).
set -eu

JMDICT_URL=http://ftp.edrdg.org/pub/Nihongo/JMdict_e.gz

usage() {
    sed -n '2,/^set -eu/p' "$0" | sed -e '$d' -e 's/^# \{0,1\}//' >&2
    exit "${1:-2}"
}

prep=$(cd "$(dirname "$0")/../python/prep" && pwd)
jmed_dir=""; jmdict=""; out=""
while [ $# -gt 0 ]; do
    case "$1" in
        --jmed-dir) jmed_dir="${2:?}"; shift 2 ;;
        --jmdict) jmdict="${2:?}"; shift 2 ;;
        --out) out="${2:?}"; shift 2 ;;
        -h|--help) usage 0 ;;
        *) echo "unknown argument: $1" >&2; usage ;;
    esac
done
[ -n "$jmed_dir" ] && [ -n "$out" ] || usage
for f in DISEASE_mini.csv MEDICATION_mini.csv BODY_mini.csv TEST_mini.csv; do
    [ -r "$jmed_dir/$f" ] || { echo "error: $jmed_dir/$f is not readable" >&2; exit 1; }
done

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
if [ -z "$jmdict" ]; then
    jmdict="$work/JMdict_e.gz"
    curl -fL --retry 3 -o "$jmdict" "$JMDICT_URL"
fi

# No pipe after python3: sh would not see its failure
python3 -I "$prep/hard_words.py" --keep-compounds "$jmdict" > "$work/jmdict.tsv"
python3 -I "$prep/jmed_top1.py" "$jmed_dir" > "$work/jmed.tsv"
for f in jmdict.tsv jmed.tsv; do
    [ -s "$work/$f" ] || { echo "error: no words in $f" >&2; exit 1; }
done
# Of equal pairs of a reading and a word, the first is kept
cut -f1-3 "$work/jmdict.tsv" | cat - "$work/jmed.tsv" | awk -F'\t' '!seen[$1 FS $2]++' > "$work/table.tsv"
cp "$work/table.tsv" "$out"
echo "$out: $(wc -l < "$out") rows"
