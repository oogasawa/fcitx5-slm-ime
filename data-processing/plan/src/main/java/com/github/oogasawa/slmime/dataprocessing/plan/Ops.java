package com.github.oogasawa.slmime.dataprocessing.plan;

import java.util.List;
import java.util.Set;

/**
 * The operations that appear in the steps of the workflow document.
 * Each operation reads datasets of one form and writes a dataset of one form; the types say which.
 * Each operation checks what it requires of its inputs and adds properties to its output.
 */
public interface Ops {

    /** Starts a step of the document. Later calls belong to this step. */
    void step(String id, int docLine, String what);

    /** Records a decision the document does not make. */
    void undetermined(String what);

    /** Downloads the Wikipedia dump or the FineWeb-2 parquet files. */
    RawData download(Origin origin);

    /** Splits the raw data into sentences and writes them into chunk files. */
    PairIntermediateData extract(RawData raw);

    /** Divides the chunks into an eval set and a train/valid set. */
    Split split(PairIntermediateData all);

    /** Selects 1/5 of the chunks evenly from the beginning to the end. */
    PairIntermediateData fraction(PairIntermediateData trainValid, Count recordedChunks);

    /** The chunks of trainValid that are not in fifth. */
    PairIntermediateData rest(PairIntermediateData trainValid, PairIntermediateData fifth);

    /** Removes the rows whose sentence is also in one of the eval sets. */
    PairIntermediateData dropSameText(PairIntermediateData train, List<PairIntermediateData> evals);

    /** Cuts the chunks into n units, in chunk order. */
    List<PairIntermediateData> units(PairIntermediateData set, int n);

    /** Has the LLM write readings and bunsetsu boundaries, one file per chunk. */
    BunsetsuData bunsetsu(PairIntermediateData pairs, Llm llm);

    /** Fixes obvious reading errors with the dictionary. */
    DictFixedBunsetsuData dictfix(BunsetsuData bunsetsu);

    /** Joins datasets of the same form whose chunks do not overlap. */
    <T extends ChunkedData> T union(List<T> parts, Selection selection);

    /** Adds up to 100 characters of preceding text to each example and divides the examples by purpose. */
    ContextData context(DictFixedBunsetsuData fixed);

    /** Puts dictionary words matching the typed hiragana in front of each example. */
    HintData hint(ContextData context, String dictionary);

    Model train(String name, ContextData data, Set<EngineVersion> versions);

    Model train(String name, HintData data, Set<EngineVersion> versions);

    Table evaluate(String name, List<Model> models, List<ContextData> evals, List<String> baselines);

    Publication publish(Destination destination, List<Artifact> items);

    /** The check "the number of chunks is the same as that of the reference set". */
    void checkSameChunkCount(ChunkedData made, ChunkedData reference);
}
