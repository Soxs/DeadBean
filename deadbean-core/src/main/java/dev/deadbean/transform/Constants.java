package dev.deadbean.transform;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import dev.deadbean.emulate.Emulator;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Works out which values are the same on every path through a method. */
public final class Constants {
    /** A value that may be known. */
    public static final class Known extends BasicValue {
        /** An Integer, Long, Float, Double or String, or null when unknown. */
        private final Object constant;
        private final Nullness nullness;

        Known(Type type, Object constant, Nullness nullness) {
            super(type);
            this.constant = constant;
            this.nullness = nullness;
        }

        public Object constant() {
            return constant;
        }

        Nullness nullness() {
            return nullness;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Known known && super.equals(other) && Objects.equals(constant, known.constant) && nullness == known.nullness;
        }

        @Override
        public int hashCode() {
            return super.hashCode() * 31 + Objects.hash(constant, nullness);
        }
    }

    enum Nullness { UNKNOWN, NULL, NOT_NULL }

    /** Platform methods whose result depends on nothing but their arguments. */
    private static final Set<String> PURE = Set.of("java/lang/String", "java/lang/Math", "java/lang/StrictMath", "java/lang/Integer",
            "java/lang/Long", "java/lang/Character", "java/lang/Boolean", "java/lang/Short", "java/lang/Byte", "java/lang/Float", "java/lang/Double");
    private static final Set<String> NOT_PURE = Set.of("random", "getInteger", "getLong", "getBoolean", "intern", "format", "hashCode");

    private Constants() {
    }

    /** Frames before each instruction, or null when the method cannot be analysed. */
    public static Frame<BasicValue>[] analyze(String owner, MethodNode method, Emulator emulator) {
        if (method.instructions.size() == 0) {
            return null;
        }
        MethodNode subject = new MethodNode(method.access, method.name, method.desc, null, null);
        subject.instructions = method.instructions;
        subject.tryCatchBlocks = method.tryCatchBlocks == null ? List.of() : method.tryCatchBlocks;
        try {
            return new Analyzer<>(new Interpreter(emulator)).analyzeAndComputeMaxs(owner, subject);
        } catch (AnalyzerException | RuntimeException e) {
            return null;
        }
    }

    /** The constant on the stack, counted from the top, or null. */
    public static Object fromTop(Frame<BasicValue> frame, int depth) {
        int index = frame.getStackSize() - 1 - depth;
        return index >= 0 && frame.getStack(index) instanceof Known known ? known.constant() : null;
    }

    static Nullness nullness(BasicValue value) {
        return value instanceof Known known ? known.nullness() : Nullness.UNKNOWN;
    }

    /** The shortest instruction that loads a constant. */
    public static AbstractInsnNode push(Object value) {
        if (value instanceof Integer number) {
            if (number >= -1 && number <= 5) {
                return new InsnNode(Opcodes.ICONST_0 + number);
            }
            if (number >= Byte.MIN_VALUE && number <= Byte.MAX_VALUE) {
                return new IntInsnNode(Opcodes.BIPUSH, number);
            }
            if (number >= Short.MIN_VALUE && number <= Short.MAX_VALUE) {
                return new IntInsnNode(Opcodes.SIPUSH, number);
            }
        } else if (value instanceof Long number && (number == 0 || number == 1)) {
            return new InsnNode(Opcodes.LCONST_0 + number.intValue());
        } else if (value instanceof Float number && (number.equals(0f) || number == 1 || number == 2)) {
            return new InsnNode(Opcodes.FCONST_0 + number.intValue());
        } else if (value instanceof Double number && (number.equals(0d) || number == 1)) {
            return new InsnNode(Opcodes.DCONST_0 + number.intValue());
        }
        return new LdcInsnNode(value);
    }

