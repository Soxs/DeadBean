package dev.deadbean.bytecode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassTooLargeException;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.LimitExceededException;
import org.objectweb.asm.MethodTooLargeException;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.MethodNode;

/** Turns edited class trees back into bytes. */
public final class ClassNodes {
    private ClassNodes() {
    }

    /** Writes a class in which any method may have changed. */
    public static byte[] write(ClassNode node, Hierarchy hierarchy) {
        return write(node, hierarchy, node.methods);
    }

    /**
     * Writes a class, working out stack frames again only for the methods that changed. Untouched methods keep
     * the compiler's own frames, so an edit cannot break them even when libraries are missing.
     */
    public static byte[] write(ClassNode node, Hierarchy hierarchy, Collection<MethodNode> changed) {
        Set<MethodNode> dirty = Collections.newSetFromMap(new IdentityHashMap<>());
        dirty.addAll(changed);
        ClassNode output = shallowCopy(node);
        boolean usesFrames = (node.version & 0xFFFF) >= Opcodes.V1_6;
        for (MethodNode method : node.methods) {
            if (!dirty.contains(method) || method.instructions.size() == 0) {
                output.methods.add(method);
            } else if (usesFrames && !hasSubroutines(method)) {
                output.methods.add(withFrames(node, method, hierarchy));
            } else {
                output.methods.add(withoutFrames(method));
            }
        }
        try {
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            output.accept(writer);
            return writer.toByteArray();
        } catch (MethodTooLargeException e) {
            throw new IllegalArgumentException("Method " + e.getMethodName() + " is too large: " + e.getCodeSize()
                    + " bytes, and the limit is 65535", e);
        } catch (ClassTooLargeException e) {
            throw new IllegalArgumentException(node.name + " needs too many constants: " + e.getConstantPoolCount(), e);
        }
    }

    /**
     * What computing the frames of one method may cost. ASM allows 10 MB and 100 million steps, which is too little for
     * the largest methods of real programs. This is a few seconds of work, so methods made to waste time still fail.
     */
    private static final int MOST_FRAME_BYTES = 256 << 20;
    private static final long MOST_FRAME_OPERATIONS = 4_000_000_000L;

    /** Compiles one method on its own so that frames can be computed, and reads the result back. */
    private static MethodNode withFrames(ClassNode owner, MethodNode method, Hierarchy hierarchy) {
        ClassNode single = new ClassNode(Opcodes.ASM9);
        single.version = owner.version;
        single.access = owner.access;
        single.name = owner.name;
        single.superName = owner.superName;
        single.interfaces = owner.interfaces;
        single.methods.add(method);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected String getCommonSuperClass(String a, String b) {
                // The class being written may not be in the workspace yet, so answer for it from the tree.
                if (a.equals(owner.name) && !b.equals(owner.name)) {
                    return owner.superName == null ? Hierarchy.OBJECT
                            : hierarchy.isSubtype(b, owner.name) ? owner.name : hierarchy.commonSuper(owner.superName, b);
                }
                if (b.equals(owner.name) && !a.equals(owner.name)) {
                    return getCommonSuperClass(b, a);
                }
                return hierarchy.commonSuper(a, b);
            }
        };
        writer.setComputeLimits(MOST_FRAME_BYTES, MOST_FRAME_OPERATIONS);
        try {
            single.accept(writer);
        } catch (LimitExceededException e) {
            throw new IllegalArgumentException("Method " + method.name + method.desc + " is too complicated to compute its frames", e);
        } catch (MethodTooLargeException e) {
            throw new IllegalArgumentException("Method " + method.name + " is too large: " + e.getCodeSize()
                    + " bytes, and the limit is 65535", e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Method " + method.name + method.desc
                    + " has inconsistent stack usage, so frames cannot be computed", e);
        }
        ClassNode result = new ClassNode(Opcodes.ASM9);
        new ClassReader(writer.toByteArray()).accept(result, ClassReader.EXPAND_FRAMES);
        return result.methods.get(0);
    }

    private static MethodNode withoutFrames(MethodNode method) {
        boolean hasFrames = false;
        for (AbstractInsnNode insn : method.instructions) {
            hasFrames |= insn instanceof FrameNode;
        }
        if (!hasFrames) {
            return method;
        }
        MethodNode copy = copy(method);
        List<AbstractInsnNode> frames = new ArrayList<>();
        for (AbstractInsnNode insn : copy.instructions) {
            if (insn instanceof FrameNode) {
                frames.add(insn);
            }
        }
        frames.forEach(copy.instructions::remove);
        return copy;
    }

    /** JSR and RET predate stack frames and cannot be combined with them. */
    public static boolean hasSubroutines(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() == Opcodes.JSR || insn.getOpcode() == Opcodes.RET) {
                return true;
            }
        }
        return false;
    }

    /** An independent copy of a method. */
    public static MethodNode copy(MethodNode method) {
        MethodNode copy = new MethodNode(Opcodes.ASM9, method.access, method.name, method.desc, method.signature,
                method.exceptions == null ? null : method.exceptions.toArray(String[]::new));
        method.accept(copy);
        return copy;
    }

    /** Same content, but with an empty method list. */
    private static ClassNode shallowCopy(ClassNode node) {
        ClassNode copy = new ClassNode(Opcodes.ASM9);
        copy.version = node.version;
        copy.access = node.access;
        copy.name = node.name;
        copy.signature = node.signature;
        copy.superName = node.superName;
        copy.interfaces = node.interfaces;
        copy.sourceFile = node.sourceFile;
        copy.sourceDebug = node.sourceDebug;
        copy.module = node.module;
        copy.outerClass = node.outerClass;
        copy.outerMethod = node.outerMethod;
        copy.outerMethodDesc = node.outerMethodDesc;
        copy.visibleAnnotations = node.visibleAnnotations;
        copy.invisibleAnnotations = node.invisibleAnnotations;
        copy.visibleTypeAnnotations = node.visibleTypeAnnotations;
        copy.invisibleTypeAnnotations = node.invisibleTypeAnnotations;
        copy.attrs = node.attrs;
        copy.innerClasses = node.innerClasses;
        copy.nestHostClass = node.nestHostClass;
        copy.nestMembers = node.nestMembers;
        copy.permittedSubclasses = node.permittedSubclasses;
        copy.recordComponents = node.recordComponents;
        copy.fields = node.fields;
        return copy;
    }

    public static MethodNode method(ClassNode node, String name, String desc) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && (desc == null || method.desc.equals(desc))) {
                return method;
            }
        }
        return null;
    }
}
