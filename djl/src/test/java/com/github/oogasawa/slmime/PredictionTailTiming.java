package com.github.oogasawa.slmime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Times the lookups of the predictions on a saved memory (args: the file, and how many texts at least): the head
 * match and the tail match, by the length of the reading typed. Run by hand, not by the tests.
 */
public final class PredictionTailTiming {

    public static void main(String[] args) throws Exception {
        Predictions p = Predictions.load(Path.of(args[0]));
        System.out.println("texts kept: " + p.size());
        // readings typed: the first characters of the readings kept, glued to another's so that the head is
        // not found, cut to a length
        List<String> readings = new ArrayList<>();
        Predictions.load(Path.of(args[0])).predictTail("あいうえお", 1, 0); // warm up
        Random random = new Random(1);
        List<String> pool = p.readingsForTiming();
        for (int length : new int[] {5, 8, 12, 20, 40}) {
            List<Long> head = new ArrayList<>();
            List<Long> tail = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                String a = pool.get(random.nextInt(pool.size()));
                String b = pool.get(random.nextInt(pool.size()));
                String typed = (a.substring(0, Math.min(a.length(), 3)) + b).codePoints()
                        .limit(length).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                        .toString();
                long t0 = System.nanoTime();
                p.predict(typed, 5, 1_000_000_000_000L);
                long t1 = System.nanoTime();
                p.predictTail(typed, 5, 1_000_000_000_000L);
                long t2 = System.nanoTime();
                head.add(t1 - t0);
                tail.add(t2 - t1);
            }
            Collections.sort(head);
            Collections.sort(tail);
            System.out.printf("typed %2d kana: head p50 %.2f ms p99 %.2f ms max %.2f ms | tail p50 %.2f ms p99 %.2f ms max %.2f ms%n",
                    length, ms(head, 0.5), ms(head, 0.99), ms(head, 1), ms(tail, 0.5), ms(tail, 0.99), ms(tail, 1));
        }
        for (String typed : new String[] {"けっきょくちらっとみえるだけ", "せきゅりてぃーのしんだん", "なにがいわかんなのか",
                "おせわになっております", "おねがいします", "ありがとうございますよろしくおねがいいたしますそれではまた"}) {
            long t0 = System.nanoTime();
            var hits = p.predictTail(typed, 5, 1_000_000_000_000L);
            System.out.printf("%s: %d hits, %.2f ms%n", typed, hits.size(), (System.nanoTime() - t0) / 1e6);
        }
    }

    private static double ms(List<Long> sorted, double q) {
        return sorted.get((int) Math.min(sorted.size() - 1, Math.floor(q * sorted.size()))) / 1e6;
    }
}
