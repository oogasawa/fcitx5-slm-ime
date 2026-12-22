package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** The strategies 1 to 3; {@link #fileName} begins the names of the files of a strategy. */
public enum Strategy {
    /** Strategy 1: the model learns from 1/5 of the Japanese Wikipedia. */
    STRATEGY1("strategy1"),
    /** Strategy 2: the model learns from the whole Japanese Wikipedia and a sample of FineWeb-2. */
    STRATEGY2("strategy2"),
    /** Strategy 3: the chunks of Wikipedia are made again with a large language model. */
    STRATEGY3("strategy3");

    /** The beginning of the names of the files of this strategy. */
    public final String fileName;

    Strategy(String fileName) {
        this.fileName = fileName;
    }
}
