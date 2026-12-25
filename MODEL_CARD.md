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
Both have the same layers, input and output. Both were trained with hints in part of the training rows: a hint is a word of a
dictionary (`reading=word`) written in front of the reading, which the model learns to copy. One model has the same weights in both formats.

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
- Amount: the standard model has 4,776,020 training rows from a fifth of the Japanese Wikipedia (dump of 2026-07-01).
  The extended model has 90,309,096 training rows from the whole of the same dump and eight samples of the Japanese part
  of FineWeb-2. The sentences of the benchmark tests are not in the training rows.
- Hints: 784,829 training rows of the standard model have up to 10 words of the dictionary that occur in the answer, and
  about a tenth of these rows were to get one wrong word, so that the model does not copy every hint. The rows of the
  extended model have up to 4 words of the dictionary whose readings are found in the row, also when the answer does not
  have them.
- Settings: `d_model` 512, 8 heads, 6 encoder layers, 6 decoder layers, `d_ff` 2048, dropout 0.1, longest input 192
  characters; 8 epochs, 1,024 rows for a step, AdamW with a one-cycle learning rate up to 0.001. The standard model was
  trained on one RTX 4080, the extended one on four B200 GPUs. The weights are those of the epoch with the lowest loss
  on the validation rows, for both models the last one.
- The section "Train" of `README.md` describes the steps and their programs.

## Accuracy

The share of sentences converted without any error (exact match), with greedy decoding, on benchmark test sentences:
36,116 from the Japanese Wikipedia and 41,787 from the Japanese part of FineWeb-2. The model is given the reading and
the text before the cursor. Strict scoring counts every different character as an error. Loose scoring also accepts
another way of writing the same words (okurigana, kana or kanji, character width, numerals and symbols).

| Model | Hints | Wikipedia, strict | Wikipedia, loose | FineWeb-2, strict | FineWeb-2, loose |
|---|---|---|---|---|---|
| standard | none | 80.6 % | 86.2 % | 70.3 % | 84.7 % |
| standard | yes (1) | 81.9 % | 87.6 % | 71.3 % | 86.0 % |
| extended | none | 84.1 % | 89.8 % | 81.2 % | 93.2 % |
| extended | yes (2) | 84.7 % | 90.4 % | 81.5 % | 93.5 % |

The two rows with hints were not measured under the same conditions and cannot be compared with each other.

1. The hint table held only the words of the hint dictionary that occur in the correct texts of the test sentences
   (11,771 words). This imitates a user who has registered the words that they write; the words were chosen by looking
   at the correct texts, so the figures are favorable.
2. The hint table was the dictionary that made the hints of the training data (`hard_words2b_jmed.tsv`), with at most
   4 hints for one conversion.

For the speed, see the section "Speed" of the `README.md` of the `main` branch; its times were measured with the model
of version 2.0.0, not with these models.

## License and attribution

The weights of both models are released under the Creative Commons Attribution-ShareAlike 4.0 International license
(CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/). They were trained on text of the Japanese
Wikipedia (https://ja.wikipedia.org/), which is licensed under CC BY-SA 4.0 (the authors of the articles are listed
in the page histories of Wikipedia), and, for `fcitx5-slm-ime-model-extended`, also of the Japanese part of FineWeb-2
(https://huggingface.co/datasets/HuggingFaceFW/fineweb-2), which is licensed under ODC-By 1.0. The readings were
checked with KANJIDIC2 and JMdict (CC BY-SA 4.0, the Electronic Dictionary Research and Development Group) and Sudachi
(SudachiDict, Apache License 2.0).
