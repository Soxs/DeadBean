package dev.deadbean.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Opcodes;

/**
 * Which method calls which, across a workspace. Calls are linked to the method that declares the target; calls
 * that may reach an override also link to the overriding methods.
 */
public final class CallGraph {
    /** @param owner internal class name */
    public record Method(String owner, String name, String desc) implements Comparable<Method> {
        @Override
        public int compareTo(Method other) {
            return toString().compareTo(other.toString());
        }

        /** {@code com.example.Main.run()V} */
        @Override
        public String toString() {
            return Names.dotted(owner) + "." + name + desc;
        }
    }

    /** A method with the methods it leads to. {@code repeated} marks one already expanded elsewhere in the tree. */
    public record Tree(Method method, boolean repeated, List<Tree> children) {
    }

    private final Map<Method, Set<Method>> callees = new HashMap<>();
    private final Map<Method, Set<Method>> callers = new HashMap<>();

    private CallGraph() {
    }

    public static CallGraph build(Workspace workspace, boolean withEmbedded, Work work) {
        Hierarchy hierarchy = workspace.hierarchy();
        List<ClassEntry> classes = workspace.classes(withEmbedded);
        List<Map<Method, Set<Method>>> parts = Parallel.map(classes, work, "Building the call graph", entry -> {
            Map<Method, Set<Method>> edges = new HashMap<>();
            for (ClassFacts.Body body : ClassFacts.of(entry).bodies()) {
                if (body.member() == null || !body.member().method()) {
                    continue;
                }
                Set<Method> targets = new HashSet<>();
                for (ClassFacts.Fact fact : body.facts()) {
                    boolean isCall = fact.kind() == ClassFacts.Kind.CALL || fact.kind() == ClassFacts.Kind.HANDLE && fact.desc().startsWith("(");
                    if (isCall && fact.owner().charAt(0) != '[') {
                        targets.add(resolve(hierarchy, fact.owner(), fact.name(), fact.desc()));
                    }
                }
                edges.put(new Method(entry.name(), body.member().name(), body.member().desc()), targets);
            }
            return edges;
        });
        CallGraph graph = new CallGraph();
        parts.forEach(graph.callees::putAll);
        graph.linkOverrides(workspace, classes);
        graph.callees.forEach((from, targets) -> targets.forEach(to -> graph.callers.computeIfAbsent(to, k -> new HashSet<>()).add(from)));
        return graph;
    }

    private static Method resolve(Hierarchy hierarchy, String owner, String name, String desc) {
        Hierarchy.Declaration declaration = hierarchy.findMethod(owner, name, desc);
        return new Method(declaration == null ? owner : declaration.owner().name(), name, desc);
    }

    private void linkOverrides(Workspace workspace, List<ClassEntry> classes) {
        Map<Method, Set<Method>> overrides = new HashMap<>();
        for (ClassEntry entry : classes) {
            Set<String> ancestors = null;
            for (MemberInfo method : entry.info().methods()) {
                if ((method.access() & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) != 0 || method.name().startsWith("<")) {
                    continue;
                }
                ancestors = ancestors == null ? workspace.hierarchy().ancestors(entry.name()) : ancestors;
                for (String ancestor : ancestors) {
                    ClassEntry parent = workspace.find(ancestor) == null ? null : workspace.find(ancestor).entry();
                    if (parent != null && parent.info().method(method.name(), method.desc()) != null) {
                        overrides.computeIfAbsent(new Method(ancestor, method.name(), method.desc()), k -> new HashSet<>())
                                .add(new Method(entry.name(), method.name(), method.desc()));
                    }
                }
            }
        }
        for (Set<Method> targets : callees.values()) {
            Set<Method> more = new HashSet<>();
            targets.forEach(target -> more.addAll(overrides.getOrDefault(target, Set.of())));
            targets.addAll(more);
        }
    }

    public Set<Method> callees(Method method) {
        return new TreeSet<>(callees.getOrDefault(method, Set.of()));
    }

    public Set<Method> callers(Method method) {
        return new TreeSet<>(callers.getOrDefault(method, Set.of()));
    }

    /** Whether the method is part of the workspace, as opposed to only being called by it. */
    public boolean isKnown(Method method) {
        return callees.containsKey(method);
    }

    public Set<Method> methods() {
        return callees.keySet();
    }

    /**
     * @param incoming true for callers, false for callees
     * @param depth    levels below the starting method
     * @param limit    most methods in the whole tree
     */
    public Tree tree(Method start, boolean incoming, int depth, int limit) {
        return expand(start, incoming, depth, new HashSet<>(), new int[] {limit});
    }

    private Tree expand(Method method, boolean incoming, int depth, Set<Method> seen, int[] budget) {
        budget[0]--;
        if (!seen.add(method)) {
            return new Tree(method, true, List.of());
        }
        List<Tree> children = new ArrayList<>();
        if (depth > 0) {
            for (Method next : incoming ? callers(method) : callees(method)) {
                if (budget[0] <= 0) {
                    break;
                }
                children.add(expand(next, incoming, depth - 1, seen, budget));
            }
        }
        return new Tree(method, false, children);
    }

    /** Shortest chain of calls from one method to another, or an empty list. */
    public List<Method> path(Method from, Method to) {
        Map<Method, Method> cameFrom = new HashMap<>();
        List<Method> frontier = List.of(from);
        cameFrom.put(from, null);
        while (!frontier.isEmpty() && !cameFrom.containsKey(to)) {
            List<Method> next = new ArrayList<>();
            for (Method method : frontier) {
                for (Method callee : callees.getOrDefault(method, Set.of())) {
                    if (!cameFrom.containsKey(callee)) {
                        cameFrom.put(callee, method);
                        next.add(callee);
                    }
                }
            }
            frontier = next;
        }
        if (!cameFrom.containsKey(to)) {
            return List.of();
        }
        List<Method> path = new ArrayList<>();
        for (Method step = to; step != null; step = cameFrom.get(step)) {
            path.add(0, step);
        }
        return path;
    }
}
