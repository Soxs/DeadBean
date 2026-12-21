package dev.deadbean.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.MemberInfo;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Everything a class mentions, read in one pass. Search, cross-references, queries and triage are all filters
 * over these facts, so they agree with each other.
 */
public final class ClassFacts {
    public enum Kind {
        /** A method call. */
        CALL,
        /** A method or field handed around as a handle, as in lambdas and method references. */
        HANDLE,
        /** A field read or written. */
        READ, WRITE,
        /** Uses of a type. */
        NEW, CAST, INSTANCEOF, CATCH, CLASS_CONSTANT,
        /** Types that appear in declarations. */
        EXTENDS, IMPLEMENTS, SIGNATURE, THROWS, ANNOTATION,
        /** Constants. */
        STRING, NUMBER
    }

    /**
     * @param owner       class involved, or null for constants
     * @param name        member name, or null
     * @param desc        descriptor, or null
     * @param value       the constant for {@link Kind#STRING} and {@link Kind#NUMBER}
     * @param instruction position among the method's instructions, or -1 outside code
     * @param line        source line, or -1 when unknown
     */
    public record Fact(Kind kind, String owner, String name, String desc, Object value, int instruction, int line) {
    }

    /**
     * Facts of one method, or of a declaration.
     *
     * @param member       the method or field, or null for the class declaration itself
     * @param opcodes      the instructions in order; empty outside code
     * @param instructions number of instructions
     * @param complexity   cyclomatic complexity; 1 for straight code
     */
    public record Body(MemberInfo member, List<Fact> facts, int[] opcodes, int instructions, int complexity) {
    }

    private final ClassEntry entry;
    private final List<Body> bodies;

    private ClassFacts(ClassEntry entry, List<Body> bodies) {
        this.entry = entry;
        this.bodies = bodies;
    }

    public ClassEntry entry() {
        return entry;
    }

    public ClassInfo info() {
        return entry.info();
    }

    /** The class declaration first, then fields, then methods. */
    public List<Body> bodies() {
        return bodies;
    }

    /** Unreadable classes have no facts. */
    public static ClassFacts of(ClassEntry entry) {
        List<Body> bodies = new ArrayList<>();
        if (entry.isReadable()) {
            entry.reader().accept(new Reader(entry.info(), bodies), ClassReader.SKIP_FRAMES);
        }
        return new ClassFacts(entry, bodies);
    }

    private static final class Collector {
        final List<Fact> facts = new ArrayList<>();
        int instruction = -1;
        int line = -1;

        void add(Kind kind, String owner, String name, String desc, Object value) {
            facts.add(new Fact(kind, owner, name, desc, value, instruction, line));
        }

        void type(Kind kind, String internalName) {
            if (internalName == null) {
                return;
            }
            if (internalName.startsWith("[")) {
                type(kind, Type.getType(internalName));
            } else {
                add(kind, internalName, null, null, null);
            }
        }

        void type(Kind kind, Type type) {
            switch (type.getSort()) {
                case Type.ARRAY -> type(kind, type.getElementType());
                case Type.OBJECT -> add(kind, type.getInternalName(), null, null, null);
                case Type.METHOD -> {
                    for (Type argument : type.getArgumentTypes()) {
                        type(kind, argument);
                    }
                    type(kind, type.getReturnType());
                }
                default -> {
                }
            }
        }

        void constant(Object value) {
            switch (value) {
                case String text -> add(Kind.STRING, null, null, null, text);
                case Number number -> add(Kind.NUMBER, null, null, null, number);
                case Character c -> add(Kind.NUMBER, null, null, null, (int) c);
                case Type type -> type(Kind.CLASS_CONSTANT, type);
                case Handle handle -> add(Kind.HANDLE, handle.getOwner(), handle.getName(), handle.getDesc(), null);
                case ConstantDynamic dynamic -> {
                    constant(dynamic.getBootstrapMethod());
                    for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++) {
                        constant(dynamic.getBootstrapMethodArgument(i));
                    }
                }
                case null, default -> {
                }
            }
        }

