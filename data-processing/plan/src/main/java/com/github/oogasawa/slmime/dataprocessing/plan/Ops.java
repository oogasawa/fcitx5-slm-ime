package com.github.oogasawa.slmime.dataprocessing.plan;

import java.util.List;
import java.util.Set;

/**
 * The operations that appear in the steps of the workflow document.
 * Each operation checks what it requires of its inputs and adds properties to its output.
 */
public interface Ops {

    /** Starts a step of the document. Later calls belong to this step. */
    void step(String id, int docLine, String what);

    /** Records a decision the document does not make. */
    void undetermined(String what);

    /** Splits the raw data into sentences, one row each. */
    ChunkSet extract(Origin origin);

    /** Divides a set by chunk into an eval set and a train/valid set. */
    Split split(ChunkSet all);

    /** Selects 1/5 of the chunks evenly from the beginning to the end. */
    ChunkSet fraction(ChunkSet trainValid, Count recordedChunks);

    /** The chunks of trainValid that are not in fifth. */
    ChunkSet rest(ChunkSet trainValid, ChunkSet fifth);

    /** Removes the rows whose sentence is also in one of the eval sets. */
    ChunkSet dropSameText(ChunkSet train, List<ChunkSet> evals);

    /** Cuts a set into n units, in chunk order. */
    List<ChunkSet> units(ChunkSet set, int n);

    /** Has the LLM write readings and bunsetsu boundaries. */
    ChunkSet bunsetsu(ChunkSet pairs, Llm llm);

    /** Fixes obvious reading errors with the dictionary. */
    ChunkSet dictfix(ChunkSet bunsetsu);

    /** Joins sets of the same form whose chunks do not overlap. */
    ChunkSet union(List<ChunkSet> parts, Selection selection);

    /** Adds up to 100 characters of preceding text to each example. */
    ChunkSet context(ChunkSet fixed);

    /** Puts dictionary words matching the typed hiragana in front of each example. */
    ChunkSet hint(ChunkSet context, String dictionary);

    Model train(String name, ChunkSet data, Set<EngineVersion> versions);

    Table evaluate(String name, List<Model> models, List<ChunkSet> evals, List<String> baselines);

    Publication publish(Destination destination, List<Artifact> items);

    /** The check "the number of chunks is the same as that of the reference set". */
    void checkSameChunkCount(ChunkSet made, ChunkSet reference);
}
