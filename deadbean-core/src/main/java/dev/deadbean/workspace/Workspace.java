package dev.deadbean.workspace;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import dev.deadbean.mapping.Mappings;

/**
 * Everything belonging to one reverse-engineering job: the opened file, archives inside it, libraries used to
 * resolve references, notes and the full edit history. Safe to use from several threads.
 */
public final class Workspace {
    /** Where a class was found. */
    public record Location(Container container, ClassEntry entry) {
    }

    private static final AtomicInteger IDS = new AtomicInteger();

    private final String id;
    private final Container primary;
    private final List<Container> embedded;
    private final List<Container> libraries = new CopyOnWriteArrayList<>();
    private final Deque<ChangeSet> undo = new ArrayDeque<>();
    private final Deque<ChangeSet> redo = new ArrayDeque<>();
    private final List<Consumer<WorkspaceEvent>> listeners = new CopyOnWriteArrayList<>();
    private final Hierarchy hierarchy = new Hierarchy(this);
    private final Notes notes = new Notes(() -> fire(WorkspaceEvent.Kind.NOTES_CHANGED, null));
    private final AtomicLong version = new AtomicLong();
    private volatile ChangeSet savedAt;

    public Workspace(Container primary, Collection<Container> embedded) {
        this("w" + IDS.incrementAndGet(), primary, embedded);
    }

    private Workspace(String id, Container primary, Collection<Container> embedded) {
        this.id = id;
        this.primary = primary;
        this.embedded = List.copyOf(embedded);
    }

    /** Short handle such as {@code w1}, unique while the application runs. */
    public String id() {
        return id;
    }

    public String name() {
        return primary.name();
    }

    /** What the user opened. */
    public Container primary() {
        return primary;
    }

    /** Archives found inside the opened file. */
    public List<Container> embedded() {
        return embedded;
    }

    public List<Container> libraries() {
        return libraries;
    }

    /** The opened file and the archives inside it. */
    public List<Container> editable() {
        List<Container> all = new ArrayList<>(1 + embedded.size());
        all.add(primary);
        all.addAll(embedded);
        return all;
    }

    /** Every container, in lookup order. */
    public List<Container> containers() {
        List<Container> all = editable();
        all.addAll(libraries);
        return all;
    }

    /** Grows with every change to classes or libraries, so results can be cached until something changes. */
    public long version() {
        return version.get();
    }

    public Hierarchy hierarchy() {
        return hierarchy;
    }

    public Notes notes() {
        return notes;
    }

    /** Oddities found while loading, across all containers. */
    public List<String> loadNotes() {
        List<String> all = new ArrayList<>();
        for (Container container : editable()) {
            for (String note : container.notes()) {
                all.add(container == primary ? note : container.name() + ": " + note);
            }
        }
        return all;
    }

    /** Finds a class in the workspace or its libraries, but not in the Java runtime. */
    public Location find(String internalName) {
        for (Container container : containers()) {
            ClassEntry entry = container.findClass(internalName);
            if (entry != null) {
                return new Location(container, entry);
            }
        }
        return null;
    }

    /** Finds a class anywhere, including the Java runtime. Null when it is missing. */
    public ClassEntry resolve(String internalName) {
        Location location = find(internalName);
        return location != null ? location.entry() : RuntimeClasses.get().find(internalName);
    }

    /** Classes of the opened file, optionally with those of the archives inside it. */
    public List<ClassEntry> classes(boolean withEmbedded) {
        List<ClassEntry> all = new ArrayList<>(primary.classes().values());
        if (withEmbedded) {
            for (Container container : embedded) {
                all.addAll(container.classes().values());
            }
        }
        return all;
    }

    public void addLibrary(Container library) {
        libraries.add(library);
        changed();
        fire(WorkspaceEvent.Kind.LIBRARIES_CHANGED, null);
    }

    public void removeLibrary(Container library) {
        if (libraries.remove(library)) {
            changed();
            fire(WorkspaceEvent.Kind.LIBRARIES_CHANGED, null);
        }
    }

    /**
     * Changes files as one undoable step.
     *
     * @param label short description for the history, such as {@code Assemble com.example.Main}
     * @return what changed, or null when the edit turned out to be empty
     */
    public ChangeSet edit(String label, Consumer<Edit> body) {
        ChangeSet change;
        synchronized (this) {
            Edit edit = new Edit(this);
            body.accept(edit);
            List<ChangeSet.Change> changes = edit.changes();
            if (changes.isEmpty()) {
                return null;
            }
            change = new ChangeSet(label, Actor.current(), Instant.now(), changes, edit.renames());
            apply(change);
            undo.push(change);
            redo.clear();
        }
        fire(WorkspaceEvent.Kind.EDITED, change);
        return change;
    }

