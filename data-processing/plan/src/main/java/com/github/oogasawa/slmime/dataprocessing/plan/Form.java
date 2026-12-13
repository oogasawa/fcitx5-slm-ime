package com.github.oogasawa.slmime.dataprocessing.plan;

/** Axis "form" of the workflow document: (1) to (6). */
public enum Form {
    RAW("raw"),
    PAIR_INTERMEDIATE("hiragana-kanji pair intermediate"),
    BUNSETSU("bunsetsu"),
    BUNSETSU_DICTFIX("dictionary-fixed bunsetsu"),
    CONTEXT("context"),
    HINT("hint");

    public final String label;

    Form(String label) {
        this.label = label;
    }
}
