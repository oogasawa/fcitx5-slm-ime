# fcitx5-slm-ime

A Japanese kana-to-kanji input method editor (IME) powered by a small language model (SLM): a character-level
Transformer (encoder-decoder) that converts hiragana into kanji-kana text, with about 62.5 million parameters in the
standard model and 72.6 million in the extended one. The model
is small enough to run on the CPU of an ordinary laptop or mini PC alone; no GPU is needed. It runs on Linux, on top
of fcitx5.


Conventional Japanese input methods first cut the typed hiragana into words with a morphological analyzer, and choose
the kanji using that cut. However, a correct cut requires understanding the meaning of the whole sentence, and
understanding the meaning of the whole sentence requires a correct cut: there is a circular dependency.

This program avoids this problem by using a small language model directly: the small language model reads the typed
hiragana and writes the kanji-kana text together with the phrasal unit (bunsetsu) boundaries in one pass, with no
separate morphological analyzer.

https://github.com/user-attachments/assets/8806d070-e978-4a14-920b-7db2cb070582

Typing a Japanese passage at an ordinary speed: one Space converts each sentence, and a wrong phrasal unit is fixed
by choosing from the candidate list.

This is version 1.5. It converts the same way as version 2.5, with the same models in another file format; the
difference is where the model is computed. Version 1.5 computes it with PyTorch in a conversion server of its own, version 2.5 in
C++ inside the engine.

## How it works

```
application (editor, browser, ...)
    |  keys typed by the user, the text before the cursor
    v
fcitx5
    |  key events, the text before the cursor (SurroundingText)
    v
SLM IME engine (llm-ime.so, loaded into the fcitx5 process)
    |   romaji -> hiragana: the reading, shown in the preedit
    |  HTTP on 127.0.0.1:8190 only
    v
conversion server (slm-ime-server, Java, a systemd user service)
    |-- Transformer model (PyTorch)  <- /usr/share/slm-ime/model (model.pt, tokenizer.json)
    |-- Anthy                        dictionary candidates of a phrasal unit
    `-- user dictionary              <- ~/.local/share/slm-ime/user_dictionary.tsv
```

1. While the user types, the engine turns the romaji into hiragana and shows it in the preedit.
2. When the user presses the convert key, the engine takes the text before the cursor from the application through
   fcitx5. If the application does not provide it, the engine takes the text the user committed before in the same
   input field. The engine sends the reading and the last 100 characters of that text to the server.
3. The model writes the kanji-kana text with `|` between the phrasal units (bunsetsu). The server finds the reading of
   each phrasal unit and returns the phrasal units to the engine, which shows them.
4. When the user moves to a phrasal unit to change it, the engine asks the server for its candidates: the model's
   text, then the candidates of Anthy, which the model puts in order after the text before the phrasal unit.
5. When the user commits, the engine sends the text to the application through fcitx5.

While the user pauses or types a punctuation mark, a live conversion replaces the kana in the preedit. The last
phrasal unit stays in kana unless the reading ends with a punctuation mark. A conversion the user asks for with a key
goes to the model before the live conversions and the candidates fetched ahead.

The server listens on this machine only, and answers only the engine of the same user: it writes a new token at every
start to `~/.local/share/slm-ime/server-token`, which only that user can read.

## User dictionary

Words that the user wants converted their way are added to the user dictionary with the editor `slm-ime-dictionary`,
which the configuration starts. The words whose readings the typed reading holds are given to the model as hints, in
front of the reading, and the model copies them; a word with a character the model cannot write is put in by rule
after the conversion. A field gets its own words by its own entries, with no new training. The editor also shows a
table of hard words (`/usr/share/slm-ime/hard_words.tsv`), from which the user takes words into the dictionary. The
candidates chosen before are not recorded: picking another candidate changes that conversion only.

## Models

The model is a package of its own and can be exchanged. Both packages install `model.pt` and
`tokenizer.json` in `/usr/share/slm-ime/model/`; one of them is installed at a time.

| Package | Training text | Distribution |
|---|---|---|
| `fcitx5-slm-ime-model-torchscript` | Japanese Wikipedia | the standard model, installed by default |
| `fcitx5-slm-ime-model-extended-torchscript` | Japanese Wikipedia and FineWeb-2 | an unofficial, extended model, from GitHub Releases |

A model package has a version of its own, apart from that of the program. See `MODEL_CARD.md`.

## Install with the Debian packages

Built for Ubuntu 24.04 and Debian 13. Version 1.5 consists of four Debian packages:

- `fcitx5-slm-ime`, the engine that runs inside `fcitx5`, and the dictionary editor
- `fcitx5-slm-ime-data`, the table of hard words
- `slm-ime-server`, the conversion server, with its own Java runtime and the PyTorch libraries
- `fcitx5-slm-ime-model-torchscript`, the weights and the tokenizer of the model

`apt` installs the other packages that they need (`fcitx5`, Anthy and libraries). Put the four files into one
directory and run this command in it:

```bash
sudo apt install ./fcitx5-slm-ime_*.deb ./fcitx5-slm-ime-data_*_all.deb ./slm-ime-server_*.deb \
                 ./fcitx5-slm-ime-model-torchscript_*_all.deb
