package com.github.oogasawa.slmime.dataprocessing.plan.figures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The tables of the figures and the stops that keep internal names and FineWeb-2 out of the official ones. */
class FigureTableTest {

    private static final String HEADER = "system\tbenchmark\tscoring\tband";

    private static final List<FigureTable.Source> SOURCES = List.of(
            new FigureTable.Source("strategy1-v4@nohints", "slm-ime", "h:a.tsv"),
            new FigureTable.Source("mozc", "Mozc", "h:b.tsv"));

    private static List<String> table(String... systems) {
        List<String> lines = new ArrayList<>(List.of(HEADER));
        for (String system : systems) {
            for (String benchmark : FigureTable.BENCHMARKS) {
                for (String scoring : List.of("strict", "loose")) {
                    for (String band : List.of("all", "20-29", "30-39", "40-49", "50-59", "60+")) {
                        lines.add(String.join("\t", system, benchmark, scoring, band));
                    }
                }
            }
        }
        return lines;
    }

    @Test
    void mergeStopsOnASystemThatIsNotInItsTable() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> FigureTable.merge(SOURCES,
                Map.of("h:a.tsv", table("strategy1-v2"), "h:b.tsv", table("mozc")), FigureTable.BENCHMARKS));
        assertTrue(e.getMessage().startsWith("strategy1-v4@nohints has 0 rows"), e.getMessage());
    }

    @Test
    void mergeTakesTheChosenSystemsUnderTheirPublishedNames() {
        Map<String, List<String>> tables = Map.of("h:a.tsv", table("strategy1-v2", "strategy1-v4@nohints"),
                "h:b.tsv", table("anthy", "mozc"));
        assertEquals(table("slm-ime", "Mozc"),
                FigureTable.merge(SOURCES, tables, FigureTable.BENCHMARKS));
        List<String> official = FigureTable.merge(SOURCES, tables, List.of(FigureTable.WIKIPEDIA));
        assertEquals(25, official.size());
        FigureTable.checkOfficialTable(official);
    }

    @Test
    void officialFiguresStopOnBenchmarkNamesAndInternalNames() {
        assertThrows(IllegalStateException.class, () -> FigureTable.checkOfficialTable(table("Mozc")));
        assertThrows(IllegalStateException.class,
                () -> FigureTable.checkOfficialPicture("a.svg", "<text>FineWeb-2</text>"));
        assertThrows(IllegalStateException.class,
                () -> FigureTable.checkOfficialPicture("a.svg", "<text>strategy1-v2</text>"));
        assertThrows(IllegalStateException.class,
                () -> FigureTable.checkOfficialPicture("a.svg", "<text>Wikipedia</text>"));
        FigureTable.checkOfficialPicture("a.svg", "<text>slm-ime</text>");
    }

    @Test
    void sourcesStopOnAnInternalNameInTheFigures() {
        assertThrows(IllegalStateException.class,
                () -> FigureTable.sources(List.of("system\tname\ttable", "strategy1-v2\tstrategy1-v2\th:a.tsv")));
        assertEquals(SOURCES.subList(1, 2),
                FigureTable.sources(List.of("# comment", "system\tname\ttable", "mozc\tMozc\th:b.tsv")));
    }
}
