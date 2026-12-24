package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.parquet.format.ColumnChunk;
import org.apache.parquet.format.ColumnMetaData;
import org.apache.parquet.format.CompressionCodec;
import org.apache.parquet.format.DataPageHeader;
import org.apache.parquet.format.Encoding;
import org.apache.parquet.format.FieldRepetitionType;
import org.apache.parquet.format.FileMetaData;
import org.apache.parquet.format.PageHeader;
import org.apache.parquet.format.PageType;
import org.apache.parquet.format.RowGroup;
import org.apache.parquet.format.SchemaElement;
import org.apache.parquet.format.Type;
import org.apache.parquet.format.Util;

/**
 * Builds a small Parquet file in memory with the columns {@code text}, {@code id}, {@code url} and {@code dump}, one
 * row group, PLAIN pages and no compression. The column {@code url} is optional, so that a row can have no URL; the
 * other columns are required.
 */
final class NullUrlParquet {

    private static final String[] COLUMNS = {"text", "id", "url", "dump"};

    private NullUrlParquet() {
    }

    /**
     * Makes the file.
     *
     * @param rows the rows; each is {@code {text, id, url or null, dump}}
     * @return the bytes of the file
     * @throws IOException if the metadata cannot be written
     */
    static byte[] build(List<String[]> rows) throws IOException {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write("PAR1".getBytes(StandardCharsets.US_ASCII));
        List<ColumnChunk> chunks = new ArrayList<>();
        long total = 0;
        for (int c = 0; c < COLUMNS.length; c++) {
            boolean optional = COLUMNS[c].equals("url");
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            if (optional) {
                ByteArrayOutputStream levels = new ByteArrayOutputStream();
                for (String[] row : rows) {
                    levels.write(2);   // an RLE run of one value: the header is (1 << 1)
                    levels.write(row[c] == null ? 0 : 1);
                }
                body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(levels.size()).array());
                body.write(levels.toByteArray());
            }
            for (String[] row : rows) {
                if (row[c] != null) {
                    byte[] value = row[c].getBytes(StandardCharsets.UTF_8);
                    body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.length).array());
                    body.write(value);
                }
            }
            PageHeader page = new PageHeader(PageType.DATA_PAGE, body.size(), body.size());
            DataPageHeader data = new DataPageHeader(rows.size(), Encoding.PLAIN, Encoding.RLE, Encoding.RLE);
            page.setData_page_header(data);
            long offset = file.size();
            Util.writePageHeader(page, file);
            file.write(body.toByteArray());
            long size = file.size() - offset;
            ColumnMetaData meta = new ColumnMetaData(Type.BYTE_ARRAY, List.of(Encoding.PLAIN, Encoding.RLE),
                    List.of(COLUMNS[c]), CompressionCodec.UNCOMPRESSED, rows.size(), size, size, offset);
            ColumnChunk chunk = new ColumnChunk(offset);
            chunk.setMeta_data(meta);
            chunks.add(chunk);
            total += size;
        }
        List<SchemaElement> schema = new ArrayList<>();
        SchemaElement root = new SchemaElement("schema");
        root.setNum_children(COLUMNS.length);
        schema.add(root);
        for (String name : COLUMNS) {
            SchemaElement column = new SchemaElement(name);
            column.setType(Type.BYTE_ARRAY);
            column.setRepetition_type(name.equals("url") ? FieldRepetitionType.OPTIONAL : FieldRepetitionType.REQUIRED);
            schema.add(column);
        }
        FileMetaData meta = new FileMetaData(1, schema, rows.size(), List.of(new RowGroup(chunks, total, rows.size())));
        ByteArrayOutputStream footer = new ByteArrayOutputStream();
        Util.writeFileMetaData(meta, footer);
        file.write(footer.toByteArray());
        file.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(footer.size()).array());
        file.write("PAR1".getBytes(StandardCharsets.US_ASCII));
        return file.toByteArray();
    }

    /**
     * Makes a data set of one file with the rows.
     *
     * @param rows the rows, as for {@link #build(List)}
     * @return the data set
     * @throws IOException if the file cannot be built
     */
    static DatasetSource dataset(List<String[]> rows) throws IOException {
        byte[] bytes = build(rows);
        return new DatasetSource() {
            @Override
            public String commitOf(String revision) {
                return "c0";
            }

            @Override
            public List<String> parquetFiles(String commit) {
                return List.of("000_00000.parquet");
            }

            @Override
            public RangeSource open(String commit, String name) {
                return new RangeSource() {
                    @Override
                    public long length() {
                        return bytes.length;
                    }

                    @Override
                    public byte[] read(long offset, int len) {
                        return Arrays.copyOfRange(bytes, (int) offset, (int) offset + len);
                    }
                };
            }
        };
    }
}
