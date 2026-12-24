package com.github.oogasawa.slmime.dataprocessing.pairs;

/**
 * Whether a step succeeded, and its text: what the copied classes return, as ActionResult of POJO-actor 4.7.0 (not on
 * Maven Central) does.
 *
 * <p>It is used by {@link VllmClient} and {@link PairWriter}. A record is immutable, so it can be shared between
 * threads.
 *
 * @param success true if the step succeeded
 * @param result the text of the result; for a failure, the reason
 */
public record ActionResult(boolean success, String result) {

    /**
     * Returns the text of the result.
     *
     * @return the text, as given to the constructor
     */
    public String getResult() {
        return result;
    }

    /**
     * Tells whether the step succeeded.
     *
     * @return true if the step succeeded
     */
    public boolean isSuccess() {
        return success;
    }
}
