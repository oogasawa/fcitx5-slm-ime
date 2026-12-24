package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A public data set on Hugging Face, read by HTTP: the commit, the file list and byte ranges of the files.
 *
 * <p>No login is used, so only a public data set can be read. {@link #parquetFiles} must be called before
 * {@link #open}, because it records the sizes of the files. The instance is not thread-safe.
 */
public final class HfDatasetSource implements DatasetSource {
    /** The base URL of Hugging Face. */
    private static final String DEFAULT_HOST = "https://huggingface.co";
    /**
     * The maximum number of tries of one HTTP request; the wait before the next try is 2, 4, 8 and 16 seconds. A
     * larger value survives a longer outage of the server and makes a permanent failure take longer to report. Chosen
     * by hand; no measurement is recorded.
     */
    private static final int ATTEMPTS = 5;
    /** The JSON parser for the API replies. */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Finds the URL of the next page in a {@code Link} header. */
    private static final Pattern NEXT = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    /** The base URL of the server. */
    private final String host;
    /** The data set name, such as {@code owner/name}. */
    private final String repo;
    /** The directory of the Parquet files in the repository. */
    private final String dataDir;
    /** Waits between two attempts of a request. */
    private final Sleeper sleeper;
    /** The HTTP client; follows redirects. */
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30)).build();
    /** The sizes in bytes of the Parquet files seen by {@code parquetFiles}, by file name. */
    private final Map<String, Long> sizes = new HashMap<>();

    /**
     * Reads the data set from the public Hugging Face server (https://huggingface.co); the connection times out after
     * 30 seconds and each request after 5 minutes (chosen by hand; no measurement is recorded).
     *
     * @param repo    the data set name, such as {@code owner/name}
     * @param dataDir the directory of the Parquet files in the repository
     */
    public HfDatasetSource(String repo, String dataDir) {
        this(DEFAULT_HOST, repo, dataDir, Thread::sleep);
    }

    /**
     * As the public constructor, but with the server and the waiting given; a test uses it.
     *
     * @param host    the base URL of the server, without a trailing slash
     * @param repo    the data set name, such as {@code owner/name}
     * @param dataDir the directory of the Parquet files in the repository
     * @param sleeper waits between two attempts of a request
     */
    HfDatasetSource(String host, String repo, String dataDir, Sleeper sleeper) {
        this.host = host;
        this.repo = repo;
        this.dataDir = dataDir;
        this.sleeper = sleeper;
    }

    /**
     * Asks the API for the commit hash of the revision.
     *
     * @throws IOException if the request fails after its attempts, is interrupted, or the reply has no {@code sha}
     */
    @Override
    public String commitOf(String revision) throws IOException {
        String url = host + "/api/datasets/" + repo + "/revision/" + enc(revision);
        JsonNode n = JSON.readTree(get(url, null).body());
        return n.get("sha").asText();
    }

    /**
     * Encodes a text for use in a URL path.
     *
     * @param s the text, for example a revision name
     * @return the text in percent-encoding, a space as {@code %20}
     */
    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * Sends a GET request and returns the reply of status 200 or 206. A status of 429 or 5xx and an I/O error are
     * tried again with a growing wait; any other status fails at once.
     *
     * @param url   the URL
     * @param range the value of the {@code Range} header, or null for none
     * @return the reply; its body is read completely
     * @throws IOException if the status is not 200, 206, 429 or 5xx, if every attempt failed (the last failure is
     *                     thrown), or if the thread is interrupted while it waits (the interrupt flag is set again)
     */
    private HttpResponse<byte[]> get(String url, String range) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(5));
                if (range != null) {
                    b.header("Range", range);
                }
                HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
                int c = r.statusCode();
                if (c == 200 || c == 206) {
                    return r;
                }
                if (c != 429 && c < 500) {
                    throw new Final("HTTP " + c + " for " + url);
                }
                last = new IOException("HTTP " + c + " for " + url);
            } catch (Final e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            } catch (IOException e) {
                last = e;
            }
            if (attempt == ATTEMPTS - 1) {
                break;   // no wait after the last attempt
            }
            try {
                sleeper.sleep(2000L << attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
        throw last;
    }

    /**
     * Returns a source that reads the file by HTTP range requests; {@code parquetFiles} must have listed it first.
     *
     * <p>Nothing is sent until the first read. Each read is one request for exactly the bytes asked for.
     *
     * @throws NullPointerException if {@code parquetFiles} did not list the file
     */
    @Override
    public RangeSource open(String commit, String name) {
        long size = sizes.get(name);
        String url = host + "/datasets/" + repo + "/resolve/" + commit + "/" + dataDir + "/" + name;
        return new RangeSource() {
            @Override
            public long length() {
                return size;
            }

            @Override
            public byte[] read(long offset, int len) throws IOException {
                byte[] b = get(url, "bytes=" + offset + "-" + (offset + len - 1)).body();
                if (b.length != len) {
                    throw new IOException("short range read: " + b.length + " of " + len);
                }
                return b;
            }
        };
    }

    /**
     * Lists the Parquet files of the data directory, following the paged reply, and records their sizes.
     *
     * @throws IOException if a request fails after its attempts, or the reply cannot be read
     */
    @Override
    public List<String> parquetFiles(String commit) throws IOException {
        List<String> names = new ArrayList<>();
        String url = host + "/api/datasets/" + repo + "/tree/" + commit + "/" + dataDir;
        while (url != null) {
            HttpResponse<byte[]> r = get(url, null);
            for (JsonNode e : JSON.readTree(r.body())) {
                String path = e.get("path").asText();
                if ("file".equals(e.get("type").asText()) && path.endsWith(".parquet")) {
                    String name = path.substring(path.lastIndexOf('/') + 1);
                    names.add(name);
                    sizes.put(name, e.get("size").asLong());
                }
            }
            url = r.headers().firstValue("Link").map(l -> {
                Matcher m = NEXT.matcher(l);
                return m.find() ? m.group(1) : null;
            }).orElse(null);
        }
        names.sort(PyText::compare);
        return names;
    }

    /** A failure that another attempt cannot cure: a status other than 200, 206, 429 and 5xx. */
    private static final class Final extends IOException {
        /** The version of the serialized form; the exception is never serialized. */
        private static final long serialVersionUID = 1L;

        /**
         * Makes the failure.
         *
         * @param message the message
         */
        Final(String message) {
            super(message);
        }
    }

    /** The wait between two attempts; a test replaces it. */
    @FunctionalInterface
    interface Sleeper {
        /**
         * Waits.
         *
         * @param millis the time to wait in milliseconds
         * @throws InterruptedException if the thread is interrupted
         */
        void sleep(long millis) throws InterruptedException;
    }
}
