#!/usr/bin/env python3
"""
Export a trained KanaKanjiTransformer to TorchScript, the form the server of version 1.5 loads through DJL
(branch 1.x, engine/src/main/java/com/github/oogasawa/slmime/KanjiTransformer.java).

Usage: export_torchscript.py <checkpoint .pt> <output model.pt> <context chars>

<context chars> is the --context-chars of the operation build-context-data the model was trained with: how many
characters before the cursor the server gives the model.

Writes one file: one traced module with these methods, so that every weight is stored once.
  encoder(src, src_key_padding_mask)                       -> memory
  decoder(tgt, memory, tgt_mask, tgt_pad, memory_pad)      -> logits
  crosskv(memory)                                          -> cross_k, cross_v
  step(token, position, self_k, self_v, cross_k, cross_v)  -> logits, self_k, self_v
crosskv and step are the decoder with a key-value cache (model/cached_decoder.py). The decoder takes tgt_mask as a
boolean matrix whose True entries hide the future. It is traced with that form because the trace records the
conversion of the mask for its type; a trace made with a floating point mask gives wrong output when it is fed a
boolean one.

The file also holds two extra files of TorchScript, as decimal text: context_chars, and max_len, the number of
positions of the model.

The export is checked: the file is read back, and for sources of several lengths, one and several targets at once,
its methods must give the same logits as the original model.
"""

import os
import sys

import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from model.cached_decoder import CrossKV, DecoderStep
from model.transformer import KanaKanjiTransformer


class Exported(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        self.cross = CrossKV(model)
        self.cached = DecoderStep(model)

    def crosskv(self, memory):
        return self.cross(memory)

    def decoder(self, tgt, memory, tgt_mask, tgt_pad, memory_pad):
        return self.model.decode(tgt, memory, tgt_mask, tgt_pad, memory_pad)

    def encoder(self, src, src_pad):
        return self.model.encode(src, src_pad)

    def step(self, token, position, self_k, self_v, cross_k, cross_v):
        return self.cached(token, position, self_k, self_v, cross_k, cross_v)


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    checkpoint_path, output_path, context_chars = sys.argv[1], sys.argv[2], int(sys.argv[3])

    checkpoint = torch.load(checkpoint_path, map_location="cpu", weights_only=False)
    a = checkpoint["args"]
    state = checkpoint["model_state"]
    vocab_size = checkpoint["vocab_size"]
    max_len = state["pos_enc.pe"].shape[1]
    model = KanaKanjiTransformer(
        vocab_size=vocab_size, d_model=a["d_model"], nhead=a["nhead"],
        num_encoder_layers=a["enc_layers"], num_decoder_layers=a["dec_layers"],
        d_ff=a["d_ff"], dropout=0.0, max_len=max_len)
    model.load_state_dict(state)
    model.eval()

    layers, heads = a["dec_layers"], a["nhead"]
    head_dim = a["d_model"] // heads

    def example(source_len, target_len, targets=1):
        src = torch.randint(4, vocab_size, (1, source_len))
        tgt = torch.randint(4, vocab_size, (targets, target_len))
        mask = torch.triu(torch.ones(target_len, target_len, dtype=torch.bool), diagonal=1)  # True hides the future
        return (src, torch.zeros(1, source_len, dtype=torch.bool), tgt, mask,
                torch.zeros(targets, target_len, dtype=torch.bool))

    src, src_pad, tgt, tgt_mask, tgt_pad = example(12, 5)
    with torch.no_grad():
        memory = model.encode(src, src_pad)
        exported = Exported(model).eval()
        traced = torch.jit.trace_module(exported, {
            "encoder": (src, src_pad),
            "decoder": (tgt, memory, tgt_mask, tgt_pad, src_pad),
            "crosskv": (memory,),
            "step": (tgt[:, :1], torch.tensor([3]), torch.randn(layers, 1, heads, 3, head_dim),
                     torch.randn(layers, 1, heads, 3, head_dim), *exported.crosskv(memory)),
        }, check_trace=False)
    os.makedirs(os.path.dirname(os.path.abspath(output_path)), exist_ok=True)
    torch.jit.save(traced, output_path,
                   _extra_files={"context_chars": str(context_chars), "max_len": str(max_len)})

    loaded = torch.jit.load(output_path, map_location="cpu")
    worst = 0.0
    worst_cached = 0.0
    with torch.no_grad():
        for source_len, target_len, targets in ((3, 2, 1), (20, 9, 1), (57, 31, 7), (100, 80, 20), (1, 1, 3)):
            source_len, target_len = min(source_len, max_len), min(target_len, max_len)
            src, src_pad, tgt, tgt_mask, tgt_pad = example(source_len, target_len, targets)
            memory = loaded.encoder(src, src_pad)
            expected = model(src.expand(targets, -1), tgt)
            got = loaded.decoder(tgt, memory.repeat(targets, 1, 1), tgt_mask, tgt_pad,
                                 src_pad.repeat(targets, 1))
            worst = max(worst, float((expected - got).abs().max()))
            cross_k, cross_v = loaded.crosskv(memory)
            self_k = torch.zeros(layers, 1, heads, 0, head_dim)
            self_v = torch.zeros(layers, 1, heads, 0, head_dim)
            for t in range(target_len):
                logits, self_k, self_v = loaded.step(tgt[:1, t:t + 1], torch.tensor([t]), self_k, self_v,
                                                     cross_k, cross_v)
                worst_cached = max(worst_cached, float((expected[0, t] - logits[0, 0]).abs().max()))
    print(f"traced; largest difference from the original model: {worst:.2e} "
          f"(decoder), {worst_cached:.2e} (decoder with cache); max_len {max_len}, context_chars {context_chars}")
    if max(worst, worst_cached) > 1e-3:
        sys.exit("the traced module does not match the original model")


if __name__ == "__main__":
    main()
