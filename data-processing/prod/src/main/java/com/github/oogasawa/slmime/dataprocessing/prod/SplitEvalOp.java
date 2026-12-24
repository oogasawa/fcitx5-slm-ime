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
 * Java version of {@code prep/split_eval.py} (and {@code split_of} of {@code prep/build_dataset_g.py}): takes the
 * chunks of {@code W/wiki_input} whose names end in {@code 0.tsv} or {@code 5.tsv} and separates the ones kept for
 * evaluation from the ones used for training.
 *
 * <p>The directory {@code W} is given by the environment variable {@code W}; the operation takes no arguments. An
 * evaluation chunk is copied to {@code W/eval/wiki_input}; every other chosen chunk is linked (symbolically) into
 * {@code W/wiki_input_ends05}. Both directories must exist already.
 */
public final class SplitEvalOp implements Operation {
    /** Creates the operation; it keeps no state. */
    public SplitEvalOp() {
    }

    @Override
    public String name() {
        return "split-eval";
    }

    /**
     * Runs the operation on the directory named by the environment variable {@code W}.
     *
     * @param args ignored
     * @return 0
     * @throws IOException           when a file cannot be listed, copied or linked
     * @throws IllegalStateException when {@code W} is not set
     */
    @Override
    public int run(String[] args) throws IOException {
        String w = System.getenv("W");
        if (w == null) {
            throw new IllegalStateException("environment variable W is not set");
        }
        run(w, System.out);
        return 0;
    }

    /**
     * Separates the chosen chunks of a directory and prints one line with the two counts.
     *
     * @param w   the directory that holds {@code wiki_input}, {@code eval/wiki_input} and {@code wiki_input_ends05}
     * @param out receives the line "eval chunks N selected chunks M"
     * @throws IOException when a file cannot be listed, copied or linked, or a target directory does not exist
     */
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

    /**
     * Assigns a chunk to a split: the CRC32 of the UTF-8 bytes of the chunk name, modulo 100, is below {@code
     * validPercent} for valid, below {@code validPercent + testPercent} for test, and train otherwise. The result
     * depends on the name only, so a chunk keeps its split between runs.
     *
     * @param chunkName    the name of the pair file of the chunk, such as {@code x_pairs.tsv}
     * @param validPercent the share of chunks for validation, in percent
     * @param testPercent  the share of chunks for testing, in percent
     * @return {@code "valid"}, {@code "test"} or {@code "train"}
     */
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
    public String usage() {
        return "env W=DIR; copies the evaluation chunks of DIR/wiki_input (names ending 0.tsv or 5.tsv, split_of == test)"
                + " to DIR/eval/wiki_input and links the others into DIR/wiki_input_ends05";
    }
}
