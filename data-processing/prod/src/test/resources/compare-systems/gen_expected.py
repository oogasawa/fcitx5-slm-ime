#!/usr/bin/env python3
"""Regenerates the expected files of the compare-systems unit tests by running the Python programs of
eval/ (path given as argv[1]) with the engines replaced by the table lookups in fake-mozc.tsv / fake-anthy.tsv.
Usage: gen_expected.py <fcitx5-slm-ime checkout> """
import io, json, os, sys, types, contextlib

root = sys.argv[1]
here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(root, "eval"))
sys.path.insert(0, root)

def table(name):
    t = {}
    for line in open(os.path.join(here, name), encoding="utf-8"):
        a, b = line.rstrip("\n").split("\t", 1)
        t[a] = b
    return t

MOZC, ANTHY = table("fake-mozc.tsv"), table("fake-anthy.tsv")

# eval_anthy loads libanthyinput at import: replace the module before anything imports it.
fake_anthy = types.ModuleType("eval_anthy")
exec(compile(open(os.path.join(root, "eval", "eval_anthy.py"), encoding="utf-8").read()
             .replace("_lib = _load_anthy()", "_lib = None")
             .replace("_lib.anthy_init()", "")
             .replace("_ctx = _lib.anthy_create_context()", "_ctx = None")
             .replace("_lib.anthy_context_set_encoding(_ctx, ANTHY_UTF8_ENCODING)", ""),
             "eval_anthy_patched", "exec"), fake_anthy.__dict__)
fake_anthy.anthy_convert = lambda kana: ANTHY.get(kana, kana)
sys.modules["eval_anthy"] = fake_anthy

import eval_mozc

class FakeMozc:
    """Stands for MozcClient: one text is the whole session."""
    def __init__(self, path): pass
    def create_session(self): return 1
    def delete_session(self, s): pass
    def reset_session(self, s): pass
    def close(self): pass
    def convert_kana(self, s, kana): return MOZC.get(kana, kana)

RealMozcClient = eval_mozc.MozcClient
eval_mozc.MozcClient = FakeMozc
eval_mozc._find_socket = lambda *a, **k: "fake"
import compare_systems, compare_cut

def run(main, argv, outname):
    sys.argv = argv
    buf = io.StringIO()
    with contextlib.redirect_stdout(buf):
        main()
    open(os.path.join(here, outname), "w", encoding="utf-8", newline="").write(buf.getvalue())

P = lambda n: os.path.join(here, n)
os.chdir(here)
run(compare_systems.main, ["x", "systems.test.tsv", "systems.model.tsv", "systems.expected.tsv"], "systems.expected.out")
run(compare_systems.main, ["x", "systems.test.tsv", "systems.model.tsv"], "systems.expected-nofile.out")
run(compare_cut.main, ["x", "cut.with_context.tsv", "cut.expected.tsv", "A=cut.a.tsv", "B=cut.b.tsv:reading"], "cut.expected.out")
run(compare_cut.main, ["x", "cut.with_context.tsv", "cut2.expected.tsv", "C=cut.c.tsv:empty"], "cut2.expected.out")
# eval_mozc / eval_anthy mains (limit, output)
import eval_anthy as ea
def mozc_main(): eval_mozc.main()
sys.argv = ["x"]
run(mozc_main, ["x", "eval.tsv", "--output", "eval-mozc.expected.tsv"], "eval-mozc.expected.out")
run(mozc_main, ["x", "eval.tsv", "--limit", "2", "--socket", "s"], "eval-mozc-limit.expected.out")
run(ea.main, ["x", "eval.tsv", "--output", "eval-anthy.expected.tsv"], "eval-anthy.expected.out")
run(ea.main, ["x", "eval.tsv", "--limit=3"], "eval-anthy-limit.expected.out")

# helpers: one line per case, TAB separated; none of the strings contains TAB, LF or CR
from compare_systems import fold, runs, edit_distance
lines = []
for t in ["ＡＢＣ１２３，．，〜～『』「」ｱｲｳ㈱①", "abc.def，ghi", "𠮷野家ｶﾞ", "ﾊﾟｰﾄ ー", "ｶﾞｷﾞ⁉ﬁ"]:
    lines.append(["fold", t, fold(t)])
