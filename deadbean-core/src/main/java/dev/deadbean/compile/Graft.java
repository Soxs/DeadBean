package dev.deadbean.compile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Moves freshly compiled methods into existing classes.
 *
 * <p>A compiled method rarely stands alone: lambdas, private accessors, anonymous classes and enum switch tables
 * come with it, under names that may already mean something else in the original. This brings along whatever a
 * method needs, renames where names collide, and drops helpers that only the replaced code used.
 */
final class Graft {
    /** The change cannot be made method by method; compiling the whole class still can work. */
    static final class NotPossible extends Exception {
        NotPossible(String message) {
            super(message);
        }
    }

    private record Key(String owner, String name, String desc) {
    }

    private final Map<String, ClassNode> compiled;
    private final Map<String, ClassNode> result = new LinkedHashMap<>();
    private final Hierarchy hierarchy;

    private final Map<Key, MethodNode> grafted = new LinkedHashMap<>();
    private final Set<String> addedClasses = new LinkedHashSet<>();
    private final Map<Key, String> methodNames = new HashMap<>();
    private final Map<String, String> classNames = new HashMap<>();
    private final Set<Key> replaced = new HashSet<>();
    private final Set<Key> removed = new HashSet<>();
    private final Map<String, Set<String>> touchedFields = new HashMap<>();
    private final Set<Key> freeMethods = new HashSet<>();
    private final Set<String> freeClasses = new TreeSet<>();

    /** @param originals copies this object may change */
    Graft(Map<String, ClassNode> originals, Map<String, ClassNode> compiled, Hierarchy hierarchy) {
        this.compiled = compiled;
        this.hierarchy = hierarchy;
        result.putAll(originals);
    }

    /** Replaces or adds a compiled method. */
    void method(String owner, MethodNode method) {
        Key key = new Key(owner, method.name, method.desc);
        if (ClassNodes.method(result.get(owner), method.name, method.desc) != null) {
            replaced.add(key);
        }
        grafted.put(key, method);
    }

    void removeMethod(String owner, String name, String desc) {
        removed.add(new Key(owner, name, desc));
    }

    void field(String owner, FieldNode field) throws NotPossible {
        ClassNode target = result.get(owner);
        for (int i = 0; i < target.fields.size(); i++) {
            FieldNode existing = target.fields.get(i);
            if (existing.name.equals(field.name)) {
                if (!existing.desc.equals(field.desc)) {
                    throw new NotPossible("the type of " + field.name + " changed");
                }
                target.fields.set(i, field);
                touch(owner, field.name);
                return;
            }
        }
        target.fields.add(field);
        touch(owner, field.name);
    }

    void removeField(String owner, String name) {
        result.get(owner).fields.removeIf(field -> field.name.equals(name));
        touch(owner, name);
    }

    private void touch(String owner, String field) {
        touchedFields.computeIfAbsent(owner, k -> new HashSet<>()).add(field);
    }

    /** @param removedClasses classes nothing uses any more */
    record Outcome(Map<String, byte[]> classes, Set<String> removedClasses) {
    }

    Outcome finish() throws NotPossible {
        findFreedHelpers();
        collectHelpers();
        Remapper names = new Remapper(Opcodes.ASM9) {
            @Override
            public String map(String internalName) {
                return classNames.getOrDefault(internalName, internalName);
            }

            @Override
            public String mapMethodName(String owner, String name, String desc) {
                return methodNames.getOrDefault(new Key(owner, name, desc), name);
            }
        };

        Map<String, Set<MethodNode>> dirty = new TreeMap<>();
        for (Key key : removed) {
            result.get(key.owner()).methods.removeIf(m -> m.name.equals(key.name()) && m.desc.equals(key.desc()));
            dirty.computeIfAbsent(key.owner(), k -> identitySet());
        }
        for (Key key : freeMethods) {
            result.get(key.owner()).methods.removeIf(m -> m.name.equals(key.name()) && m.desc.equals(key.desc()));
        }
        // Remap one class at a time, holding only what is taken from it.
        Map<String, List<MethodNode>> byOwner = new TreeMap<>();
        grafted.forEach((key, method) -> byOwner.computeIfAbsent(key.owner(), k -> new ArrayList<>()).add(method));
        byOwner.forEach((owner, methods) -> {
            ClassNode source = compiled.get(owner);
            ClassNode slice = new ClassNode(Opcodes.ASM9);
            slice.version = source.version;
            slice.access = source.access;
            slice.name = owner;
            slice.superName = source.superName;
            slice.interfaces = source.interfaces;
            slice.methods.addAll(methods);
            ClassNode renamed = new ClassNode(Opcodes.ASM9);
            slice.accept(new ClassRemapper(renamed, names));
            ClassNode target = result.get(owner);
            Set<MethodNode> changed = dirty.computeIfAbsent(owner, k -> identitySet());
            for (MethodNode method : renamed.methods) {
                place(target, method);
                changed.add(method);
            }
            addInnerClasses(target, source, names);
        });
        touchedFields.keySet().forEach(owner -> dirty.computeIfAbsent(owner, k -> identitySet()));

        Map<String, byte[]> classes = new TreeMap<>();
        for (String name : addedClasses) {
            ClassNode renamed = new ClassNode(Opcodes.ASM9);
            compiled.get(name).accept(new ClassRemapper(renamed, names));
            if (renamed.nestHostClass != null && result.containsKey(renamed.nestHostClass)) {
                ClassNode host = result.get(renamed.nestHostClass);
                host.nestMembers = host.nestMembers == null ? new ArrayList<>() : host.nestMembers;
                if (!host.nestMembers.contains(renamed.name)) {
                    host.nestMembers.add(renamed.name);
                }
                dirty.computeIfAbsent(host.name, k -> identitySet());
            }
            classes.put(renamed.name, ClassNodes.write(renamed, hierarchy));
        }
        Set<String> gone = new TreeSet<>(freeClasses);
        gone.removeAll(classes.keySet());
        for (ClassNode node : result.values()) {
            boolean listed = node.innerClasses.removeIf(inner -> gone.contains(inner.name));
            listed |= node.nestMembers != null && node.nestMembers.removeIf(gone::contains);
            if (listed && !gone.contains(node.name)) {
                dirty.computeIfAbsent(node.name, k -> identitySet());
            }
        }
        dirty.forEach((name, methods) -> {
            if (!gone.contains(name)) {
                classes.put(name, write(result.get(name), methods));
            }
        });
        return new Outcome(classes, gone);
    }

