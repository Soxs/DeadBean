package dev.deadbean.compile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.signature.SignatureVisitor;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Stands in for libraries that are not there. From how a missing class is used, this works out what it must look
 * like and writes a hollow version, which is all a compiler needs.
 */
public final class PhantomGenerator {
    /** Everything known about one missing class. */
    private static final class Sketch {
        final Map<String, Integer> fields = new TreeMap<>();
        final Map<String, Integer> methods = new TreeMap<>();
        final Set<String> abstractMethods = new HashSet<>();
        final Map<String, String> elements = new TreeMap<>();
        boolean isInterface;
        boolean isAnnotation;
        boolean isThrowable;
        boolean isEnum;
        int typeParameters;

        void merge(Sketch other) {
            fields.putAll(other.fields);
            methods.putAll(other.methods);
            abstractMethods.addAll(other.abstractMethods);
            elements.putAll(other.elements);
            isInterface |= other.isInterface;
            isAnnotation |= other.isAnnotation;
            isThrowable |= other.isThrowable;
            isEnum |= other.isEnum;
            typeParameters = Math.max(typeParameters, other.typeParameters);
        }
    }

    private final Workspace workspace;
    private final Map<String, Sketch> sketches = new HashMap<>();
    private final Map<String, List<String>> missingAncestors = new HashMap<>();

    private PhantomGenerator(Workspace workspace) {
        this.workspace = workspace;
    }

    /** Hollow classes for everything the given classes use but the workspace does not have, by internal name. */
    public static Map<String, byte[]> generate(Workspace workspace, Collection<ClassEntry> users, Work work) {
        List<Map<String, Sketch>> partial = Parallel.map(users, work, "Looking for missing libraries", entry -> {
            if (!entry.isReadable()) {
                return null;
            }
            PhantomGenerator generator = new PhantomGenerator(workspace);
            generator.scan(entry.node(ClassReader.SKIP_FRAMES));
            return generator.sketches;
        });
        Map<String, Sketch> all = new TreeMap<>();
        for (Map<String, Sketch> found : partial) {
            found.forEach((name, sketch) -> all.computeIfAbsent(name, k -> new Sketch()).merge(sketch));
        }
        addOuterClasses(all, workspace);
        Map<String, byte[]> classes = new LinkedHashMap<>();
        all.forEach((name, sketch) -> classes.put(name, write(name, sketch, all)));
        return classes;
    }

    /** A nested class needs its enclosing classes to exist too. */
    private static void addOuterClasses(Map<String, Sketch> all, Workspace workspace) {
        Deque<String> queue = new ArrayDeque<>(all.keySet());
        while (!queue.isEmpty()) {
            String name = queue.poll();
            int dollar = name.lastIndexOf('$');
            if (dollar > name.lastIndexOf('/') + 1) {
                String outer = name.substring(0, dollar);
                if (!all.containsKey(outer) && workspace.resolve(outer) == null) {
                    all.put(outer, new Sketch());
                    queue.add(outer);
                }
            }
        }
    }

    /** The sketch for a class, or null when the class exists and needs none. */
    private Sketch sketch(String name) {
        if (name == null || name.isEmpty() || name.charAt(0) == '[') {
            if (name != null && !name.isEmpty()) {
                mention(Type.getType(name));
            }
            return null;
        }
        Sketch known = sketches.get(name);
        if (known != null) {
            return known;
        }
        if (workspace.resolve(name) != null) {
            return null;
        }
        Sketch fresh = new Sketch();
        sketches.put(name, fresh);
        return fresh;
    }

    private void mention(Type type) {
        switch (type.getSort()) {
            case Type.ARRAY -> mention(type.getElementType());
            case Type.OBJECT -> sketch(type.getInternalName());
            case Type.METHOD -> {
                for (Type argument : type.getArgumentTypes()) {
                    mention(argument);
                }
                mention(type.getReturnType());
            }
            default -> {
            }
        }
    }

