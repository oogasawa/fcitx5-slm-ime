package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** The strategies 1 to 3; {@link #fileName} begins the names of the files of a strategy. */
public enum Strategy {
    STRATEGY1("strategy1"),
    STRATEGY2("strategy2"),
    STRATEGY3("strategy3");

    public final String fileName;

    Strategy(String fileName) {
        this.fileName = fileName;
    }
}
