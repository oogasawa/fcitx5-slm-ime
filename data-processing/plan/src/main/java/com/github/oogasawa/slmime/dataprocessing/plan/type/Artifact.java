package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** Anything a step makes: a set, a model, a table or a publication. */
public interface Artifact {
    String name();

    /** Id of the step that made it, for example "S1.2". */
    String producedBy();

    default String describe() {
        return name();
    }
}
