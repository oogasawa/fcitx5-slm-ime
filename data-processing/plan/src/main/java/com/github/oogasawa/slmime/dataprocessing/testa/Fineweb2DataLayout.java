package com.github.oogasawa.slmime.dataprocessing.testa;

import java.nio.file.Path;

/** The layout of the data sets of origin FineWeb-2 ({@code jpn_Jpan}): {@code ROOT/fineweb2}. */
public final class Fineweb2DataLayout extends DataLayout {

    public Fineweb2DataLayout(Path root) {
        super(root);
    }

    @Override
    String originDir() {
        return "fineweb2";
    }

    @Override
    String chunkPrefix() {
        return "fw_";
    }

    @Override
    String originalName() {
        return "all.parquet";
    }
}
