# Model card: conversion models of fcitx5-slm-ime

A small character-level Transformer (encoder-decoder) that converts typed hiragana to
kanji-kana text with phrasal unit (bunsetsu) boundaries `|`. It reads the hiragana to convert together with the
text before the cursor, and it runs on a CPU. fcitx5-slm-ime 1.5 computes it with PyTorch in a conversion server
written in Java; fcitx5-slm-ime 2.5 computes it in C++ inside the engine.

## Models

| Model | Training text | Vocabulary | Parameters | Package for 1.5 | Package for 2.5 |
|---|---|---|---|---|---|
| standard | Japanese Wikipedia | 11,957 | 62,516,405 | `fcitx5-slm-ime-model-torchscript` | `fcitx5-slm-ime-model` |
| extended (unofficial) | Japanese Wikipedia and FineWeb-2 | 18,497 | 72,568,385 | `fcitx5-slm-ime-model-extended-torchscript` | `fcitx5-slm-ime-model-extended` |

The parameters are the trained weights (the fixed table of position encodings, `pos_enc.pe`, is not counted).
Both have the same layers, input and output. Both were trained further to copy hints, the words of a dictionary
(`reading=word`) written in front of the reading. One model has the same weights in both formats.

The files of the models are on Hugging Face: the standard model at https://huggingface.co/oogasawa/fcitx5-slm-ime,
the extended model at https://huggingface.co/oogasawa/fcitx5-slm-ime-wikipedia-fineweb2.

## Files

| File | Used by | Content |
|---|---|---|
| `model.pt` | 1.5 | The model in the TorchScript format of PyTorch, written by `data-processing/src/main/python/export_torchscript.py`: the computation and the weights in one file. |
| `model.safetensors` | 2.5 | The weights in the safetensors format, written by `data-processing/src/main/python/export_weights.py`: a JSON header (the size of the model in `__metadata__`, and the `dtype`, `shape` and `data_offsets` of every tensor), then the tensors as little-endian float32. |
| `tokenizer.json` | 1.5 and 2.5 | The character vocabulary. |

A model package installs the weight file of its version and `tokenizer.json` in `/usr/share/slm-ime/model/`; one
model package is installed at a time.


## Input and output

Input: the last 100 characters before the cursor, a separator (`\x1f`, which the tokenizer turns into the `[SEP]`
token), the hiragana to convert, and the end-of-sequence token. The text before the cursor may be empty. Output: the
kanji-kana text for the hiragana, with `|` between phrasal units (bunsetsu). Decoding is greedy.

## Training

- Data: pairs of a reading and kanji-kana text. Each row is a stretch of one sentence that starts and ends at phrasal
  unit (bunsetsu) boundaries, with the text before it as the context. The reading of every sentence and the phrasal
  unit boundaries were made by a large language model and checked against KANJIDIC2, JMdict and Sudachi; they were not
  written by hand. The language model is not the same for the two models:

  | Model | Readings written by | License of the language model |
  |---|---|---|
  | standard | Gemma 4 (`google/gemma-4-26B-A4B-it`) | Apache License 2.0 |
  | extended | Qwen3.8 (`Qwen/Qwen3.8-Flash-Next`, run in the quantized form `Inferact/Qwen3.8-Flash-Next-NVFP4`) | Qwen Community License 1.0 |

  Pairs written by Gemma 4 are published at
  https://huggingface.co/datasets/oogasawa/fcitx5-slm-ime-training-data.
- Settings: `d_model` 512, 8 heads, 6 encoder layers, 6 decoder layers, `d_ff` 2048, longest input 192 characters.
- `data-processing/src/main/shell/train_from_scratch.sh` makes a model without hints from the raw corpora, with
  readings written by Gemma 4; see the section "Train" of `README.md`.

## Accuracy and speed

The sections "Accuracy" and "Speed" of `README.md` report the model of version 2. The two models of this card have not
been measured in the same way.

## License and attribution

The weights of both models are released under the Creative Commons Attribution-ShareAlike 4.0 International license
(CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/). They were trained on text of the Japanese
Wikipedia (https://ja.wikipedia.org/), which is licensed under CC BY-SA 4.0 (the authors of the articles are listed
in the page histories of Wikipedia), and, for `fcitx5-slm-ime-model-extended`, also of the Japanese part of FineWeb-2
(https://huggingface.co/datasets/HuggingFaceFW/fineweb-2), which is licensed under ODC-By 1.0. The readings were
checked with KANJIDIC2 and JMdict (CC BY-SA 4.0, the Electronic Dictionary Research and Development Group) and Sudachi
(SudachiDict, Apache License 2.0).
