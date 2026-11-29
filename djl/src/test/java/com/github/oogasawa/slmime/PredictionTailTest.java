package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The predictions found by the tail of the reading typed (T1 to T10 of the design 050). */
class PredictionTailTest {

    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final long NOW = 400 * DAY;

    private static Readings.Word w(String surface, String reading, String pos) {
        return new Readings.Word(surface, reading, pos);
    }

    /** ちらっと見えるだけで使えない (the person typed けっきょく before it, which no learned sentence has) */
    private static List<Readings.Word> kekkyoku() {
        return List.of(w("ちらっと", "ちらっと", "副詞"), w("見える", "みえる", "動詞"),
                w("だけ", "だけ", "助詞"), w("で", "で", "助詞"), w("使え", "つかえ", "動詞"), w("ない", "ない", "助動詞"));
    }

    /** お世話になっております。 */
    private static List<Readings.Word> osewa() {
        return List.of(w("お", "お", "接頭辞"), w("世話", "せわ", "名詞"), w("に", "に", "助詞"),
                w("なっ", "なっ", "動詞"), w("て", "て", "助詞"), w("おり", "おり", "動詞"),
                w("ます", "ます", "助動詞"), w("。", "", "補助記号"));
    }

    private static List<String> texts(List<Predictions.Hit> hits) {
        return hits.stream().map(Predictions.Hit::text).toList();
    }

    @Test
    void t1ASentenceThatLeftThePastOneIsFoundFromItsTail() {
        Predictions p = new Predictions();
        p.learn(kekkyoku(), 1, NOW);
        // nothing is found from the head, as before
        assertEquals(List.of(), p.predict("けっきょくちらっとみえる", 5, NOW));
        List<Predictions.Hit> hits = p.predictTail("けっきょくちらっとみえる", 5, NOW);
        assertEquals(List.of("ちらっと見えるだけで使えない"), texts(hits));
        assertEquals(5, hits.get(0).from());
        assertEquals("ちらっとみえるだけでつかえない", hits.get(0).reading());
    }

    @Test
    void t2AMatchFromTheHeadIsTheSameAsBefore() {
        Predictions p = new Predictions();
        p.learn(osewa(), 1, NOW);
        List<Predictions.Hit> hits = p.predictTail("おせわに", 5, NOW);
        assertEquals(p.predict("おせわに", 5, NOW), texts(hits));
        assertEquals(0, hits.get(0).from());
    }

    @Test
    void t3ATailOfThreeKanaFindsNothing() {
        Predictions p = new Predictions();
        p.learn(kekkyoku(), 1, NOW);
        assertEquals(List.of(), p.predictTail("あいうみえる", 5, NOW));
        // みえる has three kana: not a tail to look for
        assertEquals(List.of(), p.predictTail("けっきょくみえる", 5, NOW).stream()
                .filter(h -> h.from() > 4).toList());
    }

    @Test
    void t4ATailOfFourKanaFindsIt() {
        Predictions p = new Predictions();
        p.learn(List.of(w("セキュリティー", "せきゅりてぃー", "名詞"), w("の", "の", "助詞"), w("診断", "しんだん", "名詞"),
                w("結果", "けっか", "名詞")), 1, NOW);
        List<Predictions.Hit> hits = p.predictTail("あいうえおしんだん", 5, NOW);
        assertEquals(List.of("診断結果"), texts(hits));
        assertEquals(5, hits.get(0).from());
    }

    @Test
    void t5APositionThatIsNotTheHeadOfABunsetsuFindsNothing() {
        Predictions p = new Predictions();
        p.learn(List.of(w("違和感", "いわかん", "名詞"), w("な", "な", "助動詞"), w("の", "の", "助詞"),
                w("か", "か", "助詞"), w("少し", "すこし", "副詞"), w("わかり", "わかり", "動詞"),
                w("まし", "まし", "助動詞"), w("た", "た", "助動詞")), 1, NOW);
        assertEquals(List.of(), p.predictTail("なにがわかんなのか", 5, NOW));
        assertEquals(List.of("違和感なのか少しわかりました"), texts(p.predictTail("なにがいわかんなのか", 5, NOW)));
    }

    @Test
    void t6ATextFoundFromSeveralPositionsIsKeptOnceFromTheLongestTail() {
        Predictions p = new Predictions();
        // みえるだけで... begins a text of its own, and the middle of the first one
        p.learn(kekkyoku(), 1, NOW);
        p.learn(List.of(w("見える", "みえる", "動詞"), w("だけ", "だけ", "助詞"), w("で", "で", "助詞"),
                w("使え", "つかえ", "動詞"), w("ない", "ない", "助動詞")), 1, NOW);
        List<Predictions.Hit> hits = p.predictTail("ちらっとみえるだけで", 5, NOW);
        // ちらっと見えるだけで使えない from 0, 見えるだけで使えない from 4
        assertEquals(List.of("ちらっと見えるだけで使えない", "見えるだけで使えない"), texts(hits));
        assertEquals(List.of(0, 4), hits.stream().map(Predictions.Hit::from).toList());
        // learned again as a part of the first sentence: the same text found from the head and from the tail
        p.learn(List.of(w("見える", "みえる", "動詞"), w("だけ", "だけ", "助詞"), w("で", "で", "助詞"),
                w("使え", "つかえ", "動詞"), w("ない", "ない", "助動詞")), 1, NOW);
        assertEquals(texts(hits).size(), texts(p.predictTail("ちらっとみえるだけで", 5, NOW)).stream().distinct().count());
    }

