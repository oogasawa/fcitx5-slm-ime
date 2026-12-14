# Generates the tiny Parquet files used by the make-chunks tests (pyarrow). Run: python3 gen_parquet.py OUT_DIR
import random, sys, os
import pyarrow as pa, pyarrow.parquet as pq

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
rnd = random.Random(7)
GOOD = [
    "今日はとても良い天気ですので、散歩に出かけることにしました。",
    "私たちは新しいプロジェクトについて話し合いをしています。",
    "その本はとても面白かったので、友達にも勧めたいと思います。",
    "明日の会議は午後三時から始まる予定になっています。",
    "彼女は毎朝六時に起きて、ジョギングをするのが日課です。",
    "この料理は簡単に作れるのに、とてもおいしいと評判です。",
    "駅の近くに新しいカフェができたと聞いて、行ってみました。",
    "子供たちは公園で元気に遊んでいて、とても楽しそうでした。",
    "「ありがとうございます」と彼は笑顔で答えてくれました。",
    "来週から新しい学期が始まるので、準備をしなければなりません。",
    "どうして彼はあんなことを言ったのでしょうか？",
    "本当にすばらしい景色だったので、写真をたくさん撮りました！",
    "（これは括弧の中の文章ですので、特に問題はありません。）",
    "ひらがなだけのぶんしょうも、ちゃんとうけつけられるはずです。",
]
BAD = [
    "短い。",
    "詳細はhttps://example.com/page をご覧ください。ほんとうに。",
    "お問い合わせはこちらからお願いいたしますのでよろしくどうぞ。",
    "ああああああああああ、これは繰り返しがあるのでだめな文です。",
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz です。",
    "終わりの記号がない文はここでは使えませんのでご注意くださいね",
    "𠮷野家で食べた牛丼はとてもおいしかったのでまた行きたいです。",
    "タブ\t区切りが入っているのでこの文は使えないはずですよね。",
    "縦棒|が入っているのでこの文は使えないはずですよね、本当に。",
    "&amp; のような実体参照が入っている文はだめですよ、ええ。",
    "カタカナノブンショウダケデモヒラガナガスクナイノデダメデス。",
]
TRICKY = [
    "全角　スペース　を含む文ですが、ちゃんと使えるはずですよ。",
    "　先頭に全角スペースがある文ですが、削られるはずですよ。",
    "行区切り を含む文ですが、これも一つの文として扱われます。",
    "段落区切り を含む文ですが、これも一つの文として扱われます。",
    "結合文字がある文がですが、これも一つの文として扱われます。",
    "ＡＢＣ全角英数字を含む文ですが、これは日本語と数えますよ。",
    "改行\r\nが途中に入った文ですが、これも一つの文として扱われます。",
    "NEL\u0085を含む文ですが、これも一つの文として扱われます、よ。",
    "ノーブレークスペース を含む文ですが、これも使えますよ。",
    "々や〆を含む文ですので、これらも漢字として数えられますよ〆。",
    "終わりが閉じ括弧です。」",
    "二重の終わりです。！？」』）) そして続きます。",
]
K = "山川田中小大上下左右東西南北春夏秋冬朝昼夜星月日火水木金土花鳥風雲雨雪石林森海空道町村国人子男女父母兄弟友先生学校"
def uniq(): return "".join(rnd.choice(K) for _ in range(3))
def sentence():
    r = rnd.random()
    if r < 0.65: return uniq() + rnd.choice(GOOD)
    if r < 0.78: return rnd.choice(BAD)
    return rnd.choice(TRICKY).replace("。", "。", 1) if False else (lambda t: t[0] + uniq() + t[1:])(rnd.choice(TRICKY))
def doc(i):
    paras = []
    for _ in range(rnd.randint(1, 4)):
        s = "".join(sentence() for _ in range(rnd.randint(1, 9)))
        if rnd.random() < 0.3: s += " 末尾に終端のない断片がここにあります"
        if rnd.random() < 0.2: s = "  " + s + "　 "
        paras.append(s)
    sep = "\n" if rnd.random() < 0.8 else "\n\n \n"
    return sep.join(paras)
def table(fi, n):
    texts, ids, dumps, urls = [], [], [], []
    for i in range(n):
        texts.append(doc(i))
        ids.append("<urn:uuid:%08d-%d>" % (fi * 100000 + i, i) if not (fi == 1 and i == 3) else None)
        dumps.append("CC-MAIN-2020-%02d" % (i % 3))
        urls.append("http://example.jp/%d/%d\tx" % (fi, i) if i % 7 == 0 else "http://example.jp/%d/%d" % (fi, i))
    return pa.table({"text": pa.array(texts, pa.string()), "id": pa.array(ids, pa.string()),
                     "dump": pa.array(dumps, pa.string()), "url": pa.array(urls, pa.string()),
                     "language_score": pa.array([0.5] * n, pa.float64())})
# 3 files with different encodings of the pages
pq.write_table(table(0, 200), os.path.join(out, "000_00000.parquet"), row_group_size=20, compression="zstd")
pq.write_table(table(1, 150), os.path.join(out, "000_00001.parquet"), row_group_size=5, compression="zstd",
               use_dictionary=False, data_page_version="2.0", data_page_size=4000)
pq.write_table(table(2, 100), os.path.join(out, "000_00002.parquet"), row_group_size=10, compression="gzip",
               data_page_size=3000)
