package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;

/** A file that is read by byte ranges: a local file or a file on Hugging Face. */
public interface RangeSource extends AutoCloseable {

    /** The size of the file in bytes. */
    long length();

    /** Reads exactly {@code len} bytes from {@code offset}. */
    byte[] read(long offset, int len) throws IOException;

    /** Releases the file; does nothing by default. */
    @Override
    default void close() throws IOException {
    }
}
