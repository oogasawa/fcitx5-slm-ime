#!/usr/bin/env python3
"""Drop the evaluation sentences from the training sentence files.

Usage:
    drop_eval_sentences.py EVAL_WIKI_DIR EVAL_FW_DIR INPUT_DIR [INPUT_DIR ...] OUT_DIR

The evaluation sentences are column 2 (kanji) of every .tsv file in EVAL_WIKI_DIR and EVAL_FW_DIR.
The input files are the .tsv files named wiki_* or fw_* in each INPUT_DIR. They may be sentence
chunks (hiragana, kanji, page) or reading pairs (hiragana, kanji, page, source) whose columns are
split into bunsetsu with "|". A sentence is compared with the "|" removed, on both sides.

Each input file is written to OUT_DIR under the same name, without the rows whose sentence is an
evaluation sentence. An input file that is itself an evaluation chunk (same chunk name as a file in
an evaluation directory, ignoring a "_pairs" suffix) is not written. The first line (header) is kept.

After writing, every output file is read back and its rows are compared with the evaluation
sentences again. The last line printed is
    files=N skipped_eval_chunks=N rows_in=N rows_dropped=N rows_written=N eval_sentences_in_output=N
and eval_sentences_in_output must be 0. The exit code is 1 when it is not.
"""
import os
import sys


def sentence(line):
    cols = line.rstrip("\n").split("\t")
    if len(cols) < 2:
        return None
    return cols[1].replace("|", "")


def chunk_name(file_name):
    stem = file_name[:-len(".tsv")]
    if stem.endswith("_pairs"):
        stem = stem[:-len("_pairs")]
    return stem


def tsv_files(directory):
    return sorted(n for n in os.listdir(directory) if n.endswith(".tsv"))


def load_eval(dirs):
    sentences = set()
    chunks = set()
    for d in dirs:
        for name in tsv_files(d):
            chunks.add(chunk_name(name))
            with open(os.path.join(d, name), encoding="utf-8") as f:
                next(f, None)
                for line in f:
                    s = sentence(line)
                    if s:
                        sentences.add(s)
    return sentences, chunks


def count_eval_rows(path, eval_sentences):
    n = 0
    with open(path, encoding="utf-8") as f:
        next(f, None)
        for line in f:
            if sentence(line) in eval_sentences:
                n += 1
    return n


def main(argv):
    if len(argv) < 5:
        print(__doc__, file=sys.stderr)
        return 2
    eval_dirs = argv[1:3]
    input_dirs = argv[3:-1]
    out_dir = argv[-1]
    eval_sentences, eval_chunks = load_eval(eval_dirs)
    print(f"eval sentences={len(eval_sentences)} eval chunks={len(eval_chunks)}", flush=True)
    os.makedirs(out_dir, exist_ok=True)

    files = skipped = rows_in = dropped = written = in_output = 0
    for d in input_dirs:
        for name in tsv_files(d):
            if not name.startswith(("wiki_", "fw_")):
                continue
            if chunk_name(name) in eval_chunks:
                skipped += 1
                continue
            out_path = os.path.join(out_dir, name)
            if os.path.exists(out_path):
                print(f"output exists, refusing to overwrite: {out_path}", file=sys.stderr)
                return 2
            with open(os.path.join(d, name), encoding="utf-8") as src, \
                    open(out_path, "w", encoding="utf-8") as dst:
                header = next(src, None)
                if header is not None:
                    dst.write(header)
                for line in src:
                    rows_in += 1
                    if sentence(line) in eval_sentences:
                        dropped += 1
                        continue
                    dst.write(line)
                    written += 1
            in_output += count_eval_rows(out_path, eval_sentences)
            files += 1
            if files % 10000 == 0:
                print(f"{files} files, {dropped} rows dropped", flush=True)

    print(f"files={files} skipped_eval_chunks={skipped} rows_in={rows_in} rows_dropped={dropped} "
          f"rows_written={written} eval_sentences_in_output={in_output}", flush=True)
    return 0 if in_output == 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
