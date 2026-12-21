package dev.deadbean.workspace;

/**
 * Something changed in a workspace. Delivered on the thread that made the change, after it is visible.
 *
 * @param change the edit for {@link Kind#EDITED}, otherwise null
 */
public record WorkspaceEvent(Workspace workspace, Kind kind, ChangeSet change) {
    public enum Kind { EDITED, LIBRARIES_CHANGED, NOTES_CHANGED, SAVED, CLOSED }
}
