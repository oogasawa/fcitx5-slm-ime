package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.io.IOException;
import java.io.InputStream;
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

/**
 * Form (1), the original data of Wikipedia: the one XML dump file of the Japanese Wikipedia.
 *
 * <p>The starting point of all strategies is the one dump {@link #ORIGINAL_NAME}, md5 {@link #MD5}. A dump of another
 * version gives other chunks, and the published test-A could no longer be made again. A value of this type is made by
 * {@link #ensureAt(Path)}, so the file it refers to is on the local disk.</p>
 *
 * @param file the path of the dump file, such as {@code ROOT/wikipedia/1-original/all.xml.bz2}
 */
public record WikipediaDump(Path file) {

    /** The log of the download. */
    private static final Logger LOG = Logger.getLogger(WikipediaDump.class.getName());

    /** The name of the dump on the download site. */
    public static final String ORIGINAL_NAME = "jawiki-20260701-pages-articles.xml.bz2";

    /** The md5 of the dump {@link #ORIGINAL_NAME}. */
    public static final String MD5 = "47a1bdd67666e2554e9012919bc5ed4a";

    /** Where the dump {@link #ORIGINAL_NAME} is downloaded from. */
    public static final String URL = "https://dumps.wikimedia.org/jawiki/20260701/" + ORIGINAL_NAME;

    /**
     * Downloads {@link #URL} to {@code file}, through a temporary file {@code <file>.partial} that is moved to
     * {@code file} only after its md5 equals {@link #MD5}.
     *
     * @param file the path to write the dump to
     * @param url  the address to download, {@link #URL} except in the tests
     * @throws IOException          if the download fails, the server does not answer 200, or the md5 is wrong
     * @throws InterruptedException if the download is interrupted
     */
    static void download(Path file, String url) throws IOException, InterruptedException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path partial = file.resolveSibling(file.getFileName() + ".partial");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).GET().build();
        LOG.log(Level.INFO, "Downloading {0} to {1}", new Object[] {url, partial});
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IOException("Download of " + url + " answered " + response.statusCode());
        }
        MessageDigest md5 = newMd5();
        try (InputStream body = new DigestInputStream(response.body(), md5)) {
            Files.copy(body, partial, StandardCopyOption.REPLACE_EXISTING);
        }
        String actual = HexFormat.of().formatHex(md5.digest());
        if (!actual.equals(MD5)) {
            Files.delete(partial);
            throw new IOException("The md5 of the downloaded dump is " + actual + ", not " + MD5);
        }
        Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        LOG.log(Level.INFO, "Downloaded the dump to {0}, md5 {1}", new Object[] {file, actual});
    }

    /**
     * Makes sure that the dump is at {@code file}, and downloads it only if the file is not there.
     *
     * <p>The dump is kept locally, because it disappears from the download site when Wikimedia deletes old versions.
     * If the file is missing, it is downloaded from {@link #URL}. The download is written to {@code <file>.partial}
     * in the same directory and moved to {@code file} only after its md5 equals {@link #MD5}, so a file under the
     * name {@code file} is always the whole dump. An existing file is used as it is, without checking its md5.</p>
     *
     * <p>Example:</p>
     * <pre>{@code
     * WikipediaDataLayout wiki = new WikipediaDataLayout();
     * WikipediaDump dump = WikipediaDump.ensureAt(wiki.original.allXmlBz2());
     * // dump.file() is ~/kkime_termdict/wikipedia/1-original/all.xml.bz2
     * }</pre>
     *
     * @param file the path where the dump is to be, such as {@code ROOT/wikipedia/1-original/all.xml.bz2}
     * @return the dump at {@code file}
     * @throws IOException          if the download fails, the server does not answer 200, or the md5 of the
     *                              downloaded file is wrong
     * @throws InterruptedException if the download is interrupted
     */
    public static WikipediaDump ensureAt(Path file) throws IOException, InterruptedException {
        if (Files.exists(file)) {
            LOG.log(Level.INFO, "The dump is already at {0}", file);
            return new WikipediaDump(file);
        }
        download(file, URL);
        return new WikipediaDump(file);
    }

    /**
     * Returns a new MD5 digest.
     *
     * @return a new MD5 digest
     */
    private static MessageDigest newMd5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is not available in this JDK", e);
        }
    }
}
