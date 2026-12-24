#!/usr/bin/env python3
"""
Write the weights of a checkpoint in the form that the C++ engine reads (engine/src/main/cpp/model/weights.h): a
safetensors file, named model.safetensors where the engine looks for it.

Usage: export_weights.py <checkpoint .pt> <output .safetensors> <context chars>

<context chars> is the --context-chars of the operation build-context-data the model was trained with (48 for ctx6, 100 for
ctx6b): how many characters before the cursor the engine gives the model.

The file follows the safetensors specification:
  8 bytes   the length N of the header, little endian
  N bytes   the header, JSON: {"__metadata__": {...}, "<name>": {"dtype": "F32", "shape": [...], "data_offsets": [begin, end]}, ...}
  the data  every tensor as float32, little endian, in the order of the header, packed without gaps; "data_offsets"
            count bytes from the start of the data

The header is padded with spaces so that the data starts at a multiple of 64 bytes from the start of the file: the engine
maps the file and reads the floats in place.

__metadata__ holds, as strings, what the C++ code needs to build the model: vocab_size, d_model, nhead, enc_layers,
dec_layers, d_ff, max_len and context_chars. The tensors are those of the state dict of KanaKanjiTransformer
(model/transformer.py) with their names, and the positional encoding `pos_enc.pe` among them.
"""

import json
import os
import struct
import sys

import torch

ALIGN = 64


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    checkpoint_path, output_path, context_chars = sys.argv[1], sys.argv[2], int(sys.argv[3])
    checkpoint = torch.load(checkpoint_path, map_location="cpu", weights_only=False)
    args = checkpoint["args"]
    state = checkpoint["model_state"]
    config = {
        "vocab_size": checkpoint["vocab_size"],
        "d_model": args["d_model"],
        "nhead": args["nhead"],
        "enc_layers": args["enc_layers"],
        "dec_layers": args["dec_layers"],
        "d_ff": args["d_ff"],
        "max_len": state["pos_enc.pe"].shape[1],
        "context_chars": context_chars,
    }
    header, blobs, offset = {"__metadata__": {key: str(value) for key, value in config.items()}}, [], 0
    for name, tensor in state.items():
        data = tensor.detach().to(torch.float32).contiguous().numpy().astype("<f4").tobytes()
        header[name] = {"dtype": "F32", "shape": list(tensor.shape), "data_offsets": [offset, offset + len(data)]}
        blobs.append(data)
        offset += len(data)
    encoded = json.dumps(header).encode("utf-8")
    # Spaces after the JSON so that the data starts at a multiple of ALIGN bytes from the start of the file
    encoded += b" " * ((-(8 + len(encoded))) % ALIGN)
    # Written under a temporary name and renamed: a running engine maps the old file, which must not be cut short
    temporary = f"{output_path}.tmp{os.getpid()}"
    try:
        with open(temporary, "wb") as out:
            out.write(struct.pack("<Q", len(encoded)))
            out.write(encoded)
            for blob in blobs:
                out.write(blob)
        os.replace(temporary, output_path)
    finally:
        if os.path.exists(temporary):
            os.remove(temporary)
    print(f"{len(blobs)} tensors, {offset / 1e6:.1f} MB of data, config {config}")


if __name__ == "__main__":
    main()
