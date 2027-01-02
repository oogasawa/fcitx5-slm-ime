package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A sentence of a benchmark with the readings of the two models, and the layout of the tables.
 *
 * <p>A table has one row for a bunsetsu: {@code sentence TAB bunsetsu TAB text TAB gemma TAB qwen}. A sentence in
 * which a reading is empty, or has another number of bunsetsu than the text, is one row with {@code bunsetsu}
 * {@code 1-N}.
 *
 * @param number the number of the sentence in the benchmark, 1 for the row under the header
 * @param text the bunsetsu of the kanji text
 * @param gemma the reading of Gemma
 * @param qwen the reading of Qwen
 */
record Sentence(int number, List<String> text, Reading gemma, Reading qwen) {

    static final String HEADER = "sentence\tbunsetsu\ttext\tgemma\tqwen";

    /**
     * The reading of a sentence by one model.
     *
     * @param parts one reading for each bunsetsu, or null when the reading cannot be cut like the text
     * @param raw the reading as it is, used when {@code parts} is null
     */
    record Reading(List<String> parts, String raw) {

        static Reading of(String reading, int bunsetsu) {
            String[] parts = reading.split("\\|", -1);
            return !reading.isBlank() && parts.length == bunsetsu ? new Reading(List.of(parts), "")
                    : new Reading(null, reading);
        }

        /** The reading of the bunsetsu {@code i}; empty when there is none. */
        String part(int i) {
            return parts == null ? "" : parts.get(i);
        }

        String joined() {
            return parts == null ? raw : String.join("|", parts);
        }
    }

    boolean aligned() {
        return gemma.parts() != null && qwen.parts() != null;
    }

    List<String> rows() {
        List<String> rows = new ArrayList<>();
        if (aligned()) {
            for (int i = 0; i < text.size(); i++) {
                rows.add(number + "\t" + (i + 1) + "\t" + text.get(i) + "\t" + gemma.part(i) + "\t" + qwen.part(i));
            }
        } else {
            rows.add(number + "\t1-" + text.size() + "\t" + String.join("|", text) + "\t" + gemma.joined() + "\t"
                    + qwen.joined());
        }
        return rows;
    }

    static List<Sentence> readTable(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<Sentence> sentences = new ArrayList<>();
        int i = 1;
        while (i < lines.size()) {
            String[] first = lines.get(i).split("\t", -1);
            int number = Integer.parseInt(first[0]);
            if (first[1].startsWith("1-")) {
                List<String> text = List.of(first[2].split("\\|", -1));
                sentences.add(new Sentence(number, text, Reading.of(first[3], text.size()),
                        Reading.of(first[4], text.size())));
                i++;
                continue;
            }
            List<String> text = new ArrayList<>();
            List<String> gemma = new ArrayList<>();
            List<String> qwen = new ArrayList<>();
            while (i < lines.size()) {
                String[] columns = lines.get(i).split("\t", -1);
                if (Integer.parseInt(columns[0]) != number) {
                    break;
                }
                text.add(columns[2]);
                gemma.add(columns[3]);
                qwen.add(columns[4]);
                i++;
            }
            sentences.add(new Sentence(number, text, new Reading(gemma, ""), new Reading(qwen, "")));
        }
        return sentences;
    }

    static void writeTable(Path file, List<Sentence> sentences) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        for (Sentence sentence : sentences) {
            lines.addAll(sentence.rows());
        }
        Files.write(file, lines, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
    }
}
