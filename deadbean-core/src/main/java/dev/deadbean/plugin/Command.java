package dev.deadbean.plugin;

import java.util.List;

import dev.deadbean.DeadBean;
import dev.deadbean.util.Work;

/**
 * A command a plugin adds. It runs as {@code deadbean <name> ...} in a terminal and from the command palette in the
 * workbench.
 *
 * @param name        lowercase, one word
 * @param description one line for the help text
 */
public record Command(String name, String description, Action action) {
    @FunctionalInterface
    public interface Action {
        void run(Call call) throws Exception;
    }

    /** One invocation. The active workspace, if any, is {@code app().active()}. */
    public interface Call {
        DeadBean app();

        List<String> arguments();

        Work work();

        /** Shows a line of output. */
        void print(Object line);
    }

    public Command {
        if (!name.matches("[a-z][a-z0-9-]*")) {
            throw new IllegalArgumentException("Command names consist of lowercase letters, digits and dashes: " + name);
        }
    }
}
