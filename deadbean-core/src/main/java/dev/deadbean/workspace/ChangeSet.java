package dev.deadbean.workspace;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import dev.deadbean.mapping.Mappings;

/**
 * One step in a workspace's history.
 *
 * @param label  what happened, such as {@code Rename a/b to com/example/Login}
 * @param actor  who did it: {@code you}, {@code agent}, or a plugin's name
 * @param renames the names this step changed, or null
 */
public record ChangeSet(String label, String actor, Instant when, List<Change> changes, Mappings renames) {
    /** One path before and after. Null means the path did not exist. */
    public record Change(Container container, String path, Entry before, Entry after) {
        Change reversed() {
            return new Change(container, path, after, before);
        }
    }

    ChangeSet reversed() {
        return new ChangeSet(label, actor, when, changes.stream().map(Change::reversed).toList(), renames);
    }

    /** Internal names of every class that was added, removed or altered. */
    public Set<String> classNames() {
        Set<String> names = new TreeSet<>();
        for (Change change : changes) {
            if (change.before() instanceof ClassEntry before) {
                names.add(before.name());
            }
            if (change.after() instanceof ClassEntry after) {
                names.add(after.name());
            }
        }
        return names;
    }
}
