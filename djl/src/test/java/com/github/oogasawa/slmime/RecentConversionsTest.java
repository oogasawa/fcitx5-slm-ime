package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scivicslab.pojoactor.core.ActorRef;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The live conversion and then Space for the same reading run the model once: the model's answers are kept in its
 * actor, as {@link KanjiServer} does, and both requests of the engine find the same one.
 */
class RecentConversionsTest {

    /** A model whose answer is the reading with {@code |} after its first two characters; it counts its runs. */
    private static final class CountingModel {
        int runs;

        String translate(String kana, String context, List<DictionaryHints.Hint> choices) {
            runs++;
            return kana.length() > 2 ? kana.substring(0, 2) + "|" + kana.substring(2) : kana;
        }
    }

    private static ImeApi.Converter converter(ActorRef<CountingModel> model, RecentConversions recent) {
        return new ImeApi.Converter() {
            @Override
            public String convert(String kana, String context) {
                return Actors.ask(model, m -> recent.answer(kana, context, List.of(),
                        () -> m.translate(kana, context, List.of())));
            }

            @Override
            public String convert(String kana, String context, List<DictionaryHints.Hint> choices) {
                return Actors.ask(model, m -> recent.answer(kana, context, choices,
                        () -> m.translate(kana, context, choices)));
            }
        };
    }

    @Test
    void spaceAfterTheLiveConversionOfTheSameReadingRunsTheModelOnce() throws Exception {
        CountingModel plain = new CountingModel();
        ActorRef<CountingModel> model = new ActorRef<>("model", plain);
        ImeApi api = new ImeApi(converter(model, new RecentConversions(8)), CandidateSource.NONE,
                UserHistory.inMemory());
        String live = api.convert("{\"input\":\"きょうは\",\"context\":\"あ\",\"background\":\"live\"}");
        assertTrue(live.contains("きょうは"), live);
        String space = api.segmentConvert("{\"input\":\"きょうは\",\"context\":\"あ\",\"n\":5}");
        assertTrue(space.contains("\"reading\":\"きょ\""), space);
        assertEquals(1, plain.runs, "the model ran for the live conversion only");
        model.close();
    }

    @Test
    void anotherReadingOrAnotherTextBeforeItRunsTheModelAgain() throws Exception {
        CountingModel plain = new CountingModel();
        ActorRef<CountingModel> model = new ActorRef<>("model", plain);
        ImeApi api = new ImeApi(converter(model, new RecentConversions(8)), CandidateSource.NONE,
                UserHistory.inMemory());
        api.convert("{\"input\":\"きょうは\",\"context\":\"あ\"}");
        api.segmentConvert("{\"input\":\"きょうは\",\"context\":\"い\"}");
        api.segmentConvert("{\"input\":\"きょうも\",\"context\":\"あ\"}");
        assertEquals(3, plain.runs);
        model.close();
    }

    @Test
    void theAnswersUsedLastAreKept() throws Exception {
        RecentConversions recent = new RecentConversions(2);
        recent.answer("a", "", List.of(), () -> "A");
        recent.answer("b", "", List.of(), () -> "B");
        recent.answer("a", "", List.of(), () -> "A");  // used again: b is now the oldest
        recent.answer("c", "", List.of(), () -> "C");
        assertEquals(3, recent.runs());
        recent.answer("a", "", List.of(), () -> "A");
        assertEquals(3, recent.runs(), "a kept");
        recent.answer("b", "", List.of(), () -> "B");
        assertEquals(4, recent.runs(), "b dropped");
    }

    @Test
    void aChoiceGivenAsAHintMakesANewAnswer() throws Exception {
        RecentConversions recent = new RecentConversions(8);
        recent.answer("かんじ", "", List.of(), () -> "感じ");
        String hinted = recent.answer("かんじ", "", List.of(new DictionaryHints.Hint("かんじ", "漢字", '~')),
                () -> "漢字");
        assertEquals("漢字", hinted);
        assertEquals(2, recent.runs());
    }

    @Test
    void aFailureIsNotKept() throws Exception {
        RecentConversions recent = new RecentConversions(8);
        try {
            recent.answer("a", "", List.of(), () -> {
                throw new IllegalStateException("failed");
            });
        } catch (IllegalStateException expected) {
            // the request fails
        }
        assertEquals("A", recent.answer("a", "", List.of(), () -> "A"));
        assertEquals(2, recent.runs());
    }
}
