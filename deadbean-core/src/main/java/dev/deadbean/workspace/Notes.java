package dev.deadbean.workspace;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.UnaryOperator;

/**
 * Comments people and agents attach to classes and members.
 * Keys are {@code com/example/Main} for a class and {@code com/example/Main.run()V} for a member.
 */
public final class Notes {
    private final ConcurrentSkipListMap<String, String> notes = new ConcurrentSkipListMap<>();
    private final Runnable changed;

    Notes(Runnable changed) {
        this.changed = changed;
    }

    /** @param member {@code name(I)V} or a field name, or null for the class itself */
    public static String key(String className, String member) {
        return member == null || member.isEmpty() ? className : className + "." + member;
    }

    public String get(String key) {
        return notes.get(key);
    }

    /** Stores a note; blank text removes it. */
    public void put(String key, String text) {
        if (text == null || text.isBlank()) {
            notes.remove(key);
        } else {
            notes.put(key, text.strip());
        }
        changed.run();
    }

    public Map<String, String> all() {
        return new TreeMap<>(notes);
    }

    public void putAll(Map<String, String> more) {
        notes.putAll(more);
        changed.run();
    }

    /** Moves notes along when things are renamed. */
    public void rekey(UnaryOperator<String> mapper) {
        Map<String, String> moved = new TreeMap<>();
        notes.forEach((key, text) -> moved.put(mapper.apply(key), text));
        notes.clear();
        notes.putAll(moved);
        changed.run();
    }
}
