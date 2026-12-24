package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.util.List;

/** Where the Parquet files of the data set come from: Hugging Face, or a local directory (for tests). */
public interface DatasetSource {
    /**
     * Resolves a revision of the data set to the commit it names.
     *
     * @param revision a branch, a tag or a commit
     * @return the name of the commit
     * @throws IOException if the revision cannot be resolved (for Hugging Face: the request fails after its retries)
     */
    String commitOf(String revision) throws IOException;

    /**
     * Opens one of the Parquet files of the data set.
     *
     * @param commit the commit, as {@link #commitOf} gives it
     * @param name   the name of the file, as {@link #parquetFiles} lists it
     * @return the file, to be closed by the caller
     * @throws IOException if the file cannot be opened or reached
     */
    RangeSource open(String commit, String name) throws IOException;

    /**
     * Lists the Parquet files of the data set.
     *
     * @param commit the commit, as {@link #commitOf} gives it
     * @return the names of the {@code .parquet} files of the data directory at the commit, sorted by code point
     * @throws IOException if the list cannot be read
     */
    List<String> parquetFiles(String commit) throws IOException;
}
