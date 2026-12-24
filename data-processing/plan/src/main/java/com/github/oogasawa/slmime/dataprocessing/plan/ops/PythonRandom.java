package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import java.util.List;

/**
 * The Mersenne Twister generator of the Python 3.12 module {@code random}, with the methods that
 * {@link HintRows} needs, so that a row gets the same hints as {@code add_hints.py} gives it. Seeded by a
 * non-negative integer below 2<sup>32</sup>, as Python seeds {@code random.Random(int)}.
 *
 * <p>One instance is made for each row by {@link HintRows}. It keeps its state in the instance and is not
 * thread-safe.
 */
final class PythonRandom {

    /** The number of 32-bit words of the state of the Mersenne Twister. */
    private static final int N = 624;
    /** The offset of the word that is mixed in when the state is renewed. */
    private static final int M = 397;

    /** The state words. */
    private final int[] mt = new int[N];
    /** The index of the next state word to give out; {@code N} means the state must be renewed. */
    private int index;

    /**
     * Seeds the generator as {@code random.Random(seed)} does.
     *
     * @param seed the seed, from 0 to 2<sup>32</sup> - 1 (a CRC-32)
     * @throws IllegalArgumentException if the seed is out of that range
     */
    PythonRandom(long seed) {
        if (seed < 0 || seed > 0xFFFFFFFFL) {
            throw new IllegalArgumentException("Seed out of range: " + seed);
        }
        initGenrand(19650218);
        int[] key = {(int) seed};
        int i = 1;
        int j = 0;
        for (int k = Math.max(N, key.length); k > 0; k--) {
            mt[i] = (mt[i] ^ ((mt[i - 1] ^ (mt[i - 1] >>> 30)) * 1664525)) + key[j] + j;
            i++;
            j++;
            if (i >= N) {
                mt[0] = mt[N - 1];
                i = 1;
            }
            if (j >= key.length) {
                j = 0;
            }
        }
        for (int k = N - 1; k > 0; k--) {
            mt[i] = (mt[i] ^ ((mt[i - 1] ^ (mt[i - 1] >>> 30)) * 1566083941)) - i;
            i++;
            if (i >= N) {
                mt[0] = mt[N - 1];
                i = 1;
            }
        }
        mt[0] = 0x80000000;
        index = N;
    }

    /**
     * Chooses one element, as {@code random.choice(list)}.
     *
     * @param list a non-empty list
     * @param <T>  the type of the elements
     * @return the element
     */
    <T> T choice(List<T> list) {
        return list.get(randBelow(list.size()));
    }

    /**
     * Fills the state from a 32-bit number, as {@code init_genrand} of the Mersenne Twister does.
     *
     * @param s the number
     */
    private void initGenrand(int s) {
        mt[0] = s;
        for (int i = 1; i < N; i++) {
            mt[i] = 1812433253 * (mt[i - 1] ^ (mt[i - 1] >>> 30)) + i;
        }
        index = N;
    }

    /**
     * Returns the next 32 random bits; the state is renewed first when all its words were used.
     *
     * @return the bits, as a signed int
     */
    private int nextInt32() {
        if (index >= N) {
            for (int k = 0; k < N; k++) {
                int y = (mt[k] & 0x80000000) | (mt[(k + 1) % N] & 0x7fffffff);
                int next = mt[(k + M) % N] ^ (y >>> 1) ^ ((y & 1) != 0 ? 0x9908b0df : 0);
                mt[k] = next;
            }
            index = 0;
        }
        int y = mt[index++];
        y ^= y >>> 11;
        y ^= (y << 7) & 0x9d2c5680;
        y ^= (y << 15) & 0xefc60000;
        y ^= y >>> 18;
        return y;
    }

    /**
     * Returns an integer of {@code [0, n)}, as {@code random._randbelow(n)}.
     *
     * @param n the bound, from 1 to 2<sup>31</sup> - 1
     * @return the integer; it takes as many random bits as the bound has and draws again while the value is not below
     *         the bound, as Python does
     */
    int randBelow(int n) {
        int k = 32 - Integer.numberOfLeadingZeros(n);
        int r = nextInt32() >>> (32 - k);
        while (r >= n) {
            r = nextInt32() >>> (32 - k);
        }
        return r;
    }

    /**
     * Returns an integer of {@code [low, high]}, as {@code random.randint(low, high)}.
     *
     * @param low  the least value
     * @param high the greatest value, not less than {@code low}
     * @return the integer
     */
    int randInt(int low, int high) {
        return low + randBelow(high - low + 1);
    }

    /**
     * Returns the next float of {@code [0, 1)}, as {@code random.random()}.
     *
     * @return the float, made of 53 bits
     */
    double random() {
        long a = (nextInt32() & 0xFFFFFFFFL) >>> 5;
        long b = (nextInt32() & 0xFFFFFFFFL) >>> 6;
        return (a * 67108864.0 + b) * (1.0 / 9007199254740992.0);
    }

    /**
     * Shuffles a list in place, as {@code random.shuffle(list)}.
     *
     * @param list the list to shuffle
     * @param <T>  the type of the elements
     */
    <T> void shuffle(List<T> list) {
        for (int i = list.size() - 1; i >= 1; i--) {
            int j = randBelow(i + 1);
            T t = list.get(i);
            list.set(i, list.get(j));
            list.set(j, t);
        }
    }
}