    /** The constant an instruction loads all by itself, or null. */
    public static Object pushed(AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) {
            return opcode - Opcodes.ICONST_0;
        }
        return switch (opcode) {
            case Opcodes.LCONST_0, Opcodes.LCONST_1 -> (long) opcode - Opcodes.LCONST_0;
            case Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 -> (float) opcode - Opcodes.FCONST_0;
            case Opcodes.DCONST_0, Opcodes.DCONST_1 -> (double) opcode - Opcodes.DCONST_0;
            case Opcodes.BIPUSH, Opcodes.SIPUSH -> ((IntInsnNode) insn).operand;
            case Opcodes.LDC -> ((LdcInsnNode) insn).cst instanceof Number || ((LdcInsnNode) insn).cst instanceof String ? ((LdcInsnNode) insn).cst : null;
            default -> null;
        };
    }

    /**
     * Every value it hands out is a {@link Known}, even when nothing is known. The analyzer decides whether a frame
     * changed by calling equals, and a plain BasicValue would claim to equal any constant of its type.
     */
    static final class Interpreter extends BasicInterpreter {
        private final Emulator emulator;

        Interpreter(Emulator emulator) {
            super(Opcodes.ASM9);
            this.emulator = emulator;
        }

        private static BasicValue known(Object constant) {
            Type type = switch (constant) {
                case Integer i -> Type.INT_TYPE;
                case Long l -> Type.LONG_TYPE;
                case Float f -> Type.FLOAT_TYPE;
                case Double d -> Type.DOUBLE_TYPE;
                default -> Type.getObjectType("java/lang/Object");
            };
            return new Known(type, constant, constant instanceof String ? Nullness.NOT_NULL : Nullness.UNKNOWN);
        }

        private static Object constant(BasicValue value) {
            return value instanceof Known known ? known.constant() : null;
        }

        private static BasicValue unknown(BasicValue value) {
            boolean special = value == null || value instanceof Known || value.getType() == null || value == BasicValue.RETURNADDRESS_VALUE;
            return special ? value : new Known(value.getType(), null, Nullness.UNKNOWN);
        }

        @Override
        public BasicValue newValue(Type type) {
            return unknown(super.newValue(type));
        }

        @Override
        public BasicValue newOperation(AbstractInsnNode insn) throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.ACONST_NULL) {
                return new Known(Type.getObjectType("java/lang/Object"), null, Nullness.NULL);
            }
            if (insn.getOpcode() == Opcodes.NEW || insn.getOpcode() == Opcodes.LDC && ((LdcInsnNode) insn).cst instanceof Type) {
                return new Known(Type.getObjectType("java/lang/Object"), null, Nullness.NOT_NULL);
            }
            Object constant = pushed(insn);
            return constant != null ? known(constant) : unknown(super.newOperation(insn));
        }

        @Override
        public BasicValue unaryOperation(AbstractInsnNode insn, BasicValue value) throws AnalyzerException {
            switch (insn.getOpcode()) {
                case Opcodes.NEWARRAY, Opcodes.ANEWARRAY -> {
                    return new Known(Type.getObjectType("java/lang/Object"), null, Nullness.NOT_NULL);
                }
                case Opcodes.CHECKCAST -> {
                    boolean keeps = value instanceof Known known && (known.constant() == null || ((TypeInsnNode) insn).desc.startsWith("java/lang/"));
                    return keeps ? value : unknown(super.unaryOperation(insn, value));
                }
                default -> {
                }
            }
            Object constant = constant(value);
            Object result = constant == null || constant instanceof String ? null : unary(insn, constant);
            return result != null ? known(result) : unknown(super.unaryOperation(insn, value));
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue first, BasicValue second) throws AnalyzerException {
            Object a = constant(first);
            Object b = constant(second);
            Object result = a == null || b == null || a instanceof String || b instanceof String ? null : binary(insn.getOpcode(), a, b);
            if (result == null) {
                result = absorbing(insn.getOpcode(), a, b);
            }
            return result != null ? known(result) : unknown(super.binaryOperation(insn, first, second));
        }

        @Override
        public BasicValue naryOperation(AbstractInsnNode insn, List<? extends BasicValue> values) throws AnalyzerException {
            if (insn instanceof MethodInsnNode call && PURE.contains(call.owner) && !NOT_PURE.contains(call.name) && !call.name.startsWith("<")) {
                Object result = pureCall(call, values);
                if (result != null) {
                    return known(result);
                }
            }
            return unknown(super.naryOperation(insn, values));
        }

        private Object pureCall(MethodInsnNode call, List<? extends BasicValue> values) {
            Object[] all = new Object[values.size()];
            for (int i = 0; i < all.length; i++) {
                all[i] = constant(values.get(i));
                if (all[i] == null) {
                    return null;
                }
            }
            Type returned = Type.getReturnType(call.desc);
            if (returned.getSort() >= Type.ARRAY && !returned.getDescriptor().equals("Ljava/lang/String;")) {
                return null;
            }
            boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
            Object receiver = isStatic ? null : all[0];
            Object[] arguments = isStatic ? all : Arrays.copyOfRange(all, 1, all.length);
            Object result = emulator.evaluate(call.owner, call.name, call.desc, receiver, arguments);
            boolean huge = result instanceof String text && text.length() > 10_000;
            return huge ? null : result;
        }

        @Override
        public BasicValue merge(BasicValue first, BasicValue second) {
            if (first.equals(second)) {
                return first;
            }
            if (first instanceof Known a && second instanceof Known b && a.getType().equals(b.getType())) {
                Object constant = Objects.equals(a.constant(), b.constant()) ? a.constant() : null;
                return new Known(a.getType(), constant, a.nullness() == b.nullness() ? a.nullness() : Nullness.UNKNOWN);
            }
            return BasicValue.UNINITIALIZED_VALUE;
        }
    }

    static Object unary(AbstractInsnNode insn, Object value) {
        return switch (insn.getOpcode()) {
            case Opcodes.INEG -> -(Integer) value;
            case Opcodes.LNEG -> -(Long) value;
            case Opcodes.FNEG -> -(Float) value;
            case Opcodes.DNEG -> -(Double) value;
            case Opcodes.IINC -> (Integer) value + ((IincInsnNode) insn).incr;
            case Opcodes.I2L -> (long) (Integer) value;
            case Opcodes.I2F -> (float) (Integer) value;
            case Opcodes.I2D -> (double) (Integer) value;
            case Opcodes.L2I -> (int) (long) (Long) value;
            case Opcodes.L2F -> (float) (Long) value;
            case Opcodes.L2D -> (double) (Long) value;
            case Opcodes.F2I -> (int) (float) (Float) value;
            case Opcodes.F2L -> (long) (float) (Float) value;
            case Opcodes.F2D -> (double) (Float) value;
            case Opcodes.D2I -> (int) (double) (Double) value;
            case Opcodes.D2L -> (long) (double) (Double) value;
            case Opcodes.D2F -> (float) (double) (Double) value;
            case Opcodes.I2B -> (int) (byte) (int) (Integer) value;
            case Opcodes.I2C -> (int) (char) (int) (Integer) value;
            case Opcodes.I2S -> (int) (short) (int) (Integer) value;
            default -> null;
        };
    }

    static Object binary(int opcode, Object a, Object b) {
        if (a instanceof Integer x && b instanceof Integer y) {
            if (y == 0 && (opcode == Opcodes.IDIV || opcode == Opcodes.IREM)) {
                return null;
            }
            return switch (opcode) {
                case Opcodes.IADD -> x + y;
                case Opcodes.ISUB -> x - y;
                case Opcodes.IMUL -> x * y;
                case Opcodes.IDIV -> x / y;
                case Opcodes.IREM -> x % y;
                case Opcodes.ISHL -> x << y;
                case Opcodes.ISHR -> x >> y;
                case Opcodes.IUSHR -> x >>> y;
                case Opcodes.IAND -> x & y;
                case Opcodes.IOR -> x | y;
                case Opcodes.IXOR -> x ^ y;
                default -> null;
            };
        }
        if (a instanceof Long x && b instanceof Integer y) {
            return switch (opcode) {
                case Opcodes.LSHL -> x << y;
                case Opcodes.LSHR -> x >> y;
                case Opcodes.LUSHR -> x >>> y;
                default -> null;
            };
        }
        if (a instanceof Long x && b instanceof Long y) {
            if (y == 0 && (opcode == Opcodes.LDIV || opcode == Opcodes.LREM)) {
                return null;
            }
            return switch (opcode) {
                case Opcodes.LADD -> x + y;
                case Opcodes.LSUB -> x - y;
                case Opcodes.LMUL -> x * y;
                case Opcodes.LDIV -> x / y;
                case Opcodes.LREM -> x % y;
                case Opcodes.LAND -> x & y;
                case Opcodes.LOR -> x | y;
                case Opcodes.LXOR -> x ^ y;
                case Opcodes.LCMP -> Long.compare(x, y);
                default -> null;
            };
        }
        if (a instanceof Float x && b instanceof Float y) {
            return switch (opcode) {
                case Opcodes.FADD -> x + y;
                case Opcodes.FSUB -> x - y;
                case Opcodes.FMUL -> x * y;
                case Opcodes.FDIV -> x / y;
                case Opcodes.FREM -> x % y;
                case Opcodes.FCMPL, Opcodes.FCMPG -> x.isNaN() || y.isNaN() ? (opcode == Opcodes.FCMPL ? -1 : 1) : x < y ? -1 : x > y ? 1 : 0;
                default -> null;
            };
        }
        if (a instanceof Double x && b instanceof Double y) {
            return switch (opcode) {
                case Opcodes.DADD -> x + y;
                case Opcodes.DSUB -> x - y;
                case Opcodes.DMUL -> x * y;
                case Opcodes.DDIV -> x / y;
                case Opcodes.DREM -> x % y;
                case Opcodes.DCMPL, Opcodes.DCMPG -> x.isNaN() || y.isNaN() ? (opcode == Opcodes.DCMPL ? -1 : 1) : x < y ? -1 : x > y ? 1 : 0;
                default -> null;
            };
        }
        return null;
    }

    /** Results that hold whatever the unknown side is, such as {@code x * 0} and {@code x & 0}. */
    static Object absorbing(int opcode, Object a, Object b) {
        Object zero = a instanceof Number x && x.doubleValue() == 0 && !(x instanceof Float) && !(x instanceof Double) ? a
                : b instanceof Number y && y.doubleValue() == 0 && !(y instanceof Float) && !(y instanceof Double) ? b : null;
        boolean absorbs = opcode == Opcodes.IMUL || opcode == Opcodes.IAND || opcode == Opcodes.LMUL || opcode == Opcodes.LAND;
        if (zero != null && absorbs) {
            return zero;
        }
        if (opcode == Opcodes.IREM && b instanceof Integer one && (one == 1 || one == -1)) {
            return 0;
        }
        return null;
    }
}
