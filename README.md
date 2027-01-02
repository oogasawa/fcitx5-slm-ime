# fcitx5-slm-ime

A Japanese kana-to-kanji input method editor (IME) powered by a small language model (SLM): a character-level
Transformer (encoder-decoder) that converts hiragana into kanji-kana text, with about 70.9 million parameters. The model
is small enough to run on the CPU of an ordinary laptop or mini PC alone; no GPU is needed. It runs on Linux, on top
of fcitx5.

Conventional Japanese input methods first cut the typed hiragana into words with a morphological analyzer, and choose
the kanji using that cut. However, a correct cut requires understanding the meaning of the whole sentence, and
understanding the meaning of the whole sentence requires a correct cut: there is a circular dependency.

This program avoids this problem by using a small language model directly: the small language model reads the typed
hiragana and writes the kanji-kana text together with the phrasal unit (bunsetsu) boundaries in one pass, with no
separate morphological analyzer.

https://github.com/user-attachments/assets/8806d070-e978-4a14-920b-7db2cb070582

Typing a Japanese passage at an ordinary speed: one Space converts each sentence. The live conversion, which converts
while the user types, is turned off here. In the third paragraph one phrasal unit is replaced by its second candidate:
the Right key moves to it, Space chooses. `docs/demo/record-demo.sh` records this video.

The passage typed in the video is quoted from Tobias Dantzig, *Number: The Language of Science* (edited by Joseph
Mazur), in the Japanese translation by Jun Mizutani: 『数は科学の言葉』 (水谷淳訳, 日経BP社, 2007), pp. 43–44.

## How it works

```
application (editor, browser, ...)
    |  keys typed by the user, the text before the cursor
    v
fcitx5
    |  key events, the text before the cursor (SurroundingText)
    v
SLM IME engine (llm-ime.so, loaded into the fcitx5 process)
    |-- romaji -> hiragana: the reading, shown in the preedit
    `-- converter (in the same process)
          |-- Transformer model   <- /usr/share/slm-ime/model (model.safetensors, tokenizer.json)
          |-- Anthy               dictionary candidates of a phrasal unit
          `-- user dictionary     <- ~/.local/share/slm-ime/user_dictionary.tsv
    |
    v
fcitx5 -> application: the preedit, the candidate window and the committed text
```

1. While the user types, the engine turns the romaji into hiragana and shows it in the preedit. Numbers, the symbols
   between them and English words stay as typed (`3.14`, `2027-01-01`, `UTF-8`, `printfde` -> `printfで`), so
   they are typed without turning SLM IME off. An English word that is all kana when typed, like `make`, becomes kana,
   and the word is offered among the candidates. `z/` types the middle dot `・`.
2. When the user presses the convert key, the engine takes the text before the cursor from the application through
   fcitx5. If the application does not provide it, the engine takes the text the user committed before in the same
   input field. The engine gives the converter the reading and the last 100 characters of that text.
