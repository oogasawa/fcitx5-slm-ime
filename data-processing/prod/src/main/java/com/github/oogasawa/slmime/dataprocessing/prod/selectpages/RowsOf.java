package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.util.List;

/** {@code build_dataset_g.rows_of} for one line. */
final class RowsOf {

    /** Not instantiable: static helper only. */
    private RowsOf() {
    }

    /**
     * Parses one line of a text file of readings and kanji forms into a row.
     *
     * The columns are split at tabs after the line feed is removed, and the first two are stripped of Python
     * whitespace. The row is {reading, kanji, page, skip}, where page is the third column and skip is "skip" when the
     * fifth column says so.
     *
     * @param line one line of the file, with or without the line end
     * @return the row; {@code page} is empty if the third column is absent, and {@code skip} is null unless the fifth
     *         column is "skip". Null when the line makes no row: a header (its first column is "hiragana"), fewer than
     *         two columns, or an empty reading or kanji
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
