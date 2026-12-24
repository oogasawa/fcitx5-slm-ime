package com.github.oogasawa.slmime.dataprocessing.prod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A faithful port of CPython 3.12 {@code difflib.SequenceMatcher} (the parts that {@code get_matching_blocks} and
 * {@code get_opcodes} need). Elements are compared with {@code equals}/{@code hashCode}, as Python does with
 * {@code ==}/{@code hash}. A {@code String} is handled by code point, as a Python {@code str} is. An instance caches
 * its matching blocks and is not thread-safe.
 *
 * @param <T> the element type of the two sequences
 */
public final class PySequenceMatcher<T> {
    /** The first sequence, each element replaced by a number; equal elements have equal numbers. */
    private final int[] a;
    /** The second sequence, numbered like {@link #a}. */
    private final int[] b;
    /** Whether popular elements of a long second sequence are ignored. */
    private final boolean autojunk;
    /** The positions in {@link #b} of every element that is neither junk nor popular. */
    private final Map<Integer, int[]> b2j = new HashMap<>();
    /** The elements of {@link #b} that {@code isjunk} declares junk. */
    private final Set<Integer> bjunk = new HashSet<>();
    /** The cached result of {@link #getMatchingBlocks()}; null until it is computed. */
    private List<Match> matchingBlocks;

    /**
     * Creates a matcher, as Python {@code SequenceMatcher(isjunk, a, b, autojunk)}.
     *
     * @param isjunk   tells whether an element is junk; null when none is
     * @param a        the first sequence
     * @param b        the second sequence
     * @param autojunk whether to ignore popular elements when {@code b} has 200 or more
     */
    public PySequenceMatcher(Predicate<T> isjunk, List<T> a, List<T> b, boolean autojunk) {
        Map<T, Integer> ids = new HashMap<>();
        this.a = toIds(a, ids);
        this.b = toIds(b, ids);
        this.autojunk = autojunk;
        Map<Integer, T> elements = new HashMap<>();
        for (Map.Entry<T, Integer> e : ids.entrySet()) elements.put(e.getValue(), e.getKey());
        chainB(isjunk, elements);
    }

    /**
     * Builds {@link #b2j} and {@link #bjunk} ({@code __chain_b}). With {@code autojunk} and a second sequence of 200 or
     * more elements, an element that occurs more than {@code n / 100 + 1} times is left out; both numbers are those of
     * CPython.
     *
     * @param isjunk   tells whether an element is junk; may be null
     * @param elements the element for every number
     */
    private void chainB(Predicate<T> isjunk, Map<Integer, T> elements) {
        Map<Integer, List<Integer>> tmp = new HashMap<>();
        for (int i = 0; i < b.length; i++) {
            tmp.computeIfAbsent(b[i], k -> new ArrayList<>()).add(i);
        }
        if (isjunk != null) {
            for (Integer elt : new ArrayList<>(tmp.keySet())) {
                if (isjunk.test(elements.get(elt))) {
                    bjunk.add(elt);
                    tmp.remove(elt);
                }
            }
        }
        int n = b.length;
        if (autojunk && n >= 200) {
            int ntest = n / 100 + 1;
            tmp.values().removeIf(idxs -> idxs.size() > ntest);
        }
        for (Map.Entry<Integer, List<Integer>> e : tmp.entrySet()) {
            b2j.put(e.getKey(), e.getValue().stream().mapToInt(Integer::intValue).toArray());
        }
    }

    /**
     * Returns the code points of a string as a list, which is what Python indexing of a {@code str} sees.
     *
     * @param s the string
     * @return the code points
     */
    public static List<Integer> codePoints(String s) {
        List<Integer> out = new ArrayList<>(s.length());
        s.codePoints().forEach(out::add);
        return out;
    }

    /**
     * Returns the longest matching block of the whole of both sequences
     * ({@code find_longest_match(0, len(a), 0, len(b))}).
     *
     * @return the block; its size is 0 when the sequences have no common element
     */
    public Match findLongestMatch() {
        return findLongestMatch(0, a.length, 0, b.length);
    }

    /**
     * Returns the longest block {@code a[i..i+k) == b[j..j+k)} inside {@code a[alo..ahi)} and {@code b[blo..bhi)}; of
     * several, the one that starts first in {@code a}, then first in {@code b}. The block is extended over equal
     * popular and junk elements next to it, as CPython does.
     *
     * @param alo start in {@code a}
     * @param ahi end in {@code a}, exclusive
     * @param blo start in {@code b}
     * @param bhi end in {@code b}, exclusive
     * @return the block; {@code Match(alo, blo, 0)} when there is none
     */
    public Match findLongestMatch(int alo, int ahi, int blo, int bhi) {
        int besti = alo, bestj = blo, bestsize = 0;
        Map<Integer, Integer> j2len = new HashMap<>();
        for (int i = alo; i < ahi; i++) {
            Map<Integer, Integer> newj2len = new HashMap<>();
            int[] js = b2j.get(a[i]);
            if (js != null) {
                for (int j : js) {
                    if (j < blo) continue;
                    if (j >= bhi) break;
                    int k = j2len.getOrDefault(j - 1, 0) + 1;
                    newj2len.put(j, k);
                    if (k > bestsize) {
                        besti = i - k + 1;
                        bestj = j - k + 1;
                        bestsize = k;
                    }
                }
            }
            j2len = newj2len;
        }
        while (besti > alo && bestj > blo && !bjunk.contains(b[bestj - 1]) && a[besti - 1] == b[bestj - 1]) {
            besti--; bestj--; bestsize++;
        }
        while (besti + bestsize < ahi && bestj + bestsize < bhi && !bjunk.contains(b[bestj + bestsize])
                && a[besti + bestsize] == b[bestj + bestsize]) {
            bestsize++;
        }
        while (besti > alo && bestj > blo && bjunk.contains(b[bestj - 1]) && a[besti - 1] == b[bestj - 1]) {
            besti--; bestj--; bestsize++;
        }
        while (besti + bestsize < ahi && bestj + bestsize < bhi && bjunk.contains(b[bestj + bestsize])
                && a[besti + bestsize] == b[bestj + bestsize]) {
            bestsize++;
        }
        return new Match(besti, bestj, bestsize);
    }