systemctl --user start slm-ime-server      # or log in again
```

Then restart fcitx5 and add `SLM IME` to the input methods with `fcitx5-configtool`.

To use the extended model, install its package over the installed one. The server restarts and reads the new model:

```bash
sudo dpkg -i fcitx5-slm-ime-model-extended-torchscript_*_all.deb     # to the extended model
sudo apt install ./fcitx5-slm-ime-model-torchscript_*_all.deb       # back to the standard model
```

Upgrade from an earlier version 1: the command above also removes `slm-ime-model`, the former model package. The file
of earlier choices (`~/.local/share/slm-ime/user_history.tsv`) is left as it is and is not read. Restart fcitx5 after
the upgrade.

## Install from source

The engine needs fcitx5, CMake 3.16 or later, a C++20 compiler, libcurl, `nlohmann-json` 3.2 or later, Qt5 Widgets
and gettext. The server needs JDK 25 with Maven, and Anthy (`anthy` or `anthy-unicode`) at run time.

```bash
# Ubuntu / Debian
sudo apt install fcitx5 libfcitx5core-dev libfcitx5config-dev libfcitx5utils-dev fcitx5-modules-dev \
                 libcurl4-openssl-dev nlohmann-json3-dev qtbase5-dev libanthy-dev gettext cmake g++ pkg-config
mvn install                                  # the server: engine/target/slm-ime-server-*-shaded.jar
cmake -S engine -B build -DCMAKE_INSTALL_PREFIX=/usr -DCMAKE_BUILD_TYPE=Release
cmake --build build
(cd build && ctest)
sudo cmake --install build
```

Put the model, `model.pt` and `tokenizer.json` taken out of a model package (`dpkg-deb -x PACKAGE.deb DIR`),
into a directory, and start the server with it. DJL downloads PyTorch at the first start.

```bash
# On aarch64, use PYTORCH_FLAVOR=cpu-precxx11 instead.
PYTORCH_FLAVOR=cpu java --enable-native-access=ALL-UNNAMED -Dmodel.dir=MODEL_DIR \
    -jar engine/target/slm-ime-server-*-shaded.jar --server 8190
```

The table of hard words of the dictionary editor goes to `/usr/share/slm-ime/hard_words.tsv` (or
`SLM_IME_HARD_WORDS`). Restart fcitx5 (`fcitx5 -r -d`) and add the input method in `fcitx5-configtool`. In a source
install the engine is still named `llm-ime`, its former name.

The Debian packages of the program are made with `dpkg-buildpackage -b -us -uc` after `mvn install`, with `JAVA_HOME`
set to a JDK 25 and `hard_words.tsv` in `data-release/`. The model packages are made on the `main` branch.

## Keys

The keys are shown and changed in `fcitx5-configtool`: select SLM IME among the input methods and press the configure
button. Choose a profile (Default, MS-IME or ATOK) or change the keys one by one. The button next to "Table of the keys
of every profile" opens a table of the keys of every profile in a browser.

## Train

The programs that make the training data, train the model and export `model.pt` are on the `main` branch.

## Version 1.5 and version 2.5

Version 2.5 computes the model in C++ with Eigen, which every distribution provides, so it can be packaged with the
libraries of the distribution. Version 1.5 computes it with PyTorch through DJL, which the distributions do not
provide, so its server package carries DJL, PyTorch and a Java runtime of its own. The functions are the same.

## License

The source code is licensed under the Apache License 2.0 (see `LICENSE`).

The training data (pairs of a reading and kanji-kana text) and the trained models are licensed under the Creative
Commons Attribution-ShareAlike 4.0 International license (CC BY-SA 4.0,
https://creativecommons.org/licenses/by-sa/4.0/). They are made from the text of the Japanese Wikipedia
(https://ja.wikipedia.org/, CC BY-SA 4.0) and, for `fcitx5-slm-ime-model-extended-torchscript`, also of the Japanese
part of FineWeb-2 (https://huggingface.co/datasets/HuggingFaceFW/fineweb-2, ODC-By 1.0). The readings and the phrasal
unit (bunsetsu) boundaries were made by an LLM, Gemma 4 (Apache License 2.0) for the standard model and Qwen3.8
(`Qwen/Qwen3.8-Flash-Next`, Qwen Community License 1.0) for the extended one, and checked with KANJIDIC2 and JMdict
(CC BY-SA 4.0, the Electronic Dictionary Research and Development Group) and Sudachi (SudachiDict, Apache License
2.0). The table of hard words is made from JMdict (CC BY-SA 4.0) and the Manbyo dictionary of NAIST (CC BY 4.0,
https://sociocom.naist.jp/manbyou-dic/).

Main dependencies of the engine: fcitx5 (LGPL-2.1 or later); libcurl (curl license); nlohmann/json (MIT); Qt5
(LGPL-3). Of the server: DJL (Apache-2.0); PyTorch (BSD-3-Clause); Gson (Apache-2.0); POJO-actor (Apache-2.0); Anthy
(`libanthy`), LGPL-3 or later (part of its dictionary data is GPL-2); the Java runtime (GPL-2 with the Classpath
Exception).

## Related repositories and data

- [`Anthy-dicts`](https://github.com/oogasawa/Anthy-dicts): the dictionary data of readings and kanji words, from
  which the words of the training data are taken.
- [Training data](https://huggingface.co/datasets/oogasawa/fcitx5-slm-ime-training-data): the pairs of a reading and
  kanji-kana text that trained the standard model.
- [Trained model](https://github.com/oogasawa/fcitx5-slm-ime/releases): the models are published in the releases, as the
  packages `fcitx5-slm-ime-model-torchscript` and `fcitx5-slm-ime-model-extended-torchscript`.
