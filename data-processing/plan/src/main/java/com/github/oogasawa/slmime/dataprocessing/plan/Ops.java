package com.github.oogasawa.slmime.dataprocessing.plan;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Artifact;
import com.github.oogasawa.slmime.dataprocessing.plan.type.BunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkOrder;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkedData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Count;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Destination;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion;
import com.github.oogasawa.slmime.dataprocessing.plan.type.HintData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.RawData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Selection;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Split;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.List;
import java.util.Set;

/**
 * The operations that appear in the steps of the plan.
 * The plan program is the single source of truth for the work procedure.
 * Each operation reads datasets of one form and writes a dataset of one form; the types say which.
 * Each operation checks what it requires of its inputs and adds properties to its output.
 */
public interface Ops {

    /** Starts a step of the plan. Later calls belong to this step. */
    void step(String id, String what);

    /** Records a decision the plan does not make. */
    void undetermined(String what);

    /** Downloads the Wikipedia dump or the FineWeb-2 parquet files; {@code edition} fixes which dump, or is null. */
    RawData download(Origin origin, String edition);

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

    /** Writes the file that fixes the order of the chunks of a set; units are cut along it. */
    ChunkOrder order(PairIntermediateData set);

    /** Cuts the chunks into n units, in the order of the order file. */
    List<PairIntermediateData> units(PairIntermediateData set, ChunkOrder order, int n);

    /** Has the LLM write readings and bunsetsu boundaries, one file per chunk. */
    BunsetsuData bunsetsu(PairIntermediateData pairs, Llm llm);

    /** Fixes obvious reading errors with the dictionary. */
    DictFixedBunsetsuData dictfix(BunsetsuData bunsetsu);

    /** Joins datasets of the same form whose chunks do not overlap. */
    <T extends ChunkedData> T union(List<T> parts, Selection selection);

    /** Adds up to 100 characters of preceding text to each example and divides the examples by purpose. */
    ContextData context(DictFixedBunsetsuData fixed);

    /** Puts dictionary words matching the typed hiragana in front of each example. Training and eval data take the same dictionary. */
    HintData hint(ContextData context, String dictionary);

    Model train(String name, ContextData data, Set<EngineVersion> versions);

    Model train(String name, HintData data, Set<EngineVersion> versions);

    /**
     * Measures the models and the baselines on one eval set. {@code evals} holds that eval set in each form the models
     * learned from; a model is measured on the one of its own form.
     */
    Table evaluate(String name, List<Model> models, List<? extends ChunkedData> evals, List<String> baselines);

    Publication publish(Destination destination, List<Artifact> items);

    /** Publishes the next version into a repository that {@code previous} was published to; it waits for that. */
    Publication publishNextVersion(Publication previous, List<Artifact> items);

    /** The check "the number of chunks is the same as that of the reference set". */
    void checkSameChunkCount(ChunkedData made, ChunkedData reference);
}
