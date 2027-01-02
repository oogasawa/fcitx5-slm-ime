package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The sentences whose readings are judged. {@code draw} picks sentences of each benchmark at random and writes
 * {@code readings.tsv} (the readings of the five tables), {@code blind.txt} (for each bunsetsu, the readings that
 * differ, in random order, without saying from which table or model they are) and {@code key.tsv}. {@code judge} takes
 * the verdicts written for {@code blind.txt} and writes {@code 600-sentences.tsv}.
 *
 * <p>Two readings that differ only in white space, width or katakana against hiragana are the same reading to judge.
 */
public final class Sample {

    static final String HEADER = "benchmark\tsentence\tbunsetsu\tfull text\ttext\tmodel\treading 1\treading 2"
            + "\treading 3\treading 4\treading 5";
    static final String JUDGED_HEADER = HEADER + "\tcorrect 1\tcorrect 2\tcorrect 3\tcorrect 4\tcorrect 5";

    private Sample() {
    }

    /**
     * Draws {@code count} sentences of every benchmark.
     *
     * @param tables the directory of the tables
     * @param out the directory of the files written
     * @param seed the seed of the random choice and of the order of the readings
     * @param count the number of sentences of each benchmark
     * @param names the names of the benchmarks
     * @throws IOException if a file cannot be read or written
     */
    public static void draw(Path tables, Path out, long seed, int count, List<String> names) throws IOException {
        Random random = new Random(seed);
        Random order = new Random(seed + 1);
        List<String> readings = new ArrayList<>(List.of(HEADER));
        List<String> blind = new ArrayList<>();
        List<String> key = new ArrayList<>();
        int id = 0;
        for (String name : names) {
            List<List<Sentence>> stages = new ArrayList<>();
            for (String stage : EffectTables.STAGES) {
                stages.add(Sentence.readTable(tables.resolve(stage + "-" + name + ".tsv")));
            }
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < stages.get(0).size(); i++) {
                indices.add(i);
            }
            Collections.shuffle(indices, random);
            for (int index : indices.subList(0, Math.min(count, indices.size())).stream().sorted().toList()) {
                Sentence first = stages.get(0).get(index);
                String full = String.join("", first.text());
                id++;
                blind.add("== " + id + " " + full);
                for (int i = 0; i < first.text().size(); i++) {
                    Set<String> distinct = new LinkedHashSet<>();
                    for (boolean gemma : new boolean[] {true, false}) {
                        StringBuilder row = new StringBuilder(name + "\t" + first.number() + "\t" + (i + 1) + "\t"
                                + full + "\t" + first.text().get(i) + "\t" + (gemma ? "gemma" : "qwen"));
                        for (List<Sentence> stage : stages) {
                            Sentence s = stage.get(index);
                            String reading = (gemma ? s.gemma() : s.qwen()).part(i);
                            row.append('\t').append(reading);
                            if (!normal(reading).isEmpty()) {
                                distinct.add(normal(reading));
                            }
                        }
                        readings.add(row.toString());
                    }
                    List<String> shown = new ArrayList<>(distinct);
                    Collections.shuffle(shown, order);
                    StringBuilder line = new StringBuilder((i + 1) + " " + first.text().get(i) + "|");
                    for (int k = 0; k < shown.size(); k++) {
                        if (shown.size() > 1) {
                            line.append(k > 0 ? " " : "").append((char) ('a' + k)).append(':');
                        }
                        line.append(shown.get(k));
                        key.add(id + "\t" + name + "\t" + first.number() + "\t" + (i + 1) + "\t"
                                + (char) ('a' + k) + "\t" + shown.get(k));
                    }
                    blind.add(line.toString());
                }
            }
        }
        Files.createDirectories(out);
        Files.write(out.resolve("readings.tsv"), readings, StandardCharsets.UTF_8);
        Files.write(out.resolve("blind.txt"), blind, StandardCharsets.UTF_8);
        Files.write(out.resolve("key.tsv"), key, StandardCharsets.UTF_8);
        System.out.println("sentences: " + id);
    }

    /**
     * Writes {@code 600-sentences.tsv} from the verdicts. A line of an answers file is the number of a sentence and
     * either {@code -} or the wrong readings, each the number of a bunsetsu and the letters of its wrong readings
     * ({@code 3a 5ab}; a bunsetsu with one reading has the letter {@code a}). Every sentence must have a line.
     *
     * @param dir the directory written by {@code draw}
     * @param answers the answers files
     * @throws IOException if a file cannot be read or written, or the verdicts do not fit the sentences
     */
    public static void judge(Path dir, List<Path> answers) throws IOException {
        Map<String, Map<String, String>> shown = new LinkedHashMap<>();
        Map<String, String> sentences = new LinkedHashMap<>();
        for (String line : Files.readAllLines(dir.resolve("key.tsv"), StandardCharsets.UTF_8)) {
            String[] c = line.split("\t", -1);
            shown.computeIfAbsent(c[0] + " " + c[3], k -> new LinkedHashMap<>()).put(c[4], c[5]);
            sentences.put(c[0], c[1] + "\t" + c[2]);
        }
        Set<String> wrong = new LinkedHashSet<>();
        Set<String> answered = new LinkedHashSet<>();
        for (Path file : answers) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                String[] words = line.strip().split("\\s+");
                if (!sentences.containsKey(words[0]) || !answered.add(words[0])) {
                    throw new IOException("unknown or repeated sentence: " + line);
                }
                for (int w = 1; w < words.length && !words[w].equals("-"); w++) {
                    String bunsetsu = words[w].replaceAll("[a-z]+$", "");
                    Map<String, String> choices = shown.get(words[0] + " " + bunsetsu);
                    for (char letter : words[w].substring(bunsetsu.length()).toCharArray()) {
                        if (choices == null || !choices.containsKey(String.valueOf(letter))
                                || words[w].length() == bunsetsu.length()) {
                            throw new IOException("no such reading: " + words[w] + " in " + line);
                        }
                        wrong.add(sentences.get(words[0]) + "\t" + bunsetsu + "\t" + choices.get(String.valueOf(letter)));
                    }
                    if (words[w].length() == bunsetsu.length()) {
                        throw new IOException("no letter: " + words[w] + " in " + line);
                    }
                }
            }
        }
        if (answered.size() != sentences.size()) {
            Set<String> missing = new LinkedHashSet<>(sentences.keySet());
            missing.removeAll(answered);
            throw new IOException("sentences without verdicts: " + missing);
        }
        List<String> judged = new ArrayList<>(List.of(JUDGED_HEADER));
        List<String> readings = Files.readAllLines(dir.resolve("readings.tsv"), StandardCharsets.UTF_8);
        for (String line : readings.subList(1, readings.size())) {
            String[] c = line.split("\t", -1);
            StringBuilder row = new StringBuilder(line);
            for (int stage = 0; stage < 5; stage++) {
                String reading = normal(c[6 + stage]);
                boolean right = !reading.isEmpty() && !wrong.contains(c[0] + "\t" + c[1] + "\t" + c[2] + "\t"
                        + reading);
                row.append('\t').append(right ? 1 : 0);
            }
            judged.add(row.toString());
        }
        Files.write(dir.resolve("600-sentences.tsv"), judged, StandardCharsets.UTF_8);
        System.out.println("rows: " + (judged.size() - 1) + ", wrong readings: " + wrong.size());
    }

    static String normal(String reading) {
        return MechanicalCleaner.plain(Normalizer.normalize(reading, Normalizer.Form.NFKC));
    }
}
