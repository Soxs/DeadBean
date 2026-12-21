package dev.deadbean.mapping;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Opcodes;

/** Methods that belong together because one may override or implement the other. They can only be renamed together. */
final class OverrideGroups {
    private final Workspace workspace;
    private final Hierarchy hierarchy;
    private final Map<Mappings.Member, Set<ClassEntry>> known = new HashMap<>();

    OverrideGroups(Workspace workspace) {
        this.workspace = workspace;
        this.hierarchy = workspace.hierarchy();
    }

    private static boolean standsAlone(MemberInfo method) {
        return (method.access() & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != 0;
    }

    /** Every class whose version of the method must keep the same name, the starting one included. */
    Set<ClassEntry> of(Hierarchy.Declaration start) {
        MemberInfo method = start.member();
        if (standsAlone(method)) {
            return Set.of(start.owner());
        }
        Set<ClassEntry> group = known.get(new Mappings.Member(start.owner().name(), method.name(), method.desc()));
        if (group == null) {
            group = find(start.owner(), method);
            for (ClassEntry entry : group) {
                known.put(new Mappings.Member(entry.name(), method.name(), method.desc()), group);
            }
        }
        return group;
    }

    private Set<ClassEntry> find(ClassEntry start, MemberInfo method) {
        Set<ClassEntry> group = new LinkedHashSet<>();
        group.add(start);
        Deque<ClassEntry> queue = new ArrayDeque<>(group);
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            ClassEntry current = queue.poll();
            Set<String> related = new LinkedHashSet<>(hierarchy.ancestors(current.name()));
            // A class can inherit the method from two unrelated parents, which ties those together as well.
            for (String below : hierarchy.descendants(current.name())) {
                related.add(below);
                related.addAll(hierarchy.ancestors(below));
            }
            for (String name : related) {
                if (!visited.add(name)) {
                    continue;
                }
                ClassEntry entry = workspace.resolve(name);
                MemberInfo other = entry == null ? null : entry.info().method(method.name(), method.desc());
                if (other != null && !standsAlone(other) && group.add(entry)) {
                    queue.add(entry);
                }
            }
        }
        return group;
    }
}
