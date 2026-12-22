package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.luben.zstd.Zstd;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.apache.parquet.format.ColumnMetaData;
import org.apache.parquet.format.CompressionCodec;
import org.apache.parquet.format.DataPageHeader;
import org.apache.parquet.format.DataPageHeaderV2;
import org.apache.parquet.format.Encoding;
import org.apache.parquet.format.FileMetaData;
import org.apache.parquet.format.PageHeader;
import org.apache.parquet.format.RowGroup;
import org.apache.parquet.format.Type;
import org.apache.parquet.format.Util;

/**
 * A reader of the string columns of a Parquet file with a flat schema, without Hadoop. It knows the row groups in
 * file order, so that {@code pyarrow.parquet.ParquetFile.read_row_group(i, columns=...)} can be reproduced.
 *
 * <p>Supported: optional or required BYTE_ARRAY columns; page encodings PLAIN, PLAIN_DICTIONARY and RLE_DICTIONARY;
 * data pages of versions 1 and 2; codecs UNCOMPRESSED, GZIP and ZSTD. Anything else is an error, never a guess.
 */
public final class ParquetStrings {

    /** The file, read by byte ranges. */
    private final RangeSource source;
    /** The footer of the file. */
    private final FileMetaData meta;

    /**
     * Reads the footer of the file.
     *
     * @param source the Parquet file
     * @throws IOException if the file is not a Parquet file or its footer cannot be read
     */
    public ParquetStrings(RangeSource source) throws IOException {
        this.source = source;
        long size = source.length();
        if (size < 12) {
            throw new IOException("not a Parquet file: too short");
        }
        int tail = (int) Math.min(size, 1 << 16);
        byte[] t = source.read(size - tail, tail);
        if (t[tail - 4] != 'P' || t[tail - 3] != 'A' || t[tail - 2] != 'R' || t[tail - 1] != '1') {
            throw new IOException("not a Parquet file: no PAR1 at the end");
        }
        int metaLen = ByteBuffer.wrap(t, tail - 8, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        byte[] footer;
        if (metaLen + 8 <= tail) {
            footer = java.util.Arrays.copyOfRange(t, tail - 8 - metaLen, tail - 8);
        } else {
            footer = source.read(size - 8 - metaLen, metaLen);
        }
        this.meta = Util.readFileMetaData(new ByteArrayInputStream(footer));
    }

    /** The number of row groups ({@code num_row_groups}). */
    public int numRowGroups() {
        return meta.getRow_groups().size();
    }

    /**
     * Reads the values of one column of one row group; null where the value is null.
     *
     * @param rowGroup the index of the row group in file order
     * @param column   the name of a top-level column
     * @throws IOException if the column is missing or its encoding is not supported
     */
    public String[] readColumn(int rowGroup, String column) throws IOException {
        RowGroup rg = meta.getRow_groups().get(rowGroup);
        List<org.apache.parquet.format.ColumnChunk> chunks = rg.getColumns();
        for (org.apache.parquet.format.ColumnChunk chunk : chunks) {
            ColumnMetaData cm = chunk.getMeta_data();
            if (cm.getPath_in_schema().size() == 1 && cm.getPath_in_schema().get(0).equals(column)) {
                return readChunk(cm, (int) rg.getNum_rows());
            }
        }
        throw new IOException("no column " + column);
    }

    private String[] readChunk(ColumnMetaData cm, int numRows) throws IOException {
        if (cm.getType() != Type.BYTE_ARRAY) {
            throw new IOException("column " + cm.getPath_in_schema() + " is not BYTE_ARRAY");
        }
        optional = true;
        for (org.apache.parquet.format.SchemaElement e : meta.getSchema()) {
            if (e.getName().equals(cm.getPath_in_schema().get(0)) && e.isSetRepetition_type()) {
                if (e.getRepetition_type() == org.apache.parquet.format.FieldRepetitionType.REPEATED) {
                    throw new IOException("repeated columns are not supported");
                }
                optional = e.getRepetition_type() == org.apache.parquet.format.FieldRepetitionType.OPTIONAL;
            }
        }
        long start = cm.isSetDictionary_page_offset() && cm.getDictionary_page_offset() > 0
                ? cm.getDictionary_page_offset() : cm.getData_page_offset();
        byte[] data = source.read(start, (int) cm.getTotal_compressed_size());
        ByteArrayInputStream in = new ByteArrayInputStream(data);
        String[] dictionary = null;
        String[] result = new String[(int) cm.getNum_values()];
        int filled = 0;
        while (filled < result.length) {
            PageHeader ph = Util.readPageHeader(in);
            int compressed = ph.getCompressed_page_size();
            byte[] body = in.readNBytes(compressed);
            if (body.length != compressed) {
                throw new IOException("truncated page");
            }
            switch (ph.getType()) {
                case DICTIONARY_PAGE -> {
                    byte[] raw = decompress(cm.getCodec(), body, ph.getUncompressed_page_size());
                    dictionary = plainStrings(raw, ph.getDictionary_page_header().getNum_values());
                }
                case DATA_PAGE -> {
                    DataPageHeader h = ph.getData_page_header();
                    byte[] raw = decompress(cm.getCodec(), body, ph.getUncompressed_page_size());
                    int pos = 0;
                    int n = h.getNum_values();
                    boolean[] present = new boolean[n];
                    // the schema is flat: no repetition levels; one definition level when the column is optional
                    pos = definitionLevels(raw, pos, n, present, true, 0);
                    filled = values(h.getEncoding(), raw, pos, raw.length, present, dictionary, result, filled);
                }
                case DATA_PAGE_V2 -> {
                    DataPageHeaderV2 h = ph.getData_page_header_v2();
                    int repLen = h.getRepetition_levels_byte_length();
                    int defLen = h.getDefinition_levels_byte_length();
                    if (repLen != 0) {
                        throw new IOException("repeated columns are not supported");
                    }
                    int n = h.getNum_values();
                    boolean[] present = new boolean[n];
                    definitionLevels(body, 0, n, present, false, defLen);
                    byte[] values = java.util.Arrays.copyOfRange(body, repLen + defLen, body.length);
                    if (!h.isSetIs_compressed() || h.isIs_compressed()) {
                        values = decompress(cm.getCodec(), values, ph.getUncompressed_page_size() - repLen - defLen);
                    }
                    filled = values(h.getEncoding(), values, 0, values.length, present, dictionary, result, filled);
                }
                case INDEX_PAGE -> {
                }
                default -> throw new IOException("unknown page type " + ph.getType());
            }
        }
        if (result.length != numRows) {
            throw new IOException("the column has " + result.length + " values but the row group has " + numRows);
        }
        return result;
    }

    /**
     * Reads the definition levels (0 or 1) of an optional column into {@code present}. For a data page of version 1 the
     * levels have a 4-byte length in front; for version 2 their length is given. A required column has none: then
     * every value is present.
     */
    private int definitionLevels(byte[] raw, int pos, int n, boolean[] present, boolean v1, int v2Len) throws IOException {
        if (!optional) {
            java.util.Arrays.fill(present, true);
            return pos;
        }
        int len;
        int from;
        if (v1) {
            len = ByteBuffer.wrap(raw, pos, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            from = pos + 4;
        } else {
            len = v2Len;
            from = pos;
        }
        RleReader r = new RleReader(raw, from, from + len, 1);
        for (int i = 0; i < n; i++) {
            present[i] = r.next() == 1;
        }
        return from + len;
    }

    /** Whether the column being read is optional (has definition levels); set by {@code readChunk}. */
    private boolean optional = true;

    private int values(Encoding enc, byte[] raw, int pos, int end, boolean[] present, String[] dictionary,
            String[] result, int filled) throws IOException {
        int nonNull = 0;
        for (boolean p : present) {
            if (p) {
                nonNull++;
            }
        }
        switch (enc) {
            case PLAIN -> {
                ByteBuffer b = ByteBuffer.wrap(raw, pos, end - pos).order(ByteOrder.LITTLE_ENDIAN);
                for (boolean p : present) {
                    if (p) {
                        int len = b.getInt();
                        byte[] s = new byte[len];
                        b.get(s);
                        result[filled++] = PyText.decodeUtf8(s);
                    } else {
                        result[filled++] = null;
                    }
                }
            }
            case PLAIN_DICTIONARY, RLE_DICTIONARY -> {
                if (dictionary == null) {
                    throw new IOException("dictionary page missing");
                }
                int bitWidth = raw[pos] & 0xFF;
                RleReader r = new RleReader(raw, pos + 1, end, bitWidth);
                for (boolean p : present) {
                    result[filled++] = p ? dictionary[r.next()] : null;
                }
            }
            default -> throw new IOException("unsupported encoding " + enc);
        }
        return filled;
    }

    private static String[] plainStrings(byte[] raw, int n) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            int len = b.getInt();
            byte[] s = new byte[len];
            b.get(s);
            out[i] = PyText.decodeUtf8(s);
        }
        return out;
    }

