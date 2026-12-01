package com.github.oogasawa.slmime;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.scivicslab.pojoactor.core.ActorRef;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The requests that the fcitx5 engine ({@code fcitx5-llm-ime}) sends to its conversion daemon, answered with
 * the kana-kanji model.
 *
 * <p>The engine asks for the conversion of a typed hiragana string in four ways. It asks for the typed text
 * cut into bunsetsu, each with its reading and its candidates ({@link #segmentConvert}); for the candidates of
 * one bunsetsu whose reading it knows ({@link #segmentCandidates}); and for one candidate for the whole text
 * ({@link #convert}). It also reports what the user chose ({@link #record}) and asks for predictions
 * ({@link #predict}, {@link #continuation}); the model has nothing to answer to those two, so they get empty
 * answers.</p>
 *
 * <p>Every method takes the request body and returns the response body, both JSON text. The model is reached
 * through a {@link Converter}, so this class needs neither the model nor a server to be tested.</p>
 */
public final class ImeApi {

    /** Converts typed hiragana to kanji-kana text with {@code |} between bunsetsu, given the text before the cursor. */
    @FunctionalInterface
    public interface Converter {
        String convert(String kana, String context) throws Exception;

        /** The conversion with the user's earlier choices given to the model as hints; without them by default. */
        default String convert(String kana, String context, List<DictionaryHints.Hint> choices) throws Exception {
            return convert(kana, context);
        }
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

    private final Converter converter;
    private final CandidateSource alternatives;
    /** The user's earlier choices, an actor: learning runs there, after the answer is sent. */
    private final ActorRef<UserHistory> history;
    private final Scorer scorer;
    /** How much the order of the source of the other candidates counts against the scores of the model. */
    private final double sourceWeight;
    /** How the history is used and added to. */
    private final HistoryMode historyMode;
    /** Whether an answer says what was typed. */
    private final ReadingCheck readingCheck;
    /** The conversion used when the model's does not say what was typed, or {@code null}. */
    private final Converter dictionary;

    /**
     * @param converter the model
     * @param alternatives where the candidates after the model's own come from
     */
    public ImeApi(Converter converter, CandidateSource alternatives) {
        this(converter, alternatives, UserHistory.inMemory());
    }

    /**
     * @param converter the model
     * @param alternatives where the candidates after the model's own come from
     * @param history the candidates the user chose before, which come before the model's own
     */
    public ImeApi(Converter converter, CandidateSource alternatives, UserHistory history) {
        this(converter, alternatives, history, Scorer.NONE);
    }

    public ImeApi(Converter converter, CandidateSource alternatives, UserHistory history, Scorer scorer) {
        this(converter, alternatives, history, scorer, 0);
    }

    /**
     * @param sourceWeight the other candidates are put in the order of {@code score - sourceWeight * ln(1 + i)},
     *                     where {@code i} is the place of the candidate in the order of its source (Anthy, which
     *                     puts the words it finds more often first) and {@code score} is what the model gives it
     */
    public ImeApi(Converter converter, CandidateSource alternatives, UserHistory history, Scorer scorer,
                  double sourceWeight) {
        this(converter, alternatives, new ActorRef<>("history", history), scorer, sourceWeight);
    }

    public ImeApi(Converter converter, CandidateSource alternatives, ActorRef<UserHistory> history, Scorer scorer,
                  double sourceWeight) {
        this(converter, alternatives, history, scorer, sourceWeight, HistoryMode.fromProperty());
    }

    /**
     * @param historyMode how the history is used and added to ({@code -Dhistory.mode} when the other constructors
     *                    are used)
     */
    public ImeApi(Converter converter, CandidateSource alternatives, ActorRef<UserHistory> history, Scorer scorer,
                  double sourceWeight, HistoryMode historyMode) {
        this(converter, alternatives, history, scorer, sourceWeight, historyMode, ReadingCheck.NONE, null);
    }

    /**
     * @param readingCheck whether an answer says what was typed; an answer that does not is converted again
     *                     without the hints and the text before it, and failing that replaced by {@code dictionary}'s
     * @param dictionary the conversion of a dictionary-based converter (Anthy), bunsetsu separated by {@code |};
     *                   {@code null} for none
     */
    public ImeApi(Converter converter, CandidateSource alternatives, ActorRef<UserHistory> history, Scorer scorer,
                  double sourceWeight, HistoryMode historyMode, ReadingCheck readingCheck, Converter dictionary) {
        this.readingCheck = readingCheck;
        this.dictionary = dictionary;
        this.historyMode = historyMode;
        this.converter = converter;
        this.alternatives = alternatives;
        this.history = history;
        this.scorer = scorer;
        this.sourceWeight = sourceWeight;
    }

    /** {@code {"input":..,"context":..}} to {@code {"segments":[{"reading":..,"candidates":[..]},..]}}. */
    public String segmentConvert(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String input = text(request, "input");
        String context = text(request, "context");
        HistorySubstitution.Result answer = converted(input, context);
        JsonArray array = new JsonArray();
        for (int i = 0; i < answer.texts().size(); i++) {
            JsonObject segment = new JsonObject();
            segment.addProperty("reading", answer.readings().get(i));
            segment.add("candidates", strings(withAlternatives(answer.texts().get(i), answer.originals().get(i),
                    answer.readings().get(i), null, wanted(request))));
            array.add(segment);
        }
        JsonObject response = new JsonObject();
        response.add("segments", array);
        return response.toString();
    }

    /** {@code {"input":reading,"context":..}} to {@code {"candidates":[..]}}, the candidates of one bunsetsu. */
    public String segmentCandidates(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String input = text(request, "input");
        String context = text(request, "context");
        HistorySubstitution.Result answer = converted(input, context);
        String own = String.join("", answer.texts());
        JsonObject response = new JsonObject();
        response.add("candidates", strings(withAlternatives(own, String.join("", answer.originals()), input,
                context, wanted(request))));
        response.addProperty("output", own);
        if (request.has("debug") && request.get("debug").getAsBoolean()) {
            // for measuring the order: the other candidates in the order of their source, with the scores of the model
            List<String> others = new ArrayList<>(alternatives.candidates(input, wanted(request)));
            double[] scores = others.isEmpty() ? new double[0] : scorer.scores(input, context, others);
            response.add("sourceOrder", strings(others));
            JsonArray array = new JsonArray();
            for (double score : scores == null ? new double[0] : scores) {
                array.add(Double.isInfinite(score) ? -1e9 : score);
            }
            response.add("scores", array);
        }
        return response.toString();
    }

    /** {@code {"input":..,"context":..}} to {@code {"candidates":[..]}}, the candidates for the whole text. */
    public String convert(String body) throws Exception {
        return candidates(body);
    }

    /**
     * The choice of the user. {@code {"corrections":[{"reading":..,"chosen":..,"turnedDown":..},..]}} lists the
     * bunsetsu for which the user took another candidate than the first; each is kept in the history. The model
     * does not learn from it. {@code turnedDown} is the text offered for the reading (absent when not known): an
     * earlier choice that was put into it and that the user took out is forgotten, so that one correction undoes a
     * choice made by mistake, however often it was made. Anything else in the body, or a body that cannot be read,
     * changes nothing. With {@link HistoryMode#OFF} nothing is kept.
     */
    public String record(String body) {
        if (!historyMode.used()) {
            return "{}";
        }
        try {
            JsonObject request = JsonParser.parseString(body).getAsJsonObject();
            if (request.has("corrections") && request.get("corrections").isJsonArray()) {
                for (var element : request.getAsJsonArray("corrections")) {
                    JsonObject correction = element.getAsJsonObject();
                    String reading = text(correction, "reading");
                    String chosen = text(correction, "chosen");
                    String turnedDown = text(correction, "turnedDown");
                    if (!readingCheck.follows(reading, chosen)) {
                        // a text that does not say what was typed was not chosen for that reading
                        continue;
                    }
                    history.tell(h -> h.takeCorrection(reading, chosen, turnedDown));
                }
            }
        } catch (RuntimeException e) {
            // A body that is not what the engine sends is ignored.
        }
        return "{}";
    }

    /** Waits until the choices recorded so far are learned (for the tests: {@link #record} does not wait). */
    void awaitLearning() {
        Actors.ask(history, h -> null);
    }

    /**
     * Readings of earlier choices shorter than this are not given as hints ({@code -Dhistory.shortestHint}): the
     * model learned to judge choices of two bunsetsu (かんじをかく~漢字を書く), which carry the text they were chosen
     * in, and copies a short one of one bunsetsu, as the engine learned them before, wherever its reading is
     * (ようりょう~容量 into 要領良く).
     */
    private static final int SHORTEST_CHOICE = Integer.getInteger("history.shortestHint", 6);
    private static final UserHistory NO_HISTORY = UserHistory.inMemory();

    /** The model's answer for the reading, cut into bunsetsu, with the user's earlier choices used as the mode says. */
    private HistorySubstitution.Result converted(String input, String context) throws Exception {
        List<DictionaryHints.Hint> choices = historyMode.hints() ? choicesIn(input) : List.of();
        return withHistory(input, saying(input, context, choices,
                covered(input, converter.convert(input, context, choices))));
    }

    /**
     * The model's answer if it says what was typed. If not, the model is asked again without the hints and the text
     * before the reading, which may have led it astray; if that answer does not say it either, the dictionary's
     * conversion is taken, whose candidates the model puts in order when the user goes through them. The model's
     * answer is kept when there is nothing better.
     */
    private String saying(String input, String context, List<DictionaryHints.Hint> choices, String answer)
            throws Exception {
        if (answer == null || readingCheck.follows(input, answer)) {
            return answer;
        }
        if (!choices.isEmpty() || (context != null && !context.isEmpty())) {
            String again = covered(input, converter.convert(input, ""));
            if (again != null && !again.isEmpty() && readingCheck.follows(input, again)) {
                return again;
            }
        }
        String fallback = dictionary == null ? null : dictionary.convert(input, context);
        if (fallback != null && !fallback.replace("|", "").isEmpty() && readingCheck.follows(input, fallback)) {
            return fallback;
        }
        return answer;
    }

    /** The user's earlier choices whose readings the input holds, as hints {@code reading~text}. */
    private List<DictionaryHints.Hint> choicesIn(String input) {
        return Actors.ask(history, h -> h.matchesIn(input, SHORTEST_CHOICE)).stream()
                .filter(m -> m.chosen() != null)
                .map(m -> new DictionaryHints.Hint(input.substring(m.start(), m.end()), m.chosen(), '~'))
                .toList();
    }

    /** The model's answer cut into bunsetsu, with the user's earlier choices put in when the mode says so. */
    private HistorySubstitution.Result withHistory(String input, String modelOutput) {
        List<String> segments = segmentsOf(input, modelOutput);
        if (!historyMode.substitution()) {
            return HistorySubstitution.apply(input, segments, NO_HISTORY);
        }
        return Actors.ask(history, h -> HistorySubstitution.apply(input, segments, h));
    }

    /** Prefix predictions; none. */
    public String predict() {
        return "[]";
    }

    /** Continuations of the text before the cursor; none. */
    public String continuation(String body) {
        JsonObject response = new JsonObject();
        response.add("candidates", new JsonArray());
        return response.toString();
    }

    private String candidates(String body) throws Exception {
        JsonObject request = JsonParser.parseString(body).getAsJsonObject();
        String input = text(request, "input");
        String joined = String.join("",
                converted(input, text(request, "context")).texts());
        JsonObject response = new JsonObject();
        response.add("candidates", strings(List.of(joined)));
        response.addProperty("output", joined);
        return response.toString();
    }

    /** What the user chose before for the whole reading first, then the model's answer with the user's earlier
     *  choices put in, then the model's answer as it was, then the alternatives from the dictionary, without
     *  duplicates. */
    /**
     * The candidates of one bunsetsu: what the user chose before for the reading, the text of the model, and the
     * other candidates, put in the order of the scores the model gives them after the text before the bunsetsu
     * ({@code context}). With a null context the others keep the order of their source: the conversion of a
     * whole text does not score them, since every bunsetsu would cost a run of the model, and the engine asks for
     * the candidates of one bunsetsu ({@link #segmentCandidates}) when the user starts to choose among them.
     */
    private List<String> withAlternatives(String own, String original, String reading, String context, int wanted)
            throws Exception {
        Set<String> first = new LinkedHashSet<>();
        Optional<String> chosen = historyMode.used() ? Actors.ask(history, h -> h.preferred(reading)) : Optional.empty();
        // Put in where the earlier choices are put into answers; given as hints, the model decides, and the choice
        // comes right after its answer, one key away
        if (historyMode.substitution()) {
            chosen.ifPresent(first::add);
        }
        first.add(own);
        chosen.ifPresent(first::add);
        first.add(original);
        List<String> others = new ArrayList<>();
        for (String candidate : alternatives.candidates(reading, wanted)) {
            if (!first.contains(candidate) && !others.contains(candidate)) {
                others.add(candidate);
            }
        }
        double[] scores = others.isEmpty() || context == null ? null : scorer.scores(reading, context, others);
        List<String> all = new ArrayList<>(first);
        if (scores == null) {
            all.addAll(others);
        } else {
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < others.size(); i++) {
                order.add(i);
            }
            // stable: equal values keep their order
            order.sort(Comparator.comparingDouble((Integer i) -> -(scores[i] - sourceWeight * Math.log1p(i))));
            order.forEach(i -> all.add(others.get(i)));
        }
        return all;
    }

    /** The model's answer is checked against the reading only if it cannot be explained better than this. */
    private static final double UNEXPLAINED_COST = 3.0;
    /** A reading explains the answer well if it costs no more than this. */
    private static final double EXPLAINED_COST = 1.0;
    /** The most characters of the end of a reading that are put back. */
    private static final int MOST_PUT_BACK = 3;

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
