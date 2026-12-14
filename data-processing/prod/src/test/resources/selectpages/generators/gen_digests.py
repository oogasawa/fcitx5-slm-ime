# For every column and row group of the test Parquet files: the sha256 of the values (utf-8, 0x00 after each value,
# a single 0x01 for a null). usage: gen_digests.py PARQUET_DIR > parquet_digests.tsv
import sys, os, hashlib
import pyarrow.parquet as pq
d = sys.argv[1]
for n in sorted(os.listdir(d)):
    if not n.endswith(".parquet"): continue
    pf = pq.ParquetFile(os.path.join(d, n))
    for g in range(pf.metadata.num_row_groups):
        t = pf.read_row_group(g, columns=["text", "id", "url", "dump"])
        for c in ("text", "id", "url", "dump"):
            h = hashlib.sha256()
            for v in t.column(c).to_pylist():
                h.update(b"\x01" if v is None else v.encode("utf-8")); h.update(b"\x00")
            print("%s\t%d\t%s\t%d\t%s" % (n, g, c, len(t), h.hexdigest()))
