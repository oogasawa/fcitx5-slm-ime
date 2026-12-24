package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;

/** A file that is read by byte ranges: a local file or a file on Hugging Face. */
public interface RangeSource extends AutoCloseable {
    /** Releases the file; does nothing by default. */
    @Override
    default void close() throws IOException {
    }

    /**
     * Returns the size of the file in bytes.
     *
     * @return the size, 0 or more
     */
    long length();

    /**
     * Reads exactly {@code len} bytes from {@code offset}.
     *
     * @param offset the position of the first byte, counted from the start of the file, in bytes
     * @param len    the number of bytes to read, 0 or more
     * @return a new array of {@code len} bytes
     * @throws IOException if the bytes cannot be read, or the file ends before {@code len} bytes
     */
    byte[] read(long offset, int len) throws IOException;
}
