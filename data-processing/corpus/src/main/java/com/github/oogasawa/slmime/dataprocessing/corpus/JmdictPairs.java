package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Makes the reading pairs {@code jmdict_pairs.tsv} from the XML of JMdict and JMnedict.
 *
 * <p>For each {@code <entry>}, every kanji form {@code <keb>} that has a kanji is paired with every reading
 * {@code <reb>} that has only kana. The reading is written in hiragana. The pairs of all files are written in the
 * order they appear, each pair once, one {@code reading<TAB>word} per line.</p>
 *
 * <p>Usage, which downloads JMdict and JMnedict and writes the pairs:</p>
 * <pre>
 * java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs jmdict_pairs.tsv
 * </pre>
 *
 * <p>Example:</p>
 * <pre>{@code
 * JmdictPairs.write(List.of(Path.of("JMdict_e.gz"), Path.of("JMnedict.xml.gz")), Path.of("jmdict_pairs.tsv"));
 * // jmdict_pairs.tsv has lines such as "にほんご<TAB>日本語"
 * }</pre>
 */
public final class JmdictPairs {

    /** Logger of this class; it receives the download and write messages. */
    private static final Logger LOG = Logger.getLogger(JmdictPairs.class.getName());

    /** Matches a {@code keb} element (a kanji form) on one line; group 1 is its text. */
    private static final Pattern KEB = Pattern.compile("<keb>([^<]+)</keb>");
    /** Matches a {@code reb} element (a reading) on one line; group 1 is its text. */
    private static final Pattern REB = Pattern.compile("<reb>([^<]+)</reb>");

    /** Where JMdict with English glosses is downloaded from. */
    public static final String JMDICT_URL = "https://www.edrdg.org/pub/Nihongo/JMdict_e.gz";

    /** Where JMnedict, the dictionary of proper nouns, is downloaded from. */
    public static final String JMNEDICT_URL = "https://www.edrdg.org/pub/Nihongo/JMnedict.xml.gz";

    /** Not used; the class only has static methods. */
    private JmdictPairs() {
    }

    /**
     * Adds the text of every match of a tag pattern, without the surrounding white space.
     *
     * @param matcher the matcher of {@link #KEB} or {@link #REB} on one line
     * @param values  the list to add to
     */
    private static void addAll(Matcher matcher, List<String> values) {
        while (matcher.find()) {
            values.add(matcher.group(1).strip());
        }
    }

    /**
     * Adds the pairs of one entry: each kanji form that has a kanji with each reading that has only kana.
     *
     * @param kanjiForms the kanji forms of the entry
     * @param readings   the readings of the entry
     * @param pairs      the list to add the pairs to
     */
    private static void addPairs(List<String> kanjiForms, List<String> readings, List<String> pairs) {
        for (String kanji : kanjiForms) {
            if (!hasKanji(kanji)) {
                continue;
            }
            for (String reading : readings) {
                if (isKana(reading)) {
                    pairs.add(toHiragana(reading) + "\t" + kanji);
                }
            }
        }
    }

    /**
     * Downloads {@link #JMDICT_URL} and {@link #JMNEDICT_URL} next to {@code out}, writes their pairs to {@code out}
     * with {@link #write(List, Path)}, and deletes the two downloaded files.
     *
     * @param out the file to write, one {@code reading<TAB>word} per line
     * @return the number of pairs written
     * @throws IOException          if a download fails, a server does not answer 200, or a file cannot be written
     * @throws InterruptedException if a download is interrupted
     */
    public static int download(Path out) throws IOException, InterruptedException {
        return download(out, JMDICT_URL, JMNEDICT_URL);
    }

