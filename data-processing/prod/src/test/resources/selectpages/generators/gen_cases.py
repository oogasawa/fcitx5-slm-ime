# Writes the expected values of the unit tests of PyText and ChunkText, computed by Python.
# usage: gen_cases.py OUT_DIR PATH_TO_make_chunks.py
import sys, os, json, struct, random, importlib.util, hashlib
out, script = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
spec = importlib.util.spec_from_file_location("make_chunks", script)
mc = importlib.util.module_from_spec(spec); spec.loader.exec_module(mc)

# 1. which code points are whitespace for str.strip()
with open(os.path.join(out, "py_space_codepoints.txt"), "w") as f:
    f.write(" ".join("%x" % c for c in range(0x110000) if chr(c).isspace()) + "\n")

# 2. float repr
rnd = random.Random(3)
vals = [0.0, 1.0, 0.5, 1e-5, 0.0001, 0.00012345, 1e16, 1e15, 123456789012345678.0, 1.5e300, 5e-324, 0.1, 1/3, 2/3, 1e22, 1e21, 9007199254740993.0, 0.30000000000000004]
for _ in range(150):
    n = rnd.randint(1, 400); k = rnd.randint(0, n); vals.append(k / n)
for _ in range(60): vals.append(rnd.uniform(0, 1) * 10 ** rnd.randint(-12, 20))
with open(os.path.join(out, "py_float_repr.tsv"), "w") as f:
    for v in vals:
        f.write("%d\t%s\n" % (struct.unpack(">q", struct.pack(">d", v))[0], repr(v)))

# 3. code point order
words = ["a", "b", "～", "퟿", "", "￿", "\U00010000", "\U0001f600", "\U00020bb7", "ab", "～a", "\U00010000a", "", "あ", "あい"]
with open(os.path.join(out, "py_sorted.json"), "w") as f:
    json.dump({"input": words, "sorted": sorted(words)}, f)

# 4. sentences of tricky texts and the verdict of every sentence
texts = [
    "今日は晴れです。明日は雨でしょう！本当ですか？はい」と言った。（注）。",
    "段落一。\n段落二\n\n  \n段落三のおわり",
    "全角　スペース　で　区切る。　前後にも　　",
    "行区切り と段落区切り を含む。次の文 ",
    "結合文字がを含む。ゔ゙も。",
    "改行\r\nが入る。次\rの文。\x0b垂直タブ。\x0c改ページ。\x1c分離。\x85NEL。",
    "𠮷野家。😀絵文字を含む文章です。𝒳も。",
    "句点が続く。。。！！？？」』）)。",
    "終端なし",
    "ａｂｃ１２３全角英数字を含む文です。",
    "A" * 10 + "。" + "あ" * 120 + "。",
    "あいうえおかきくけこ。",
    "ああああああああああ。いいいいい。うううう。",
    "うれしいですね。ううううううううううう。",
    " ノーブレーク スペース。​幅ゼロ。﻿BOM。",
    "。" , "！！" , "「閉じ」", "a。b。c",
    "これはhttps://xx です。www.xx もだ。メール@あり。ドット.com ですよ。ドット.jp/あり。©あり。&#123; です。&amp; です。&Amp; です。",
    "", "\n\n", "   ",
]
rnd = random.Random(5)
# add generated texts from the pools of the Parquet generator
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
cases = []
for t in texts:
    ss = list(mc.sentences_of(t))
    cases.append({"text": t, "sentences": ss, "reasons": [mc.good_sentence(s) for s in ss]})
# single sentences for good_sentence, covering every rule and the borders of the fractions
CY = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほ"
def F(n): return (CY * 10)[:n]
singles = [
    F(7) + "。", F(8) + "。", F(99) + "。", F(100) + "。", F(101) + "。",
    "ア" * 4 + "ガ" * 16 + F(4) + "。", "ア" * 4 + "ガ" * 15 + F(5) + "。", "漢字" * 10 + F(5) + "。",
    "abcde" + F(19) + "。", "abcd" + F(20) + "。", "abcdef" + F(19) + "。",
    F(10) + "!?" * 2 + "。", F(7) + "xyz。", F(6) + "wxyz。", F(5) + "vwxyz。",
    "あいう\u2028えおかき。", "あいう\u2029えおかき。", "あいう\u3000えおかき。", "あいう\u0301えおかき。",
    "あいうえおかきくけ\u3099。", "あいうえおかきく？", "あいうえおかきく）", "あいうえおかきく)", "あいうえおかきく」", "あいうえおかきく』",
    "あいうえおかきく.", "あいうえおかきくー", "々々々々々々々々々々あ。", "〆" * 5 + F(5) + "。", "㐀㐁㐂㐃㐄㐅" + F(6) + "。",
    "あ𠮷あいうえおかき。", F(8) + "\r\n。", "あいうえおか\nきく。", "あ\x1cあいうえおかき。",
    F(4) + "\u30a0" + F(4) + "。", F(4) + "\u30ff" + F(4) + "。", F(4) + "\u309f" + F(4) + "。", F(4) + "\u3040" + F(4) + "。",
    F(4) + "\u31f0" + F(4) + "。", F(4) + "\u4dc0" + F(4) + "。", F(4) + "\u9fff" + F(4) + "。", F(4) + "\ua000" + F(4) + "。",
    "あいうえおかきく出会い系。", "あいうえおかきくこの記事は。", F(8) + "ログイン" + F(2) + "。", F(7) + "&a;" + F(2) + "。",
    F(7) + "&A;" + F(2) + "。", F(7) + "&;" + F(2) + "。", F(7) + "＠" + F(2) + "。", F(7) + "@" + F(2) + "。",
    F(10) + "\u2028\u2028\u2028\u2028\u2028。", F(6) + "\r\r\r\r\r" + F(2) + "。", F(6) + "\u0085" * 5 + F(2) + "。",
    F(6) + "\u0085" * 4 + F(2) + "。", F(6) + "\n" * 5 + F(2) + "。", F(6) + "\u2029" * 5 + F(2) + "。",
    F(6) + "ええええ" + F(4) + "。", F(6) + "えええええ" + F(4) + "。", F(6) + "\U0001d4b3" * 5 + F(2) + "。",
]
for s in singles:
    cases.append({"text": s, "sentences": list(mc.sentences_of(s)), "reasons": [mc.good_sentence(s2) for s2 in mc.sentences_of(s)],
                  "single": mc.good_sentence(s)})
with open(os.path.join(out, "py_chunk_text.jsonl"), "w") as f:
    for c in cases: f.write(json.dumps(c) + "\n")   # ensure_ascii: the file is plain ASCII
