package dev.deadbean.plugin;

import dev.deadbean.workspace.Workspace;

/**
 * A menu entry in the workbench.
 *
 * @param place where it appears
 */
public record MenuAction(String title, Place place, Action action) {
    public enum Place {
        /** The Plugins menu. */
        MENU,
        /** The context menu of a class. */
        CLASS,
        /** The context menu of a field or method. */
        MEMBER
    }

    @FunctionalInterface
    public interface Action {
        /** Runs outside the user interface thread, so it may take its time. */
        void run(Target target) throws Exception;
    }

    /** What was clicked, and ways to answer. */
    public interface Target {
        /** Null when nothing is open. */
        Workspace workspace();

        /** Internal class name, or null for {@link Place#MENU}. */
        String className();

        /** {@code name(I)V} or a field name, or null. */
        String member();

        /** Opens a read-only text tab. */
        void showText(String title, String text);

        /** Shows a short message. */
        void message(String text);

        /** Asks for one line of text. Returns null when the user cancels. */
        String ask(String question, String suggestion);

        /** Opens a class, and moves to a member when one is given. */
        void openClass(String className, String member);
    }
}
