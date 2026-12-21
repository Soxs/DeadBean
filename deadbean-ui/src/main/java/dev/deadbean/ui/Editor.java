package dev.deadbean.ui;

import javax.swing.Icon;
import javax.swing.JComponent;

import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;

/** What a tab in the middle of the window shows. */
interface Editor {
    JComponent component();

    String title();

    Icon icon();

    /** Shown when the mouse rests on the tab. */
    String explanation();

    /** The program this belongs to, or null. */
    default Workspace workspace() {
        return null;
    }

    default boolean isDirty() {
        return false;
    }

    /** Puts changes into the program. */
    default void save() {
    }

    /** Called when the tab comes to the front. */
    default void shown() {
    }

    /** Called when something happened to an open program. Returns false when there is nothing left to show. */
    default boolean changed(WorkspaceEvent event) {
        return event.kind() != WorkspaceEvent.Kind.CLOSED || event.workspace() != workspace();
    }

    default void closed() {
    }
}
