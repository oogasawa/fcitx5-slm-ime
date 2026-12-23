package com.github.oogasawa.slmime;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The requests that the fcitx5 engine ({@code fcitx5-llm-ime}) sends to its conversion server, answered with the
 * kana-kanji model as the converter of version 2 answers them.
 *
 * <p>The engine asks for the conversion of a typed hiragana string in three ways. It asks for the typed text cut into
 * bunsetsu, each with its reading and its candidates ({@link #segmentConvert}); for the candidates of one bunsetsu
 * whose reading it knows ({@link #segmentCandidates}); and for one candidate for the whole text
 * ({@link #convert}).</p>
 *
 * <p>Every method takes the request body and returns the response body, both JSON text. The model is reached through a
 * {@link Converter}, so this class needs neither the model nor a server to be tested.</p>
 */
public final class ImeApi {

    /** Converts typed hiragana to kanji-kana text with {@code |} between bunsetsu, given the text before the cursor. */
    @FunctionalInterface
    public interface Converter {
        String convert(String kana, String context) throws Exception;
    }

    /**
     * Scores texts of one reading with the model, given the text before it: the higher, the likelier the model
     * finds the text in that place. {@link #NONE} scores nothing, and the candidates keep the order of their source.
     */
    @FunctionalInterface
    public interface Scorer {
        /** One score per text, or {@code null} when the texts are not scored. */
        double[] scores(String reading, String context, List<String> texts) throws Exception;

        Scorer NONE = (reading, context, texts) -> null;
    }

    /** The user can pick among at least this many candidates for a bunsetsu, whatever the engine asked for. */
    private static final int AT_LEAST_CANDIDATES = 50;
    /** The model's answer is checked against the reading only if it cannot be explained better than this. */
    private static final double UNEXPLAINED_COST = 3.0;
    /** A reading explains the answer well if it costs no more than this. */
    private static final double EXPLAINED_COST = 1.0;
    /** The most characters of the end of a reading that are put back. */
    private static final int MOST_PUT_BACK = 3;

    private final Converter converter;
    private final CandidateSource alternatives;
    private final Scorer scorer;

    /** The candidates from the other source keep their order. */
    public ImeApi(Converter converter, CandidateSource alternatives) {
        this(converter, alternatives, Scorer.NONE);
    }

    /**
     * @param converter the model
     * @param alternatives where the candidates after the model's own come from
     * @param scorer puts those candidates in the order of the model
     */
    public ImeApi(Converter converter, CandidateSource alternatives, Scorer scorer) {
        this.converter = converter;
        this.alternatives = alternatives;
        this.scorer = scorer;
    }

    /** {@code {"input":..,"context":..}} to {@code {"candidates":[..]}}, the candidates for the whole text. */
    public String convert(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String joined = String.join("", segmentsOfAnswer(text(request, "input"), text(request, "context")));
        JsonObject response = new JsonObject();
        response.add("candidates", strings(List.of(joined)));
        response.addProperty("output", joined);
        return response.toString();
    }

    /** {@code {"input":reading,"context":..}} to {@code {"candidates":[..]}}, the candidates of one bunsetsu. */
    public String segmentCandidates(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String input = text(request, "input");
        String context = text(request, "context");
        String own = String.join("", segmentsOfAnswer(input, context));
        JsonObject response = new JsonObject();
        response.add("candidates", strings(withAlternatives(own, input, context, wanted(request))));
        response.addProperty("output", own);
        return response.toString();
    }

    /** {@code {"input":..,"context":..}} to {@code {"segments":[{"reading":..,"candidates":[..]},..]}}. */
    public String segmentConvert(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String input = text(request, "input");
        List<String> texts = segmentsOfAnswer(input, text(request, "context"));
        List<String> readings = ReadingAligner.readings(input, texts);
        JsonArray array = new JsonArray();
        for (int i = 0; i < texts.size(); i++) {
            JsonObject segment = new JsonObject();
            segment.addProperty("reading", readings.get(i));
            // not scored: every bunsetsu would cost a run of the model, and the engine asks for the candidates of one
            // bunsetsu when the user starts to choose among them
            segment.add("candidates", strings(withAlternatives(texts.get(i), readings.get(i), null, wanted(request))));
            array.add(segment);
        }
        JsonObject response = new JsonObject();
        response.add("segments", array);
        return response.toString();
    }

    /** The model's answer for the reading, cut into bunsetsu. */
    private List<String> segmentsOfAnswer(String input, String context) throws Exception {
        return segmentsOf(input, covered(input, converter.convert(input, context)));
    }

    /**
     * The candidates of one bunsetsu: the text of the model, then the other candidates, put in the order of the scores
     * the model gives them after the text before the bunsetsu ({@code context}). With a null context they keep the
     * order of their source.
     */
    private List<String> withAlternatives(String own, String reading, String context, int wanted) throws Exception {
        List<String> others = new ArrayList<>();
        for (String candidate : alternatives.candidates(reading, wanted)) {
            if (!own.equals(candidate) && !others.contains(candidate)) {
                others.add(candidate);
            }
        }
        double[] scores = others.isEmpty() || context == null ? null : scorer.scores(reading, context, others);
        List<String> all = new ArrayList<>();
        all.add(own);
        if (scores == null) {
            all.addAll(others);
        } else {
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < others.size(); i++) {
                order.add(i);
            }
            // stable: equal values keep their order
            order.sort(Comparator.comparingDouble((Integer i) -> -scores[i]));
            order.forEach(i -> all.add(others.get(i)));
        }
        return all;
    }

    /**
     * The model leaves out the last characters of a reading that ends inside a word: asked to convert せいどがよ it
     * answers 精度が. This puts the characters left out back, as they were typed (精度がよ). It does so only when the
     * answer cannot be explained as the conversion of the whole reading but can be explained, well, as the
     * conversion of the reading without its last one to three characters, and only for an answer of kanji, kana and
     * punctuation (an answer with letters or digits, such as AI for えーあい, does not follow the reading character by
     * character).
     */
    static String covered(String reading, String answer) {
        if (answer == null || answer.isEmpty() || reading.length() < 2) {
            return answer;
        }
        String plain = answer.replace("|", "");
        if (plain.isEmpty() || !onlyJapanese(plain)
                || ReadingAligner.alignmentCost(reading, plain) < UNEXPLAINED_COST) {
            return answer;
        }
        for (int k = 1; k <= MOST_PUT_BACK && k < reading.length(); k++) {
            if (ReadingAligner.alignmentCost(reading.substring(0, reading.length() - k), plain) <= EXPLAINED_COST) {
                return answer + reading.substring(reading.length() - k);
            }
        }
        return answer;
    }

    private static boolean onlyJapanese(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(c);
            boolean japanese = script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HAN || "ー々、。！？「」『』（）…・".indexOf(c) >= 0;
            if (!japanese) {
                return false;
            }
        }
        return true;
    }

    private static int wanted(JsonObject request) {
        int asked = request.has("n") && request.get("n").isJsonPrimitive() ? request.get("n").getAsInt() : 0;
        return Math.max(asked, AT_LEAST_CANDIDATES);
    }

    private static List<String> segmentsOf(String input, String modelOutput) {
        List<String> segments = new ArrayList<>();
        if (modelOutput != null) {
            for (String part : modelOutput.split("\\|", -1)) {
                if (!part.isEmpty()) {
                    segments.add(part);
                }
            }
        }
        if (segments.isEmpty()) {
            segments.add(input);
        }
        return segments;
    }

    private static String text(JsonObject object, String name) {
        return object.has(name) && !object.get(name).isJsonNull() ? object.get(name).getAsString() : "";
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }
}
