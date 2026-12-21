package dev.deadbean.util;

import java.util.concurrent.CancellationException;

/**
 * Lets long-running operations report progress and notice cancellation.
 * The workbench, the command line and the MCP server each provide their own.
 */
public interface Work {
    /** Ignores progress and is never cancelled. */
    Work NONE = new Work() {
        @Override
        public void progress(long done, long total, String message) {
        }

        @Override
        public boolean cancelled() {
            return false;
        }
    };

    /**
     * @param done    units finished so far; never decreases during one operation
     * @param total   units in all, or 0 when unknown
     * @param message what is happening, for people
     */
    void progress(long done, long total, String message);

    boolean cancelled();

    /** Throws when the caller no longer wants the result. */
    default void check() {
        if (cancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Cancelled");
        }
    }
}
