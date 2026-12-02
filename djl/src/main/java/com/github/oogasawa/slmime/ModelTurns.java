package com.github.oogasawa.slmime;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Whose turn it is to use the model: one request at a time, the ones asked for by a key the user pressed (Space)
 * before the ones the engine asks for on its own in the background (the live conversion, the conversion of a
 * predicted tail).
 *
 * <p>A background request waits in a lane of its own ({@code "live"}, {@code "head"}), in which only the newest
 * waits: an older one still waiting is answered {@code false}, superseded, since its reading is no longer what is
 * shown. A request asked for by a key is never superseded and goes before every background one still waiting.</p>
 *
 * <p>Plain object, used by one actor ({@code turns} of {@link KanjiServer}) that takes its messages one at a time; the
 * futures it hands out are completed by that actor and waited for by the threads of the requests.</p>
 */
final class ModelTurns {

    /** The lane of a background request that names none. */
    static final String DEFAULT_LANE = "background";

    private boolean busy;
    private final Deque<CompletableFuture<Boolean>> foreground = new ArrayDeque<>();
    private final Map<String, CompletableFuture<Boolean>> background = new LinkedHashMap<>();

    /**
     * A request asks for the model: the future completes {@code true} when it is its turn (at once when the model is
     * free), {@code false} when a newer background request of the same lane took its place first.
     *
     * @param lane {@code null} for a request asked for by a key, else the lane of the background request
     */
    CompletableFuture<Boolean> enter(String lane) {
        CompletableFuture<Boolean> turn = new CompletableFuture<>();
        if (!busy) {
            busy = true;
            turn.complete(true);
        } else if (lane == null) {
            foreground.addLast(turn);
        } else {
            CompletableFuture<Boolean> older = background.remove(lane);
            if (older != null) {
                older.complete(false);
            }
            background.put(lane, turn); // at the end: the lanes take their turns in the order they were last asked
        }
        return turn;
    }

    /** The request whose turn it was is done with the model: the next one waiting gets it. */
    void leave() {
        CompletableFuture<Boolean> next = foreground.pollFirst();
        if (next == null) {
            Iterator<CompletableFuture<Boolean>> lanes = background.values().iterator();
            if (lanes.hasNext()) {
                next = lanes.next();
                lanes.remove();
            }
        }
        if (next == null) {
            busy = false;
        } else {
            next.complete(true);
        }
    }

    /** How many requests wait for their turn. */
    int waiting() {
        return foreground.size() + background.size();
    }
}
