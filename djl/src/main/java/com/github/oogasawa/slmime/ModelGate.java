package com.github.oogasawa.slmime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.scivicslab.pojoactor.core.ActorRef;

import java.util.concurrent.CompletableFuture;

/**
 * The requests that use the model, each let in at its turn ({@link ModelTurns}): the ones asked for by a key the user
 * pressed first, the background ones after them, the newest of each lane only.
 *
 * <p>The engine marks a background request with {@code "background"} in its JSON body: a lane name
 * ({@code "live"}, {@code "candidates"}) or {@code true} for {@link ModelTurns#DEFAULT_LANE}. A request without it (every
 * request of an engine older than the mark) is one asked for by a key. A background request superseded before its
 * turn is answered {@code {"superseded":true}} at once, without the model.</p>
 */
final class ModelGate {

    /** The answer to a background request a newer one of its lane took the place of. */
    static final String SUPERSEDED = "{\"superseded\":true}";

    /** The work of a request: its JSON body to its JSON answer. */
    @FunctionalInterface
    interface Handler {
        String handle(String body) throws Exception;
    }

    private final ActorRef<ModelTurns> turns;

    ModelGate(ActorRef<ModelTurns> turns) {
        this.turns = turns;
    }

    /** The answer to the request, given when it is its turn; on the thread of the request, which waits for it. */
    String answer(String body, Handler handler) throws Exception {
        String lane = lane(body);
        CompletableFuture<Boolean> turn = Actors.ask(turns, t -> t.enter(lane));
        if (!turn.join()) {
            return SUPERSEDED;
        }
        try {
            return handler.handle(body);
        } finally {
            turns.tell(ModelTurns::leave);
        }
    }

    /** The lane of a background request, {@code null} for one asked for by a key (or a body that is not JSON). */
    static String lane(String body) {
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject request = parsed.getAsJsonObject();
            if (!request.has("background") || request.get("background").isJsonNull()) {
                return null;
            }
            JsonElement mark = request.get("background");
            if (mark.isJsonPrimitive() && mark.getAsJsonPrimitive().isBoolean()) {
                return mark.getAsBoolean() ? ModelTurns.DEFAULT_LANE : null;
            }
            String name = mark.getAsString();
            return name.isEmpty() ? null : name;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
