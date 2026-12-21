package dev.deadbean.workspace;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.objectweb.asm.Opcodes;

/** Type relationships across the workspace, its libraries and the Java runtime. */
public final class Hierarchy {
    public static final String OBJECT = "java/lang/Object";

    /** A member together with the class that really declares it. */
    public record Declaration(ClassEntry owner, MemberInfo member) {
    }

    private final Workspace workspace;
    private volatile Map<String, Set<String>> subtypes;

    Hierarchy(Workspace workspace) {
        this.workspace = workspace;
    }

    void invalidate() {
        subtypes = null;
    }

    private ClassInfo info(String name) {
        ClassEntry entry = workspace.resolve(name);
        return entry == null ? null : entry.info();
    }

    public boolean isKnown(String name) {
        return workspace.resolve(name) != null;
    }

    public boolean isInterface(String name) {
        ClassInfo info = info(name);
        return info != null && info.isInterface();
    }

    /** The direct superclass. Object for unknown types, null for Object itself. */
    public String superOf(String name) {
        if (name.equals(OBJECT)) {
            return null;
        }
        ClassInfo info = info(name);
        return info == null || info.superName() == null ? OBJECT : info.superName();
    }

    /** Every supertype, nearest first. Types that cannot be found are listed but not followed. */
    public Set<String> ancestors(String name) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(name);
        while (!queue.isEmpty()) {
            ClassInfo info = info(queue.poll());
            if (info == null) {
                continue;
            }
            if (info.superName() != null && seen.add(info.superName())) {
                queue.add(info.superName());
            }
            for (String itf : info.interfaces()) {
                if (seen.add(itf)) {
                    queue.add(itf);
                }
            }
        }
        seen.remove(name);
        return seen;
    }

    /** Whether every supertype could be found, so that answers about this type are certain. */
    public boolean isComplete(String name) {
        return isKnown(name) && ancestors(name).stream().allMatch(this::isKnown);
    }

    public boolean isSubtype(String sub, String sup) {
        return sub.equals(sup) || sup.equals(OBJECT) || ancestors(sub).contains(sup);
    }

    /** The closest class both extend, as the verifier defines it. Falls back to Object when something is missing. */
    public String commonSuper(String a, String b) {
        if (a.equals(b)) {
            return a;
        }
        ClassInfo first = info(a);
        ClassInfo second = info(b);
        if (first == null || second == null) {
            return OBJECT;
        }
        if (isSubtype(b, a)) {
            return a;
        }
        if (isSubtype(a, b)) {
            return b;
        }
        if (first.isInterface() || second.isInterface()) {
            return OBJECT;
        }
        Set<String> visited = new LinkedHashSet<>();
        String current = first.superName();
        while (current != null && visited.add(current)) {
            if (isSubtype(b, current)) {
                return current;
            }
            ClassInfo info = info(current);
            current = info == null ? null : info.superName();
        }
        return OBJECT;
    }

    private Map<String, Set<String>> subtypes() {
        Map<String, Set<String>> index = subtypes;
        if (index == null) {
            index = new HashMap<>();
            for (Container container : workspace.containers()) {
                for (ClassEntry entry : container.classes().values()) {
                    ClassInfo info = entry.info();
                    if (info.superName() != null) {
                        index.computeIfAbsent(info.superName(), k -> new TreeSet<>()).add(info.name());
                    }
                    for (String itf : info.interfaces()) {
                        index.computeIfAbsent(itf, k -> new TreeSet<>()).add(info.name());
                    }
                }
            }
            subtypes = index;
        }
        return index;
    }

    /** Classes in the workspace that directly extend or implement the type. */
    public Set<String> directSubtypes(String name) {
        return Collections.unmodifiableSet(subtypes().getOrDefault(name, Set.of()));
    }

    /** All classes in the workspace below the type. */
    public Set<String> descendants(String name) {
        Map<String, Set<String>> index = subtypes();
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>(List.of(name));
        while (!queue.isEmpty()) {
            for (String child : index.getOrDefault(queue.poll(), Set.of())) {
                if (seen.add(child)) {
                    queue.add(child);
                }
            }
        }
        seen.remove(name);
        return seen;
    }

    /** Finds the declaration a method reference resolves to, or null. */
    public Declaration findMethod(String owner, String name, String desc) {
        if (owner.startsWith("[")) {
            owner = OBJECT;
        }
        return findMember(owner, name, desc, true);
    }

    /** Finds the declaration a field reference resolves to, or null. */
    public Declaration findField(String owner, String name, String desc) {
        return findMember(owner, name, desc, false);
    }

    private Declaration findMember(String owner, String name, String desc, boolean method) {
        Declaration found = memberIn(owner, name, desc, method);
        if (found != null) {
            return found;
        }
        Declaration weaker = null;
        for (String ancestor : ancestors(owner)) {
            found = memberIn(ancestor, name, desc, method);
            if (found == null || (found.member().access() & Opcodes.ACC_PRIVATE) != 0) {
                continue;
            }
            // A class implementation beats an interface's abstract declaration.
            if (method && found.owner().info().isInterface()) {
                weaker = weaker == null ? found : weaker;
                continue;
            }
            return found;
        }
        return weaker;
    }

    private Declaration memberIn(String owner, String name, String desc, boolean method) {
        ClassEntry entry = workspace.resolve(owner);
        if (entry == null) {
            return null;
        }
        MemberInfo member = method ? entry.info().method(name, desc) : entry.info().field(name, desc);
        return member == null ? null : new Declaration(entry, member);
    }
}
