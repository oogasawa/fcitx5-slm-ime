package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.util.List;

/** Where the Parquet files of the data set come from: Hugging Face, or a local directory (for tests). */
public interface DatasetSource {

    /** The commit of the data set that the revision (a branch, tag or commit) names. */
    String commitOf(String revision) throws IOException;

    /** The names of the {@code .parquet} files of the data directory at the commit, sorted by code point. */
    List<String> parquetFiles(String commit) throws IOException;

    /** Opens one of those files. */
    RangeSource open(String commit, String name) throws IOException;
}
