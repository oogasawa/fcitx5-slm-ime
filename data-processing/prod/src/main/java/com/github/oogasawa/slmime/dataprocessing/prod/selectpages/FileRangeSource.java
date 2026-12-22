package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** A local file read by byte ranges. */
public final class FileRangeSource implements RangeSource {

    /** The open file. */
    private final RandomAccessFile file;

    /**
     * Opens the file for reading.
     *
     * @param path the file to read
     * @throws IOException if the file cannot be opened
     */
    public FileRangeSource(Path path) throws IOException {
        this.file = new RandomAccessFile(path.toFile(), "r");
    }

    /** Returns the size of the file; an I/O failure is rethrown as {@link IllegalStateException}. */
    @Override
    public long length() {
        try {
            return file.length();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads exactly {@code len} bytes from {@code offset}; fails with an I/O error if the file is shorter. */
    @Override
    public byte[] read(long offset, int len) throws IOException {
        byte[] b = new byte[len];
        file.seek(offset);
        file.readFully(b);
        return b;
    }

    /** Closes the file. */
    @Override
    public void close() throws IOException {
        file.close();
    }
}