    /**
     * Downloads two dictionaries next to {@code out} and writes their pairs to {@code out}.
     *
     * @param out         the file to write, one {@code reading<TAB>word} per line
     * @param jmdictUrl   where JMdict is downloaded from
     * @param jmnedictUrl where JMnedict is downloaded from
     * @return the number of pairs written
     * @throws IOException          if a download fails, a server does not answer 200, or a file cannot be written
     * @throws InterruptedException if a download is interrupted
     */
    static int download(Path out, String jmdictUrl, String jmnedictUrl) throws IOException, InterruptedException {
        Path dir = out.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path jmdict = dir.resolve("JMdict_e.gz.partial");
        Path jmnedict = dir.resolve("JMnedict.xml.gz.partial");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        try {
            downloadTo(client, jmdictUrl, jmdict);
            downloadTo(client, jmnedictUrl, jmnedict);
            return write(List.of(jmdict, jmnedict), out);
        } finally {
            Files.deleteIfExists(jmdict);
            Files.deleteIfExists(jmnedict);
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
    private static void downloadTo(HttpClient client, String url, Path file) throws IOException, InterruptedException {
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
     * Extracts the pairs of every {@code <entry>} of a JMdict or JMnedict XML, in the order they appear.
     *
     * @param xml the XML text
     * @return the pairs, each as {@code reading<TAB>word}; a pair can appear more than once
     * @throws IOException if the text cannot be read
     */
    public static List<String> extract(BufferedReader xml) throws IOException {
        List<String> pairs = new ArrayList<>();
        List<String> kanjiForms = new ArrayList<>();
        List<String> readings = new ArrayList<>();
        boolean inEntry = false;
        String line;
        while ((line = xml.readLine()) != null) {
            if (line.contains("<entry>")) {
                inEntry = true;
                kanjiForms.clear();
                readings.clear();
            }
            if (inEntry) {
                addAll(KEB.matcher(line), kanjiForms);
                addAll(REB.matcher(line), readings);
            }
            if (line.contains("</entry>")) {
                inEntry = false;
                addPairs(kanjiForms, readings, pairs);
            }
        }
        return pairs;
    }

    /**
     * Tells whether a text has at least one kanji.
     *
     * @param text the text
     * @return true if some character is in U+4E00 to U+9FFF or U+3400 to U+4DBF
     */
    static boolean hasKanji(String text) {
        return text.codePoints().anyMatch(c -> (0x4E00 <= c && c <= 0x9FFF) || (0x3400 <= c && c <= 0x4DBF));
    }

    /**
     * Tells whether a text has only hiragana, katakana and the prolonged sound marks.
     *
     * @param text the text
     * @return true if every character is in U+3040 to U+30FF or is U+FF70
     */
    static boolean isKana(String text) {
        return text.codePoints().allMatch(c -> (0x3040 <= c && c <= 0x30FF) || c == 0xFF70);
    }

    /**
     * Downloads JMdict and JMnedict and writes their pairs to the file given as the only argument. An existing file
     * is kept as it is.
     *
     * @param args the file to write, such as {@code jmdict_pairs.tsv}
     * @throws IOException          if a download fails, a server does not answer 200, or the file cannot be written
     * @throws InterruptedException if a download is interrupted
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length != 1) {
            LOG.severe("usage: java -cp corpus-VERSION-shaded.jar "
                    + "com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs OUT.tsv");
            System.exit(2);
        }
        Path out = Path.of(args[0]);
        if (Files.exists(out)) {
            LOG.log(Level.INFO, "{0} already exists; it is kept as it is", out);
            return;
        }
        download(out);
    }

    /**
     * Converts the katakana U+30A1 to U+30F6 of a text to hiragana.
     *
     * @param text the text
     * @return the text with its katakana written in hiragana
     */
    static String toHiragana(String text) {
        StringBuilder result = new StringBuilder(text.length());
        text.codePoints().forEach(c -> result.appendCodePoint(0x30A1 <= c && c <= 0x30F6 ? c - 0x60 : c));
        return result.toString();
    }

    /**
     * Reads gzipped JMdict or JMnedict files and writes their pairs, each pair once, to {@code out}.
     *
     * @param gzXmlFiles the gzipped XML files, such as {@code JMdict_e.gz} and {@code JMnedict.xml.gz}, in the
     *                   order their pairs are to be written
     * @param out        the file to write, one {@code reading<TAB>word} per line
     * @return the number of pairs written
     * @throws IOException if a file cannot be read or {@code out} cannot be written; {@code out} is then not changed
     */
    public static int write(List<Path> gzXmlFiles, Path out) throws IOException {
        SequencedSet<String> unique = new LinkedHashSet<>();
        for (Path file : gzXmlFiles) {
            List<String> pairs;
            try (InputStream in = new GZIPInputStream(Files.newInputStream(file), 1 << 16)) {
                pairs = extract(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
            }
            LOG.log(Level.INFO, "{0}: {1} pairs", new Object[] {file.getFileName(), pairs.size()});
            unique.addAll(pairs);
        }
        // Written under another name and renamed when complete, so a failure leaves no half-written file at out.
        Path partial = out.resolveSibling(out.getFileName() + ".partial");
        try (BufferedWriter writer = Files.newBufferedWriter(partial, StandardCharsets.UTF_8)) {
            for (String pair : unique) {
                writer.write(pair);
                writer.write('\n');
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(partial);
            throw e;
        }
        Files.move(partial, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        LOG.log(Level.INFO, "Wrote {0} unique pairs to {1}", new Object[] {unique.size(), out});
        return unique.size();
    }
}
