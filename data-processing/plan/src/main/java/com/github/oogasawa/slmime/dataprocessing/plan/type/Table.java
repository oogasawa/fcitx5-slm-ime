package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.List;

/** An evaluation table: one row per reading-length band, one column per converter. */
public record Table(String name, List<String> columns, List<String> evalSets, String producedBy)
        implements Artifact {

    @Override
    public String describe() {
        return name + " | columns " + columns + " | measured on " + evalSets;
    }
}
