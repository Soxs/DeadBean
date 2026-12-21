package dev.deadbean.mapping;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Opcodes;

/**
 * Finds new names that would make a member hide, override or implement another one it has nothing to do with. Such a
 * program may still load and run, but it does something else.
 */
final class NameConflicts {
    /** What the JVM looks members up by, after renaming. Class names inside the descriptor are the old ones. */
    private record Key(boolean method, String name, String desc) {
    }

    private final Workspace workspace;
    private final Hierarchy hierarchy;
    private final Mappings mappings;
    /** For each class, the new names of its members and what they were called before. */
    private final Map<String, Map<Key, String>> renamed = new HashMap<>();
    private final Map<Mappings.Member, String> conflicts = new LinkedHashMap<>();

    private NameConflicts(Workspace workspace, Mappings mappings) {
        this.workspace = workspace;
        this.hierarchy = workspace.hierarchy();
        this.mappings = mappings;
        collect(mappings.fields(), false);
        collect(mappings.methods(), true);
    }

    /**
     * @param changed classes where names were added or taken back; null to look everywhere
     * @return members that cannot have their new name, and why
     */
    static Map<Mappings.Member, String> find(Workspace workspace, Mappings mappings, Collection<String> changed) {
        NameConflicts search = new NameConflicts(workspace, mappings);
        Set<String> affected = new TreeSet<>(changed == null ? search.renamed.keySet() : changed);
        for (String name : List.copyOf(affected)) {
            affected.addAll(search.hierarchy.descendants(name));
        }
        affected.forEach(search::check);
        return search.conflicts;
    }

    private void collect(Map<Mappings.Member, String> names, boolean methods) {
        names.forEach((member, to) -> {
            String other = renamed.computeIfAbsent(member.owner(), owner -> new HashMap<>()).putIfAbsent(new Key(methods, to, member.desc()), member.name());
            if (other != null) {
                conflicts.put(member, "would have the same name as " + other);
            }
        });
    }

    private Map<Key, String> renamedIn(String className) {
        return renamed.getOrDefault(className, Map.of());
    }

    private MemberInfo member(String className, Key key, String name) {
        ClassEntry entry = workspace.resolve(className);
        return entry == null ? null : key.method() ? entry.info().method(name, key.desc()) : entry.info().field(name, key.desc());
    }

    private boolean isRenamed(String className, Key key) {
        return key.method() ? mappings.method(className, key.name(), key.desc()) != null : mappings.field(className, key.name(), key.desc()) != null;
    }

    /** The old name of the member that will go by this key in a class, or null when there is none. */
    private String occupant(String className, Key key) {
        String before = renamedIn(className).get(key);
        return before != null ? before : member(className, key, key.name()) != null && !isRenamed(className, key) ? key.name() : null;
    }

    /** Nobody outside can refer to a private member, so sharing its name is harmless. */
    private boolean isPrivate(String className, Key key, String name) {
        MemberInfo member = member(className, key, name);
        return member != null && (member.access() & Opcodes.ACC_PRIVATE) != 0;
    }

    private void report(String className, Key key, String before, String reason) {
        conflicts.putIfAbsent(new Mappings.Member(className, before, key.desc()), reason);
    }

    private static String describe(String className, String name) {
        return Names.dotted(className) + "." + name;
    }

    private void check(String className) {
        ClassEntry entry = workspace.resolve(className);
        if (entry == null) {
            return;
        }
        List<String> ancestors = hierarchy.ancestors(className).stream().filter(name -> !name.equals(className)).toList();
        renamedIn(className).forEach((key, before) -> {
            if (member(className, key, key.name()) != null && !isRenamed(className, key)) {
                report(className, key, before, "would have the same name as another member");
            }
            for (String ancestor : ancestors) {
                String other = occupant(ancestor, key);
                if (other != null && !other.equals(before) && !isPrivate(ancestor, key, other)) {
                    report(className, key, before, "would " + (key.method() ? "override " : "hide ") + describe(ancestor, other));
                }
            }
        });
        for (String ancestor : ancestors) {
            renamedIn(ancestor).forEach((key, before) -> {
                boolean kept = member(className, key, key.name()) != null && !isRenamed(className, key);
                if (kept && !isPrivate(ancestor, key, before)) {
                    report(ancestor, key, before, "would be " + (key.method() ? "overridden by " : "hidden by ") + describe(className, key.name()));
                }
            });
        }
        // Parents that do not know each other can clash in a class that inherits from both.
        long parents = entry.info().interfaces().size() + (entry.info().superName() == null || entry.info().superName().equals(Hierarchy.OBJECT) ? 0 : 1);
        if (parents > 1) {
            checkInherited(className, ancestors);
        }
    }

    private void checkInherited(String className, List<String> ancestors) {
        Map<Key, Mappings.Member> seen = new HashMap<>();
        for (String ancestor : ancestors) {
            renamedIn(ancestor).forEach((key, before) -> {
                if (isPrivate(ancestor, key, before)) {
                    return;
                }
                Mappings.Member other = seen.putIfAbsent(key, new Mappings.Member(ancestor, before, key.desc()));
                if (other != null && !other.name().equals(before)) {
                    report(ancestor, key, before, "would be mixed up with " + describe(other.owner(), other.name()) + " in " + Names.dotted(className));
                }
            });
        }
        seen.forEach((key, member) -> {
            for (String ancestor : ancestors) {
                boolean kept = member(ancestor, key, key.name()) != null && !isRenamed(ancestor, key) && !isPrivate(ancestor, key, key.name());
                if (kept) {
                    report(member.owner(), key, member.name(), "would be mixed up with " + describe(ancestor, key.name()) + " in " + Names.dotted(className));
                }
            }
        });
    }
}
