# Select whole pages (runs of neighbouring sentences) of the new FineWeb-2 chunks so that every band of the length of the
# reading is expected to have TARGET rows. Expected rows per sentence by the length of its text come from the old pairs
# (run_u1, FineWeb part) cut by the same function (cut_of) as build_dataset_g.py. Pages with a sentence whose text is in
# the pairs of units 1 and 2 are dropped.
import sys, os, glob, hashlib, collections, random, json
sys.path.insert(0, os.path.expanduser("~/works/kana-kanji-ime/run_ctx6b/prep"))
sys.path.insert(0, os.path.expanduser("~/works/kana-kanji-ime"))
import build_dataset_g as g
TARGET = int(sys.argv[1]) if len(sys.argv) > 1 else 650
B = [(20,29),(30,39),(40,49),(50,59),(60,10**9)]
def band(n):
    for i,(a,b) in enumerate(B):
        if a <= n <= b: return i
def bucket(n): return min(n // 5, 20)
# 1. P[bucket][band] from the old pairs
cnt = collections.Counter(); hit = collections.defaultdict(lambda: [0]*5)
for f in sorted(glob.glob("sim/pairs/fw_*_pairs.tsv")):
    name = os.path.basename(f)
    for idx,(reading,kanji,page,skip) in enumerate(g.rows_of(f)):
        if skip: continue
        r, k = reading.split("|"), kanji.split("|")
        s, e = g.cut_of(name, idx, r, k)
        rl = len(g.to_hiragana("".join(r[s:e])))
        b = bucket(len(kanji.replace("|","")))
        cnt[b] += 1
        i = band(rl)
        if i is not None: hit[b][i] += 1
P = {b: [hit[b][i]/cnt[b] for i in range(5)] for b in cnt}
json.dump({str(b): P[b] for b in P}, open("select_P.json","w"))
# 2. the pages of the new chunks
def h(s): return hashlib.md5(s.encode("utf-8")).digest()[:8]
train = set()
for d in ("run_u1/pairs", "run_u12/clean2"):
    d = os.path.expanduser("~/works/kana-kanji-ime/" + d)
    for f in os.listdir(d):
        if f.endswith("_pairs.tsv"):
            with open(os.path.join(d,f), encoding="utf-8") as fh:
                next(fh)
                for line in fh:
                    p = line.split("\t")
                    if len(p) > 1: train.add(h(p[1].replace("|","")))
pages = []; dropped = 0
for f in sorted(glob.glob("newfw/fw_*.tsv")):
    cur = {}
    with open(f, encoding="utf-8") as fh:
        next(fh)
        for line in fh:
            c = line.rstrip("\n").split("\t"); cur.setdefault(c[2], []).append(c[1])
    for pg, ss in cur.items():
        if any(h(s) in train for s in ss): dropped += 1; continue
        pages.append((os.path.basename(f), pg, ss))
print("pages", len(pages), "dropped for text in u1/u2:", dropped)
def yield_of(ss):
    y = [0.0]*5
    for s in ss:
        p = P.get(bucket(len(s)))
        if p:
            for i in range(5): y[i] += p[i]
    return y
random.Random(5).shuffle(pages)
Y = [yield_of(p[2]) for p in pages]
tot = [0.0]*5; chosen = []; order = sorted(range(len(pages)), key=lambda i: -(Y[i][4] + Y[i][3]*0.5) / len(pages[i][2]))
for i in order:
    if all(t >= TARGET for t in tot): break
    # take pages by richness in the long bands until all bands reach the target
    chosen.append(i)
    for b in range(5): tot[b] += Y[i][b]
print("chosen pages", len(chosen), "sentences", sum(len(pages[i][2]) for i in chosen))
print("expected rows per band", [round(t) for t in tot])
with open("select_pages.tsv","w",encoding="utf-8") as w:
    w.write("chunk\tpage\tsentences\n")
    for i in sorted(chosen): w.write(f"{pages[i][0]}\t{pages[i][1]}\t{len(pages[i][2])}\n")