    private static byte[] decompress(CompressionCodec codec, byte[] body, int uncompressed) throws IOException {
        switch (codec) {
            case UNCOMPRESSED:
                return body;
            case ZSTD: {
                byte[] out = new byte[uncompressed];
                long n = Zstd.decompressByteArray(out, 0, uncompressed, body, 0, body.length);
                if (Zstd.isError(n) || n != uncompressed) {
                    throw new IOException("zstd decompression failed");
                }
                return out;
            }
            case GZIP:
                try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(body))) {
                    return g.readNBytes(uncompressed);
                }
            default:
                throw new IOException("unsupported compression " + codec);
        }
    }

    /** The hybrid run-length / bit-packed encoding of Parquet. */
    private static final class RleReader {
        private final byte[] b;
        private int pos;
        private final int end;
        private final int bitWidth;
        private int runLeft;
        private boolean packed;
        private int value;
        private int packedBit;   // bit offset in b where the next packed value starts

        RleReader(byte[] b, int pos, int end, int bitWidth) {
            this.b = b;
            this.pos = pos;
            this.end = end;
            this.bitWidth = bitWidth;
        }

        int next() throws IOException {
            if (runLeft == 0) {
                if (pos >= end) {
                    throw new IOException("RLE data ended early");
                }
                long header = 0;
                int shift = 0;
                while (true) {
                    int x = b[pos++] & 0xFF;
                    header |= (long) (x & 0x7F) << shift;
                    if ((x & 0x80) == 0) {
                        break;
                    }
                    shift += 7;
                }
                if ((header & 1) == 1) {
                    packed = true;
                    runLeft = (int) (header >>> 1) * 8;
                    packedBit = pos * 8;
                    pos += (int) (header >>> 1) * bitWidth;
                } else {
                    packed = false;
                    runLeft = (int) (header >>> 1);
                    int bytes = (bitWidth + 7) / 8;
                    value = 0;
                    for (int i = 0; i < bytes; i++) {
                        value |= (b[pos++] & 0xFF) << (8 * i);
                    }
                }
            }
            runLeft--;
            if (!packed) {
                return value;
            }
            int v = 0;
            for (int i = 0; i < bitWidth; i++) {
                int bit = (b[(packedBit + i) >>> 3] >>> ((packedBit + i) & 7)) & 1;
                v |= bit << i;
            }
            packedBit += bitWidth;
            return v;
        }
    }
}
