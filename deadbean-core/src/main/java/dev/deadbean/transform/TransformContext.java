package dev.deadbean.transform;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import dev.deadbean.emulate.Emulator;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.MethodNode;

/** What a transformer can use while it works on a class. */
public final class TransformContext {
    private final Workspace workspace;
    private final Work work;
    private final Map<String, Object> shared;
    private final Set<MethodNode> changed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<MethodNode, Set<Integer>> dispatchers = new IdentityHashMap<>();
    private Emulator emulator;

    TransformContext(Workspace workspace, Work work, Map<String, Object> shared) {
        this.workspace = workspace;
        this.work = work;
        this.shared = shared;
    }

    public Workspace workspace() {
        return workspace;
    }

    public Hierarchy hierarchy() {
        return workspace.hierarchy();
    }

    public Work work() {
        return work;
    }

    /** An emulator for this class. Static fields it has initialized stay initialized while the class is processed. */
    public Emulator emulator() {
        if (emulator == null) {
            emulator = new Emulator(workspace, new Emulator.Limits(2_000_000, 200, 16_000_000, 3_000));
            emulator.setImaginaryComputer(false);
        }
        return emulator;
    }

    /** Marks a method's code as changed. */
    public void changed(MethodNode method) {
        changed.add(method);
    }

    Set<MethodNode> changedMethods() {
        return changed;
    }

    /** Variables that only told flattened code where to go next. They are of no use once the code is straight again. */
    Set<Integer> dispatchers(MethodNode method) {
        return dispatchers.computeIfAbsent(method, key -> new HashSet<>());
    }

    /**
     * A value computed once per run and shared by all classes, such as an index of the whole workspace.
     *
     * @param key unique to the transformer
     */
    @SuppressWarnings("unchecked")
    public <T> T shared(String key, Supplier<T> compute) {
        return (T) ((ConcurrentHashMap<String, Object>) shared).computeIfAbsent(key, k -> compute.get());
    }
}