    private void scan(ClassNode node) {
        sketch(node.superName);
        for (String itf : node.interfaces) {
            Sketch sketch = sketch(itf);
            if (sketch != null) {
                sketch.isInterface = true;
            }
        }
        signature(node.signature);
        annotations(node.visibleAnnotations);
        annotations(node.invisibleAnnotations);
        for (FieldNode field : node.fields) {
            mention(Type.getType(field.desc));
            signature(field.signature);
            annotations(field.visibleAnnotations);
            annotations(field.invisibleAnnotations);
        }
        for (MethodNode method : node.methods) {
            mention(Type.getMethodType(method.desc));
            signature(method.signature);
            annotations(method.visibleAnnotations);
            annotations(method.invisibleAnnotations);
            for (String exception : method.exceptions) {
                throwable(exception);
            }
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                throwable(block.type);
            }
            for (AbstractInsnNode insn : method.instructions) {
                scan(insn);
            }
        }
    }

    private void throwable(String name) {
        Sketch sketch = sketch(name);
        if (sketch != null) {
            sketch.isThrowable = true;
        }
    }

    private void scan(AbstractInsnNode insn) {
        switch (insn) {
            case TypeInsnNode type -> {
                Sketch sketch = sketch(type.desc);
                if (sketch != null && type.getOpcode() == Opcodes.NEW && isThrown(insn)) {
                    sketch.isThrowable = true;
                }
            }
            case FieldInsnNode field -> {
                mention(Type.getType(field.desc));
                Sketch sketch = declaring(field.owner, field.name, field.desc, false);
                if (sketch != null) {
                    boolean isStatic = field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC;
                    sketch.fields.put(field.name + ' ' + field.desc, isStatic ? Opcodes.ACC_STATIC : 0);
                }
            }
            case MethodInsnNode call -> {
                mention(Type.getMethodType(call.desc));
                Sketch sketch = declaring(call.owner, call.name, call.desc, true);
                if (sketch != null) {
                    sketch.isInterface |= call.itf && sketches.get(call.owner) == sketch;
                    boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
                    if (call.name.equals("ordinal") && call.desc.equals("()I") || isStatic && call.name.equals("values") && call.desc.equals("()[L" + call.owner + ";")) {
                        sketch.isEnum = true;
                    } else {
                        sketch.methods.put(call.name + call.desc, isStatic ? Opcodes.ACC_STATIC : 0);
                    }
                }
            }
            case InvokeDynamicInsnNode dynamic -> {
                mention(Type.getMethodType(dynamic.desc));
                Type result = Type.getReturnType(dynamic.desc);
                Sketch sketch = result.getSort() == Type.OBJECT ? sketch(result.getInternalName()) : null;
                // A lambda shows exactly which method the interface leaves open.
                if (sketch != null && dynamic.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                        && dynamic.bsmArgs.length > 0 && dynamic.bsmArgs[0] instanceof Type erased) {
                    sketch.isInterface = true;
                    sketch.abstractMethods.add(dynamic.name + erased.getDescriptor());
                }
                for (Object argument : dynamic.bsmArgs) {
                    if (argument instanceof Handle handle) {
                        handle(handle);
                    }
                }
            }
            default -> {
            }
        }
    }

    /**
     * The missing class a member belongs to, or null when the member exists. Inherited members are referenced
     * through the subclass, so for a class that is there, this looks for a missing ancestor.
     */
    private Sketch declaring(String owner, String name, String desc, boolean method) {
        Sketch direct = sketch(owner);
        if (direct != null || owner.startsWith("[") || name.startsWith("<")) {
            return direct;
        }
        List<String> missing = missingAncestors.computeIfAbsent(owner, this::findMissingAncestors);
        if (missing.isEmpty()) {
            return null;
        }
        boolean known = method ? workspace.hierarchy().findMethod(owner, name, desc) != null
                : workspace.hierarchy().findField(owner, name, desc) != null;
        return known ? null : sketch(missing.get(0));
    }

    /** Superclasses first, because that is where inherited code usually lives. */
    private List<String> findMissingAncestors(String owner) {
        List<String> missing = new ArrayList<>();
        String current = owner;
        Set<String> seen = new HashSet<>();
        while (current != null && seen.add(current)) {
            ClassEntry entry = workspace.resolve(current);
            if (entry == null) {
                missing.add(current);
                break;
            }
            current = entry.info().superName();
        }
        for (String ancestor : workspace.hierarchy().ancestors(owner)) {
            if (!missing.contains(ancestor) && !workspace.hierarchy().isKnown(ancestor)) {
                missing.add(ancestor);
            }
        }
        return missing;
    }

    private void handle(Handle handle) {
        boolean isMethod = handle.getTag() >= Opcodes.H_INVOKEVIRTUAL;
        Sketch sketch = declaring(handle.getOwner(), handle.getName(), handle.getDesc(), isMethod);
        if (sketch == null) {
            return;
        }
        sketch.isInterface |= handle.isInterface() && sketches.get(handle.getOwner()) == sketch;
        if (isMethod) {
            sketch.methods.put(handle.getName() + handle.getDesc(), handle.getTag() == Opcodes.H_INVOKESTATIC ? Opcodes.ACC_STATIC : 0);
        }
    }

    /** Whether {@code new X} is followed by its constructor call and athrow. */
    private static boolean isThrown(AbstractInsnNode created) {
        int distance = 0;
        for (AbstractInsnNode insn = created.getNext(); insn != null && distance++ < 40; insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.ATHROW) {
                return true;
            }
            if (insn.getOpcode() >= Opcodes.IFEQ && insn.getOpcode() <= Opcodes.RETURN) {
                return false;
            }
        }
        return false;
    }

    private void annotations(List<AnnotationNode> annotations) {
        if (annotations == null) {
            return;
        }
        for (AnnotationNode annotation : annotations) {
            Sketch sketch = sketch(Type.getType(annotation.desc).getInternalName());
            if (sketch != null) {
                sketch.isAnnotation = true;
                sketch.isInterface = true;
                for (int i = 0; annotation.values != null && i + 1 < annotation.values.size(); i += 2) {
                    sketch.elements.put((String) annotation.values.get(i), elementType(annotation.values.get(i + 1)));
                }
            }
        }
    }

    private String elementType(Object value) {
        return switch (value) {
            case Boolean b -> "Z";
            case Byte b -> "B";
            case Character c -> "C";
            case Short s -> "S";
            case Integer i -> "I";
            case Long l -> "J";
            case Float f -> "F";
            case Double d -> "D";
            case Type type -> "Ljava/lang/Class;";
            case String[] constant -> {
                Sketch sketch = sketch(Type.getType(constant[0]).getInternalName());
                if (sketch != null) {
                    sketch.isEnum = true;
                    sketch.fields.put(constant[1] + ' ' + constant[0], Opcodes.ACC_STATIC);
                }
                yield constant[0];
            }
            case AnnotationNode nested -> {
                annotations(List.of(nested));
                yield nested.desc;
            }
            case List<?> list -> "[" + (list.isEmpty() ? "Ljava/lang/String;" : elementType(list.get(0)));
            default -> "Ljava/lang/String;";
        };
    }

    /** Generic signatures reveal how many type parameters a class takes. */
    private void signature(String signature) {
        if (signature == null) {
            return;
        }
        try {
            new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
                private final Deque<int[]> open = new ArrayDeque<>();
                private final Deque<String> names = new ArrayDeque<>();

                @Override
                public void visitClassType(String name) {
                    names.push(name);
                    open.push(new int[1]);
                }

                @Override
                public void visitInnerClassType(String name) {
                    finish();
                    names.push(names.pop() + '$' + name);
                    open.push(new int[1]);
                }

                @Override
                public void visitTypeArgument() {
                    open.peek()[0]++;
                }

                @Override
                public SignatureVisitor visitTypeArgument(char wildcard) {
                    open.peek()[0]++;
                    return this;
                }

                @Override
                public void visitEnd() {
                    finish();
                    names.pop();
                }

                private void finish() {
                    int arguments = open.pop()[0];
                    Sketch sketch = sketch(names.peek());
                    if (sketch != null) {
                        sketch.typeParameters = Math.max(sketch.typeParameters, arguments);
                    }
                }
            });
        } catch (RuntimeException e) {
            // Obfuscators leave broken signatures behind; there is nothing to learn from them.
        }
    }

    private static byte[] write(String name, Sketch sketch, Map<String, Sketch> all) {
        ClassWriter writer = new ClassWriter(0);
        int access = Opcodes.ACC_PUBLIC;
        String superName = "java/lang/Object";
        String[] interfaces = null;
        if (sketch.isAnnotation) {
            access |= Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
            interfaces = new String[] {"java/lang/annotation/Annotation"};
        } else if (sketch.isInterface) {
            access |= Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
        } else if (sketch.isEnum) {
            access |= Opcodes.ACC_ENUM | Opcodes.ACC_SUPER | Opcodes.ACC_FINAL;
            superName = "java/lang/Enum";
        } else {
            access |= Opcodes.ACC_SUPER;
            // Unchecked, so that no throws clause or catch block is ever rejected because of it.
            superName = sketch.isThrowable ? "java/lang/RuntimeException" : superName;
        }
        writer.visit(Opcodes.V1_8, access, name, signature(sketch, superName), superName, interfaces);
        linkNested(writer, name, all);
        sketch.fields.forEach((key, flags) -> {
            int space = key.lastIndexOf(' ');
            String desc = key.substring(space + 1);
            boolean constant = sketch.isEnum && desc.equals("L" + name + ";");
            int extra = constant ? Opcodes.ACC_ENUM | Opcodes.ACC_FINAL : sketch.isInterface ? Opcodes.ACC_STATIC | Opcodes.ACC_FINAL : 0;
            writer.visitField(Opcodes.ACC_PUBLIC | flags | extra, key.substring(0, space), desc, null, null).visitEnd();
        });
        Map<String, Integer> methods = new TreeMap<>(sketch.methods);
        if (!sketch.isInterface && !sketch.isEnum) {
            methods.putIfAbsent("<init>()V", 0);
        }
        if (sketch.isEnum) {
            methods.put("values()[L" + name + ";", Opcodes.ACC_STATIC);
            methods.put("valueOf(Ljava/lang/String;)L" + name + ";", Opcodes.ACC_STATIC);
        }
        sketch.abstractMethods.forEach(method -> methods.put(method, Opcodes.ACC_ABSTRACT));
        sketch.elements.forEach((element, desc) -> methods.put(element + "()" + desc, Opcodes.ACC_ABSTRACT));
        methods.forEach((key, flags) -> {
            int open = key.indexOf('(');
            MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | flags, key.substring(0, open), key.substring(open), null, null);
            if (flags != Opcodes.ACC_ABSTRACT) {
                method.visitCode();
                method.visitInsn(Opcodes.ACONST_NULL);
                method.visitInsn(Opcodes.ATHROW);
                method.visitMaxs(1, (Type.getArgumentsAndReturnSizes(key.substring(open)) >> 2) + 1);
            }
            method.visitEnd();
        });
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static String signature(Sketch sketch, String superName) {
        if (sketch.typeParameters == 0 || sketch.isAnnotation || sketch.isEnum || sketch.isThrowable) {
            return null;
        }
        StringBuilder signature = new StringBuilder("<");
        for (int i = 0; i < sketch.typeParameters; i++) {
            signature.append('T').append(i).append(":Ljava/lang/Object;");
        }
        return signature.append(">L").append(superName).append(';').toString();
    }

    /** Lists nested classes with their kind, which compilers take from here and not from the nested class. */
    private static void linkNested(ClassWriter writer, String name, Map<String, Sketch> all) {
        for (Map.Entry<String, Sketch> other : all.entrySet()) {
            String inner = other.getKey();
            if (!inner.equals(name) && !inner.startsWith(name + "$")) {
                continue;
            }
            int dollar = inner.lastIndexOf('$');
            if (dollar <= inner.lastIndexOf('/') + 1 || dollar == inner.length() - 1) {
                continue;
            }
            Sketch sketch = other.getValue();
            int kind = sketch.isAnnotation ? Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT
                    : sketch.isInterface ? Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT : sketch.isEnum ? Opcodes.ACC_ENUM | Opcodes.ACC_FINAL : 0;
            String simple = inner.substring(dollar + 1);
            boolean anonymous = Character.isDigit(simple.charAt(0));
            writer.visitInnerClass(inner, anonymous ? null : inner.substring(0, dollar), anonymous ? null : simple,
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | kind);
        }
    }
}
