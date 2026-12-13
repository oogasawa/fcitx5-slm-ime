package com.github.oogasawa.slmime.dataprocessing.plan;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * A set of chunks named by the axes of the document.
 *
 * @param pairsName name of the pair-intermediate set this set was derived from;
 *                  used to say "no same text as" an eval set in any later form
 * @param chunks    synthetic chunk ids, used only to compute unions, differences and overlaps
 * @param chunkCount number of chunks as recorded in the document
 */
public record ChunkSet(Set<Origin> origins, Set<Purpose> purposes, Form form, Selection selection,
                       Llm llm, String pairsName, SortedSet<String> chunks, Count chunkCount,
                       Set<Property> properties, String producedBy) implements Artifact {

    public ChunkSet {
        chunks = new TreeSet<>(chunks);
        if (pairsName == null && form == Form.PAIR_INTERMEDIATE) {
            pairsName = baseName(origins, purposes, form, selection, null);
        }
    }

    @Override
    public String name() {
        return baseName(origins, purposes, form, selection, llm);
    }

    @Override
    public String describe() {
        return name() + " | chunks: " + chunkCount + " | " + properties.stream()
                .map(Property::text).sorted().collect(Collectors.joining(", "));
    }

    ChunkSet with(Form f, Llm l, Selection s, SortedSet<String> c, Count n, Set<Property> p, String step) {
        return new ChunkSet(origins, purposes, f, s, l, pairsName, c, n, p, step);
    }

    private static String baseName(Set<Origin> origins, Set<Purpose> purposes, Form form,
                                   Selection selection, Llm llm) {
        String o = origins.stream().sorted().map(x -> x.label).collect(Collectors.joining("+"));
        String p = purposes.equals(Set.of(Purpose.EVAL)) ? "eval"
                : purposes.equals(Set.of(Purpose.TRAIN, Purpose.VALID)) ? "train/valid"
                : purposes.equals(Set.of(Purpose.TRAIN, Purpose.VALID, Purpose.EVAL)) ? "train/valid/eval"
                : purposes.toString();
        String l = llm == null ? "" : " (" + llm.label + ")";
        String s = selection.label().isEmpty() ? "" : ", " + selection.label();
        return o + ", " + p + ", " + form.label + l + s;
    }
}
