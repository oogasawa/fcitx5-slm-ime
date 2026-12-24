package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.prod.DropEvalSentencesOp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads and writes files of bunsetsu data: a heading line, then one row per sentence with the columns
 * {@code hiragana}, {@code kanji}, {@code page}, {@code source} and an optional {@code skip}. The sentence of a row
 * is its {@code kanji} column without the bunsetsu marks {@code |}.
 *
 * <p>The steps of the strategies call it to join the chunks of one purpose into one file and to check the result
 * against a published file. It has only static methods and keeps no state.
 */
public final class BunsetsuRows {

    /** The log of the numbers of rows and of the result of the comparison with a published file. */
    private static final Logger logger = Logger.getLogger(BunsetsuRows.class.getName());

    /** Not instantiable: static helpers only. */
    private BunsetsuRows() {
    }

    /**
     * Writes the heading line of the first chunk and then the rows of all chunks to one file, without the rows whose
     * sentence is in {@code dropped}.
     *
     * @param chunks  the chunks, in the order to write them
     * @param out     the file to write
     * @param dropped the sentences whose rows are not written
     * @return the numbers of rows written and left out
     * @throws IOException if a chunk cannot be read or the file cannot be written
     */
    public static Written concatenate(List<Path> chunks, Path out, Set<String> dropped) throws IOException {
        long rows = 0;
        long droppedRows = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            boolean headingWritten = false;
            for (Path chunk : chunks) {
                try (BufferedReader reader = Files.newBufferedReader(chunk, StandardCharsets.UTF_8)) {
                    String heading = reader.readLine();
                    if (heading != null && !headingWritten) {
                        writer.write(heading);
                        writer.write('\n');
                        headingWritten = true;
                    }
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String sentence = DropEvalSentencesOp.sentence(line);
                        if (sentence != null && dropped.contains(sentence)) {
                            droppedRows++;
                            continue;
                        }
                        writer.write(line);
                        writer.write('\n');
                        rows++;
                    }
                }
            }
        }
        logger.log(Level.INFO, "Wrote {0} rows of {1} chunks to {2}; left out {3} rows of dropped sentences",
                new Object[] {rows, chunks.size(), out, droppedRows});
        return new Written(rows, droppedRows);
    }

    /**
     * Logs whether a file is the same as a published file, by comparing their SHA-256.
     *
     * @param file      the file that was made
     * @param name      the name of the published file, such as {@code wikipedia-5M_test-A.tsv}
     * @param published the SHA-256 of the published file
     * @return true if the SHA-256 of {@code file} is {@code published}
     * @throws IOException if the file cannot be read
     */
    public static boolean logIfSame(Path file, String name, String published) throws IOException {
        String sha256 = sha256(file);
        boolean same = sha256.equals(published);
        if (same) {
            logger.log(Level.INFO, "{0} is the same as {1} (SHA-256 {2})", new Object[] {file, name, sha256});
        } else {
            logger.log(Level.WARNING, "{0} is not the same as {1}: SHA-256 {2}, {1} has {3}",
                    new Object[] {file, name, sha256, published});
        }
        return same;
    }

    /**
     * Returns the sentences of the rows of a file, without empty ones.
     *
     * @param file a file of bunsetsu data with a heading line
     * @return the sentences
     * @throws IOException if the file cannot be read
     */
    public static Set<String> sentencesOf(Path file) throws IOException {
        Set<String> sentences = new HashSet<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line = reader.readLine();
            while ((line = reader.readLine()) != null) {
                String sentence = DropEvalSentencesOp.sentence(line);
                if (sentence != null && !sentence.isEmpty()) {
                    sentences.add(sentence);
                }
            }
        }
        return sentences;
    }

    /**
     * Returns the SHA-256 of a file, in lower-case hexadecimal.
     *
     * @param file the file
     * @return the SHA-256 of the bytes of the file
     * @throws IOException if the file cannot be read
     */
    public static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buffer)) > 0) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * The number of rows written to a file and the number of rows left out.
     *
     * @param rows        the rows written, without the heading line
     * @param droppedRows the rows left out because their sentence was to be dropped
     */
    public record Written(long rows, long droppedRows) {
    }
}
