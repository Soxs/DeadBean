package dev.deadbean.workspace;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A group of files opened together: an archive, a folder, a single class or a dump of a running JVM.
 * Content is swapped as a whole, so readers always see a consistent state.
 */
public final class Container {
    /** How a container takes part in a workspace. */
    public enum Role {
        /** What the user opened. */
        PRIMARY,
        /** An archive inside another one, such as {@code BOOT-INF/lib/x.jar}. Saved back into its parent. */
        EMBEDDED,
        /** Only there to resolve references. Never exported. */
        LIBRARY
    }

    private record Content(Map<String, Entry> entries, Map<String, ClassEntry> classes) {
        static Content of(Map<String, Entry> entries) {
            Map<String, ClassEntry> classes = new LinkedHashMap<>();
            for (Entry entry : entries.values()) {
                if (entry instanceof ClassEntry type && type.release() == 0) {
                    // The copy at the expected place wins over strays with the same name.
                    ClassEntry existing = classes.get(type.name());
                    if (existing == null || !existing.prefix().isEmpty() && type.prefix().isEmpty() && type.path().equals(type.name() + ".class")) {
                        classes.put(type.name(), type);
                    }
                }
            }
            return new Content(Collections.unmodifiableMap(entries), Collections.unmodifiableMap(classes));
        }
    }

    private final String id;
    private final String name;
    private final Role role;
    private final Path origin;
    private final Container parent;
    private final List<String> notes;
    private volatile Content content;

    /**
     * @param id     unique within the workspace; for embedded containers, the path in the parent
     * @param origin file or folder on disk, or null
     * @param parent container this one is embedded in, or null
     * @param notes  oddities found while loading
     */
    public Container(String id, String name, Role role, Path origin, Container parent, Collection<? extends Entry> entries, List<String> notes) {
        this.id = id;
        this.name = name;
        this.role = role;
        this.origin = origin;
        this.parent = parent;
        this.notes = List.copyOf(notes);
        Map<String, Entry> map = new LinkedHashMap<>(entries.size() * 2);
        for (Entry entry : entries) {
            map.put(entry.path(), entry);
        }
        this.content = Content.of(map);
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Role role() {
        return role;
    }

    public Path origin() {
        return origin;
    }

    public Container parent() {
        return parent;
    }

    public List<String> notes() {
        return notes;
    }


    /** Everything, by path, in archive order. */
    public Map<String, Entry> entries() {
        return content.entries();
    }

    /** Classes by internal name. Release-specific copies are only in {@link #entries()}. */
    public Map<String, ClassEntry> classes() {
        return content.classes();
    }

    public Entry entry(String path) {
        return content.entries().get(path);
    }

    public ClassEntry findClass(String internalName) {
        return content.classes().get(internalName);
    }

    public List<FileEntry> files() {
        return content.entries().values().stream().filter(FileEntry.class::isInstance).map(FileEntry.class::cast).toList();
    }

    /** Applies changes in one step. A null value removes the path. Only {@link Workspace} calls this. */
    void apply(Map<String, Entry> changes) {
        Map<String, Entry> next = new LinkedHashMap<>(content.entries());
        changes.forEach((path, entry) -> {
            if (entry == null) {
                next.remove(path);
            } else {
                next.put(path, entry);
            }
        });
        content = Content.of(next);
    }

    @Override
    public String toString() {
        return name;
    }
}