for t in ["きょうABCです、「あ」12", "abc", "ああ", "", "1あ2い3", "あ ア"]:
    lines.append(["runs", t, "|".join(("K:" if k else "O:") + x for k, x in runs(t))])
for a, b in [("𠮷野家", "吉野家"), ("", "abc"), ("kitten", "sitting"), ("あいう", "あう")]:
    lines.append(["edit", a, b, str(edit_distance(a, b))])
for v in [3.125, 0.375, 2.675, 1.005, 0.125, 12.5, 100.0, 0.0, 99.995, 1e-3, 7.14285714285714, 0.045]:
    lines.append(["fixed2", repr(v), f"{v:.2f}"])
for v in [12.5, 0.25, 0.35, 33.333333333333336, 100.0, 0.05]:
    lines.append(["fixed1", repr(v), f"{v:.1f}"])
for v in [1/3, 0.5, 2/3, 0.0000005, 0.0000015, 0.0000025, 1.0]:
    lines.append(["fixed6", repr(v), f"{v:.6f}"])
for a, b in [("abc", "abd"), ("", ""), ("x", ""), ("𠮷野", "吉野家"), ("今日は", "今日は良い")]:
    lines.append(["cer", a, b, repr(eval_mozc.cer(a, b))])
for t in ["  a ", " b　", "\x1fc\x1f", "\x85d ", "​e​", "﻿f", "\x0b\x0cg\x0b", "᠎h᠎"]:
    lines.append(["strip", t, t.strip()])
open(P("helpers.expected.tsv"), "w", encoding="utf-8", newline="").write("".join("\t".join(l) + "\n" for l in lines))

# read_lines: universal newlines
raw = "a\r\nb\rc\n\nd\u0085e f\x1fg\r\n\r\nlast".encode("utf-8")
open(P("newlines.input.bin"), "wb").write(raw)
with open(P("newlines.input.bin"), encoding="utf-8") as f:
    open(P("newlines.expected.tsv"), "w", encoding="utf-8", newline="").write("".join(l.rstrip("\n") + "\n" for l in f))

# protocol: scripted server over the real MozcClient code with _call replaced
from eval_mozc import _decode_fields, pb_varint, pb_bytes
def seg(v): return pb_bytes(4, v.encode()) if v is not None else pb_varint(1, 0)
def preedit(segs, group): return pb_bytes(5, b"".join(
    (bytes([(2 << 3) | 3]) + seg(v) + bytes([(2 << 3) | 4])) if group else pb_bytes(2, seg(v)) for v in segs))
SCENARIOS = {
    "delimited": preedit(["今日", "は𠮷"], False),
    "group": preedit(["今日", "は"], True),
    "result": pb_bytes(4, pb_bytes(2, "決定".encode())),
    "empty": b"",
    "novalue": preedit([None, None], False),
    "mixed": preedit(["あ", None, "い"], False) + pb_varint(7, 300) + b"\x3d\x01\x02\x03\x04",
}
class Scripted(RealMozcClient):
    def __init__(self, space):
        super().__init__("x"); self.log = []; self.space = space
    def _call(self, b):
        self.log.append(b.hex())
        f = _decode_fields(b)
        if f[1][0] == 1: return pb_varint(1, 7)
        if f[1][0] == 3 and 3 in _decode_fields(f[3][0]): return self.space
        return b""
plines = []
for name, space in SCENARIOS.items():
    c = Scripted(space)
    sid = c.create_session()
    r = c.convert_kana(sid, "きょう𠮷")
    c.reset_session(sid); c.delete_session(sid)
    plines.append(["scenario", name, space.hex(), r, ",".join(c.log)])
c = Scripted(b"")
big = 2**63 + 5
c.delete_session(big); plines.append(["encode", "delete_big", c.log[-1]])
plines.append(["encode", "varint300", pb_varint(1, 300).hex()])
c.send_key(7, key_code=0, special_key=0); plines.append(["encode", "key0", c.log[-1]])
open(P("protocol.expected.tsv"), "w", encoding="utf-8", newline="").write("".join("\t".join(l) + "\n" for l in plines))