    /**
     * Returns the matching blocks in increasing order, adjacent ones merged, ending with the sentinel
     * {@code Match(len(a), len(b), 0)}.
     *
     * @return the blocks
     */
    public List<Match> getMatchingBlocks() {
        if (matchingBlocks != null) return matchingBlocks;
        int la = a.length, lb = b.length;
        List<int[]> queue = new ArrayList<>();
        queue.add(new int[] {0, la, 0, lb});
        List<Match> blocks = new ArrayList<>();
        while (!queue.isEmpty()) {
            int[] q = queue.remove(queue.size() - 1);
            int alo = q[0], ahi = q[1], blo = q[2], bhi = q[3];
            Match x = findLongestMatch(alo, ahi, blo, bhi);
            int i = x.a(), j = x.b(), k = x.size();
            if (k != 0) {
                blocks.add(x);
                if (alo < i && blo < j) queue.add(new int[] {alo, i, blo, j});
                if (i + k < ahi && j + k < bhi) queue.add(new int[] {i + k, ahi, j + k, bhi});
            }
        }
        java.util.Collections.sort(blocks);
        int i1 = 0, j1 = 0, k1 = 0;
        List<Match> nonAdjacent = new ArrayList<>();
        for (Match m : blocks) {
            if (i1 + k1 == m.a() && j1 + k1 == m.b()) {
                k1 += m.size();
            } else {
                if (k1 != 0) nonAdjacent.add(new Match(i1, j1, k1));
                i1 = m.a(); j1 = m.b(); k1 = m.size();
            }
        }
        if (k1 != 0) nonAdjacent.add(new Match(i1, j1, k1));
        nonAdjacent.add(new Match(la, lb, 0));
        matchingBlocks = nonAdjacent;
        return matchingBlocks;
    }

    /**
     * Returns the opcodes ({@code replace}, {@code delete}, {@code insert}, {@code equal}) that turn {@code a} into
     * {@code b}.
     *
     * @return the opcodes in order; empty when both sequences are empty
     */
    public List<Opcode> getOpcodes() {
        int i = 0, j = 0;
        List<Opcode> answer = new ArrayList<>();
        for (Match m : getMatchingBlocks()) {
            int ai = m.a(), bj = m.b(), size = m.size();
            String tag = "";
            if (i < ai && j < bj) tag = "replace";
            else if (i < ai) tag = "delete";
            else if (j < bj) tag = "insert";
            if (!tag.isEmpty()) answer.add(new Opcode(tag, i, ai, j, bj));
            i = ai + size;
            j = bj + size;
            if (size != 0) answer.add(new Opcode("equal", i - size, i, j - size, j));
        }
        return answer;
    }

    /**
     * Creates a matcher of two strings by code point, as {@code SequenceMatcher(None, a, b, autojunk=...)}.
     *
     * @param a        the first string
     * @param b        the second string
     * @param autojunk whether to ignore popular characters when {@code b} has 200 or more
     * @return the matcher
     */
    public static PySequenceMatcher<Integer> ofStrings(String a, String b, boolean autojunk) {
        return new PySequenceMatcher<>(null, codePoints(a), codePoints(b), autojunk);
    }

    /**
     * Replaces every element with a number, giving a new number to an element not seen before.
     *
     * @param <T> the element type
     * @param seq the sequence
     * @param ids the numbers given so far; new ones are added
     * @return the numbers of the elements
     */
    private static <T> int[] toIds(List<T> seq, Map<T, Integer> ids) {
        int[] out = new int[seq.size()];
        for (int i = 0; i < out.length; i++) {
            Integer id = ids.get(seq.get(i));
            if (id == null) {
                id = ids.size();
                ids.put(seq.get(i), id);
            }
            out[i] = id;
        }
        return out;
    }

    /**
     * A matching block (Python: {@code Match(a, b, size)}); blocks are ordered by {@code a}, then {@code b}, then size.
     *
     * @param a    the start in the first sequence
     * @param b    the start in the second sequence
     * @param size the number of matching elements
     */
    public record Match(int a, int b, int size) implements Comparable<Match> {
        @Override
        public int compareTo(Match o) {
            int c = Integer.compare(a, o.a);
            if (c == 0) c = Integer.compare(b, o.b);
            if (c == 0) c = Integer.compare(size, o.size);
            return c;
        }
    }

    /**
     * One step from the first sequence to the second.
     *
     * @param tag {@code replace}, {@code delete}, {@code insert} or {@code equal}
     * @param i1  the start in the first sequence
     * @param i2  the end in the first sequence, exclusive
     * @param j1  the start in the second sequence
     * @param j2  the end in the second sequence, exclusive
     */
    public record Opcode(String tag, int i1, int i2, int j1, int j2) {
        @Override
        public String toString() {
            return tag + "," + i1 + "," + i2 + "," + j1 + "," + j2;
        }
    }
}
