package dev.deadbean.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.deadbean.mapping.Mappings;

/** Collects changes that become visible together, and are undone together. */
public final class Edit {
    private final Workspace workspace;
    private final Map<Container, Map<String, Entry>> changes = new LinkedHashMap<>();
    private Mappings renames;

    Edit(Workspace workspace) {
        this.workspace = workspace;
    }

    /** Records which names this edit changes, so that they can be exported as mappings later. */
    public Edit renames(Mappings mappings) {
        renames = mappings;
        return this;
    }

    Mappings renames() {
        return renames;
    }

    /** Adds or replaces a file. */
    public Edit put(Container container, Entry entry) {
        requireEditable(container);
        changes.computeIfAbsent(container, k -> new LinkedHashMap<>()).put(entry.path(), entry);
        return this;
    }

    public Edit remove(Container container, String path) {
        requireEditable(container);
        changes.computeIfAbsent(container, k -> new LinkedHashMap<>()).put(path, null);
        return this;
    }

    /**
     * Stores a class. It replaces the existing class of the same name wherever that lives,
     * or is added to what the user opened.
     */
    public Edit putClass(byte[] bytes) {
        ClassEntry fresh = ClassEntry.of(bytes);
        for (Container container : workspace.editable()) {
            ClassEntry existing = container.findClass(fresh.name());
            if (existing != null) {
                return replaceClass(container, existing, bytes);
            }
        }
        Container primary = workspace.primary();
        return put(primary, fresh.withPath(classRoot(primary) + fresh.path()));
    }

    /** Swaps a class for new bytes. The class may have been renamed; it stays in the same folder tree. */
    public Edit replaceClass(Container container, ClassEntry existing, byte[] bytes) {
        ClassEntry fresh = ClassEntry.of(existing.path(), bytes, existing.meta());
        if (!fresh.name().equals(existing.name())) {
            requireEditable(container);
            // When classes trade names, the old place may already hold its new occupant.
            Map<String, Entry> paths = changes.computeIfAbsent(container, k -> new LinkedHashMap<>());
            if (!paths.containsKey(existing.path())) {
                paths.put(existing.path(), null);
            }
            fresh = fresh.withPath(existing.prefix() + fresh.name() + ".class");
        }
        return put(container, fresh);
    }

    /** Where new classes belong: next to the ones already there. */
    private static String classRoot(Container container) {
        Map<String, Integer> votes = new LinkedHashMap<>();
        for (ClassEntry entry : container.classes().values()) {
            votes.merge(entry.prefix(), 1, Integer::sum);
        }
        return votes.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
    }

    private void requireEditable(Container container) {
        if (container.role() == Container.Role.LIBRARY) {
            throw new IllegalArgumentException(container.name() + " is a library and cannot be edited. Open it as the main file to change it.");
        }
    }

    List<ChangeSet.Change> changes() {
        List<ChangeSet.Change> list = new ArrayList<>();
        changes.forEach((container, paths) -> paths.forEach((path, after) -> {
            Entry before = container.entry(path);
            if (before != after) {
                list.add(new ChangeSet.Change(container, path, before, after));
            }
        }));
        return list;
    }
}
