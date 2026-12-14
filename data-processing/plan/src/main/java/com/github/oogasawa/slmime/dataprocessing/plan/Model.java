package com.github.oogasawa.slmime.dataprocessing.plan;

import java.util.Set;

/** A trained model and the context or hint data it was trained on. */
public record Model(String name, Set<EngineVersion> versions, ChunkedData trainSet, String producedBy)
        implements Artifact {

    /** The properties of the training data, for example which eval sets it has no sentences of. */
    public Set<Property> properties() {
        return trainSet.properties();
    }

    @Override
    public String describe() {
        return name + " | versions " + versions + " | trained on [" + trainSet.name() + "]";
    }
}
