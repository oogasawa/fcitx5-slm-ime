package com.github.oogasawa.slmime.dataprocessing.prod;

import java.util.List;

/**
 * The random number generator of Python 3.12 ({@code random.Random}): Mersenne Twister MT19937 with the same seeding
 * from an integer and the same {@code getrandbits}, {@code randrange}, {@code randint}, {@code shuffle},
 * {@code choice} and {@code sample}, so that the same seed gives the same numbers as Python. An instance keeps the
 * generator state and is not thread-safe.
 */
public final class PyRandom {
    /** The number of 32-bit words of the MT19937 state, fixed by the definition of the algorithm. */
    private static final int N = 624;
    /** The offset of the MT19937 twist, fixed by the definition of the algorithm. */
    private static final int M = 397;

    /** The generator state. */
    private final int[] mt = new int[N];
    /** The next word of the state to give out; {@link #N} when the state must be regenerated. */
    private int index;

    /**
     * Creates the generator of {@code random.Random(seed)}.
     *
     * @param seed the seed, 0 or more
     * @throws IllegalArgumentException when the seed is negative
     */
    public PyRandom(long seed) {
        if (seed < 0) {
            throw new IllegalArgumentException("negative seed is not supported: " + seed);
        }
        // Python's key is abs(seed) as little-endian 32-bit words; 0 is the single word 0.
        int[] key = (seed >>> 32) == 0 ? new int[] {(int) seed} : new int[] {(int) seed, (int) (seed >>> 32)};
        initByArray(key);
    }

    /**
     * Returns a random element, as {@code choice(seq)}.
     *
     * @param <T> the element type
     * @param seq the list
     * @return one element
     * @throws IllegalArgumentException when the list is empty
     */
    public <T> T choice(List<T> seq) {
        if (seq.isEmpty()) {
            throw new IllegalArgumentException("cannot choose from an empty sequence");
        }
        return seq.get((int) randbelow(seq.size()));
    }

    /**
     * Returns the next 32-bit word of MT19937, regenerating the state when it is used up.
     *
     * @return 32 random bits
     */
    private int genrandInt32() {
        if (index >= N) {
            int kk;
            int y;
            for (kk = 0; kk < N - M; kk++) {
                y = (mt[kk] & 0x80000000) | (mt[kk + 1] & 0x7fffffff);
                mt[kk] = mt[kk + M] ^ (y >>> 1) ^ ((y & 1) != 0 ? 0x9908b0df : 0);
            }
            for (; kk < N - 1; kk++) {
                y = (mt[kk] & 0x80000000) | (mt[kk + 1] & 0x7fffffff);
                mt[kk] = mt[kk + (M - N)] ^ (y >>> 1) ^ ((y & 1) != 0 ? 0x9908b0df : 0);
            }
            y = (mt[N - 1] & 0x80000000) | (mt[0] & 0x7fffffff);
            mt[N - 1] = mt[M - 1] ^ (y >>> 1) ^ ((y & 1) != 0 ? 0x9908b0df : 0);
            index = 0;
        }
        int y = mt[index++];
        y ^= (y >>> 11);
        y ^= (y << 7) & 0x9d2c5680;
        y ^= (y << 15) & 0xefc60000;
        y ^= (y >>> 18);
        return y;
    }

    /**
     * Returns a random number of {@code k} bits, as {@code getrandbits(k)}.
     *
     * @param k the number of bits, from 1 to 63
     * @return a number in [0, 2^k)
     * @throws IllegalArgumentException when {@code k} is out of range
     */
    public long getrandbits(int k) {
        if (k <= 0 || k > 63) {
            throw new IllegalArgumentException("k out of range: " + k);
        }
        if (k <= 32) {
            return (genrandInt32() & 0xffffffffL) >>> (32 - k);
        }
        long low = genrandInt32() & 0xffffffffL;
        long high = (genrandInt32() & 0xffffffffL) >>> (64 - k);
        return low | (high << 32);
    }

