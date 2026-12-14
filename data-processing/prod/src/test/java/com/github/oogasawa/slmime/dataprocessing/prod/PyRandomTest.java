package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The expected values were printed by Python 3.12.3 with the same calls. */
class PyRandomTest {

    private static List<Integer> range(int n) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(i);
        }
        return l;
    }

    @Test
    void randomAndGetrandbits() {
        PyRandom r = new PyRandom(5);
        assertEquals(0.6229016948897019, r.random());
        assertEquals(0.7417869892607294, r.random());
        assertEquals(759329574455L, r.getrandbits(40));
        assertEquals(927465761770L, r.getrandbits(40));
    }

    @Test
    void randrangeAndRandint() {
        PyRandom r = new PyRandom(3000000000L);
        long[] a = new long[8];
        for (int i = 0; i < a.length; i++) {
            a[i] = r.randrange(7);
        }
        assertEquals(List.of(6L, 3L, 6L, 3L, 3L, 1L, 6L, 6L), java.util.Arrays.stream(a).boxed().toList());
        long[] b = new long[5];
        for (int i = 0; i < b.length; i++) {
            b[i] = r.randint(3, 900);
        }
        assertEquals(List.of(843L, 45L, 224L, 248L, 248L), java.util.Arrays.stream(b).boxed().toList());
    }

    @Test
    void shuffle() {
        PyRandom r = new PyRandom(5);
        List<Integer> x = range(10);
        r.shuffle(x);
        assertEquals(List.of(2, 3, 1, 0, 8, 7, 6, 5, 4, 9), x);
    }

    @Test
    void sampleAndChoice() {
        PyRandom r = new PyRandom(5L * 1000003 + 7);
        assertEquals(List.of(10, 31, 12), r.sample(range(40), 3));
        assertEquals(List.of(16, 965, 222, 359, 616, 286, 516, 979), r.sample(range(1000), 8));
        assertEquals("a", r.choice(List.of("a", "b", "c", "d", "e", "f")));
    }

    @Test
    void seedOver32Bits() {
        PyRandom r = new PyRandom((1L << 33) + 5);
        assertEquals(3185278367L, r.getrandbits(33));
        assertEquals(3089592080L, r.getrandbits(33));
        assertEquals(556490131451L, r.randrange(1_000_000_000_000L));
        assertEquals(356152398886L, r.randrange(1_000_000_000_000L));
    }
}
