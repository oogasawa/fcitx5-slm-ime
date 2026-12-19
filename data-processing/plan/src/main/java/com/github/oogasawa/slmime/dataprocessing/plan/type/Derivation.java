package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.List;
import java.util.stream.Collectors;

/**
 * The step that wrote a dataset, the datasets it read, and how their files and rows correspond.
 *
 * @param step  id of the step, for example "S1.2"
 * @param from  the datasets the step read; empty for raw data, which is downloaded
 * @param files how the input files correspond to the output files
 * @param rows  how the input rows correspond to the output rows
 */
public record Derivation(String step, List<Dataset> from, Correspondence files, Correspondence rows) {

    public Derivation {
        from = List.copyOf(from);
    }

    @Override
    public String toString() {
        String sources = from.isEmpty() ? "downloaded"
                : "from " + from.stream().map(d -> "[" + d.name() + "]").collect(Collectors.joining(", "));
        return sources + "; files " + files + ", rows " + rows;
    }
}
