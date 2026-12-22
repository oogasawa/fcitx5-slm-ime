package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.evalprep.PyText;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * Java version of {@code prep/split_eval.py} (and {@code split_of} of {@code prep/build_dataset_g.py}).
 * Reads the environment variable {@code W}; takes no arguments.
 */
public final class SplitEvalOp implements Operation {

    @Override
    public String name() {
        return "split-eval";
    }

    @Override
    public String usage() {
        return "env W=DIR; copies the evaluation chunks of DIR/wiki_input (names ending 0.tsv or 5.tsv, split_of == test)"
                + " to DIR/eval/wiki_input and links the others into DIR/wiki_input_ends05";
    }

    /** CRC32 of the UTF-8 bytes of the chunk name, modulo 100, mapped to valid, test or train. */
    public static String splitOf(String chunkName, int validPercent, int testPercent) {
        CRC32 crc = new CRC32();
        crc.update(chunkName.getBytes(StandardCharsets.UTF_8));
        long bucket = crc.getValue() % 100;
        if (bucket < validPercent) {
            return "valid";
        }
        if (bucket < validPercent + testPercent) {
            return "test";
        }
        return "train";
    }

    @Override
    public int run(String[] args) throws IOException {
        String w = System.getenv("W");
        if (w == null) {
            throw new IllegalStateException("environment variable W is not set");
        }
        run(w, System.out);
        return 0;
    }

    /** Does the work for the directory {@code w} and prints the one result line to {@code out}. */
    public static void run(String w, PrintStream out) throws IOException {
        int nEval = 0;
        int nSelected = 0;
        List<String> names = new ArrayList<>();
        try (Stream<Path> s = Files.list(Path.of(w + "/wiki_input"))) {
            s.forEach(p -> names.add(p.getFileName().toString()));
        }
        names.sort(PyText.CODE_POINT_ORDER);
        for (String name : names) {
            if (!(name.endsWith("0.tsv") || name.endsWith("5.tsv"))) {
                continue;
            }
            String src = w + "/wiki_input/" + name;
            String chunk = name.substring(0, name.length() - 4) + "_pairs.tsv";
            if (splitOf(chunk, 1, 1).equals("test")) {
                // shutil.copy: content and permission bits, overwriting an existing file
                Path dst = Path.of(w + "/eval/wiki_input/" + name);
                Files.copy(Path.of(src), dst, StandardCopyOption.REPLACE_EXISTING);
                Set<PosixFilePermission> mode = Files.getPosixFilePermissions(Path.of(src));
                Files.setPosixFilePermissions(dst, mode);
                nEval++;
            } else {
                Path link = Path.of(w + "/wiki_input_ends05/" + name);
                Files.deleteIfExists(link);   // the link of an earlier run is made again
                Files.createSymbolicLink(link, Path.of(src));
                nSelected++;
            }
        }
        out.print("eval chunks " + nEval + " selected chunks " + nSelected + "\n");
        out.flush();
    }
}