3. The converter gives both to the model, together with the words of the [user dictionary](#user-dictionary) whose
   readings are found in the reading, and the model writes the kanji-kana text with `|` between the phrasal units
   (bunsetsu). The converter finds the reading of each phrasal unit and returns the phrasal units to the engine, which
   shows them.
4. When the user moves to a phrasal unit to change it, the engine asks the converter for its candidates. The
   converter returns the model's text, then the candidates of Anthy, which the model puts in order after the text
   before the phrasal unit.
5. When the user commits, the engine sends the text to the application through fcitx5. The choice is not recorded:
   another candidate changes that conversion only.

While the user pauses or types a punctuation mark, a live conversion replaces the kana in the preedit. The last
phrasal unit stays in kana unless the reading ends with a punctuation mark.
The live conversion can be turned off in the configuration of SLM IME in `fcitx5-configtool`; the reading then stays in
kana until the convert key is pressed.

## Accuracy

The figures of this section were measured with the model that is installed with the program,
trained on the Japanese Wikipedia, with nothing in the user dictionary. `MODEL_CARD.md` gives the figures
with and without words of a dictionary.

Compared with Mozc and Anthy, the open-source Japanese IMEs most widely used on Linux, it converts sentences of the
Japanese Wikipedia with fewer errors: 84 % of them without an error (Mozc 51 %, Anthy 44 %). Zenzai v3.2-small, the
conversion system of azooKey, which uses the GPT-2 model zenz together with a dictionary, converts 81 % of them without
an error. The difference is largest for long readings: of readings of 60 characters or more, it converts 52 % without
an error (Zenzai v3.2-small 46 %, Mozc 9 %, Anthy 3 %).

We compared the conversion with Zenzai, Mozc and Anthy on 36,116 examples from the Japanese Wikipedia that were not
used for training. Every example is a stretch of a sentence as a user types it: the reading of a few phrasal units
(bunsetsu), with the text before the cursor. Mozc and Anthy are given the reading only; this program and Zenzai are
also given the text before the cursor. The chart shows the readings of 20 characters or more, by length.

![Accuracy by the length of the reading: SLM-IME, Zenzai, Mozc and Anthy](docs/accuracy-by-length.svg)

A place to correct is a run of characters where the output differs from the correct text. Strict scoring counts every
different character as an error. Loose scoring also accepts another way of writing the same words: differences of
okurigana, kana or kanji, character width, numerals and symbols.

The training set has about 28.7 million examples from all of the Japanese Wikipedia. The model has about 70.9 million
parameters. The correct texts are the original sentences. The readings were written by Gemma 4 31B, a
large language model that needs GPUs, and the obvious errors were corrected by post-processing. The ideal for this
program is the accuracy of such a language model with this correction, on a PC without a GPU.

There is also an [extended model](https://github.com/oogasawa/fcitx5-slm-ime-extended-model), which is more accurate on
web pages because it learned from about 3 times as much text: all of the Japanese Wikipedia and web pages. It is kept in
a repository of its own because of the license of its training data, and is installed in place of the model of this
program.

## Speed

The model is computed on the CPU alone. On a mini PC, the ASUS MINIPC PN51-S1 (AMD Ryzen 7 5700U, 8 cores, 16 threads,
32 GB of DDR4-3200 memory, no GPU), a conversion takes 91 ms on average, 86 ms in the middle and 247 ms at most, on
100 phrasal units of FineWeb-2 text. On an arm64 machine, the NVIDIA DGX Spark (20 cores), it takes 67 ms on average,
62 ms in the middle and 236 ms at most. The wait is not noticeable in use.

## Integration of Anthy for the alternative kanji

Once the SLM has decided the kanji-kana text and the phrasal units (bunsetsu), choosing among alternative kanji for
one phrasal unit is a well-defined job, and Anthy (`libanthy`) is exactly the right tool for it. Anthy is installed
together with this program and called from inside the engine, so the user does not set it up and does not
have to be aware of it. Choosing alternative kanji is the only job of Anthy: given the reading of one phrasal unit, it
reliably returns the alternative kanji. It is simple and robust, and it has done its work for many years. There is
nothing to improve by replacing something that already does its job this well, so this program does not reimplement
it; it relies on it. The SLM decides the phrasal units and gives the first candidate; Anthy supplies the other
candidates that the user steps through with the Space key. The order of the candidates for a phrasal unit is: the
SLM's answer, and then Anthy's candidates, which the SLM puts in order by
how likely it finds each of them after the text before the phrasal unit. Because Anthy has a dictionary,
it also reaches rare words, single kanji and proper nouns that a small model is weak at.

## Install with the Debian packages

The current version is 2.6; [Versions 1, 2 and 2.5](#versions-1-2-and-25) tells how it differs from the earlier ones.
The packages are built for Ubuntu 24.04 and Debian 13; the Ubuntu 24.04 package also installs on Ubuntu 26.04. The
program consists of two Debian packages:

- `fcitx5-slm-ime`, the engine that runs inside `fcitx5`, with the conversion, and the editor of the user
  dictionary
- `fcitx5-slm-ime-model`, the weights and the tokenizer of the model

`apt` installs the other packages that they need (`fcitx5`, Anthy and libraries). The two packages are on GitHub
Releases and not in an `apt` repository, so both files are named on the command line. The release has
`fcitx5-slm-ime` for Ubuntu 24.04 (`ubuntu24.04` in the file name) and Debian 13 (`deb13`), each for `amd64` and `arm64`
(`dpkg --print-architecture` prints the architecture of the machine); the model package is the same everywhere.
Download the files from <https://github.com/oogasawa/fcitx5-slm-ime/releases/latest> into one directory and run this
command in it (on Debian 13, `deb13` in place of `ubuntu24.04`):

```bash
sudo apt install ./fcitx5-slm-ime_*ubuntu24.04_$(dpkg --print-architecture).deb ./fcitx5-slm-ime-model_*_all.deb
```

Then follow [After installing](#after-installing).

Upgrade from an earlier version: the command above also removes `slm-ime-model`, the model package of version 2, and
`slm-ime-server`, the conversion server of version 1, and the package of 2.5.0 with a table of words for the dictionary
editor, which is not part of the program any more. The file in which these versions recorded the choices of the user
(`~/.local/share/slm-ime/user_history.tsv`) is left as it is and is not read. Restart fcitx5 after the upgrade.

### After installing

The packages do not add SLM IME to the input methods of fcitx5, and fcitx5 does not add it by itself. Add it as
follows.

1. Restart fcitx5:

   ```bash
   fcitx5 -r -d
   ```

   fcitx5 now knows SLM IME. Before the restart it does not, and SLM IME cannot be chosen in the next step.

2. Run `fcitx5-configtool`. In the tab "Input Method", select "SLM IME" in the list "Available Input Method", move it
   to the list "Current Input Method" with the button "Add" (an arrow) between the lists, and press "Apply".

   SLM IME is now among the current input methods. Nothing else has to be set: the model and the keys of the Default
   profile are used as they are. When SLM IME is the only Japanese input method in the list, `Ctrl+Space` or
   `半角/全角` turns it on and off.

3. When Mozc or another Japanese input method is also in "Current Input Method", the key still turns that one on. To
   use SLM IME, select the other one in "Current Input Method" in `fcitx5-configtool`, press
   "Remove" and then "Apply".

   `Ctrl+Space` or `半角/全角` now turns SLM IME on and off.

These steps need a desktop on which fcitx5 is the input method framework. GNOME on Ubuntu and Debian uses IBus instead:
there, run `im-config -n fcitx5` and log out and in again before step 1.

## Install with the RPM packages

The packages are the same two: `fcitx5-slm-ime` and `fcitx5-slm-ime-model`. On Fedora, install them from the COPR
repository [`oogasawa/fcitx5-slm-ime`](https://copr.fedorainfracloud.org/coprs/oogasawa/fcitx5-slm-ime/), so that `dnf
upgrade` also upgrades them (tested on Fedora 43 and 44):

```bash
sudo dnf copr enable oogasawa/fcitx5-slm-ime
sudo dnf install fcitx5-slm-ime
```

Or download the packages for Fedora 44 from
<https://github.com/oogasawa/fcitx5-slm-ime/releases/latest> into one directory and run this command in it:

```bash
sudo dnf install ./fcitx5-slm-ime-*.rpm
```

Then follow [After installing](#after-installing).

## Install on Arch Linux

The two packages are not on the AUR yet. Their `PKGBUILD` files are in [`packaging/arch`](packaging/arch) (tested on
`x86_64`). Build and install the model first, then the program:

```bash
sudo pacman -S --needed base-devel git
git clone https://github.com/oogasawa/fcitx5-slm-ime.git
cd fcitx5-slm-ime/packaging/arch/fcitx5-slm-ime-model
makepkg -si
cd ../fcitx5-slm-ime
makepkg -si
```

The model is downloaded from Hugging Face. Then follow [After installing](#after-installing).

## Install from source

The engine needs fcitx5, CMake 3.16 or later, a C++20 compiler, Eigen 3.3 or later, Anthy (`anthy` or
`anthy-unicode`), `nlohmann-json` 3.2 or later and gettext.

```bash
# Ubuntu / Debian
sudo apt install fcitx5 libfcitx5core-dev libfcitx5config-dev libfcitx5utils-dev fcitx5-modules-dev \
                 nlohmann-json3-dev libeigen3-dev libanthy-dev gettext cmake g++ pkg-config
cmake -S engine -B build -DCMAKE_INSTALL_PREFIX=/usr -DCMAKE_BUILD_TYPE=Release
cmake --build build
(cd build && ctest)
sudo cmake --install build
```

Then put the model in `/usr/share/slm-ime/model` (or in the directory named by the environment variable
`SLM_IME_MODEL_DIR` of fcitx5): `model.safetensors` and `tokenizer.json`, taken out of a model package (`dpkg-deb -x
PACKAGE.deb DIR`), or made from a checkpoint as in step 8 of [Train](#train). Then follow [After
installing](#after-installing).

In a source install the engine is still named `llm-ime`, its former name.

## Make a release

The release packages are made and checked by a program, `ReleaseMain` in `data-processing/plan`. It makes
version 2.5 and also version 1.5, the same program with the model computed in a separate server (see
[Versions 1, 2 and 2.5](#versions-1-2-and-25)). The tag says which: `v2.` is version 2.5 and `v1.` is version 1.5 (the
`1.x` branch). It builds the engine from the tag
in a new container of each target, builds the model packages, installs the built files in new containers and
types a reading into fcitx5, and upgrades from the previous release (2.1.0 for
2.5, 1.3.0 for 1.5). It stops at the first failed step.

The targets of 2.5 are Ubuntu 24.04 and Debian 13, each `amd64` and `arm64`, and Fedora 44. Version 1.5 has the four
Debian and Ubuntu targets only; its packages also include `slm-ime-server`, and on Debian 13 `amd64` the program also
checks that an installation of 1.5 moves to 2.5, where the model package changes with the engine.

It runs on a machine with Java 25, git, `kubectl` (the `amd64` containers are pods) and `ssh` to the `arm64` machine,
whose `docker` needs `sudo`: `SLM_IME_SUDO_PASSWORD_COMMAND` names a command that prints the password. Make the jar
with `mvn package -pl data-processing/plan -am`, and run it in a checkout of `main` for both versions. The tag is `v`
followed by the version of `debian/changelog` (and, for 2.5, of the Fedora spec), with `-` for `~`. The work directory
needs:

- `input/standard/tokenizer.json`
- `input/standard/model.safetensors` for 2.5, `input/standard/model.pt` for 1.5
- for 1.5 only, `input/version2.5/` with `fcitx5-slm-ime` and `fcitx5-slm-ime-model` of 2.5 for
  Debian 13 `amd64`, taken from `out/` of the build of 2.5, which therefore comes first

The checksums of the input files are written in the code; the build stops while one of them is not written. A build of
1.5 takes the packaging of the model packages (`packaging/model/*-torchscript`) and the typing program from the `HEAD`
of the checkout, because the `1.x` branch has neither.

```bash
JAR=data-processing/plan/target/plan-2.5.1-shaded.jar
MAIN=com.github.oogasawa.slmime.dataprocessing.plan.release.ReleaseMain
java -cp $JAR $MAIN build v2.5.1 WORK_DIR    # in the repository
java -cp $JAR $MAIN publish WORK_DIR         # a draft on GitHub Releases, after the tag is pushed
```

`build` leaves the files to publish and `SHA256SUMS` in `WORK_DIR/out` and writes `WORK_DIR/release-report.tsv`.
`publish` creates the draft only if the report has every check as succeeded and the files still have the reported
checksums. The draft of 1.5 is not marked as the latest release.

## Keys

The keys are shown and changed in `fcitx5-configtool`: select SLM IME among the input methods and press the configure
button. Choose a profile (Default, MS-IME or ATOK) or change the keys one by one. The button next to "Table of the keys
of every profile" opens a table of the keys of every profile in a browser.

## User dictionary

The names and terms of your own work that the model does not know go into the user dictionary. For example, the sentence
`あおばけいさんきをつかう。` is converted to `青葉計算機を使う。`; with the word `蒼葉計算機`
in the user dictionary, it becomes `蒼葉計算機を使う。`.

![The window of the user dictionary](docs/user-dictionary.png)

To open the window, select SLM IME in `fcitx5-configtool`, press the configure button, and press "Configure" next to
"Edit the user dictionary". The command `slm-ime-dictionary` opens the same window.

- **Add a word**: press "Add" and type the reading in hiragana and the word. "Kind" and "Field" are notes for yourself
  and may stay empty.
- **Change or delete words**: double-click a cell to change it. Select rows and press "Delete selected" to delete them.
- **Load many words at once**: "Load from a file..." adds the words of a file. Words that are already in the dictionary
  are not added twice.
- **Write the words to a file**: "Write to a file..." writes all words of the window to a file, as a backup or for
  another machine, where "Load from a file..." reads it.

Press "Save" at the end. The words are used from the next conversion on, without a restart of fcitx5.

A word is used if its reading has 5 kana or more and the word itself has 3 characters or more. The other words are shown
in grey and are not used.

### The file of words

A file to load is a text file in UTF-8 with one word per line: the reading, the word, the kind and the field, separated
by a TAB. The kind and the field may be left out, and a line that starts with `#` is a comment:

```
# reading<TAB>word<TAB>kind<TAB>field
おうもんきんゆうかいしょう	横紋筋融解症	term	medicine
あおばけいさんき	蒼葉計算機
```

The file that the dictionary tool of Mozc exports can be loaded as it is. Lines without a reading and a word are
skipped, and the window tells how many.

The user dictionary itself is a file of the same form, `~/.local/share/slm-ime/user_dictionary.tsv`.

## Train

The model learns from rows of a reading and the kanji-kana text of that reading, with the text before the cursor.
The kanji-kana text comes from published text. The readings and the phrasal unit (bunsetsu) boundaries are written by a
large language model, checked with dictionaries, and corrected where the check fails.

This section describes how the standard model `wikipedia-29M` was made, in the order of the work, with the program of
each step. The steps were run by the programs of `data-processing/plan`, which hold the order and the settings. They
also hold the addresses and directories of the machines on which we ran them, so they do not run elsewhere as they are.
The programs of the single steps below do.

The pairs made by steps 1 to 4 are published at
https://huggingface.co/datasets/oogasawa/fcitx5-slm-ime-training-data, as `wikipedia-29M_train.tsv` and
`wikipedia-29M_validation.tsv`.

```bash
mvn install                                                         # JDK 25 and Maven
pip install -r data-processing/src/main/python/requirements.txt
CORPUS_JAR=$(ls data-processing/corpus/target/corpus-*-shaded.jar)
PAIRS_JAR=$(ls data-processing/pairs/target/pairs-*-shaded.jar)
PROD_JAR=$(ls data-processing/prod/target/prod-*-shaded.jar)
PLAN_JAR=$(ls data-processing/plan/target/plan-*-shaded.jar)
PY=data-processing/src/main/python
```

### 1. Take the sentences out of Wikipedia

```bash
# the prose paragraphs of the articles of the dump: one line "title TAB paragraph"
java -cp $CORPUS_JAR -Djdk.xml.maxGeneralEntitySizeLimit=0 -Djdk.xml.totalEntitySizeLimit=0 \
     com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor \
     jawiki-20260701-pages-articles.xml.bz2 > jawiki_text.tsv
# chunk files wiki_<n>.tsv of 200 paragraphs each, one sentence per row
java -cp $CORPUS_JAR com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks jawiki_text.tsv CHUNK_DIR 0 200
```

The text is the dump of the Japanese Wikipedia of 2026-07-01. The first program skips redirects and pages that are not
articles, and removes the wiki markup with simple rules. The second one cuts the paragraphs into sentences and writes
them in chunks. The model uses all 50,586 chunks, the whole Wikipedia.

### 2. Have a language model write the readings

```bash
# ORDER_FILE has the path of one chunk per line; WORKERS chunks are worked on at a time
java -jar $PAIRS_JAR LLM_URL google/gemma-4-31B-it WORKERS ORDER_FILE PAIRS_DIR
```

`LLM_URL` is the chat completions URL of an OpenAI-compatible server that serves Gemma 4; set one up as you like, for
example with [vLLM](https://docs.vllm.ai/). For every paragraph, Gemma 4 first cuts the sentences into phrasal units,
and then writes the reading of every unit. The result is a file `<chunk>_pairs.tsv`, in which a sentence is written as
a reading and as kanji-kana text, both cut by `|`; the n-th unit of the reading answers the n-th unit of the text.
This is the only step that needs a large language model.

Gemma 4 does not always do as it is told. Some rows are not sentences of the article but answers of Gemma 4 itself,
such as 「OCRテキストが入力されていません。解析対象のテキストをご提示ください。」 These rows were not removed: the model was
trained with them. In the published data, a row whose text does not come from the paragraph of the article, mostly
such an answer, has an empty `title`: 3,278 of the 23,276,881 training pairs (0.014 %) and 27 of the 229,693
validation pairs.

### 3. Correct the readings with dictionaries

```bash
curl -O https://www.edrdg.org/kanjidic/kanjidic2.xml.gz
java -cp $CORPUS_JAR com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs jmdict_pairs.tsv
SUDACHI_DIC=$(python3 -c 'import os, sudachidict_full as d; print(os.path.join(os.path.dirname(d.__file__), "resources", "system.dic"))')
java --enable-native-access=ALL-UNNAMED -jar $PROD_JAR clean-readings PAIRS_DIR CLEAN_DIR \
     --kanjidic kanjidic2.xml.gz --jmdict jmdict_pairs.tsv --sudachi-dict $SUDACHI_DIC --workers 8
```

The language model gets some readings wrong (相互作用 read そうごさくよう, 来日 read らいにゅう). The
program checks that the reading of every phrasal unit can be made of the readings of its kanji in KANJIDIC2 or of its
words in JMdict and JMnedict. A reading that fails is replaced by the reading of Sudachi for the same stretch of the
sentence, if that one passes. A sentence that neither explains is marked `skip`: it is not used as an answer, only as
the text before the cursor of the sentences after it.

### 4. Set the test data apart

```bash
# the test chunks of wikipedia-5M: the number ends in 0 or 5, and the CRC32 of the file name, modulo 100, is 1
mkdir TEST_DIR
python3 -c 'import glob, os, shutil, sys, zlib
for p in glob.glob(sys.argv[1] + "/wiki_*_pairs.tsv"):
    n = os.path.basename(p)
    if n[-11] in "05" and zlib.crc32(n.encode()) % 100 == 1: shutil.copy(p, sys.argv[2])' CLEAN_DIR_5M TEST_DIR
# the other chunks without the test sentences
java -jar $PROD_JAR drop-eval-sentences TEST_DIR FW_TEST_DIR CLEAN_DIR SPLIT_DIR
```

The test data are those of the earlier standard model `wikipedia-5M`, so that the two models are measured on the same
sentences. They are the rows of 83 chunks whose number ends in 0 or 5 and whose file name has a CRC32 of 1 modulo 100;
their readings were written by Gemma 4 (`google/gemma-4-26B-A4B-it`) and corrected as in step 3. `CLEAN_DIR_5M` is the
directory of these chunks after step 3. The published benchmark, `wikipedia-benchmark.tsv`, has these sentences with
corrected readings. `FW_TEST_DIR` has the
FineWeb-2 test data of the extended model `wikipedia-fineweb2-78M`, made as in its README; they are not published, and
an empty directory may be given instead.

A chunk belongs as a whole to the training data, to the validation data or to the test data. The sentences of a chunk
come from neighboring articles, so rows of one chunk in two of them would leak the test text into the training.
`drop-eval-sentences` leaves out the 83 test chunks by name. Of the other chunks, those whose file name has a CRC32 of 0
modulo 100 are the validation data (step 5 chooses them), and the rest are the training data: 50,010 training chunks
and 493 validation chunks. A sentence that is the same as a sentence of the test data of Wikipedia or of FineWeb-2 is
removed from both: 167,124 rows of the training chunks and 1,766 rows of the validation chunks. The benchmark of the
section "Accuracy" is made from the test chunks of Wikipedia.

### 5. Make the training rows

```bash
java --enable-native-access=ALL-UNNAMED -jar $PROD_JAR build-context-data SPLIT_DIR DATA_DIR --test-percent 0 \
     --context-chars 100 --empty-percent 20 --partial-end-percent 20 --partial-start-percent 20 --hiragana-source
```

The program cuts each sentence the way a user types it, from left to right. A row is the reading of a few phrasal units
from a random place in a sentence, put after the last 100 characters of the text before it, and the answer is the
kanji-kana text of that reading with `|` kept.

- In 20 % of the rows the text before the cursor is left empty, so that the model also converts well in applications
  that do not tell what is before the cursor.
- 20 % of the training rows get a twin whose reading stops inside the okurigana or particles at the end of the last unit
  (`せいどがよ` for `せいどがよい`), as when the user has typed only a part of them.
- Another 20 % of the training rows get a twin whose reading starts inside the okurigana or particles of the unit
  before.
- The katakana of the readings is written in hiragana, as the user types it.

The first command writes `train.tsv` and `valid.tsv`, choosing the validation chunks by the hash of step 4;
`--test-percent 0` leaves `test.tsv` empty, as the test chunks are not in `SPLIT_DIR`. There are 28,671,746 training
rows and 229,693 validation rows. The test rows were not made again: `TEST_DATA_DIR/test.tsv` is the `test.tsv` that
the same program wrote from the test chunks for `wikipedia-5M`.

### 6. Add the hints

```bash
# the words that the hints are taken from; made for this step only
data-processing/src/main/shell/make_hard_words.sh --jmed-dir JMED_DIR --out hard_words.tsv
# the vocabulary is made from the rows without hints
PYTHONPATH=$PY python3 -c 'import sys
from train import build_tokenizer, load_tsv
build_tokenizer(load_tsv(sys.argv[1] + "/train.tsv")).save(sys.argv[1] + "/tokenizer.json")' DATA_DIR
mkdir HINT_DIR
cp DATA_DIR/tokenizer.json HINT_DIR/
jshell --class-path $PLAN_JAR - <<'EOF'
import com.github.oogasawa.slmime.dataprocessing.plan.ops.HintRows
var words = HintRows.loadHardWords(Path.of("hard_words.tsv"), 3)
var hints = HintRows.answerAware(words, 5, 10, 192, 38)
hints.convertFile(Path.of("DATA_DIR/train.tsv"), Path.of("HINT_DIR/train.tsv"), true, 8)
hints.convertFile(Path.of("DATA_DIR/valid.tsv"), Path.of("HINT_DIR/valid.tsv"), true, 8)
hints.convertFile(Path.of("TEST_DATA_DIR/test.tsv"), Path.of("HINT_DIR/test.tsv"), false, 8)
EOF
```

A part of the rows gets words of a dictionary in front, as `reading=word`; the user dictionary gives its words to the
model in the same form. The class `HintRows` of `data-processing/plan` adds them; it has no command of its own, so
`jshell` calls it. The dictionary is a table of hard words, 469,063 words from JMdict and JMED-DICT mini, which
`make_hard_words.sh` makes at the beginning of this step.
`JMED_DIR` has the four CSV files of JMED-DICT mini, downloaded from <https://sip3-d2.naist.jp/jmed-dict.html>; the
script fetches JMdict itself, so the number of words changes a little with its date.

Only this step uses the table. The input method does not need it, and it is not a user dictionary: hints work with a
small dictionary of the user's own words. The table is not published.

- A row gets a word if the reading of the word has 5 kana or more and is found in the reading of the row, and if the
  word has 3 characters or more and occurs in the answer of the row; at most 10 words.
- About a tenth of the rows with hints are to get one wrong word.
- 4,734,956 of the 28,671,746 training rows and 38,278 of the 229,693 validation rows have hints.
- The test rows get every word whose reading is found in the reading of the row, as the engine gives them
  (`false` above).

### 7. Train

```bash
torchrun --standalone --nproc_per_node=4 data-processing/src/main/python/train.py --data-dir HINT_DIR --run-name NAME \
         --epochs 8 --batch-size 1024 --lr 0.001 --num-workers 6 --d-model 512 --nhead 8 --enc-layers 6 \
         --dec-layers 6 --d-ff 2048 --dropout 0.1 --max-len 192 --amp tf32
```

The model is a Transformer of 512 dimensions, 8 heads, 6 encoder layers and 6 decoder layers. It reads characters: its
vocabulary is the characters of the training rows of step 5, 17,435 characters, and it has 70,936,091 parameters
(about 70.9 million). The program reads the vocabulary from `HINT_DIR/tokenizer.json`; if there is none, it builds one
from `train.tsv` and saves it there.

The optimizer is AdamW with a one-cycle schedule of the learning rate, whose highest value is 0.001. A step learns from
1,024 rows, shared by the four GPUs; `--num-workers 6` gives each GPU 6 processes that tokenize the rows, and
`--amp tf32` computes in TF32. The model was trained on four NVIDIA H200 GPUs, for 8 epochs, from 2026-12-31 12:02 to
2027-01-01 00:00. After every epoch the program saves `checkpoints/NAME/last.pt`, and `best.pt` when the loss on
`valid.tsv` is the lowest so far. The loss on `valid.tsv` fell in every epoch, from 0.0915 to 0.0454, and the released
model is `best.pt`, that of the 8th epoch. Two runs do not give the same weights bit for bit.

### 8. Export the model

```bash
python3 $PY/export_weights.py checkpoints/NAME/best.pt MODEL_DIR/model.safetensors 100     # version 2.5
python3 $PY/export_torchscript.py checkpoints/NAME/best.pt MODEL_DIR/model.pt 100          # version 1.5
cp HINT_DIR/tokenizer.json MODEL_DIR/
```

The first program writes the weights in the safetensors format, which the engine of version 2.5 reads; the second one
writes `model.pt` for version 1.5 (see [Versions 1, 2 and 2.5](#versions-1-2-and-25)). The last argument is the number
of characters of the text before the cursor, that of step 5. `MODEL_DIR` is the model directory of "Install from
source".
`engine/src/test/cpp/model-check.cpp` compares the C++ computation with PyTorch on cases that
`data-processing/src/main/python/eval/make_cpp_golden.py` writes from the same checkpoint.

### 9. Evaluate

```bash
# all test rows (the third argument; 300 if left out), with hints, and 8 examples printed
python3 $PY/eval/greedy_check.py checkpoints/NAME HINT_DIR 1000000 8
# the same rows without hints, compared with Mozc and Anthy; mozc_server must be running
python3 $PY/eval/greedy_check.py checkpoints/NAME HINT_DIR 1000000 8 TEST_DATA_DIR/test.tsv NAME.tsv
java --enable-native-access=ALL-UNNAMED -jar $PROD_JAR compare-systems cut TEST_DATA_DIR/test.tsv compared.tsv \
     NAME=NAME.tsv
```

The first program converts the rows of `test.tsv` with the checkpoint, in the same way as the engine (greedy decoding),
and prints the character error rate, the share of exact matches, the error rate of the `|` marks alone, and a few
examples. With a test file and a file name more, it converts that file and writes its output there. `compare-systems
cut` converts the same rows with Mozc and Anthy and prints the results of the three side by side; `compared.tsv` gets
the result of every row.

## Versions 1, 2 and 2.5

The aim is that anyone can install this program from their distribution, as Debian and Fedora packages. Such packages
may use only the libraries that the distribution provides. Version 1 computed the model in a server written in Java,
with a library (DJL) that the distributions do not provide, so its package had to carry DJL, PyTorch and a Java
runtime of its own. Version 2 computes the same model inside the engine, in C++ with Eigen, which every distribution
provides. The functions are the same.

What users missed in version 2 was a user dictionary. A conventional input method adds the user's words to the
dictionary of its morphological analyzer. This program has no morphological analyzer: the model reads the typed hiragana
and writes the whole sentence in one pass, so there was no place to put the words. Version 2.5 gives them to the model
as hints. When the typed hiragana contains the reading of a word in the [user dictionary](#user-dictionary), the model
gets that word together with the sentence:

```
hint:   あおばけいさんき = 蒼葉計算機
typed:  あおばけいさんきをつかう。
result: 蒼葉計算機を使う。
```

The model was trained to read such hints, also with wrong words among them, so that it learns to use a word where it
fits the sentence. The user's own words thus take part in the conversion of the whole sentence, and the words around
them are chosen together with them. Only when the model fails to write a word, for example because of a kanji it was
never trained to write, is the word put in afterwards.

Version 2.6 keeps numbers and English words as typed inside a Japanese reading, as step 1 of
[How it works](#how-it-works) shows. An English word is kept when the romaji leaves a consonant that no kana takes
and the word is in a list of English words (the Debian package `wamerican` and terms of programming).

Version 1.5 has the functions and the model of version 2.5, but computes the model with PyTorch in a server, as
version 1 does.

## Models

The model is a package of its own and can be exchanged. It comes in two formats:
`model.pt` (TorchScript) for version 1.5, whose conversion server computes the model with PyTorch, and
`model.safetensors` for version 2.5, whose engine computes it in C++. A model package installs its weight file and
`tokenizer.json` in `/usr/share/slm-ime/model/`; one model package is installed at a time.

| Training text | Readings written by | Package for 1.5 | Package for 2.5 | Model files |
|---|---|---|---|---|
| Japanese Wikipedia | Gemma 4 | `fcitx5-slm-ime-model-torchscript`: [deb](https://github.com/oogasawa/fcitx5-slm-ime/releases/download/v1.5.0/fcitx5-slm-ime-model-torchscript_2-1_all.deb) | `fcitx5-slm-ime-model`: [deb](https://github.com/oogasawa/fcitx5-slm-ime/releases/download/v2.5.1/fcitx5-slm-ime-model_2-1_all.deb), [rpm](https://github.com/oogasawa/fcitx5-slm-ime/releases/download/v2.5.1/fcitx5-slm-ime-model-2-1.fc44.noarch.rpm) | [Hugging Face](https://huggingface.co/oogasawa/fcitx5-slm-ime) |

The packages are on GitHub Releases: [version 2.5.1](https://github.com/oogasawa/fcitx5-slm-ime/releases/tag/v2.5.1)
and [version 1.5.0](https://github.com/oogasawa/fcitx5-slm-ime/releases/tag/v1.5.0). Of version 1.5 only the model
package is there; the program is built from the source of the `1.x` branch. A model package has a version of its own, apart from that of the program. See [MODEL_CARD.md](MODEL_CARD.md).

The model is installed together with the program: see
[Install with the Debian packages](#install-with-the-debian-packages) and
[Install with the RPM packages](#install-with-the-rpm-packages).

## Future directions

**More training data.** The [extended model](https://github.com/oogasawa/fcitx5-slm-ime-extended-model) already shows
what more training data brings. It learned from about 3 times as much data as the standard model, made from all of the
Japanese Wikipedia and from web pages. The share of sentences that need no correction is 84 % on Wikipedia for both
models, and rose from 75 % to 81 % on web pages. It still runs on an ordinary CPU.

**Dictionaries of special fields.** The model takes the words of the [user dictionary](#user-dictionary) into account
when it converts a sentence. With well-prepared dictionaries of technical terms, for example of medicine, law or
engineering, the text of such a field should need fewer corrections, without training the model again.

**Voice input.** The model turns a sequence of kana into a sentence of kanji and kana, choosing the words by the
context. It does not matter to the model whether the kana were typed or spoken, so it may also serve as the kanji
conversion of a voice input system, after a speech recognizer that writes kana. This has not been tried yet.

## License

The source code is licensed under the Apache License 2.0 (see `LICENSE`).

The training data (pairs of a reading and kanji-kana text) and the trained models are licensed under the Creative
Commons Attribution-ShareAlike 4.0 International license (CC BY-SA 4.0,
https://creativecommons.org/licenses/by-sa/4.0/). They are made from the text of the Japanese Wikipedia
(https://ja.wikipedia.org/, CC BY-SA 4.0). The readings and the phrasal
unit (bunsetsu) boundaries were made by an LLM, Gemma 4 (Apache License 2.0), and checked with KANJIDIC2 and JMdict
(CC BY-SA 4.0, the Electronic Dictionary Research and Development Group) and Sudachi (SudachiDict, Apache License
2.0). The words of the hints in the training rows were taken from JMdict and from JMED-DICT mini (Nagai et al., Journal
of Natural Language Processing 33(1), 2026, https://doi.org/10.5715/jnlp.33.3).

Main dependencies of the engine: Eigen (MPL-2.0); nlohmann/json (MIT); Anthy (`libanthy`), LGPL-3 or later
(part of its dictionary data is GPL-2); fcitx5 (LGPL-2.1 or later).

## Related repositories and data

- [`Anthy-dicts`](https://github.com/oogasawa/Anthy-dicts): the dictionary data of readings and kanji words, from
  which the words of the training data are taken.
- [Training data](https://huggingface.co/datasets/oogasawa/fcitx5-slm-ime-training-data): the pairs of a reading and
  kanji-kana text that trained the model.
- [Trained model](https://github.com/oogasawa/fcitx5-slm-ime/releases): the model is published in the releases, as the
  package `fcitx5-slm-ime-model`.
