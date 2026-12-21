package dev.deadbean.workspace;

import java.util.concurrent.Callable;

/** Records who is responsible for edits made on the current thread, so history can say so. */
public final class Actor {
    public static final String USER = "you";
    public static final String AGENT = "agent";

    private static final ThreadLocal<String> CURRENT = ThreadLocal.withInitial(() -> USER);

    private Actor() {
    }

    public static String current() {
        return CURRENT.get();
    }

    public static <T> T call(String actor, Callable<T> action) throws Exception {
        String previous = CURRENT.get();
        CURRENT.set(actor);
        try {
            return action.call();
        } finally {
            CURRENT.set(previous);
        }
    }
}
