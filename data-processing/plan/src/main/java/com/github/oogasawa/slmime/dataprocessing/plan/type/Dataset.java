package com.github.oogasawa.slmime.dataprocessing.plan.type;

/**
 * A set of files on disk written by one step. The program does not read the files and does not hold
 * their contents; it holds what the files are, and what they were made from.
 * There is one class for each form (1) to (6) of the data.
 */
public sealed interface Dataset extends Artifact permits RawData, ChunkedData {

    /** The form, as a label. */
    String form();

    /** The step that wrote the files, what it read, and how the files and rows correspond. */
    Derivation madeBy();

    @Override
    default String producedBy() {
        return madeBy().step();
    }
}
