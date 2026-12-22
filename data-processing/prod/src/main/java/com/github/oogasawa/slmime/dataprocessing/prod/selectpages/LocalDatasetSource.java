package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** A directory of Parquet files standing in for the data set; the commit is given. */
public final class LocalDatasetSource implements DatasetSource {

    /** The directory of the Parquet files. */
    private final Path dir;
    /** The commit name that {@code commitOf} returns for every revision. */
    private final String commit;

    /**
     * Creates a source over a local directory.
     *
     * @param dir    the directory of the Parquet files
     * @param commit the commit name to report
     */
    public LocalDatasetSource(Path dir, String commit) {
        this.dir = dir;
        this.commit = commit;
    }

    /** Returns the commit given to the constructor, whatever the revision. */
    @Override
    public String commitOf(String revision) {
        return commit;
    }

    /** Lists the {@code .parquet} files of the directory, sorted by code point. */
    @Override
    public List<String> parquetFiles(String commitName) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".parquet"))
                    .sorted(PyText::compare).toList();
        }
    }

    /** Opens a file of the directory. */
    @Override
    public RangeSource open(String commitName, String name) throws IOException {
        return new FileRangeSource(dir.resolve(name));
    }
}
