package dev.deadbean.transform;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.bytecode.MethodAnalysis;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Runs transformers over a workspace. Nothing changes until the result is applied, so it can be reviewed first. */
public final class TransformService {
    /** Passes feed each other, so they are repeated until nothing changes, or this often. */
    private static final int MOST_ROUNDS = 12;

    /** @param counts changes by transformer id */
    public record ClassChange(String className, byte[] before, byte[] after, Map<String, Integer> counts) {
    }

    /**
     * @param counts   changes by transformer id, over all classes
     * @param warnings classes that were left alone because something went wrong
     */
    public record Result(List<ClassChange> changes, Map<String, Integer> counts, List<String> warnings) {
        public int total() {
            return counts.values().stream().mapToInt(Integer::intValue).sum();
        }

        /** Stores the result as one undoable step. */
        public void apply(Workspace workspace) {
            String label = "Deobfuscate " + changes.size() + (changes.size() == 1 ? " class" : " classes");
            workspace.edit(label, edit -> changes.forEach(change -> edit.putClass(change.after())));
        }
    }

    private final List<Transformer> transformers = new CopyOnWriteArrayList<>(List.of(
            new CleanupPasses.RemoveJunk(), new CleanupPasses.RevealHidden(), new CleanupPasses.InlineSubroutines(),
            new ConstantPasses.InlineStaticConstants(), new SecretPasses.ResolveCalls(), new SecretPasses.DecryptStrings(),
            new ConstantPasses.FoldConstants(), new ConstantPasses.TidyStack(), new FlowPasses.FoldPredicates(), new FlowPasses.Unflatten(),
            new FlowPasses.RemoveFakeCatches(), new FlowPasses.RemoveDeadCode(), new FlowPasses.SimplifyFlow(), new FlowPasses.RemoveDeadStores()));

    /** All transformers, in the order they work best. */
    public List<Transformer> all() {
        return transformers;
    }

    public void register(Transformer transformer) {
        if (transformers.stream().anyMatch(known -> known.id().equals(transformer.id()))) {
            throw new IllegalArgumentException("There is already a transformer called " + transformer.id());
        }
        transformers.add(transformer);
    }

    public void unregister(Transformer transformer) {
        transformers.remove(transformer);
    }

    /** @param ids identifiers, or empty for the recommended set */
    public List<Transformer> select(Collection<String> ids) {
        if (ids.isEmpty()) {
            return transformers.stream().filter(Transformer::recommended).toList();
        }
        for (String id : ids) {
            if (transformers.stream().noneMatch(known -> known.id().equals(id))) {
                String closest = Names.closest(id, transformers.stream().map(Transformer::id).toList());
                throw new IllegalArgumentException("Unknown transformer '" + id + "'" + (closest == null ? "" : "; did you mean " + closest + "?"));
            }
        }
        // Keep the working order, whatever order was asked for.
        return transformers.stream().filter(known -> ids.contains(known.id())).toList();
    }

    public Result run(Workspace workspace, List<Transformer> selected, SearchService.Scope scope, Work work) {
        Map<String, Object> shared = new ConcurrentHashMap<>();
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        List<ClassChange> changes = Parallel.map(scope.classes(workspace), work, "Deobfuscating", entry -> {
            try {
                return entry.isReadable() ? transform(workspace, entry, selected, new TransformContext(workspace, work, shared), warnings) : null;
            } catch (CancellationException e) {
                throw e;
            } catch (RuntimeException | StackOverflowError e) {
                warnings.add(Names.dotted(entry.name()) + " was left alone: " + (e.getMessage() == null ? e : e.getMessage()));
                return null;
            }
        });
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Transformer transformer : selected) {
            int count = changes.stream().mapToInt(change -> change.counts().getOrDefault(transformer.id(), 0)).sum();
            if (count > 0) {
                counts.put(transformer.id(), count);
            }
        }
        return new Result(changes, counts, warnings.stream().sorted().toList());
    }

    private static ClassChange transform(Workspace workspace, ClassEntry entry, List<Transformer> selected, TransformContext context, List<String> warnings) {
        ClassNode node = entry.node();
        Map<String, Integer> counts = new TreeMap<>();
        boolean changed = true;
        for (int round = 0; changed && round < MOST_ROUNDS; round++) {
            changed = false;
            for (Transformer transformer : selected) {
                context.work().check();
                int count = transformer.transform(node, context);
                if (count > 0) {
                    counts.merge(transformer.id(), count, Integer::sum);
                    changed = true;
                }
            }
        }
        if (counts.isEmpty()) {
            return null;
        }
        // A transformer may replace method nodes, so only those still in the class matter.
        List<MethodNode> dirty = node.methods.stream().filter(context.changedMethods()::contains).toList();
        for (MethodNode method : dirty) {
            if (method.instructions.size() == 0 || ClassNodes.hasSubroutines(method)) {
                continue;
            }
            MethodAnalysis.Problem problem = MethodAnalysis.of(node, method, workspace.hierarchy()).problem();
            if (problem != null) {
                ClassNode original = entry.node();
                MethodNode before = ClassNodes.method(original, method.name, method.desc);
                boolean wasBroken = before != null && MethodAnalysis.of(original, before, workspace.hierarchy()).problem() != null;
                if (!wasBroken) {
                    warnings.add(Names.dotted(entry.name()) + " was left alone: the result for " + method.name + " would not be valid (" + problem.message() + ")");
                    return null;
                }
            }
        }
        return new ClassChange(entry.name(), entry.bytes(), ClassNodes.write(node, workspace.hierarchy(), dirty), counts);
    }
}