    @Test
    void t7AMatchFromTheHeadComesBeforeAMatchFromTheTail() {
        Predictions p = new Predictions();
        // a heavy text from the tail, a light one from the head
        List<Readings.Word> tailText = List.of(w("見える", "みえる", "動詞"), w("だけ", "だけ", "助詞"),
                w("です", "です", "助動詞"));
        p.learn(tailText, 1, NOW);
        p.learn(tailText, 1, NOW);
        p.learn(tailText, 1, NOW);
        p.learn(List.of(w("見える", "みえる", "動詞"), w("だけ", "だけ", "助詞"), w("で", "で", "助詞"),
                w("使え", "つかえ", "動詞"), w("ない", "ない", "助動詞")), 1, NOW);
        List<Predictions.Hit> hits = p.predictTail("みえるだけ", 5, NOW);
        assertEquals("見えるだけです", hits.get(0).text());
        // the head of a longer typed reading is the light one: the longer match comes first, whatever its weight
        Predictions q = new Predictions();
        q.learn(List.of(w("ちらっと", "ちらっと", "副詞"), w("見える", "みえる", "動詞"), w("だけ", "だけ", "助詞"),
                w("で", "で", "助詞"), w("ある", "ある", "動詞")), 1, NOW);
        for (int i = 0; i < 3; i++) {
            q.learn(tailText, 1, NOW);
        }
        List<Predictions.Hit> h2 = q.predictTail("ちらっとみえるだけ", 5, NOW);
        // from the tail too: the heavy 見えるだけです, then 見えるだけである (the middle of the first sentence)
        assertEquals(List.of("ちらっと見えるだけである", "見えるだけです", "見えるだけである"), texts(h2));
    }

    @Test
    void t8TheSameTailLengthIsOrderedByWeightThenByLength() {
        Predictions p = new Predictions();
        List<Readings.Word> show = List.of(w("感情", "かんじょう", "名詞"), w("を", "を", "助詞"), w("表す", "あらわす", "動詞"));
        List<Readings.Word> move = List.of(w("感情", "かんじょう", "名詞"), w("が", "が", "助詞"),
                w("動く", "うごく", "動詞"));
        p.learn(show, 1, NOW);
        p.learn(move, 1, NOW);
        p.learn(move, 1, NOW);
        // both are found from the same position: the heavier first
        assertEquals(List.of("感情が動く", "感情を表す"), texts(p.predictTail("あいかんじょう", 5, NOW)));
        // the same weight: the shorter text first
        Predictions q = new Predictions();
        q.learn(List.of(w("感情", "かんじょう", "名詞"), w("を", "を", "助詞"), w("表し", "あらわし", "動詞"),
                w("ます", "ます", "助動詞")), 1, NOW);
        q.learn(show, 1, NOW);
        assertEquals(List.of("感情を表す", "感情を表します"), texts(q.predictTail("あいかんじょう", 5, NOW)));
    }

    @Test
    void t9WithoutTailTheAnswerIsTheOldOne() {
        Predictions p = new Predictions();
        p.learn(kekkyoku(), 1, NOW);
        assertEquals(List.of(), p.predict("けっきょくちらっとみえる", 5, NOW));
        assertEquals(List.of(), p.predict("あいうちらっとみえる", 5, NOW));
        // the old answer has no from and no reading
        JsonArray old = JsonParser.parseString(PredictionService.toJson(
                List.of(new Predictions.Hit("ちらっと見える", 4, "ちらっとみえる")), false)).getAsJsonArray();
        assertEquals(1, old.get(0).getAsJsonObject().size());
        assertTrue(old.get(0).getAsJsonObject().has("candidate"));
    }

    @Test
    void t10TheAnswerHasCandidateFromAndReading() {
        Predictions p = new Predictions();
        p.learn(kekkyoku(), 1, NOW);
        JsonArray answer = JsonParser.parseString(PredictionService.toJson(
                p.predictTail("けっきょくちらっとみえる", 5, NOW), true)).getAsJsonArray();
        assertEquals(1, answer.size());
        var first = answer.get(0).getAsJsonObject();
        assertEquals("ちらっと見えるだけで使えない", first.get("candidate").getAsString());
        assertEquals(5, first.get("from").getAsInt());
        assertEquals("ちらっとみえるだけでつかえない", first.get("reading").getAsString());
    }
}