    private byte[] write(ClassNode node, Set<MethodNode> changed) {
        boolean needsNewer = (node.version & 0xFFFF) < Opcodes.V1_7 && changed.stream().anyMatch(Graft::usesInvokeDynamic);
        if (needsNewer) {
            // Lambdas do not exist in class files this old, and newer ones need frames in every method.
            node.version = Opcodes.V1_8;
            return ClassNodes.write(node, hierarchy);
        }
        return ClassNodes.write(node, hierarchy, changed);
    }

    private static boolean usesInvokeDynamic(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof InvokeDynamicInsnNode) {
                return true;
            }
        }
        return false;
    }

    private static Set<MethodNode> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static void place(ClassNode target, MethodNode method) {
        for (int i = 0; i < target.methods.size(); i++) {
            if (target.methods.get(i).name.equals(method.name) && target.methods.get(i).desc.equals(method.desc)) {
                target.methods.set(i, method);
                return;
            }
        }
        target.methods.add(method);
    }

    private static void addInnerClasses(ClassNode target, ClassNode source, Remapper names) {
        for (InnerClassNode inner : source.innerClasses) {
            String name = names.map(inner.name);
            if (target.innerClasses.stream().noneMatch(existing -> existing.name.equals(name))) {
                target.innerClasses.add(new InnerClassNode(name, inner.outerName, inner.innerName, inner.access));
            }
        }
    }

    // ---- helpers of the old code

    /** Finds lambdas, accessors and anonymous classes that only the replaced code used. */
    private void findFreedHelpers() {
        Reach kept = new Reach(result);
        Reach old = new Reach(result);
        for (ClassNode node : result.values()) {
            if (isUnstable(node.name, result)) {
                continue;
            }
            for (MethodNode method : node.methods) {
                Key key = new Key(node.name, method.name, method.desc);
                if (replaced.contains(key) || removed.contains(key)) {
                    old.visit(method);
                } else if (!isHelper(method)) {
                    kept.visit(method);
                }
            }
        }
        for (Key key : old.methods) {
            if (!kept.methods.contains(key) && !replaced.contains(key)) {
                freeMethods.add(key);
            }
        }
        for (String name : old.classes) {
            if (!kept.classes.contains(name)) {
                freeClasses.add(name);
            }
        }
    }

    private static boolean isHelper(MethodNode method) {
        return (method.access & Opcodes.ACC_SYNTHETIC) != 0 && (method.access & Opcodes.ACC_BRIDGE) == 0;
    }

    /** Classes whose names the compiler numbers, so the same name can mean something else after compiling again. */
    private static boolean isUnstable(String name, Map<String, ClassNode> family) {
        ClassNode node = family.get(name);
        if (node == null) {
            return false;
        }
        if ((node.access & Opcodes.ACC_SYNTHETIC) != 0) {
            return true;
        }
        for (InnerClassNode inner : node.innerClasses) {
            if (inner.name.equals(name)) {
                return inner.outerName == null || inner.innerName == null;
            }
        }
        return false;
    }

    /** Follows references from method to method, staying inside one family of classes. */
    private static final class Reach {
        private final Map<String, ClassNode> family;
        final Set<Key> methods = new LinkedHashSet<>();
        final Set<String> classes = new LinkedHashSet<>();

        Reach(Map<String, ClassNode> family) {
            this.family = family;
        }

        void visit(MethodNode start) {
            Deque<MethodNode> queue = new ArrayDeque<>();
            queue.add(start);
            while (!queue.isEmpty()) {
                references(queue.poll(), key -> {
                    ClassNode owner = family.get(key.owner());
                    if (owner == null) {
                        return;
                    }
                    if (isUnstable(key.owner(), family)) {
                        if (classes.add(key.owner())) {
                            queue.addAll(owner.methods);
                        }
                        return;
                    }
                    MethodNode target = key.name() == null ? null : ClassNodes.method(owner, key.name(), key.desc());
                    if (target != null && isHelper(target) && methods.add(key)) {
                        queue.add(target);
                    }
                });
            }
        }
    }

    /** Reports every class and member a method mentions. The name is null for plain class references. */
    private static void references(MethodNode method, Consumer<Key> sink) {
        for (AbstractInsnNode insn : method.instructions) {
            switch (insn) {
                case MethodInsnNode call -> sink.accept(new Key(call.owner, call.name, call.desc));
                case FieldInsnNode field -> sink.accept(new Key(field.owner, field.name, field.desc));
                case TypeInsnNode type -> type(Type.getObjectType(type.desc), sink);
                case MultiANewArrayInsnNode array -> type(Type.getType(array.desc), sink);
                case LdcInsnNode constant -> constant(constant.cst, sink);
                case InvokeDynamicInsnNode dynamic -> {
                    constant(dynamic.bsm, sink);
                    for (Object argument : dynamic.bsmArgs) {
                        constant(argument, sink);
                    }
                }
                default -> {
                }
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            if (block.type != null) {
                sink.accept(new Key(block.type, null, null));
            }
        }
    }

    private static void type(Type type, Consumer<Key> sink) {
        Type element = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        if (element.getSort() == Type.OBJECT) {
            sink.accept(new Key(element.getInternalName(), null, null));
        }
    }

    private static void constant(Object value, Consumer<Key> sink) {
        switch (value) {
            case Handle handle -> sink.accept(new Key(handle.getOwner(), handle.getName(), handle.getDesc()));
            case Type type when type.getSort() != Type.METHOD -> type(type, sink);
            case ConstantDynamic dynamic -> {
                constant(dynamic.getBootstrapMethod(), sink);
                for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++) {
                    constant(dynamic.getBootstrapMethodArgument(i), sink);
                }
            }
            default -> {
            }
        }
    }

    // ---- helpers of the new code

    private void collectHelpers() throws NotPossible {
        Deque<MethodNode> queue = new ArrayDeque<>(grafted.values());
        List<String> problems = new ArrayList<>();
        while (!queue.isEmpty()) {
            references(queue.poll(), key -> {
                ClassNode owner = compiled.get(key.owner());
                if (owner == null) {
                    return;
                }
                if (isUnstable(key.owner(), compiled)) {
                    if (addedClasses.add(key.owner())) {
                        classNames.put(key.owner(), freeClassName(key.owner()));
                        queue.addAll(owner.methods);
                    }
                    return;
                }
                if (key.name() == null) {
                    return;
                }
                ClassNode original = result.get(key.owner());
                if (original == null) {
                    problems.add(key.owner() + " is new");
                    return;
                }
                if (key.desc().charAt(0) != '(') {
                    checkField(owner, original, key, problems);
                    return;
                }
                MethodNode target = ClassNodes.method(owner, key.name(), key.desc());
                if (target != null && isHelper(target) && !grafted.containsKey(key)) {
                    grafted.put(key, target);
                    methodNames.put(key, freeMethodName(original, target, key));
                    queue.add(target);
                }
            });
        }
        if (!problems.isEmpty()) {
            throw new NotPossible(String.join(", ", problems));
        }
    }

    /** Compilers add hidden fields, such as the one behind assert, that need set-up code in the initializer. */
    private static void checkField(ClassNode owner, ClassNode original, Key key, List<String> problems) {
        for (FieldNode field : owner.fields) {
            if (field.name.equals(key.name()) && (field.access & Opcodes.ACC_SYNTHETIC) != 0
                    && original.fields.stream().noneMatch(existing -> existing.name.equals(field.name))) {
                problems.add("the hidden field " + field.name + " is new");
            }
        }
    }

    private String freeMethodName(ClassNode original, MethodNode method, Key key) {
        Set<String> taken = new HashSet<>(methodNames.values());
        for (MethodNode existing : original.methods) {
            if (existing.desc.equals(method.desc) && !freeMethods.contains(new Key(original.name, existing.name, existing.desc))) {
                taken.add(existing.name);
            }
        }
        return firstFree(key.name(), taken);
    }

    private String freeClassName(String wanted) {
        Set<String> taken = new HashSet<>(classNames.values());
        for (String existing : result.keySet()) {
            if (!freeClasses.contains(existing)) {
                taken.add(existing);
            }
        }
        for (String freed : freeClasses) {
            if (!taken.contains(freed)) {
                return freed;
            }
        }
        return firstFree(wanted, taken);
    }

    /** The name itself, or the same name with a higher number at the end. */
    private static String firstFree(String wanted, Set<String> taken) {
        if (!taken.contains(wanted)) {
            return wanted;
        }
        String stem = wanted.replaceFirst("\\d+$", "");
        int number = 0;
        while (taken.contains(stem + number) || stem.endsWith("$") && number == 0) {
            number++;
        }
        return stem + number;
    }
}
