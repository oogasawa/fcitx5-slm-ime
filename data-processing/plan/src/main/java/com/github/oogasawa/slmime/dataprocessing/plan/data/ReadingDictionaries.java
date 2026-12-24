package com.github.oogasawa.slmime.dataprocessing.plan.data;

import com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The dictionaries that step 5 of strategy 1 uses to find and fix the readings that Gemma 4 wrote wrong.
 *
 * <p>{@link #ensureAt(Path, Path, Path)} downloads the dictionaries that are not on the local disk yet. Each file is
 * written under the name {@code <file>.partial} and moved to its name only when it is whole, so a file under its
 * name is always a whole dictionary.</p>
 *
 * @param kanjidic    KANJIDIC2, {@code kanjidic2.xml.gz}: the readings of each kanji
 * @param jmdict      {@code jmdict_pairs.tsv}: the readings of the words of JMdict and JMnedict, one
 *                    {@code reading<TAB>word} per line
 * @param sudachiDict the {@code system_full.dic} of SudachiDict full: the readings that replace the ones the
 *                    other two dictionaries cannot explain
 */
public record ReadingDictionaries(Path kanjidic, Path jmdict, Path sudachiDict) {

    /** The log of the downloads. */
    private static final Logger LOG = Logger.getLogger(ReadingDictionaries.class.getName());

    /** Where KANJIDIC2 is downloaded from. */
    public static final String KANJIDIC_URL = "https://www.edrdg.org/kanjidic/kanjidic2.xml.gz";

    /** The version of SudachiDict full. */
    public static final String SUDACHI_VERSION = "20261015";

    /**
     * Where the zip of SudachiDict full {@link #SUDACHI_VERSION} is downloaded from. The zip under {@code /v1/} has
     * the dictionary format that Sudachi 0.8 reads; the zip without {@code /v1/} has the legacy format.
     */
    public static final String SUDACHI_URL = "https://d2ej7fkh96fzlu.cloudfront.net/sudachidict/v1/"
            + "sudachi-dictionary-" + SUDACHI_VERSION + "-full.zip";

    /** The name of the dictionary file in the zip {@link #SUDACHI_URL}. */
    public static final String SUDACHI_FILE = "system_full.dic";

    /** The md5 of {@link #SUDACHI_FILE} in the zip {@link #SUDACHI_URL}. */
    public static final String SUDACHI_MD5 = "1805aecdd8ed16cd37b9f4b6d6ce2817";

    /**
     * Reads a gzip file to its end, so that a broken download is found.
     *
     * @param file the gzip file
     * @throws IOException if the file is not a whole gzip file
     */
    private static void checkGzip(Path file) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file), 1 << 16)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
    }

    /**
     * Checks the md5 of a file, and deletes the file if it is wrong.
     *
     * @param file     the file
     * @param expected the md5 the file must have, in lower-case hexadecimal
     * @throws IOException if the file cannot be read or its md5 is not {@code expected}
     */
    private static void checkMd5(Path file, String expected) throws IOException {
        MessageDigest md5;
        try {
            md5 = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is not available in this JDK", e);
        }
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), md5)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        String actual = HexFormat.of().formatHex(md5.digest());
        if (!actual.equals(expected)) {
            Files.delete(file);
            throw new IOException("The md5 of " + file + " is " + actual + ", not " + expected);
        }
    }

    /**
     * Downloads a URL to a file.
     *
     * @param client the HTTP client
     * @param url    the URL
     * @param file   the file to write
     * @throws IOException          if the download fails or the server does not answer 200
     * @throws InterruptedException if the download is interrupted
     */
    private static void download(HttpClient client, String url, Path file) throws IOException, InterruptedException {
        LOG.log(Level.INFO, "Downloading {0} to {1}", new Object[] {url, file});
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).GET().build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IOException("Download of " + url + " answered " + response.statusCode());
        }
        try (InputStream body = response.body()) {
            Files.copy(body, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Makes sure that the three dictionaries are at the given paths, and downloads only the ones that are not there.
     *
     * <p>{@code kanjidic} is downloaded from {@link #KANJIDIC_URL} as it is. {@code jmdict} is made by
     * {@link JmdictPairs#download(Path)}. {@code sudachiDict} is the file {@link #SUDACHI_FILE} taken out of the zip
     * {@link #SUDACHI_URL}, and its md5 must be {@link #SUDACHI_MD5}. An existing file is used as it is.</p>
     *
     * <p>Example:</p>
     * <pre>{@code
     * Path dir = Path.of("ROOT/dictionaries");
     * ReadingDictionaries dictionaries = ReadingDictionaries.ensureAt(
     *         dir.resolve("kanjidic2.xml.gz"), dir.resolve("jmdict_pairs.tsv"), dir.resolve("system_full.dic"));
     * }</pre>
     *
     * @param kanjidic    the path where KANJIDIC2 is to be
     * @param jmdict      the path where the pairs of JMdict and JMnedict are to be
     * @param sudachiDict the path where the dictionary of SudachiDict full is to be
     * @return the dictionaries at the three paths
     * @throws IOException          if a download fails, a server does not answer 200, or a file is broken
     * @throws InterruptedException if a download is interrupted
     */
    public static ReadingDictionaries ensureAt(Path kanjidic, Path jmdict, Path sudachiDict)
            throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        if (missing(kanjidic)) {
            Path partial = partialOf(kanjidic);
            download(client, KANJIDIC_URL, partial);
            checkGzip(partial);
            moveInPlace(partial, kanjidic);
        }
        if (missing(jmdict)) {
            Path partial = partialOf(jmdict);
            JmdictPairs.download(partial);
            moveInPlace(partial, jmdict);
        }
        if (missing(sudachiDict)) {
            Path zip = sudachiDict.resolveSibling("sudachi-dictionary-" + SUDACHI_VERSION + "-full.zip.partial");
            download(client, SUDACHI_URL, zip);
            Path partial = partialOf(sudachiDict);
            unzipOne(zip, SUDACHI_FILE, partial);
            Files.delete(zip);
            checkMd5(partial, SUDACHI_MD5);
            moveInPlace(partial, sudachiDict);
        }
        return new ReadingDictionaries(kanjidic, jmdict, sudachiDict);
    }

    /**
     * Tells whether a dictionary still has to be made, and makes its directory if so.
     *
     * @param file the path of the dictionary
     * @return true if the file is not there
     * @throws IOException if the directory cannot be made
     */
    static boolean missing(Path file) throws IOException {
        if (Files.exists(file)) {
            LOG.log(Level.INFO, "The dictionary is already at {0}", file);
            return false;
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        return true;
    }

    /**
     * Moves a whole file from its temporary name to its name.
     *
     * @param partial the temporary file
     * @param file    the name of the file
     * @throws IOException if the file cannot be moved
     */
    private static void moveInPlace(Path partial, Path file) throws IOException {
        Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        LOG.log(Level.INFO, "Made the dictionary {0}", file);
    }

    /**
     * Returns the temporary name {@code <file>.partial} of a file that is being made.
     *
     * @param file the path of the file
     * @return the path {@code <file>.partial} in the same directory
     */
    private static Path partialOf(Path file) {
        return file.resolveSibling(file.getFileName() + ".partial");
    }

    /**
     * Writes the one entry of a zip file whose name ends with {@code /name} or is {@code name}.
     *
     * @param zip  the zip file
     * @param name the file name of the entry
     * @param file the file to write the entry to
     * @throws IOException if the zip cannot be read or has no such entry
     */
    private static void unzipOne(Path zip, String name, Path file) throws IOException {
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().equals(name) || entry.getName().endsWith("/" + name)) {
                    Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                    return;
                }
            }
        }
        throw new IOException(zip + " has no entry " + name);
    }
}
