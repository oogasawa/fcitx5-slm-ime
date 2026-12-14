package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** A local file read by byte ranges. */
public final class FileRangeSource implements RangeSource {

    private final RandomAccessFile file;

    public FileRangeSource(Path path) throws IOException {
        this.file = new RandomAccessFile(path.toFile(), "r");
    }

    @Override
    public long length() {
        try {
            return file.length();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public byte[] read(long offset, int len) throws IOException {
        byte[] b = new byte[len];
        file.seek(offset);
        file.readFully(b);
        return b;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
