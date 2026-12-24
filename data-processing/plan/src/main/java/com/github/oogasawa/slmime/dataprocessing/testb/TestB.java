package com.github.oogasawa.slmime.dataprocessing.testb;

/**
 * Mock of the pipeline that makes test-B (FineWeb-2). It does nothing yet.
 */
public final class TestB {

    /** The text that the program prints. */
    static final String MESSAGE = "TestB is not implemented yet.";

    /** Not instantiated; the class only has a static method. */
    private TestB() {
    }

    /**
     * Prints that the pipeline is not implemented yet; this is the output of the program.
     *
     * @param args not used
     */
    public static void main(String[] args) {
        System.out.println(MESSAGE);
    }
}
