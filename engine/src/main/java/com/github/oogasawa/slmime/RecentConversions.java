package com.github.oogasawa.slmime;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The model's last answers, by reading and text before the cursor, so that the same conversion asked for twice
 * runs the model once: the live conversion of the whole reading and then the convert key (Space) for the same reading
 * ask for the same answer, the one through {@code /api/convert} and the other through {@code /api/segment-convert}.
 *
 * <p>The model answers greedily, the same reading in the same place always the same, until the user dictionary that
 * gives it its hints is read again ({@link #clear}). Plain object, used only in the messages of the model's actor,
 * which takes them one at a time.</p>
 */
final class RecentConversions {

    /** A model call that may throw. */
    @FunctionalInterface
    interface Conversion {
        String run() throws Exception;
    }

    private record Key(String reading, String context) {
    }

    private final int kept;
    private final Map<Key, String> answers;
    private int runs;

    /** @param kept how many answers are kept, the ones used last */
    RecentConversions(int kept) {
        this.kept = kept;
        this.answers = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, String> eldest) {
                return size() > RecentConversions.this.kept;
            }
        };
    }

    /** The answer kept for the conversion, or the one {@code conversion} gives, then kept; a failure is not kept. */
    String answer(String reading, String context, Conversion conversion) throws Exception {
        Key key = new Key(reading, context == null ? "" : context);
        String kept = answers.get(key);
        if (kept != null) {
            return kept;
        }
        runs++;
        String answer = conversion.run();
        if (answer != null) {
            answers.put(key, answer);
        }
        return answer;
    }

    /** Forgets every answer: the next conversion runs the model again. */
    void clear() {
        answers.clear();
    }

    /** How many times the model was run (for the tests). */
    int runs() {
        return runs;
    }
}
