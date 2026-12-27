#!/usr/bin/env python3
"""
Take the medical terms with their readings from JMED-DICT mini (NAIST, https://sip3-d2.naist.jp/jmed-dict.html), one
term for a reading, in the form of prep/hard_words.py. Only the training with hints uses them; the input method does
not. shell/make_hard_words.sh runs this program.

Usage: prep/jmed_top1.py DIR > jmed.tsv
DIR holds DISEASE_mini.csv, MEDICATION_mini.csv, BODY_mini.csv and TEST_mini.csv.
"""

import csv, re, sys
csv.field_size_limit(10**9)
kana=re.compile(r'^[ぁ-ゖー]+$'); kanji=re.compile(r'[一-鿿㐀-䶿々]')
bad=re.compile(r'[\s　（）()［］\[\]、，,・/／]')
best={}
d=sys.argv[1]
for fi,name in enumerate(["DISEASE_mini.csv","MEDICATION_mini.csv","BODY_mini.csv","TEST_mini.csv"]):
    with open(f"{d}/{name}",encoding="utf-8-sig",newline="") as f:
        for row in csv.DictReader(f):
            s=(row.get("出現形") or "").strip(); y=(row.get("出現形よみ") or "").strip()
            if s in("","-1") or not kana.match(y) or not kanji.search(s) or len(s)<2: continue
            if re.search(r'[ぁ-ゖ]', s) or bad.search(s): continue
            try: rid=int(float(row.get("行ID") or 10**9))
            except ValueError: rid=10**9
            key=(rid,fi)
            if y not in best or key<best[y][0]: best[y]=(key,s)
for y,(k,s) in best.items(): print(f"{y}\t{s}\tmedical\tmedicine")
