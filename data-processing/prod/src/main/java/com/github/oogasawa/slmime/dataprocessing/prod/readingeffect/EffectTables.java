package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;
import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Makes the tables {@code 1-raw-NAME.tsv}, {@code 2-mechanical-NAME.tsv}, {@code 3-jmdict-NAME.tsv},
 * {@code 4-kanjidic2-NAME.tsv} and {@code 5-sudachi-NAME.tsv}: the readings of Gemma and Qwen as read-kanji wrote them,
 * and after each of the four processes. The tables are made read-only and are never written over.
 */
public final class EffectTables {

    /** The names of the tables, without the name of the benchmark. */
    static final List<String> STAGES = List.of("1-raw", "2-mechanical", "3-jmdict", "4-kanjidic2", "5-sudachi");

    /** The number of sentences handed to a maker at a time. */
    private static final int PIECE = 500;

    private EffectTables() {
    }

    /** Makes the five tables of one benchmark. */
    public static void make(String name, Path gemma, Path qwen, Path outDir, Path kanjidic, Path jmdict,
            Path sudachiDict, int workers) throws Exception {
        List<Sentence> sentences = read(gemma, qwen);
        Processes.Dictionaries dictionaries = Processes.Dictionaries.load(kanjidic, jmdict);
        Files.createDirectories(outDir);
        List<List<Sentence>> stages = new ArrayList<>();
        for (int i = 0; i < STAGES.size(); i++) {
            stages.add(new ArrayList<>(sentences.size()));
        }
        try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(sudachiDict)) {
            ActorSystem system = new ActorSystem("effect-tables", workers);
            try {
                List<ActorRef<TableMaker>> makers = new ArrayList<>();
                for (int i = 0; i < workers; i++) {
                    makers.add(system.actorOf("maker-" + i,
                            new TableMaker(new Processes(dictionaries, sudachi.newSegmenter()))));
                }
                List<CompletableFuture<List<List<Sentence>>>> made = new ArrayList<>();
                for (int from = 0; from < sentences.size(); from += PIECE) {
                    List<Sentence> piece = sentences.subList(from, Math.min(from + PIECE, sentences.size()));
                    made.add(makers.get(from / PIECE % workers).ask(m -> m.make(piece)));
                }
                for (CompletableFuture<List<List<Sentence>>> future : made) {
                    for (List<Sentence> versions : future.join()) {
                        for (int i = 0; i < STAGES.size(); i++) {
                            stages.get(i).add(versions.get(i));
                        }
                    }
                }
            } finally {
                system.terminate();
            }
        }
        for (int i = 0; i < STAGES.size(); i++) {
            Path file = outDir.resolve(STAGES.get(i) + "-" + name + ".tsv");
            Sentence.writeTable(file, stages.get(i));
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r--r--"));
            System.out.println(file + ": " + stages.get(i).size() + " sentences");
        }
    }

    /** Joins the two files of read-kanji, {@code reading TAB text ...} under a header, which have the same texts. */
    static List<Sentence> read(Path gemma, Path qwen) throws IOException {
        List<String> g = Files.readAllLines(gemma, StandardCharsets.UTF_8);
        List<String> q = Files.readAllLines(qwen, StandardCharsets.UTF_8);
        if (g.size() != q.size()) {
            throw new IOException(gemma + " has " + g.size() + " lines, " + qwen + " has " + q.size());
        }
        List<Sentence> sentences = new ArrayList<>(g.size() - 1);
        for (int i = 1; i < g.size(); i++) {
            String[] a = g.get(i).split("\t", -1);
            String[] b = q.get(i).split("\t", -1);
            if (!a[1].equals(b[1])) {
                throw new IOException("row " + i + " has another text in " + qwen + ": " + b[1]);
            }
            List<String> text = List.of(a[1].split("\\|", -1));
            sentences.add(new Sentence(i, text, Sentence.Reading.of(a[0], text.size()),
                    Sentence.Reading.of(b[0], text.size())));
        }
        return sentences;
    }
}
