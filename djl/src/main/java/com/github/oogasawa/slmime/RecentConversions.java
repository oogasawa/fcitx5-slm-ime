package com.github.oogasawa.slmime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The model's last answers, by reading, text before the cursor and hints, so that the same conversion asked for twice
 * runs the model once: the live conversion of the whole reading and then the convert key (Space) for the same reading
 * ask for the same answer, the one through {@code /api/convert} and the other through {@code /api/segment-convert}.
 *
 * <p>The model answers greedily, the same reading in the same place always the same; the user's earlier choices are
 * in the key as the hints they are given as, so that one learned since makes a new answer. Plain object, used only
 * in the messages of the model's actor, which takes them one at a time.</p>
 */
final class RecentConversions {

    /** A model call that may throw. */
    @FunctionalInterface
    interface Conversion {
        String run() throws Exception;
    }

    private record Key(String reading, String context, List<DictionaryHints.Hint> hints) {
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
    String answer(String reading, String context, List<DictionaryHints.Hint> hints, Conversion conversion)
            throws Exception {
        Key key = new Key(reading, context == null ? "" : context, List.copyOf(hints));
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

    /** How many times the model was run (for the tests). */
    int runs() {
        return runs;
    }
}
