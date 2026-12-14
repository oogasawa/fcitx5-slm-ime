package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** A directory of Parquet files standing in for the data set; the commit is given. */
public final class LocalDatasetSource implements DatasetSource {

    private final Path dir;
    private final String commit;

    public LocalDatasetSource(Path dir, String commit) {
        this.dir = dir;
        this.commit = commit;
    }

    @Override
    public String commitOf(String revision) {
        return commit;
    }

    @Override
    public List<String> parquetFiles(String commitName) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".parquet"))
                    .sorted(PyText::compare).toList();
        }
    }

    @Override
    public RangeSource open(String commitName, String name) throws IOException {
        return new FileRangeSource(dir.resolve(name));
    }
}
