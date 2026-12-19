package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** The LLM that writes readings and bunsetsu boundaries. */
public enum Llm {
    GEMMA4("Gemma-4"),
    QWEN38("Qwen3.8");

    public final String label;

    Llm(String label) {
        this.label = label;
    }
}
