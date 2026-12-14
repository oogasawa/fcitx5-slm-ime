# Generates the input of the select-pages test: sim/pairs, newfw and the pair directories of units 1 and 2.
# Run: python3 gen_select.py OUT_DIR     (OUT_DIR gets sim/pairs, newfw, run_u1/pairs, run_u12/clean2)
import os, random, sys
out = sys.argv[1]
rnd = random.Random(11)
K = "山川田中小大上下左右東西南北春夏秋冬朝昼夜星月日火水木金土花鳥風雲雨雪石林森海空道町村国人子男女父母兄弟友先生学校"
H = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"
KT = "ァアィイゥウェエォオカガキギクグケゲコゴサザシジスズセゼソゾタダチヂッツヅテデトドナニヌネノハバパヒビピフブプヘベペホボポマミムメモャヤュユョヨラリルレロヮワヰヱヲンヴヵヶー"
def bun():
    k = "".join(rnd.choice(K) for _ in range(rnd.randint(1, 3))) + "".join(rnd.choice(H) for _ in range(rnd.randint(0, 2)))
    r = "".join(rnd.choice(H) for _ in range(rnd.randint(2, 8)))
    if rnd.random() < 0.15: r = "".join(rnd.choice(KT) for _ in range(rnd.randint(2, 6)))
    return r, k
def sent():
    bs = [bun() for _ in range(rnd.randint(2, 20))]
    return "|".join(b[0] for b in bs), "|".join(b[1] for b in bs), bs
def row(page):
    r, k, bs = sent()
    t = rnd.random()
    if t < 0.1:   # different numbers of bunsetsu
        r = r + "|" + "ほげ"
    pad = "　" if rnd.random() < 0.1 else ""
    cols = [pad + r + pad, k + (" " if rnd.random() < 0.05 else ""), str(page), "fw"]
    if rnd.random() < 0.1: cols.append("skip")
    return "\t".join(cols), k
def w(path, lines, nl="\n"):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        for l in lines: f.write(l + nl)
for fi in range(3):
    lines = ["hiragana\tkanji\tpage\tsource"]
    for page in range(1, 25):
        for _ in range(rnd.randint(2, 10)):
            lines.append(row(page)[0])
    if fi == 1: lines.insert(5, "")      # an empty line and a line with one column
    if fi == 2: lines.insert(7, "onlyone")
    w(os.path.join(out, "sim/pairs/fw_%07d_pairs.tsv" % fi), lines, "\r\n" if fi == 2 else "\n")
w(os.path.join(out, "sim/pairs/other_pairs.tsv"), ["x\ty"])  # not matched by the glob
trainsent = []
for fi in range(2):
    lines = ["hiragana\tkanji\tpage\tsource"]
    for page in range(1, 6):
        for _ in range(3):
            c, k = row(page); lines.append(c); trainsent.append(k.replace("|", ""))
    w(os.path.join(out, "run_u1/pairs/c%d_pairs.tsv" % fi), lines)
w(os.path.join(out, "run_u12/clean2/d0_pairs.tsv"), ["hiragana\tkanji"] + ["a\t%s" % s for s in trainsent[-3:]] + ["a\t" + trainsent[0] + "\n"[:0]])
w(os.path.join(out, "run_u12/clean2/not_a_pairs.txt"), ["x", "y\tzz"])
# the new chunks: sentences of 8..100 characters; some pages hold a sentence of the train data
for fi in range(3):
    lines = ["hiragana\tkanji\tpage"]
    for page in range(1, 30):
        for _ in range(rnd.randint(1, 10)):
            n = rnd.randint(8, 80)
            s = "".join(rnd.choice(K + H) for _ in range(n))
            if rnd.random() < 0.01: s = rnd.choice(trainsent)
            lines.append("\t%s\t%d" % (s, page))
    w(os.path.join(out, "newfw/fw_%07d.tsv" % fi), lines, "\r\n" if fi == 2 else "\n")
w(os.path.join(out, "newfw/note.txt"), ["not a chunk"])
