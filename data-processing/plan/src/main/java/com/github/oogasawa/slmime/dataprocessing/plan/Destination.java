package com.github.oogasawa.slmime.dataprocessing.plan;

/** Hugging Face repositories named in the workflow document. */
public enum Destination {
    HF_DATASET_TRAINING_DATA("oogasawa/fcitx5-slm-ime-training-data"),
    HF_MODEL("oogasawa/fcitx5-slm-ime"),
    HF_MODEL_WIKIPEDIA_FINEWEB2("oogasawa/fcitx5-slm-ime-wikipedia-fineweb2");

    public final String repo;

    Destination(String repo) {
        this.repo = repo;
    }
}
