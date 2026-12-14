package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.util.List;

/** {@code build_dataset_g.rows_of} for one line. */
final class RowsOf {

    private RowsOf() {
    }

    /**
     * Returns {reading, kanji, page, skip} where skip is "skip" or null, or null when the line makes no row. The
     * rules are those of Python: the columns are split at tabs after the line feed is removed, and the first two are
     * stripped of Python whitespace.
     */
    static String[] parse(String line) {
        List<String> columns = PyText.split(PyText.rstripNewlines(line), "\t");
        if (columns.size() < 2 || columns.get(0).equals("hiragana")) {
            return null;
        }
        String reading = PyText.strip(columns.get(0));
        String kanji = PyText.strip(columns.get(1));
        if (reading.isEmpty() || kanji.isEmpty()) {
            return null;
        }
        boolean skip = columns.size() > 4 && columns.get(4).equals("skip");
        return new String[] {reading, kanji, columns.size() > 2 ? columns.get(2) : "", skip ? "skip" : null};
    }
}
