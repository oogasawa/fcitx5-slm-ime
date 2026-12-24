package com.github.oogasawa.slmime.dataprocessing.prod;

/**
 * One command-line operation of the data processing program. {@link Main} selects it by {@link #name()} and calls
 * {@link #run(String[])} with the remaining arguments, which are those of the Python program the operation replaces.
 */
public interface Operation {
    /**
     * Returns the name given on the command line.
     *
     * @return the operation name, such as {@code split-eval}
     */
    String name();

    /**
     * Runs the operation.
     *
     * @param args the arguments after the operation name
     * @return the process exit status, 0 for success
     * @throws Exception when the operation fails; {@link Main} does not catch it
     */
    int run(String[] args) throws Exception;

    /**
     * Returns one line that says what arguments the operation takes and what it reads and writes.
     *
     * @return the usage text without the operation name
     */
    String usage();
}