        AnnotationVisitor annotation(String desc) {
            type(Kind.ANNOTATION, Type.getType(desc));
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(String name, Object value) {
                    constant(value);
                }

                @Override
                public void visitEnum(String name, String enumDesc, String value) {
                    add(Kind.READ, Type.getType(enumDesc).getInternalName(), value, enumDesc, null);
                }

                @Override
                public AnnotationVisitor visitAnnotation(String name, String nested) {
                    return annotation(nested);
                }

                @Override
                public AnnotationVisitor visitArray(String name) {
                    return this;
                }
            };
        }
    }

    private static final class Reader extends ClassVisitor {
        private final ClassInfo info;
        private final List<Body> bodies;
        private final Collector declaration = new Collector();

        Reader(ClassInfo info, List<Body> bodies) {
            super(Opcodes.ASM9);
            this.info = info;
            this.bodies = bodies;
            bodies.add(new Body(null, declaration.facts, new int[0], 0, 0));
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            declaration.type(Kind.EXTENDS, superName);
            for (String itf : interfaces) {
                declaration.type(Kind.IMPLEMENTS, itf);
            }
        }

        @Override
        public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
            return declaration.annotation(desc);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
            Collector collector = new Collector();
            collector.type(Kind.SIGNATURE, Type.getType(desc));
            collector.constant(value);
            MemberInfo member = info.field(name, desc);
            bodies.add(new Body(member, collector.facts, new int[0], 0, 0));
            return new FieldVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                    return collector.annotation(annotation);
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
            Collector collector = new Collector();
            collector.type(Kind.SIGNATURE, Type.getMethodType(desc));
            if (exceptions != null) {
                for (String exception : exceptions) {
                    collector.type(Kind.THROWS, exception);
                }
            }
            return new CodeReader(collector, info.method(name, desc), bodies);
        }
    }

    private static final class CodeReader extends MethodVisitor {
        private final Collector collector;
        private final MemberInfo member;
        private final List<Body> bodies;
        private int[] opcodes = new int[32];
        private int count;
        private int complexity = 1;

        CodeReader(Collector collector, MemberInfo member, List<Body> bodies) {
            super(Opcodes.ASM9);
            this.collector = collector;
            this.member = member;
            this.bodies = bodies;
        }

        private void instruction(int opcode) {
            if (count == opcodes.length) {
                opcodes = Arrays.copyOf(opcodes, count * 2);
            }
            opcodes[count] = opcode;
            collector.instruction = count++;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
            return collector.annotation(desc);
        }

        @Override
        public AnnotationVisitor visitParameterAnnotation(int parameter, String desc, boolean visible) {
            return collector.annotation(desc);
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            collector.line = line;
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            complexity++;
            collector.type(Kind.CATCH, type);
        }

        @Override
        public void visitInsn(int opcode) {
            instruction(opcode);
            Number value = switch (opcode) {
                case Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2, Opcodes.ICONST_3,
                     Opcodes.ICONST_4, Opcodes.ICONST_5 -> opcode - Opcodes.ICONST_0;
                case Opcodes.LCONST_0, Opcodes.LCONST_1 -> (long) opcode - Opcodes.LCONST_0;
                case Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 -> (float) opcode - Opcodes.FCONST_0;
                case Opcodes.DCONST_0, Opcodes.DCONST_1 -> (double) opcode - Opcodes.DCONST_0;
                default -> null;
            };
            if (value != null) {
                collector.constant(value);
            }
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            instruction(opcode);
            if (opcode != Opcodes.NEWARRAY) {
                collector.constant(operand);
            }
        }

        @Override
        public void visitVarInsn(int opcode, int slot) {
            instruction(opcode);
        }

        @Override
        public void visitIincInsn(int slot, int amount) {
            instruction(Opcodes.IINC);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            instruction(opcode);
            collector.type(opcode == Opcodes.CHECKCAST ? Kind.CAST : opcode == Opcodes.INSTANCEOF ? Kind.INSTANCEOF : Kind.NEW, type);
        }

        @Override
        public void visitMultiANewArrayInsn(String desc, int dimensions) {
            instruction(Opcodes.MULTIANEWARRAY);
            collector.type(Kind.NEW, Type.getType(desc));
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
            instruction(opcode);
            boolean read = opcode == Opcodes.GETFIELD || opcode == Opcodes.GETSTATIC;
            collector.add(read ? Kind.READ : Kind.WRITE, owner, name, desc, null);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
            instruction(opcode);
            collector.add(Kind.CALL, owner, name, desc, null);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... arguments) {
            instruction(Opcodes.INVOKEDYNAMIC);
            boolean concat = bootstrap.getOwner().equals("java/lang/invoke/StringConcatFactory");
            if (!bootstrap.getOwner().startsWith("java/lang/")) {
                collector.constant(bootstrap);
            }
            for (Object argument : arguments) {
                // The compiler folds the text of "a" + b + "c" into one recipe with markers for the values.
                collector.constant(concat && argument instanceof String recipe ? recipe.replace("\u0001", "{}").replace("\u0002", "{}") : argument);
            }
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            instruction(opcode);
            if (opcode != Opcodes.GOTO && opcode != Opcodes.JSR) {
                complexity++;
            }
        }

        @Override
        public void visitLdcInsn(Object value) {
            instruction(Opcodes.LDC);
            collector.constant(value);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label fallback, Label... labels) {
            instruction(Opcodes.TABLESWITCH);
            complexity += labels.length;
        }

        @Override
        public void visitLookupSwitchInsn(Label fallback, int[] keys, Label[] labels) {
            instruction(Opcodes.LOOKUPSWITCH);
            complexity += labels.length;
            for (int key : keys) {
                collector.constant(key);
            }
        }

        @Override
        public void visitEnd() {
            bodies.add(new Body(member, collector.facts, Arrays.copyOf(opcodes, count), count, complexity));
        }
    }
}
