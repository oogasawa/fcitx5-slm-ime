package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.util.ArrayList;
import java.util.List;

/** Applies the processes to a piece of the sentences; run as an actor, one Sudachi tokenizer each. */
final class TableMaker {

    private final Processes processes;

    TableMaker(Processes processes) {
        this.processes = processes;
    }

    /** For each sentence, its five versions. */
    List<List<Sentence>> make(List<Sentence> sentences) {
        List<List<Sentence>> made = new ArrayList<>(sentences.size());
        for (Sentence sentence : sentences) {
            made.add(processes.all(sentence));
        }
        return made;
    }
}
