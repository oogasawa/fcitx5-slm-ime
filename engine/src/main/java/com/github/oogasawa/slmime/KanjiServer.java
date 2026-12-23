package com.github.oogasawa.slmime;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

/**
 * The conversion server of the fcitx5 engine: the HTTP requests of the engine, answered by {@link ImeApi} with the
 * kana-kanji model.
 *
 * <p>The parts that the requests share are actors, each taking its messages one at a time in the order they came:
 * the model ({@link KanjiModel}) and the dictionary candidates of Anthy. The requests themselves run each on a
 * virtual thread of its own. The requests that need the model take turns ({@link ModelGate}): a key's request goes
 * before the ones the engine marks as background, and of the live conversions and of the candidates fetched ahead
 * only the newest waiting is computed.</p>
 */
public class KanjiServer {

    private static final Logger log = Logger.getLogger(KanjiServer.class.getName());

    private final ActorSystem system = new ActorSystem("slm-ime-server");

    private final ActorRef<KanjiModel> model;

    private final ActorRef<CandidateSource> anthy;

    /** The model's last answers, so that Space after the live conversion of the same reading does not run it again;
     *  used only in the messages of {@link #model}. */
    private final RecentConversions recent = new RecentConversions(32);

    /** The requests of the fcitx5 engine, answered with this model. */
    private final ImeApi ime;

    /** Who goes next to the model. */
    private final ModelGate turns = new ModelGate(system.actorOf("turns", new ModelTurns()));

    /**
     * @param weights model.safetensors
     * @param tokenizer tokenizer.json
     * @param hints the user dictionary
     */
    public KanjiServer(Path weights, Path tokenizer, Path hints) throws IOException {
        model = system.actorOf("model", new KanjiModel(weights, tokenizer, hints));
        anthy = system.actorOf("anthy", AnthyCandidates.loadOrNone());
        ime = new ImeApi((kana, context) -> Actors.ask(model, m -> recent.answer(kana, context,
                        () -> m.translate(kana, context))),
                (reading, limit) -> Actors.ask(anthy, a -> a.candidates(reading, limit)),
                (reading, context, texts) -> Actors.ask(model, m -> m.scores(reading, context, texts)));
    }

    /** The requests that need the model, each waiting for its turn ({@link ModelGate}). */
    static void addModelContexts(HttpServer server, ImeApi ime, ModelGate turns, Filter guard) {
        server.createContext("/api/convert", ex -> answer(ex, body -> turns.answer(body, ime::convert))).getFilters().add(guard);
        server.createContext("/api/segment-convert", ex -> answer(ex, body -> turns.answer(body, ime::segmentConvert)))
                .getFilters().add(guard);
        server.createContext("/api/segment-candidates", ex -> answer(ex, body -> turns.answer(body, ime::segmentCandidates)))
                .getFilters().add(guard);
    }

    private static void answer(HttpExchange ex, JsonHandler handler) throws IOException {
        try {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            respond(ex, 200, handler.handle(body));
        } catch (Exception e) {
            log.warning("Request error: " + e.getMessage());
            respond(ex, 500, errorJson(String.valueOf(e.getMessage())));
        }
    }

    static String errorJson(String message) {
        JsonObject error = new JsonObject();
        error.addProperty("error", message);
        return error.toString();
    }

    private void handleReload(HttpExchange ex) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            respond(ex, 405, "{\"error\":\"method not allowed\"}");
            return;
        }
        answer(ex, body -> {
            int words = Actors.ask(model, m -> {
                int read = m.reloadHints();
                recent.clear();
                return read;
            });
            return "{\"words\":" + words + "}";
        });
    }

    private static void respond(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** Serves the requests of the engine on {@code port}; returns only when the thread is interrupted. */
    public void startAndBlock(int port) throws IOException {
        // The text the user types goes through this server, so it listens on this machine only unless told otherwise.
        String bind = System.getProperty("bind.address", "127.0.0.1");
        // Only the user's own engine may use it: it sends the token written here (AccessGuard)
        AccessGuard guard = new AccessGuard(AccessGuard.writeNewToken(tokenFile()), port);
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        // Every request on a thread of its own: the requests wait for each other only where they share a part
        // (the model, Anthy), each of which takes them one at a time.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        addModelContexts(server, ime, turns, guard);
        server.createContext("/api/health", ex -> respond(ex, 200, "{\"status\":\"ok\"}"));
        server.createContext("/api/reload-dictionary", this::handleReload).getFilters().add(guard);
        server.start();
        log.info("kana-kanji-server listening on :" + port);
        // block forever
        try {
            Thread.currentThread().join();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The file of the token the engine must send: {@code -Dtoken.file=PATH}, by default
     * {@code $XDG_DATA_HOME/slm-ime/server-token}, where the engine reads it.
     */
    private static Path tokenFile() {
        String path = System.getProperty("token.file");
        if (path != null && !path.isBlank()) {
            return Paths.get(path);
        }
        String data = System.getenv("XDG_DATA_HOME");
        if (data == null || data.isBlank()) {
            data = System.getProperty("user.home") + "/.local/share";
        }
        return Paths.get(data, "slm-ime", "server-token");
    }

    /** A request and a response that are both JSON text. */
    @FunctionalInterface
    private interface JsonHandler {
        String handle(String requestBody) throws Exception;
    }
}
