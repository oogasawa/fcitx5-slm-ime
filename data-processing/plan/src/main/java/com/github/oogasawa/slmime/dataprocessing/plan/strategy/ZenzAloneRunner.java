package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Runs zenz v3.2-small alone (no dictionary, greedy decoding) on the rows of the benchmarks with a
 * {@code llama-server} on the CPU. The prompt, the limit and the server arguments are those of {@link Strategy2}
 * ({@link Strategy2#zenzPrompt}, {@link Strategy2#zenzMaxTokens}, {@link Strategy2#zenzServerArguments}); the
 * program {@code bench_zenz.py} of the earlier experiment is only the reference of the prompt. Zenzai
 * ({@link Strategy2#zenzaiRows}) uses the same rows.
 *
 * <p>Commands (arguments of {@link #main(String[])}):</p>
 * <ul>
 *   <li>{@code check GGUF SERVER ITEMS PREVIOUS PORT}: converts the first 100 items of the earlier input
 *       ({@code fw_items.json}) and compares the answers with the earlier output
 *       ({@code fw_zenz-v3.2-small.json});</li>
 *   <li>{@code run ROOT GGUF SERVER SHARD SHARDS PORT}: converts the rows {@code i} with {@code i % SHARDS == SHARD}
 *       of test-A and test-B and appends them to {@code ROOT/evaluation/zenz/out/BENCHMARK.shard-SHARD.jsonl}; rows
 *       that are already there are not converted again.</li>
 * </ul>
 * The server is started with {@code nice -n 19} and ended when the command ends.
 */
public final class ZenzAloneRunner {

    /** The logger of the runner. */
    private static final Logger LOG = Logger.getLogger(ZenzAloneRunner.class.getName());

    /**
     * The number of items that the check converts: the first 100 items of the earlier input, as the plan of step 10 of
     * strategy 2 sets for the comparison with the earlier output.
     */
    public static final int CHECK_ITEMS = 100;

    /** Reads and writes the JSON of the files and of the server. */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** No instance is made; the entry points are static. */
    private ZenzAloneRunner() {
    }

    /**
     * The check of the first {@link #CHECK_ITEMS} items of the earlier input against the earlier output.
     *
     * @param server   a started server
     * @param items    {@code fw_items.json} ({@code index}, {@code context_text}, {@code input} in katakana)
     * @param previous {@code fw_zenz-v3.2-small.json} ({@code index}, {@code output}, {@code ntok_prompt})
     * @return the indexes of the items whose answer or token count differs
     * @throws IOException if a file cannot be read or the server fails
     */
    public static List<Integer> check(Server server, Path items, Path previous) throws IOException {
        JsonNode input = MAPPER.readTree(Files.readString(items, StandardCharsets.UTF_8));
        JsonNode earlier = MAPPER.readTree(Files.readString(previous, StandardCharsets.UTF_8));
        List<Integer> differ = new ArrayList<>();
        for (int i = 0; i < Math.min(CHECK_ITEMS, input.size()); i++) {
            Answer answer = server.convert(input.get(i).path("context_text").asText(""),
                    input.get(i).path("input").asText());
            JsonNode old = earlier.get(i);
            if (old == null || old.path("index").asInt() != input.get(i).path("index").asInt()
                    || !old.path("output").asText().equals(answer.output())
                    || old.path("ntok_prompt").asInt() != answer.promptTokens()) {
                differ.add(input.get(i).path("index").asInt());
            }
        }
        return differ;
    }

    /**
     * Entry point: see {@link #run(String[], PrintStream)}.
     *
     * @param args the command and its arguments
     * @throws IOException if a step fails
     */
    public static void main(String[] args) throws IOException {
        int status = run(args, System.out);
        if (status != 0) {
            System.exit(status);
        }
    }

    /**
     * Fails if a file is not the model that is measured.
     *
     * @param gguf the model file
     * @throws IOException if the file cannot be read or its sha256 is not {@link Strategy2#ZENZAI_MODEL_SHA256}
     */
    private static void requireModel(Path gguf) throws IOException {
        String actual = sha256(gguf);
        if (!actual.equals(Strategy2.ZENZAI_MODEL_SHA256)) {
            throw new IOException("the model " + gguf + " has sha256 " + actual + ", not "
                    + Strategy2.ZENZAI_MODEL_SHA256);
        }
    }

    /**
     * Converts the rows of this part of both benchmarks and appends them to the part files.
     *
     * @param server the started server
     * @param root   the root of the data ({@code ROOT/evaluation/...})
     * @param shard  the number of this part
     * @param shards the number of parts
     * @param out    where the progress is printed
     * @throws IOException if a file cannot be read or written or the server fails
     */
    public static void run(Server server, Path root, int shard, int shards, PrintStream out) throws IOException {
        Path evaluation = new Strategy2DataLayout(root).evaluationDir();
        Path outDir = evaluation.resolve("zenz").resolve("out");
        Files.createDirectories(outDir);
        for (String benchmark : List.of("test-A", "test-B")) {
            List<Strategy2.ZenzaiRow> rows = Strategy2.zenzaiRows(
                    evaluation.resolve("strategy2").resolve("strategy2-v2__" + benchmark + ".full.selected.tsv"));
            Path file = Strategy2.zenzShardFile(outDir, benchmark, shard);
            Set<Integer> done = new HashSet<>();
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (!line.isBlank()) {
                        done.add(MAPPER.readTree(line).path("row").asInt());
                    }
                }
            }
            int converted = 0;
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                for (int i = shard; i < rows.size(); i += shards) {
                    if (done.contains(i)) {
                        continue;
                    }
                    Strategy2.ZenzaiRow row = rows.get(i);
                    Answer answer = server.convert(row.context(), Strategy2.toKatakana(row.reading()));
                    ObjectNode line = MAPPER.createObjectNode();
                    line.put("row", i);
                    line.put("output", answer.output());
                    if (answer.skipped()) {
                        line.put("skipped", true);
                    }
                    writer.write(MAPPER.writeValueAsString(line));
                    writer.newLine();
                    writer.flush();
                    if (++converted % 1000 == 0) {
                        out.println(benchmark + " part " + shard + ": " + converted + " rows converted");
                    }
                }
            }
            out.println(benchmark + " part " + shard + " done: " + converted + " rows converted now, " + done.size()
                    + " were there");
        }
    }

    /**
     * Runs one command (see the class description).
     *
     * @param args the command and its arguments
     * @param out  where the messages are printed
     * @return the exit status
     * @throws IOException if a step fails
     */
    public static int run(String[] args, PrintStream out) throws IOException {
        if (args.length == 6 && args[0].equals("check")) {
            Path gguf = Path.of(args[1]);
            requireModel(gguf);
            try (Server server = Server.start(Path.of(args[2]), gguf, Integer.parseInt(args[5]),
                    Path.of("zenz-check.server.log"))) {
                List<Integer> differ = check(server, Path.of(args[3]), Path.of(args[4]));
                out.println("items that differ from the earlier output: " + differ.size() + " " + differ);
                return differ.isEmpty() ? 0 : 1;
            }
        }
        if (args.length == 7 && args[0].equals("run")) {
            Path gguf = Path.of(args[2]);
            requireModel(gguf);
            Path root = Path.of(args[1]);
            int shard = Integer.parseInt(args[4]);
            Path log = new Strategy2DataLayout(root).evaluationDir().resolve("zenz")
                    .resolve("server-" + shard + ".log");
            Files.createDirectories(log.getParent());
            try (Server server = Server.start(Path.of(args[3]), gguf, Integer.parseInt(args[6]), log)) {
                run(server, root, shard, Integer.parseInt(args[5]), out);
            }
            return 0;
        }
        out.println("Usage: ZenzAloneRunner check GGUF SERVER ITEMS PREVIOUS PORT"
                + " | run ROOT GGUF SERVER SHARD SHARDS PORT");
        return args.length == 1 && args[0].equals("help") ? 0 : 2;
    }

    /**
     * The sha256 of a file as lower-case hexadecimal.
     *
     * @param file the file
     * @return the digest
     * @throws IOException if the file cannot be read
     */
    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 20];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What the model wrote for a row, or that the row does not fit the context of the model.
     *
     * @param output       the answer without {@code |}; empty when the row was skipped
     * @param skipped      whether the row was not converted because the prompt and the longest answer do not fit the
     *                     context of the model
     * @param promptTokens the number of tokens of the prompt
     */
    public record Answer(String output, boolean skipped, int promptTokens) {
    }

    /** A running {@code llama-server} and the calls to it. */
    public static final class Server implements AutoCloseable {

        /** The server process, or {@code null} for a server that was only attached to. */
        private final Process process;
        /** The client of the calls to the server. */
        private final HttpClient client = HttpClient.newHttpClient();
        /** The address of the server, {@code http://127.0.0.1:PORT}. */
        private final String base;

        /**
         * Attaches to a server that is already running (used by the tests with a stand-in server).
         *
         * @param port the port on 127.0.0.1
         * @return the server; closing it does not end any process
         */
        static Server attach(int port) {
            return new Server(null, port);
        }

        /**
         * Makes the object; nothing is started or checked.
         *
         * @param process the server process to end at {@link #close()}, or {@code null}
         * @param port    the port on 127.0.0.1
         */
        private Server(Process process, int port) {
            this.process = process;
            this.base = "http://127.0.0.1:" + port;
        }

        /**
         * Starts the server on the CPU and waits until it answers.
         *
         * @param server the {@code llama-server} program
         * @param gguf   the model file
         * @param port   the port on 127.0.0.1
         * @param log    the file for the output of the server
         * @return the running server
         * @throws IOException if it cannot be started, ends, or does not answer 200 on {@code /health} in 120 looks
         *                     made 1 s apart (each look waits up to 2 s)
         */
        public static Server start(Path server, Path gguf, int port, Path log) throws IOException {
            List<String> command = new ArrayList<>(List.of("nice", "-n", "19", server.toString()));
            command.addAll(Strategy2.zenzServerArguments(gguf.toString(), port));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.environment().put("LD_LIBRARY_PATH", server.getParent().toString());
            builder.environment().put("CUDA_VISIBLE_DEVICES", "-1");
            builder.redirectErrorStream(true).redirectOutput(log.toFile());
            Server started = new Server(builder.start(), port);
            try {
                started.waitUntilHealthy();
            } catch (IOException | RuntimeException e) {
                started.close();
                throw e;
            }
            return started;
        }

        /**
         * Looks at {@code /health} until the server answers 200: at most 120 looks, 1 s apart, each with a timeout of
         * 2 s. The numbers were chosen by hand; no measurement is recorded.
         *
         * @throws IOException if the process ended, the looks are used up, or the wait is interrupted
         */
        private void waitUntilHealthy() throws IOException {
            for (int i = 0; i < 120; i++) {
                if (!process.isAlive()) {
                    throw new IOException("llama-server ended with status " + process.exitValue());
                }
                try {
                    HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/health"))
                            .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200) {
                        return;
                    }
                } catch (IOException e) {
                    LOG.fine("the server is not ready: " + e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
            }
            throw new IOException("llama-server did not answer in two minutes");
        }

        /**
         * Posts a JSON body to the server and reads the JSON answer. A call waits up to 300 s for the answer (chosen by
         * hand; no measurement is recorded).
         *
         * @param path the path, such as {@code /completion}
         * @param body the request
         * @return the answer
         * @throws IOException if the call fails, the status is not 200, or the wait is interrupted
         */
        private JsonNode post(String path, ObjectNode body) throws IOException {
            try {
                HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + path))
                        .timeout(Duration.ofSeconds(300)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body))).build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() != 200) {
                    throw new IOException(path + " answered " + response.statusCode() + ": " + response.body());
                }
                return MAPPER.readTree(response.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }

        /**
         * Converts one reading: tokenizes the prompt of {@link Strategy2#zenzPrompt}, and, if the prompt and the
         * limit of {@link Strategy2#zenzMaxTokens} fit the context of the model, lets the model write the answer
         * greedily until the end of the text.
         *
         * @param context  the context, possibly empty
         * @param katakana the reading in katakana
         * @return the answer (a row that does not fit has an empty output and {@code skipped})
         * @throws IOException if the server fails
         */
        public Answer convert(String context, String katakana) throws IOException {
            ObjectNode tokenize = MAPPER.createObjectNode();
            tokenize.put("content", Strategy2.zenzPrompt(context, katakana));
            tokenize.put("add_special", false);
            tokenize.put("parse_special", true);
            JsonNode tokens = post("/tokenize", tokenize).path("tokens");
            int limit = Strategy2.zenzMaxTokens(katakana);
            if (tokens.size() + limit > Strategy2.ZENZ_CONTEXT_LENGTH) {
                return new Answer("", true, tokens.size());
            }
            ObjectNode completion = MAPPER.createObjectNode();
            completion.set("prompt", tokens);
            completion.put("n_predict", limit);
            completion.put("temperature", 0);
            completion.put("top_k", 1);
            completion.put("cache_prompt", false);
            String content = post("/completion", completion).path("content").asText("");
            return new Answer(content.replace("|", ""), false, tokens.size());
        }

        @Override
        public void close() {
            if (process == null) {
                return;
            }
            process.destroy();
            try {
                if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }
}
