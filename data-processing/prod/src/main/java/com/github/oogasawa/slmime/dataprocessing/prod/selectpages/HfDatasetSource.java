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

/** A public data set on Hugging Face, read by HTTP: the commit, the file list and byte ranges of the files. */
public final class HfDatasetSource implements DatasetSource {

    private static final String DEFAULT_HOST = "https://huggingface.co";
    private static final int ATTEMPTS = 5;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern NEXT = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"");

    /** The wait between two attempts; a test replaces it. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final String host;
    private final String repo;
    private final String dataDir;
    private final Sleeper sleeper;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30)).build();
    private final Map<String, Long> sizes = new HashMap<>();

    public HfDatasetSource(String repo, String dataDir) {
        this(DEFAULT_HOST, repo, dataDir, Thread::sleep);
    }

    HfDatasetSource(String host, String repo, String dataDir, Sleeper sleeper) {
        this.host = host;
        this.repo = repo;
        this.dataDir = dataDir;
        this.sleeper = sleeper;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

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
                last = new IOException("HTTP " + c + " for " + url);
                if (c != 429 && c < 500) {
                    throw last;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            } catch (IOException e) {
                last = e;
                if (e.getMessage() != null && e.getMessage().startsWith("HTTP 4") && !e.getMessage().startsWith("HTTP 429")) {
                    throw e;
                }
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

    @Override
    public String commitOf(String revision) throws IOException {
        String url = host + "/api/datasets/" + repo + "/revision/" + enc(revision);
        JsonNode n = JSON.readTree(get(url, null).body());
        return n.get("sha").asText();
    }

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
}