    private void apply(ChangeSet change) {
        Map<Container, Map<String, Entry>> byContainer = new LinkedHashMap<>();
        for (ChangeSet.Change item : change.changes()) {
            byContainer.computeIfAbsent(item.container(), k -> new LinkedHashMap<>()).put(item.path(), item.after());
        }
        byContainer.forEach(Container::apply);
        changed();
    }

    private void changed() {
        version.incrementAndGet();
        hierarchy.invalidate();
    }

    /** Takes back the latest edit. Returns it, or null when there is nothing to undo. */
    public ChangeSet undo() {
        ChangeSet change;
        synchronized (this) {
            if (undo.isEmpty()) {
                return null;
            }
            change = undo.pop();
            apply(change.reversed());
            redo.push(change);
        }
        fire(WorkspaceEvent.Kind.EDITED, change.reversed());
        return change;
    }

    /** Repeats the latest undone edit. Returns it, or null when there is nothing to redo. */
    public ChangeSet redo() {
        ChangeSet change;
        synchronized (this) {
            if (redo.isEmpty()) {
                return null;
            }
            change = redo.pop();
            apply(change);
            undo.push(change);
        }
        fire(WorkspaceEvent.Kind.EDITED, change);
        return change;
    }

    /** Edits that are in effect, latest first. */
    /** Everything that can be undone, latest first. */
    public synchronized List<ChangeSet> history() {
        return new ArrayList<>(undo);
    }

    /** Everything that can be redone, in the order in which that would happen. */
    public synchronized List<ChangeSet> undone() {
        return new ArrayList<>(redo);
    }

    /** Every rename in effect, from the original names to the current ones. */
    public Mappings renames() {
        Mappings all = new Mappings();
        for (ChangeSet change : history().reversed()) {
            if (change.renames() != null) {
                all = all.then(change.renames());
            }
        }
        return all;
    }

    /** Whether there are edits that have not been exported. */
    public synchronized boolean isModified() {
        return undo.peek() != savedAt;
    }

    synchronized void markSaved() {
        savedAt = undo.peek();
    }

    void fireSaved() {
        fire(WorkspaceEvent.Kind.SAVED, null);
    }

    /** Files that differ from what was loaded, with their original content (null when they were added). */
    public synchronized Map<Container, Map<String, Entry>> originals() {
        Map<Container, Map<String, Entry>> result = new HashMap<>();
        // Oldest first, so the first value seen for a path is the original.
        for (var it = undo.descendingIterator(); it.hasNext(); ) {
            for (ChangeSet.Change change : it.next().changes()) {
                Map<String, Entry> paths = result.computeIfAbsent(change.container(), k -> new LinkedHashMap<>());
                if (!paths.containsKey(change.path())) {
                    paths.put(change.path(), change.before());
                }
            }
        }
        result.forEach((container, paths) -> paths.entrySet().removeIf(e -> container.entry(e.getKey()) == e.getValue()));
        result.values().removeIf(Map::isEmpty);
        return result;
    }

    /** A second workspace that shows everything as it was before the first edit. Changing it has no effect here. */
    public Workspace original() {
        Map<Container, Map<String, Entry>> before = originals();
        Map<Container, Container> copies = new LinkedHashMap<>();
        for (Container container : editable()) {
            Map<String, Entry> entries = new LinkedHashMap<>(container.entries());
            before.getOrDefault(container, Map.of()).forEach((path, entry) -> {
                if (entry == null) {
                    entries.remove(path);
                } else {
                    entries.put(path, entry);
                }
            });
            copies.put(container, new Container(container.id(), container.name(), container.role(), container.origin(),
                    copies.get(container.parent()), entries.values(), container.notes()));
        }
        Workspace original = new Workspace(id + "-original", copies.get(primary), embedded.stream().map(copies::get).toList());
        libraries.forEach(original::addLibrary);
        return original;
    }

    public void addListener(Consumer<WorkspaceEvent> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<WorkspaceEvent> listener) {
        listeners.remove(listener);
    }

    /** Tells listeners that the workspace is no longer needed. {@code DeadBean.close} calls this. */
    public void close() {
        fire(WorkspaceEvent.Kind.CLOSED, null);
        listeners.clear();
    }

    private void fire(WorkspaceEvent.Kind kind, ChangeSet change) {
        WorkspaceEvent event = new WorkspaceEvent(this, kind, change);
        for (Consumer<WorkspaceEvent> listener : listeners) {
            listener.accept(event);
        }
    }

    @Override
    public String toString() {
        return id + " " + name();
    }
}
