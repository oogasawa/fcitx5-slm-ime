package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.List;

/** What a step uploads to one Hugging Face repository. */
public record Publication(Destination destination, List<String> items, String producedBy)
        implements Artifact {

    @Override
    public String name() {
        return destination.repo;
    }

    @Override
    public String describe() {
        return destination.repo + " <- " + items;
    }
}