    /**
     * Seeds the state from a key of 32-bit words ({@code init_by_array} of the reference implementation).
     *
     * @param key the key, least significant word first
     */
    private void initByArray(int[] key) {
        initGenrand(19650218);
        int i = 1, j = 0;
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
     * Fills the state from one 32-bit seed ({@code init_genrand} of the reference implementation).
     *
     * @param s the seed
     */
    private void initGenrand(int s) {
        mt[0] = s;
        for (int i = 1; i < N; i++) {
            mt[i] = 1812433253 * (mt[i - 1] ^ (mt[i - 1] >>> 30)) + i;
        }
        index = N;
    }

    /**
     * Returns a number in [0, n), as {@code _randbelow(n)}: numbers of the bit length of {@code n} are drawn until one
     * is below {@code n}.
     *
     * @param n the upper bound, exclusive; it must be positive
     * @return the number
     * @throws IllegalArgumentException when {@code n} is 0 or less
     */
    public long randbelow(long n) {
        if (n <= 0) {
            throw new IllegalArgumentException("empty range");
        }
        int k = 64 - Long.numberOfLeadingZeros(n);
        long r = getrandbits(k);
        while (r >= n) {
            r = getrandbits(k);
        }
        return r;
    }

    /**
     * Returns a number in [a, b], as {@code randint(a, b)}.
     *
     * @param a the lower bound
     * @param b the upper bound, inclusive
     * @return the number
     * @throws IllegalArgumentException when {@code b} is less than {@code a}
     */
    public long randint(long a, long b) {
        return randrange(a, b + 1);
    }

    /**
     * Returns a number in [0, 1) with 53 random bits, as {@code random.random()}.
     *
     * @return the number
     */
    public double random() {
        long a = (genrandInt32() & 0xffffffffL) >>> 5;
        long b = (genrandInt32() & 0xffffffffL) >>> 6;
        return (a * 67108864.0 + b) * (1.0 / 9007199254740992.0);
    }

    /**
     * Returns a number in [0, stop), as {@code randrange(stop)}.
     *
     * @param stop the upper bound, exclusive
     * @return the number
     * @throws IllegalArgumentException when {@code stop} is 0 or less
     */
    public long randrange(long stop) {
        return randbelow(stop);
    }

    /**
     * Returns a number in [start, stop), as {@code randrange(start, stop)}.
     *
     * @param start the lower bound
     * @param stop  the upper bound, exclusive
     * @return the number
     * @throws IllegalArgumentException when the range is empty
     */
    public long randrange(long start, long stop) {
        return start + randbelow(stop - start);
    }

    /**
     * Returns {@code k} elements from different positions of the list, as {@code sample(population, k)}.
     *
     * @param <T>        the element type
     * @param population the list; it is not changed
     * @param k          the number of elements, from 0 to the size of the list
     * @return the chosen elements in the order of choice
     * @throws IllegalArgumentException when {@code k} is negative or larger than the list
     */
    public <T> java.util.ArrayList<T> sample(List<T> population, int k) {
        int n = population.size();
        if (k < 0 || k > n) {
            throw new IllegalArgumentException("sample larger than population or is negative");
        }
        java.util.ArrayList<T> result = new java.util.ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            result.add(null);
        }
        int setsize = 21;
        if (k > 5) {
            setsize += (int) Math.pow(4, Math.ceil(Math.log(k * 3.0) / Math.log(4)));
        }
        if (n <= setsize) {
            java.util.ArrayList<T> pool = new java.util.ArrayList<>(population);
            for (int i = 0; i < k; i++) {
                int j = (int) randbelow(n - i);
                result.set(i, pool.get(j));
                pool.set(j, pool.get(n - i - 1));
            }
        } else {
            java.util.HashSet<Integer> selected = new java.util.HashSet<>();
            for (int i = 0; i < k; i++) {
                int j = (int) randbelow(n);
                while (selected.contains(j)) {
                    j = (int) randbelow(n);
                }
                selected.add(j);
                result.set(i, population.get(j));
            }
        }
        return result;
    }

    /**
     * Shuffles a list in place, as {@code shuffle(x)}.
     *
     * @param <T> the element type
     * @param x   the list
     */
    public <T> void shuffle(List<T> x) {
        for (int i = x.size() - 1; i >= 1; i--) {
            int j = (int) randbelow(i + 1);
            T t = x.get(i);
            x.set(i, x.get(j));
            x.set(j, t);
        }
    }
}
