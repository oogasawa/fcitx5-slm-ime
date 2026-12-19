package com.github.oogasawa.slmime.dataprocessing.testa;

import java.nio.file.Path;

/** The layout of the data sets of origin Wikipedia: {@code ROOT/wikipedia}. */
public final class WikipediaDataLayout extends DataLayout {

    /** The dump in {@code 1-original/all.xml.bz2}. */
    public static final String DUMP = "jawiki-20260701-pages-articles.xml.bz2";

    /** The md5 of {@link #DUMP}. */
    public static final String DUMP_MD5 = "47a1bdd67666e2554e9012919bc5ed4a";

    public WikipediaDataLayout(Path root) {
        super(root);
    }

    @Override
    String originDir() {
        return "wikipedia";
    }

    @Override
    String chunkPrefix() {
        return "wiki_";
    }

    @Override
    String originalName() {
        return "all.xml.bz2";
    }
}
