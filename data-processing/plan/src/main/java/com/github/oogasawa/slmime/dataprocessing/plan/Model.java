package com.github.oogasawa.slmime.dataprocessing.plan;

import java.util.Set;

/** A trained model and what it was trained on. */
public record Model(String name, Set<EngineVersion> versions, Form trainedOn, String trainSet,
                   Set<Property> properties, String producedBy) implements Artifact {

    @Override
    public String describe() {
        return name + " | versions " + versions + " | trained on [" + trainSet + "]";
    }
}
