package com.github.oogasawa.slmime.dataprocessing.prod;

/**
 * One command-line operation. {@code Main} runs it by name; the arguments are the ones of the Python program it
 * replaces.
 */
public interface Operation {
    /** The name given on the command line. */
    String name();

    /** Runs the operation. Returns the process exit status. */
    int run(String[] args) throws Exception;

    /** One line that says what the operation reads and writes. */
    String usage();
}
