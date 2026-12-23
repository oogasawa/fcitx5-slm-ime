package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scivicslab.pojoactor.core.ActorRef;
import org.junit.jupiter.api.Test;

/**
 * The live conversion and then Space for the same reading run the model once: the model's answers are kept in its
 * actor, as {@link KanjiServer} does, and both requests of the engine find the same one.
 */
class RecentConversionsTest {

    /** A model whose answer is the reading with {@code |} after its first two characters; it counts its runs. */
    private static final class CountingModel {
        int runs;

        String translate(String kana) {
            runs++;
            return kana.length() > 2 ? kana.substring(0, 2) + "|" + kana.substring(2) : kana;
        }
    }

    private static ImeApi.Converter converter(ActorRef<CountingModel> model, RecentConversions recent) {
        return (kana, context) -> Actors.ask(model, m -> recent.answer(kana, context, () -> m.translate(kana)));
    }

    @Test
    void spaceAfterTheLiveConversionOfTheSameReadingRunsTheModelOnce() throws Exception {
        CountingModel plain = new CountingModel();
        ActorRef<CountingModel> model = new ActorRef<>("model", plain);
        ImeApi api = new ImeApi(converter(model, new RecentConversions(8)), CandidateSource.NONE,
                ImeApi.Scorer.NONE);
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
                ImeApi.Scorer.NONE);
        api.convert("{\"input\":\"きょうは\",\"context\":\"あ\"}");
        api.segmentConvert("{\"input\":\"きょうは\",\"context\":\"い\"}");
        api.segmentConvert("{\"input\":\"きょうも\",\"context\":\"あ\"}");
        assertEquals(3, plain.runs);
        model.close();
    }

    @Test
    void theAnswersUsedLastAreKept() throws Exception {
        RecentConversions recent = new RecentConversions(2);
        recent.answer("a", "", () -> "A");
        recent.answer("b", "", () -> "B");
        recent.answer("a", "", () -> "A");  // used again: b is now the oldest
        recent.answer("c", "", () -> "C");
        assertEquals(3, recent.runs());
        recent.answer("a", "", () -> "A");
        assertEquals(3, recent.runs(), "a kept");
        recent.answer("b", "", () -> "B");
        assertEquals(4, recent.runs(), "b dropped");
    }

    @Test
    void afterTheDictionaryWasReadAgainTheModelRunsAgain() throws Exception {
        RecentConversions recent = new RecentConversions(8);
        recent.answer("かんじ", "", () -> "感じ");
        recent.clear();
        assertEquals("漢字", recent.answer("かんじ", "", () -> "漢字"));
        assertEquals(2, recent.runs());
    }

    @Test
    void aFailureIsNotKept() throws Exception {
        RecentConversions recent = new RecentConversions(8);
        try {
            recent.answer("a", "", () -> {
                throw new IllegalStateException("failed");
            });
        } catch (IllegalStateException expected) {
            // the request fails
        }
        assertEquals("A", recent.answer("a", "", () -> "A"));
        assertEquals(2, recent.runs());
    }
}
