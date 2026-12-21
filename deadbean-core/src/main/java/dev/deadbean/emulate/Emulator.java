package dev.deadbean.emulate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Runs bytecode from a workspace without loading it into the JVM.
 *
 * <p>Instructions are interpreted one by one, within a budget. Platform classes that only compute are used for
 * real, and everything else is refused, so even malicious code can be run safely. That makes it possible to ask
 * a string decryption method for its results instead of reading how it works.
 *
 * <p>Static fields keep their values between calls on the same emulator. Not safe for use from several threads.
 */
public final class Emulator {
    /**
     * @param instructions most instructions per call
     * @param depth        most nested calls
     * @param elements     most array elements created per call
     * @param millis       longest time per call
     */
    public record Limits(long instructions, int depth, long elements, long millis) {
        public static final Limits DEFAULT = new Limits(20_000_000, 300, 64_000_000, 10_000);
    }

    /**
     * How a call ended. Exactly one of three things is true: it returned, it threw, or it was stopped.
     *
     * @param value        what it returned; null for void methods
     * @param exception    what it threw, or null
     * @param problem      why the emulator stopped it, or null
     * @param origin       the method in which the exception was thrown, or null
     * @param output       text printed to System.out and System.err
     * @param trace        executed instructions, when tracing was on
     */
    public record Outcome(Object value, Object exception, String problem, String origin, long instructions, String output, List<String> trace) {
        public boolean returned() {
            return exception == null && problem == null;
        }
    }

    private static final class ClassState {
        final ClassNode node;
        final Map<String, Object> statics = new HashMap<>();
        boolean initialized;
        boolean cutShort;

        ClassState(ClassNode node) {
            this.node = node;
            for (FieldNode field : node.fields) {
                if ((field.access & Opcodes.ACC_STATIC) != 0) {
                    statics.put(field.name + ' ' + field.desc, field.value != null ? field.value : defaultValue(field.desc));
                }
            }
        }
    }

    /** A method prepared for running. */
    private record Code(AbstractInsnNode[] instructions, Map<LabelNode, Integer> labels, List<TryCatchBlockNode> handlers) {
    }

    private static final class Frame {
        final ClassNode owner;
        final MethodNode method;
        final Object[] locals;
        final Object[] stack;
        int top;
        int position;

        Frame(ClassNode owner, MethodNode method) {
            this.owner = owner;
            this.method = method;
            this.locals = new Object[method.maxLocals + 2];
            this.stack = new Object[method.maxStack + 4];
        }

        void push(Object value) {
            stack[top++] = value;
        }

        /** Longs and doubles take two places, exactly as in the JVM, so that dup2 and friends behave. */
        void pushWide(Object value) {
            stack[top++] = value;
            stack[top++] = SECOND_HALF;
        }

        Object pop() {
            return stack[--top];
        }

        Object popWide() {
            top -= 2;
            return stack[top];
        }

        int popInt() {
            return (Integer) pop();
        }

        long popLong() {
            return (Long) popWide();
        }

        float popFloat() {
            return (Float) pop();
        }

        double popDouble() {
            return (Double) popWide();
        }

        void pushTyped(Object value, Type type) {
            if (type.getSize() == 2) {
                pushWide(value);
            } else if (type.getSize() == 1) {
                push(value);
            }
        }

        Object popTyped(Type type) {
            return type.getSize() == 2 ? popWide() : pop();
        }

        /** Puts the finished object wherever the unfinished one was copied to. */
        void replace(Object from, Object to) {
            for (int i = 0; i < top; i++) {
                if (stack[i] == from) {
                    stack[i] = to;
                }
            }
            for (int i = 0; i < locals.length; i++) {
                if (locals[i] == from) {
                    locals[i] = to;
                }
            }
        }
    }

    /** What {@code new} produces for a platform class, until its constructor runs. */
    private record Unfinished(String type, Object identity) {
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(identity);
        }
    }

    private static final Object SECOND_HALF = new Object();
    private static final Object NOT_HANDLED = new Object();
    /** An ordinary computer that does not exist. Programs often ask, and must not learn anything about the real one. */
    private static final Map<String, String> PROPERTIES = Map.ofEntries(Map.entry("java.version", "21.0.1"), Map.entry("java.specification.version", "21"),
            Map.entry("java.vm.specification.version", "21"), Map.entry("java.class.version", "65.0"), Map.entry("java.vendor", "Unknown"), Map.entry("java.vm.name", "OpenJDK 64-Bit Server VM"),
            Map.entry("java.home", "/usr/lib/jvm/java"), Map.entry("java.io.tmpdir", "/tmp"), Map.entry("java.class.path", ""), Map.entry("os.name", "Linux"), Map.entry("os.arch", "amd64"),
            Map.entry("os.version", "6.1"), Map.entry("file.separator", "/"), Map.entry("path.separator", ":"), Map.entry("line.separator", "\n"), Map.entry("file.encoding", "UTF-8"),
            Map.entry("user.name", "user"), Map.entry("user.home", "/home/user"), Map.entry("user.dir", "/home/user"), Map.entry("user.language", "en"));
    private static final String ENUM_NAME = "java/lang/Enum.name";
    private static final String ENUM_ORDINAL = "java/lang/Enum.ordinal";
    private static final int OUTPUT_LIMIT = 1 << 20;

    private final Workspace workspace;
    private final Hierarchy hierarchy;
    private final Limits limits;
    private final Platform platform = new Platform(this);
    private final Map<String, ClassState> classes = new HashMap<>();
    private final Map<MethodNode, Code> prepared = new IdentityHashMap<>();
    private final Map<AbstractInsnNode, EmuObject.CallSite> callSites = new IdentityHashMap<>();
    private final Deque<Frame> frames = new ArrayDeque<>();
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private final PrintStream output = new PrintStream(printed, true, StandardCharsets.UTF_8) {
        @Override
        public void write(byte[] bytes, int offset, int length) {
            if (printed.size() + length <= OUTPUT_LIMIT) {
                super.write(bytes, offset, length);
            }
        }
    };
    private final List<String> trace = new ArrayList<>();
    private int traceLimit;
    private boolean imaginaryComputer = true;
    private long executed;
    private long elements;
    private long deadline;

    public Emulator(Workspace workspace, Limits limits) {
        this.workspace = workspace;
        this.hierarchy = workspace.hierarchy();
        this.limits = limits;
    }

    /**
     * Whether system properties such as {@code os.name} have made-up values, which is the default, or none at all.
     * Results that end up in the program should not depend on an invented computer.
     */
    public void setImaginaryComputer(boolean on) {
        imaginaryComputer = on;
    }

    /** Records up to this many instructions per call. Zero turns tracing off. */
    public void setTraceLimit(int instructions) {
        traceLimit = instructions;
    }

    PrintStream output() {
        return output;
    }

    // ---- entry points

    /**
     * Calls a method.
     *
     * @param receiver  the object to call it on; ignored for static methods. Null creates an empty object without
     *                  running a constructor
     * @param arguments primitives as Integer, Long, Float or Double, with booleans and characters as Integer
     */
    public Outcome call(String owner, String name, String desc, Object receiver, List<Object> arguments) {
        return call(null, null, null, owner, name, desc, receiver, arguments);
    }

    /**
     * Creates an object by running a constructor.
     *
     * @return the new object as the outcome's value
     */
    public Outcome construct(String owner, String desc, List<Object> arguments) {
        EmuObject.Instance instance = new EmuObject.Instance(owner);
        Outcome outcome = call(owner, "<init>", desc, instance, arguments);
        return outcome.returned() ? new Outcome(instance, null, null, null, outcome.instructions(), outcome.output(), outcome.trace()) : outcome;
    }

    /**
     * Calls a method as if from a particular instruction. Some decryption methods look at the stack trace to find
     * out who is calling and use the answer as part of the key.
     */
    public Outcome callFrom(ClassNode callerClass, MethodNode caller, AbstractInsnNode at, String owner, String name, String desc, List<Object> arguments) {
        return call(callerClass, caller, at, owner, name, desc, null, arguments);
    }

    private Outcome call(ClassNode callerClass, MethodNode caller, AbstractInsnNode at, String owner, String name, String desc, Object receiver, List<Object> arguments) {
        begin(callerClass, caller, at);
        try {
            ClassState state = state(owner);
            MethodNode method = ClassNodes.method(state.node, name, desc);
            if (method == null) {
                throw new EmulationException("There is no method " + Disassembler.method(owner, name, desc));
            }
            boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
            initialize(owner);
            Object self = isStatic ? null : receiver != null ? receiver : new EmuObject.Instance(owner);
            Object value = run(state.node, method, self, arguments.toArray());
            return outcome(value, null, null, null);
        } catch (EmulationException.Thrown e) {
            return outcome(null, e.value, null, e.origin);
        } catch (EmulationException e) {
            return outcome(null, null, e.getMessage(), null);
        } catch (StackOverflowError e) {
            return outcome(null, null, "The code calls itself too deeply", null);
        } catch (OutOfMemoryError e) {
            return outcome(null, null, "The code used too much memory", null);
        } catch (ClassCastException | IndexOutOfBoundsException | NullPointerException | IllegalArgumentException e) {
            // Only invalid bytecode gets here, for example code that treats a number as an object.
            return outcome(null, null, "The bytecode is not valid" + where() + ": " + e, null);
        }
    }

    private void begin(ClassNode callerClass, MethodNode caller, AbstractInsnNode at) {
        executed = 0;
        elements = 0;
        printed.reset();
        trace.clear();
        frames.clear();
        deadline = System.nanoTime() + limits.millis() * 1_000_000;
        if (caller != null) {
            Frame frame = new Frame(callerClass, caller);
            frame.position = caller.instructions.indexOf(at);
            // The caller may be edited between calls, so its prepared form must not be reused.
            prepared.remove(caller);
            frames.push(frame);
        }
    }

    /**
     * Finds out what an invokedynamic instruction really calls, by running the program's bootstrap method.
     *
     * @return the target, or null when it cannot be determined
     */
    public EmuObject.Function link(ClassNode callerClass, MethodNode caller, InvokeDynamicInsnNode insn) {
        begin(callerClass, caller, insn);
        try {
            callSites.remove(insn);
            return callSite(callerClass.name, insn).target;
        } catch (EmulationException | EmulationException.Thrown | StackOverflowError | ClassCastException | IndexOutOfBoundsException
                 | NullPointerException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Evaluates a call to a side-effect-free platform method, or returns null when that is not possible. */
    public Object evaluate(String owner, String name, String desc, Object receiver, Object[] arguments) {
        begin(null, null, null);
        try {
            return platform.call(owner, name, desc, receiver, arguments);
        } catch (EmulationException | EmulationException.Thrown | OutOfMemoryError e) {
            return null;
        }
    }

    private Outcome outcome(Object value, Object exception, String problem, String origin) {
        String text = problem == null ? null : problem + where();
        // Lines end the same way wherever DeadBean runs.
        String output = printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        return new Outcome(value, exception, text, origin, executed, output, List.copyOf(trace));
    }

    private String where() {
        Frame frame = frames.peek();
        return frame == null ? "" : " (in " + Names.dotted(frame.owner.name) + "." + frame.method.name + ")";
    }

    /** Runs a class's static initializer and returns its static fields by {@code name descriptor}. */
    public Map<String, Object> staticFields(String owner) {
        initialize(owner);
        return Collections.unmodifiableMap(state(owner).statics);
    }

    // ---- classes

    private boolean isEmulated(String name) {
        return classes.containsKey(name) || workspace.find(name) != null;
    }

    private ClassState state(String name) {
        ClassState known = classes.get(name);
        if (known != null) {
            return known;
        }
        Workspace.Location location = workspace.find(name);
        if (location == null || !location.entry().isReadable()) {
            throw new EmulationException("The code needs the class " + Names.dotted(name) + ", which is not in the workspace");
        }
        ClassState state = new ClassState(location.entry().node(ClassReader.SKIP_FRAMES));
        classes.put(name, state);
        return state;
    }

    private void initialize(String name) {
        if (!isEmulated(name)) {
            return;
        }
        ClassState state = state(name);
        if (state.initialized) {
            return;
        }
        state.initialized = true;
        if (state.node.superName != null) {
            initialize(state.node.superName);
        }
        MethodNode initializer = ClassNodes.method(state.node, "<clinit>", "()V");
        if (initializer == null) {
            return;
        }
        Deque<Frame> before = new ArrayDeque<>(frames);
        try {
            run(state.node, initializer, null, new Object[0]);
        } catch (EmulationException e) {
            if (executed > limits.instructions() || System.nanoTime() > deadline) {
                throw e;
            }
            // Decryption classes often do unrelated set-up as well. Whatever was ready before the refusal still counts.
            state.cutShort = true;
            frames.clear();
            frames.addAll(before);
        }
    }

    /** False when the static initializer did something the emulator refuses, so that some fields may not be set. */
    public boolean isFullyInitialized(String owner) {
        ClassState state = state(owner);
        return state.initialized && !state.cutShort;
    }

    static Object defaultValue(String desc) {
        return switch (desc.charAt(0)) {
            case 'I', 'Z', 'B', 'C', 'S' -> 0;
            case 'J' -> 0L;
            case 'F' -> 0f;
            case 'D' -> 0d;
            default -> null;
        };
    }

    // ---- exceptions

    /** Wraps an exception for the emulated code, with a stack trace of emulated frames. */
    EmulationException.Thrown thrown(Throwable exception) {
        exception.setStackTrace(stackTrace(null));
        return new EmulationException.Thrown(exception);
    }

    /** @param skipConstructorsOf leave out constructor frames of this exception and its parents, or null */
    private StackTraceElement[] stackTrace(EmuObject.Instance skipConstructorsOf) {
        List<StackTraceElement> elementsFound = new ArrayList<>();
        boolean skipping = skipConstructorsOf != null;
        for (Frame frame : frames) {
            if (skipping && frame.method.name.equals("<init>") && hierarchy.isSubtype(skipConstructorsOf.type(), frame.owner.name)) {
                continue;
            }
            skipping = false;
            elementsFound.add(new StackTraceElement(Names.dotted(frame.owner.name), frame.method.name, frame.owner.sourceFile, line(frame)));
        }
        return elementsFound.toArray(StackTraceElement[]::new);
    }

    private int line(Frame frame) {
        AbstractInsnNode[] code = prepare(frame.method).instructions();
        for (int i = Math.min(frame.position, code.length - 1); i >= 0; i--) {
            if (code[i] instanceof LineNumberNode line) {
                return line.line;
            }
        }
        return -1;
    }

    private Object requireNonNull(Object value) {
        if (value == null) {
            throw thrown(new NullPointerException());
        }
        return value;
    }

    // ---- running

    private Code prepare(MethodNode method) {
        return prepared.computeIfAbsent(method, key -> {
            AbstractInsnNode[] instructions = method.instructions.toArray();
            Map<LabelNode, Integer> labels = new IdentityHashMap<>();
            for (int i = 0; i < instructions.length; i++) {
                if (instructions[i] instanceof LabelNode label) {
                    labels.put(label, i);
                }
            }
            return new Code(instructions, labels, method.tryCatchBlocks == null ? List.of() : method.tryCatchBlocks);
        });
    }

    private Object run(ClassNode owner, MethodNode method, Object receiver, Object[] arguments) {
        if (method.instructions.size() == 0) {
            throw new EmulationException("The code calls " + Disassembler.method(owner.name, method.name, method.desc) + ", which has no bytecode");
        }
        if (frames.size() >= limits.depth()) {
            throw thrown(new StackOverflowError());
        }
        Frame frame = new Frame(owner, method);
        int slot = 0;
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            frame.locals[slot++] = receiver;
        }
        Type[] types = Type.getArgumentTypes(method.desc);
        for (int i = 0; i < types.length; i++) {
            frame.locals[slot] = arguments[i];
            slot += types[i].getSize();
        }
        frames.push(frame);
        Code code = prepare(method);
        while (true) {
            try {
                Object result = execute(frame, code);
                frames.pop();
                return result;
            } catch (EmulationException.Thrown e) {
                while (frames.peek() != frame) {
                    frames.pop();
                }
                int handler = findHandler(code, frame.position, e.value);
                if (handler < 0) {
                    if (e.origin == null) {
                        int line = line(frame);
                        e.origin = Names.dotted(owner.name) + "." + method.name + (line > 0 ? ", line " + line : "");
                    }
                    frames.pop();
                    throw e;
                }
                frame.top = 0;
                frame.push(e.value);
                frame.position = handler;
            }
        }
    }

    private int findHandler(Code code, int position, Object exception) {
        for (TryCatchBlockNode block : code.handlers()) {
            if (position >= code.labels().get(block.start) && position < code.labels().get(block.end)
                    && (block.type == null || isInstance(exception, block.type))) {
                return code.labels().get(block.handler);
            }
        }
        return -1;
    }

    private void record(Frame frame, AbstractInsnNode insn) {
        StringBuilder line = new StringBuilder(Names.simple(frame.owner.name)).append('.').append(frame.method.name).append("  ")
                .append(Disassembler.instruction(frame.owner, frame.method, insn)).append("    [");
        boolean first = true;
        for (int i = Math.max(0, frame.top - 6); i < frame.top; i++) {
            if (frame.stack[i] != SECOND_HALF) {
                line.append(first ? "" : ", ").append(Values.describe(frame.stack[i], 40));
                first = false;
            }
        }
        trace.add(line.append(']').toString());
    }

    private Object execute(Frame f, Code code) {
        AbstractInsnNode[] instructions = code.instructions();
        while (true) {
            if (f.position >= instructions.length) {
                throw new EmulationException("The method runs past its last instruction");
            }
            AbstractInsnNode insn = instructions[f.position];
            int opcode = insn.getOpcode();
            if (opcode < 0) {
                f.position++;
                continue;
            }
            if (++executed > limits.instructions()) {
                throw new EmulationException("Stopped after " + limits.instructions() + " instructions");
            }
            if ((executed & 0x3FF) == 0 && (System.nanoTime() > deadline || Thread.currentThread().isInterrupted())) {
                throw new EmulationException("Stopped after " + limits.millis() + " ms");
            }
            if (trace.size() < traceLimit) {
                record(f, insn);
            }
            int next = f.position + 1;
            switch (opcode) {
                case Opcodes.NOP, Opcodes.MONITORENTER, Opcodes.MONITOREXIT -> {
                    if (opcode != Opcodes.NOP) {
                        requireNonNull(f.pop());
                    }
                }
                case Opcodes.ACONST_NULL -> f.push(null);
                case Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2, Opcodes.ICONST_3, Opcodes.ICONST_4, Opcodes.ICONST_5 ->
                        f.push(opcode - Opcodes.ICONST_0);
                case Opcodes.LCONST_0, Opcodes.LCONST_1 -> f.pushWide((long) opcode - Opcodes.LCONST_0);
                case Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 -> f.push((float) opcode - Opcodes.FCONST_0);
                case Opcodes.DCONST_0, Opcodes.DCONST_1 -> f.pushWide((double) opcode - Opcodes.DCONST_0);
                case Opcodes.BIPUSH, Opcodes.SIPUSH -> f.push(((IntInsnNode) insn).operand);
                case Opcodes.LDC -> {
                    Object value = constant(((LdcInsnNode) insn).cst);
                    if (value instanceof Long || value instanceof Double) {
                        f.pushWide(value);
                    } else {
                        f.push(value);
                    }
                }
                case Opcodes.ILOAD, Opcodes.FLOAD, Opcodes.ALOAD -> f.push(f.locals[((VarInsnNode) insn).var]);
                case Opcodes.LLOAD, Opcodes.DLOAD -> f.pushWide(f.locals[((VarInsnNode) insn).var]);
                case Opcodes.ISTORE, Opcodes.FSTORE, Opcodes.ASTORE -> f.locals[((VarInsnNode) insn).var] = f.pop();
                case Opcodes.LSTORE, Opcodes.DSTORE -> f.locals[((VarInsnNode) insn).var] = f.popWide();
                case Opcodes.IALOAD, Opcodes.LALOAD, Opcodes.FALOAD, Opcodes.DALOAD, Opcodes.AALOAD, Opcodes.BALOAD, Opcodes.CALOAD, Opcodes.SALOAD ->
                        loadElement(f, opcode);
                case Opcodes.IASTORE, Opcodes.LASTORE, Opcodes.FASTORE, Opcodes.DASTORE, Opcodes.AASTORE, Opcodes.BASTORE, Opcodes.CASTORE, Opcodes.SASTORE ->
                        storeElement(f, opcode);
                case Opcodes.POP -> f.top--;
                case Opcodes.POP2 -> f.top -= 2;
                case Opcodes.DUP -> f.push(f.stack[f.top - 1]);
                case Opcodes.DUP_X1 -> insert(f, 1, 1);
                case Opcodes.DUP_X2 -> insert(f, 1, 2);
                case Opcodes.DUP2 -> insert(f, 2, 0);
                case Opcodes.DUP2_X1 -> insert(f, 2, 1);
                case Opcodes.DUP2_X2 -> insert(f, 2, 2);
                case Opcodes.SWAP -> {
                    Object a = f.pop();
                    Object b = f.pop();
                    f.push(a);
                    f.push(b);
                }
                case Opcodes.IINC -> {
                    IincInsnNode iinc = (IincInsnNode) insn;
                    f.locals[iinc.var] = (Integer) f.locals[iinc.var] + iinc.incr;
                }
                case Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFLT, Opcodes.IFGE, Opcodes.IFGT, Opcodes.IFLE -> {
                    if (compare(opcode - Opcodes.IFEQ, f.popInt(), 0)) {
                        next = code.labels().get(((JumpInsnNode) insn).label);
                    }
                }
                case Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPLT, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE -> {
                    int b = f.popInt();
                    int a = f.popInt();
                    if (compare(opcode - Opcodes.IF_ICMPEQ, a, b)) {
                        next = code.labels().get(((JumpInsnNode) insn).label);
                    }
                }
                case Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE -> {
                    boolean same = same(f.pop(), f.pop());
                    if (same == (opcode == Opcodes.IF_ACMPEQ)) {
                        next = code.labels().get(((JumpInsnNode) insn).label);
                    }
                }
                case Opcodes.IFNULL, Opcodes.IFNONNULL -> {
                    if ((f.pop() == null) == (opcode == Opcodes.IFNULL)) {
                        next = code.labels().get(((JumpInsnNode) insn).label);
                    }
                }
                case Opcodes.GOTO -> next = code.labels().get(((JumpInsnNode) insn).label);
                case Opcodes.JSR -> {
                    f.push(next);
                    next = code.labels().get(((JumpInsnNode) insn).label);
                }
                case Opcodes.RET -> next = (Integer) f.locals[((VarInsnNode) insn).var];
                case Opcodes.TABLESWITCH -> {
                    TableSwitchInsnNode table = (TableSwitchInsnNode) insn;
                    int key = f.popInt();
                    boolean inside = key >= table.min && key <= table.max;
                    next = code.labels().get(inside ? table.labels.get(key - table.min) : table.dflt);
                }
                case Opcodes.LOOKUPSWITCH -> {
                    LookupSwitchInsnNode lookup = (LookupSwitchInsnNode) insn;
                    int index = lookup.keys.indexOf(f.popInt());
                    next = code.labels().get(index >= 0 ? lookup.labels.get(index) : lookup.dflt);
                }
                case Opcodes.IRETURN, Opcodes.FRETURN, Opcodes.ARETURN -> {
                    return f.pop();
                }
                case Opcodes.LRETURN, Opcodes.DRETURN -> {
                    return f.popWide();
                }
                case Opcodes.RETURN -> {
                    return null;
                }
                case Opcodes.ATHROW -> throw new EmulationException.Thrown(requireNonNull(f.pop()));
                case Opcodes.GETSTATIC, Opcodes.PUTSTATIC, Opcodes.GETFIELD, Opcodes.PUTFIELD -> field(f, (FieldInsnNode) insn);
                case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC, Opcodes.INVOKEINTERFACE -> call(f, (MethodInsnNode) insn);
                case Opcodes.INVOKEDYNAMIC -> dynamic(f, (InvokeDynamicInsnNode) insn);
                case Opcodes.NEW -> {
                    String type = ((TypeInsnNode) insn).desc;
                    if (isEmulated(type)) {
                        initialize(type);
                        f.push(new EmuObject.Instance(type));
                    } else {
                        f.push(new Unfinished(type, new Object()));
                    }
                }
                case Opcodes.NEWARRAY -> f.push(newArray(Type.getType(primitiveDesc(((IntInsnNode) insn).operand)), f.popInt()));
                case Opcodes.ANEWARRAY -> f.push(newArray(Type.getObjectType(((TypeInsnNode) insn).desc), f.popInt()));
                case Opcodes.MULTIANEWARRAY -> {
                    MultiANewArrayInsnNode multi = (MultiANewArrayInsnNode) insn;
                    int[] sizes = new int[multi.dims];
                    for (int i = multi.dims - 1; i >= 0; i--) {
                        sizes[i] = f.popInt();
                    }
                    f.push(newArrays(multi.desc, sizes, 0));
                }
                case Opcodes.ARRAYLENGTH -> f.push(length(requireNonNull(f.pop())));
                case Opcodes.CHECKCAST -> {
                    Object value = f.stack[f.top - 1];
                    String type = ((TypeInsnNode) insn).desc;
                    if (value != null && !isInstance(value, type)) {
                        throw thrown(new ClassCastException(typeName(value) + " cannot be cast to " + Names.dotted(type)));
                    }
                }
                case Opcodes.INSTANCEOF -> {
                    Object value = f.pop();
                    f.push(value != null && isInstance(value, ((TypeInsnNode) insn).desc) ? 1 : 0);
                }
                default -> arithmetic(f, opcode);
            }
            f.position = next;
        }
    }

    private static boolean compare(int kind, int a, int b) {
        return switch (kind) {
            case 0 -> a == b;
            case 1 -> a != b;
            case 2 -> a < b;
            case 3 -> a >= b;
            case 4 -> a > b;
            default -> a <= b;
        };
    }

    private static boolean same(Object a, Object b) {
        if (a == b) {
            return true;
        }
        // Class objects are created on demand, but must compare as if there were only one.
        return a instanceof EmuObject.ClassValue && a.equals(b);
    }

    /** Copies the top {@code count} places to below the next {@code below} places. */
    private static void insert(Frame f, int count, int below) {
        int total = count + below;
        Object[] moved = new Object[total];
        System.arraycopy(f.stack, f.top - total, moved, 0, total);
        f.top -= total;
        System.arraycopy(moved, below, f.stack, f.top, count);
        f.top += count;
        System.arraycopy(moved, 0, f.stack, f.top, total);
        f.top += total;
    }

    private void arithmetic(Frame f, int opcode) {
        switch (opcode) {
            case Opcodes.INEG -> f.push(-f.popInt());
            case Opcodes.LNEG -> f.pushWide(-f.popLong());
            case Opcodes.FNEG -> f.push(-f.popFloat());
            case Opcodes.DNEG -> f.pushWide(-f.popDouble());
            case Opcodes.I2L -> f.pushWide((long) f.popInt());
            case Opcodes.I2F -> f.push((float) f.popInt());
            case Opcodes.I2D -> f.pushWide((double) f.popInt());
            case Opcodes.L2I -> f.push((int) f.popLong());
            case Opcodes.L2F -> f.push((float) f.popLong());
            case Opcodes.L2D -> f.pushWide((double) f.popLong());
            case Opcodes.F2I -> f.push((int) f.popFloat());
            case Opcodes.F2L -> f.pushWide((long) f.popFloat());
            case Opcodes.F2D -> f.pushWide((double) f.popFloat());
            case Opcodes.D2I -> f.push((int) f.popDouble());
            case Opcodes.D2L -> f.pushWide((long) f.popDouble());
            case Opcodes.D2F -> f.push((float) f.popDouble());
            case Opcodes.I2B -> f.push((int) (byte) f.popInt());
            case Opcodes.I2C -> f.push((int) (char) f.popInt());
            case Opcodes.I2S -> f.push((int) (short) f.popInt());
            case Opcodes.LSHL, Opcodes.LSHR, Opcodes.LUSHR -> {
                int distance = f.popInt();
                long value = f.popLong();
                f.pushWide(opcode == Opcodes.LSHL ? value << distance : opcode == Opcodes.LSHR ? value >> distance : value >>> distance);
            }
            case Opcodes.LCMP -> {
                long b = f.popLong();
                f.push(Long.compare(f.popLong(), b));
            }
            case Opcodes.FCMPL, Opcodes.FCMPG -> {
                float b = f.popFloat();
                float a = f.popFloat();
                f.push(Float.isNaN(a) || Float.isNaN(b) ? (opcode == Opcodes.FCMPL ? -1 : 1) : a < b ? -1 : a > b ? 1 : 0);
            }
            case Opcodes.DCMPL, Opcodes.DCMPG -> {
                double b = f.popDouble();
                double a = f.popDouble();
                f.push(Double.isNaN(a) || Double.isNaN(b) ? (opcode == Opcodes.DCMPL ? -1 : 1) : a < b ? -1 : a > b ? 1 : 0);
            }
            default -> binary(f, opcode);
        }
    }

    private void binary(Frame f, int opcode) {
        // From IADD to LXOR, opcodes cycle through int, long, float and double.
        boolean bitwise = opcode >= Opcodes.ISHL;
        int kind = bitwise ? (opcode - Opcodes.ISHL) % 2 : (opcode - Opcodes.IADD) % 4;
        switch (kind) {
            case 0 -> {
                int b = f.popInt();
                int a = f.popInt();
                if (b == 0 && (opcode == Opcodes.IDIV || opcode == Opcodes.IREM)) {
                    throw thrown(new ArithmeticException("/ by zero"));
                }
                f.push(switch (opcode) {
                    case Opcodes.IADD -> a + b;
                    case Opcodes.ISUB -> a - b;
                    case Opcodes.IMUL -> a * b;
                    case Opcodes.IDIV -> a / b;
                    case Opcodes.IREM -> a % b;
                    case Opcodes.ISHL -> a << b;
                    case Opcodes.ISHR -> a >> b;
                    case Opcodes.IUSHR -> a >>> b;
                    case Opcodes.IAND -> a & b;
                    case Opcodes.IOR -> a | b;
                    case Opcodes.IXOR -> a ^ b;
                    default -> throw new EmulationException("Unknown instruction " + opcode);
                });
            }
            case 1 -> {
                long b = f.popLong();
                long a = f.popLong();
                if (b == 0 && (opcode == Opcodes.LDIV || opcode == Opcodes.LREM)) {
                    throw thrown(new ArithmeticException("/ by zero"));
                }
                f.pushWide(switch (opcode) {
                    case Opcodes.LADD -> a + b;
                    case Opcodes.LSUB -> a - b;
                    case Opcodes.LMUL -> a * b;
                    case Opcodes.LDIV -> a / b;
                    case Opcodes.LREM -> a % b;
                    case Opcodes.LAND -> a & b;
                    case Opcodes.LOR -> a | b;
                    case Opcodes.LXOR -> a ^ b;
                    default -> throw new EmulationException("Unknown instruction " + opcode);
                });
            }
            case 2 -> {
                float b = f.popFloat();
                float a = f.popFloat();
                f.push(switch (opcode) {
                    case Opcodes.FADD -> a + b;
                    case Opcodes.FSUB -> a - b;
                    case Opcodes.FMUL -> a * b;
                    case Opcodes.FDIV -> a / b;
                    default -> a % b;
                });
            }
            default -> {
                double b = f.popDouble();
                double a = f.popDouble();
                f.pushWide(switch (opcode) {
                    case Opcodes.DADD -> a + b;
                    case Opcodes.DSUB -> a - b;
                    case Opcodes.DMUL -> a * b;
                    case Opcodes.DDIV -> a / b;
                    default -> a % b;
                });
            }
        }
    }

    // ---- arrays

    private static String primitiveDesc(int operand) {
        return switch (operand) {
            case Opcodes.T_BOOLEAN -> "Z";
            case Opcodes.T_CHAR -> "C";
            case Opcodes.T_FLOAT -> "F";
            case Opcodes.T_DOUBLE -> "D";
            case Opcodes.T_BYTE -> "B";
            case Opcodes.T_SHORT -> "S";
            case Opcodes.T_LONG -> "J";
            default -> "I";
        };
    }

    private Object newArray(Type element, int length) {
        if (length < 0) {
            throw thrown(new NegativeArraySizeException(String.valueOf(length)));
        }
        elements += length;
        if (elements > limits.elements()) {
            throw new EmulationException("The code creates arrays with more than " + limits.elements() + " elements");
        }
        return Platform.newArray(element.getDescriptor(), length);
    }

    private Object newArrays(String desc, int[] sizes, int level) {
        Object array = newArray(Type.getType(desc.substring(1)), sizes[level]);
        if (level + 1 < sizes.length) {
            for (int i = 0; i < sizes[level]; i++) {
                setElement(array, i, newArrays(desc.substring(1), sizes, level + 1));
            }
        }
        return array;
    }

    private static int length(Object array) {
        return array instanceof EmuObject.Array emulated ? emulated.values().length : Array.getLength(array);
    }

    private static Object getElement(Object array, int index) {
        return array instanceof EmuObject.Array emulated ? emulated.values()[index] : ((Object[]) array)[index];
    }

    private void setElement(Object array, int index, Object value) {
        if (array instanceof EmuObject.Array emulated) {
            emulated.values()[index] = value;
            return;
        }
        try {
            ((Object[]) array)[index] = value;
        } catch (ArrayStoreException e) {
            if (value instanceof EmuObject) {
                throw new EmulationException("The code stores a " + typeName(value) + " in a platform array");
            }
            throw thrown(new ArrayStoreException(typeName(value)));
        }
    }

    private void checkIndex(Object array, int index) {
        int length = length(requireNonNull(array));
        if (index < 0 || index >= length) {
            throw thrown(new ArrayIndexOutOfBoundsException("Index " + index + " out of bounds for length " + length));
        }
    }

    private void loadElement(Frame f, int opcode) {
        int index = f.popInt();
        Object array = f.pop();
        checkIndex(array, index);
        switch (opcode) {
            case Opcodes.IALOAD -> f.push(((int[]) array)[index]);
            case Opcodes.LALOAD -> f.pushWide(((long[]) array)[index]);
            case Opcodes.FALOAD -> f.push(((float[]) array)[index]);
            case Opcodes.DALOAD -> f.pushWide(((double[]) array)[index]);
            case Opcodes.BALOAD -> f.push(array instanceof boolean[] flags ? (flags[index] ? 1 : 0) : (int) ((byte[]) array)[index]);
            case Opcodes.CALOAD -> f.push((int) ((char[]) array)[index]);
            case Opcodes.SALOAD -> f.push((int) ((short[]) array)[index]);
            default -> f.push(getElement(array, index));
        }
    }

    private void storeElement(Frame f, int opcode) {
        Object value = opcode == Opcodes.LASTORE || opcode == Opcodes.DASTORE ? f.popWide() : f.pop();
        int index = f.popInt();
        Object array = f.pop();
        checkIndex(array, index);
        switch (opcode) {
            case Opcodes.IASTORE -> ((int[]) array)[index] = (Integer) value;
            case Opcodes.LASTORE -> ((long[]) array)[index] = (Long) value;
            case Opcodes.FASTORE -> ((float[]) array)[index] = (Float) value;
            case Opcodes.DASTORE -> ((double[]) array)[index] = (Double) value;
            case Opcodes.BASTORE -> {
                if (array instanceof boolean[] flags) {
                    flags[index] = ((Integer) value & 1) != 0;
                } else {
                    ((byte[]) array)[index] = ((Integer) value).byteValue();
                }
            }
            case Opcodes.CASTORE -> ((char[]) array)[index] = (char) ((Integer) value).intValue();
            case Opcodes.SASTORE -> ((short[]) array)[index] = ((Integer) value).shortValue();
            default -> setElement(array, index, value);
        }
    }

    // ---- types

    private static String typeName(Object value) {
        return value instanceof EmuObject emulated ? Names.dotted(emulated.type()) : value.getClass().getName();
    }

    boolean isInstance(Object value, String type) {
        if (type.equals(Hierarchy.OBJECT)) {
            return true;
        }
        if (value instanceof EmuObject.Array array) {
            if (!type.startsWith("[")) {
                return type.equals("java/lang/Cloneable") || type.equals("java/io/Serializable");
            }
            String wanted = type.substring(1);
            return wanted.equals(array.elementDesc()) || wanted.startsWith("L") && array.elementDesc().startsWith("L")
                    && hierarchy.isSubtype(array.elementDesc().substring(1, array.elementDesc().length() - 1), wanted.substring(1, wanted.length() - 1));
        }
        if (value instanceof EmuObject emulated) {
            return !type.startsWith("[") && hierarchy.isSubtype(emulated.type(), type);
        }
        if (value instanceof Unfinished) {
            return true;
        }
        if (isEmulated(type)) {
            return false;
        }
        Class<?> real = type.startsWith("[") ? Platform.realClass(type) : Platform.load(type);
        return real != null && real.isInstance(value);
    }

    private Object classValue(Type type) {
        if (type.getSort() == Type.OBJECT && isEmulated(type.getInternalName())) {
            return new EmuObject.ClassValue(type.getInternalName());
        }
        Class<?> real = Platform.realClass(type.getDescriptor());
        return real != null ? real : new EmuObject.ClassValue(type.getSort() == Type.ARRAY ? type.getDescriptor() : type.getInternalName());
    }

    private Object constant(Object value) {
        return switch (value) {
            case Type type when type.getSort() == Type.METHOD -> new EmuObject.MethodTypeValue(type.getDescriptor());
            case Type type -> classValue(type);
            case Handle handle -> function(handle, "java/lang/invoke/MethodHandle", "invokeExact", new Object[0]);
            case ConstantDynamic dynamic -> throw new EmulationException("The code uses the dynamic constant " + dynamic.getName());
            default -> value;
        };
    }

    private static EmuObject.Function function(Handle handle, String type, String method, Object[] captured) {
        return new EmuObject.Function(type, method, handle.getTag(), handle.getOwner(), handle.getName(), handle.getDesc(), captured);
    }

    // ---- fields

    private void field(Frame f, FieldInsnNode insn) {
        Type type = Type.getType(insn.desc);
        boolean isStatic = insn.getOpcode() == Opcodes.GETSTATIC || insn.getOpcode() == Opcodes.PUTSTATIC;
        boolean isPut = insn.getOpcode() == Opcodes.PUTSTATIC || insn.getOpcode() == Opcodes.PUTFIELD;
        Object value = isPut ? narrow(f.popTyped(type), type) : null;
        if (isStatic) {
            Hierarchy.Declaration declaration = isEmulated(insn.owner) ? hierarchy.findField(insn.owner, insn.name, insn.desc) : null;
            String owner = declaration == null ? insn.owner : declaration.owner().name();
            if (!isEmulated(owner)) {
                if (isPut) {
                    throw new EmulationException("The code writes " + Disassembler.field(insn.owner, insn.name, insn.desc));
                }
                f.pushTyped(platform.staticField(owner, insn.name, insn.desc), type);
                return;
            }
            initialize(owner);
            Map<String, Object> statics = state(owner).statics;
            if (isPut) {
                statics.put(insn.name + ' ' + insn.desc, value);
            } else {
                f.pushTyped(statics.containsKey(insn.name + ' ' + insn.desc) ? statics.get(insn.name + ' ' + insn.desc) : defaultValue(insn.desc), type);
            }
            return;
        }
        Object target = requireNonNull(f.pop());
        if (!(target instanceof EmuObject.Instance instance)) {
            throw new EmulationException("The code accesses " + Disassembler.field(insn.owner, insn.name, insn.desc) + " directly");
        }
        Hierarchy.Declaration declaration = hierarchy.findField(insn.owner, insn.name, insn.desc);
        String key = (declaration == null ? insn.owner : declaration.owner().name()) + '.' + insn.name;
        if (isPut) {
            instance.fields.put(key, value);
        } else {
            f.pushTyped(instance.fields.containsKey(key) ? instance.fields.get(key) : defaultValue(insn.desc), type);
        }
    }

    /** Storing an int in a smaller type cuts it off. */
    private static Object narrow(Object value, Type type) {
        if (!(value instanceof Integer number)) {
            return value;
        }
        return switch (type.getSort()) {
            case Type.BOOLEAN -> number & 1;
            case Type.BYTE -> (int) number.byteValue();
            case Type.SHORT -> (int) number.shortValue();
            case Type.CHAR -> (int) (char) number.intValue();
            default -> value;
        };
    }

    // ---- calls

    private void call(Frame f, MethodInsnNode insn) {
        Type[] types = Type.getArgumentTypes(insn.desc);
        Object[] arguments = new Object[types.length];
        for (int i = types.length - 1; i >= 0; i--) {
            arguments[i] = f.popTyped(types[i]);
        }
        Object result;
        if (insn.getOpcode() == Opcodes.INVOKESTATIC) {
            result = invokeStatic(insn.owner, insn.name, insn.desc, arguments);
        } else {
            Object receiver = requireNonNull(f.pop());
            if (insn.name.equals("<init>")) {
                if (receiver instanceof Unfinished) {
                    f.replace(receiver, construct(insn.owner, insn.desc, arguments));
                } else {
                    initializeInstance((EmuObject.Instance) receiver, insn.owner, insn.desc, arguments);
                }
                return;
            }
            result = insn.getOpcode() == Opcodes.INVOKESPECIAL ? invokeExact(insn.owner, insn.name, insn.desc, receiver, arguments)
                    : invokeVirtual(insn.owner, insn.name, insn.desc, receiver, arguments);
        }
        f.pushTyped(result, Type.getReturnType(insn.desc));
    }

    private Object construct(String type, String desc, Object[] arguments) {
        if (type.equals("java/lang/invoke/ConstantCallSite") || type.equals("java/lang/invoke/MutableCallSite") || type.equals("java/lang/invoke/VolatileCallSite")) {
            return new EmuObject.CallSite(arguments[0] instanceof EmuObject.Function target ? target : null);
        }
        Object created = platform.construct(type, desc, arguments);
        if (created instanceof Throwable exception) {
            exception.setStackTrace(stackTrace(null));
        }
        return created;
    }

    /** Creates an instance of any class and runs its constructor. */
    private Object create(String type, String desc, Object[] arguments) {
        if (!isEmulated(type)) {
            return construct(type, desc, arguments);
        }
        initialize(type);
        EmuObject.Instance instance = new EmuObject.Instance(type);
        initializeInstance(instance, type, desc, arguments);
        return instance;
    }

    private void initializeInstance(EmuObject.Instance instance, String owner, String desc, Object[] arguments) {
        if (isEmulated(owner)) {
            MethodNode constructor = ClassNodes.method(state(owner).node, "<init>", desc);
            if (constructor == null) {
                throw new EmulationException("There is no constructor " + Disassembler.method(owner, "<init>", desc));
            }
            run(state(owner).node, constructor, instance, arguments);
            return;
        }
        switch (owner) {
            case "java/lang/Object", "java/lang/Record", "java/lang/Thread", "java/util/TimerTask" -> {
            }
            case "java/lang/Enum" -> {
                instance.fields.put(ENUM_NAME, arguments[0]);
                instance.fields.put(ENUM_ORDINAL, arguments[1]);
            }
            default -> {
                if (!hierarchy.isSubtype(owner, "java/lang/Throwable")) {
                    throw new EmulationException(Names.dotted(instance.type()) + " extends " + Names.dotted(owner) + ", which the emulator does not imitate");
                }
                for (Object argument : arguments) {
                    if (argument instanceof String text) {
                        instance.message = text;
                    } else if (argument instanceof Throwable || argument instanceof EmuObject.Instance) {
                        instance.cause = argument;
                    }
                }
                instance.trace = stackTrace(instance);
            }
        }
    }

    Object invokeStatic(String owner, String name, String desc, Object[] arguments) {
        Object handled = staticIntrinsic(owner, name, desc, arguments);
        if (handled != NOT_HANDLED) {
            return handled;
        }
        if (!isEmulated(owner)) {
            return platform.call(owner, name, desc, null, arguments);
        }
        Hierarchy.Declaration declaration = hierarchy.findMethod(owner, name, desc);
        String actual = declaration == null ? owner : declaration.owner().name();
        initialize(actual);
        MethodNode method = ClassNodes.method(state(actual).node, name, desc);
        if (method == null) {
            throw new EmulationException("There is no method " + Disassembler.method(owner, name, desc));
        }
        return narrow(run(state(actual).node, method, null, arguments), Type.getReturnType(desc));
    }

    /** Calls a method on the class named in the instruction, as {@code super.x()} and private calls do. */
    private Object invokeExact(String owner, String name, String desc, Object receiver, Object[] arguments) {
        for (String type = owner; type != null; type = hierarchy.superOf(type)) {
            if (isEmulated(type)) {
                MethodNode method = ClassNodes.method(state(type).node, name, desc);
                if (method != null) {
                    return narrow(run(state(type).node, method, receiver, arguments), Type.getReturnType(desc));
                }
            } else {
                break;
            }
        }
        return builtIn(owner, name, desc, receiver, arguments);
    }

    Object invokeVirtual(String owner, String name, String desc, Object receiver, Object[] arguments) {
        if (receiver instanceof EmuObject.Function function) {
            Object handled = handleIntrinsic(function, name, desc, arguments);
            if (handled != NOT_HANDLED) {
                return handled;
            }
            if (name.equals(function.method())) {
                return invokeFunction(function, desc, arguments);
            }
        }
        if (receiver instanceof EmuObject.Instance || receiver instanceof EmuObject.Function) {
            String type = ((EmuObject) receiver).type();
            MethodNode method = null;
            String found = null;
            for (String current = type; current != null && isEmulated(current) && method == null; current = hierarchy.superOf(current)) {
                method = ClassNodes.method(state(current).node, name, desc);
                found = current;
            }
            if (method == null || method.instructions.size() == 0) {
                // Default methods live in interfaces.
                for (String ancestor : hierarchy.ancestors(type)) {
                    if (isEmulated(ancestor)) {
                        MethodNode candidate = ClassNodes.method(state(ancestor).node, name, desc);
                        if (candidate != null && candidate.instructions.size() > 0) {
                            method = candidate;
                            found = ancestor;
                            break;
                        }
                    }
                }
            }
            if (method != null && method.instructions.size() > 0) {
                return narrow(run(state(found).node, method, receiver, arguments), Type.getReturnType(desc));
            }
        }
        return builtIn(owner, name, desc, receiver, arguments);
    }

    /** Methods every object has, and calls into the platform. */
    private Object builtIn(String owner, String name, String desc, Object receiver, Object[] arguments) {
        Object handled = instanceIntrinsic(owner, name, desc, receiver, arguments);
        if (handled != NOT_HANDLED) {
            return handled;
        }
        String target = owner;
        if (receiver instanceof EmuObject.Instance && isEmulated(owner)) {
            Hierarchy.Declaration declaration = hierarchy.findMethod(owner, name, desc);
            target = declaration == null ? owner : declaration.owner().name();
        }
        if (isEmulated(target)) {
            throw new EmulationException("The code calls " + Disassembler.method(target, name, desc) + ", which has no bytecode");
        }
        return platform.call(target, name, desc, receiver, arguments);
    }

    // ---- lambdas and method handles

    /** Calls what a lambda or handle points at, converting between primitives and their wrappers where needed. */
    private Object invokeFunction(EmuObject.Function function, String calledAs, Object[] arguments) {
        Object[] all = new Object[function.captured().length + arguments.length];
        System.arraycopy(function.captured(), 0, all, 0, function.captured().length);
        System.arraycopy(arguments, 0, all, function.captured().length, arguments.length);
        int kind = function.kind();
        Object result;
        Type returned;
        if (kind <= Opcodes.H_PUTSTATIC) {
            Type type = Type.getType(function.desc());
            boolean isStatic = kind == Opcodes.H_GETSTATIC || kind == Opcodes.H_PUTSTATIC;
            boolean isGet = kind == Opcodes.H_GETFIELD || kind == Opcodes.H_GETSTATIC;
            // Field access works on a frame, so give it one with just the operands.
            Frame temporary = new Frame(frames.peek().owner, new MethodNode(Opcodes.ASM9, 0, "handle", "()V", null, null));
            if (!isStatic) {
                temporary.push(all[0]);
            }
            if (!isGet) {
                temporary.pushTyped(all[all.length - 1], type);
            }
            int opcode = isStatic ? (isGet ? Opcodes.GETSTATIC : Opcodes.PUTSTATIC) : isGet ? Opcodes.GETFIELD : Opcodes.PUTFIELD;
            field(temporary, new FieldInsnNode(opcode, function.owner(), function.name(), function.desc()));
            result = isGet ? temporary.popTyped(type) : null;
            returned = isGet ? type : Type.VOID_TYPE;
        } else {
            Type[] types = Type.getArgumentTypes(function.desc());
            boolean isStatic = kind == Opcodes.H_INVOKESTATIC || kind == Opcodes.H_NEWINVOKESPECIAL;
            Object receiver = isStatic ? null : requireNonNull(all[0]);
            Object[] values = new Object[types.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = Values.unbox(all[i + (isStatic ? 0 : 1)], types[i]);
            }
            returned = Type.getReturnType(function.desc());
            switch (kind) {
                case Opcodes.H_INVOKESTATIC -> result = invokeStatic(function.owner(), function.name(), function.desc(), values);
                case Opcodes.H_NEWINVOKESPECIAL -> {
                    result = create(function.owner(), function.desc(), values);
                    returned = Type.getObjectType(function.owner());
                }
                case Opcodes.H_INVOKESPECIAL -> result = invokeExact(function.owner(), function.name(), function.desc(), receiver, values);
                default -> result = invokeVirtual(function.owner(), function.name(), function.desc(), receiver, values);
            }
        }
        Type wanted = Type.getReturnType(calledAs);
        return wanted.getSort() < Type.ARRAY ? Values.unbox(result, wanted) : Values.box(result, returned);
    }

    private void dynamic(Frame f, InvokeDynamicInsnNode insn) {
        Type[] types = Type.getArgumentTypes(insn.desc);
        Object[] arguments = new Object[types.length];
        for (int i = types.length - 1; i >= 0; i--) {
            arguments[i] = f.popTyped(types[i]);
        }
        Type returned = Type.getReturnType(insn.desc);
        Object result = switch (insn.bsm.getOwner()) {
            case "java/lang/invoke/LambdaMetafactory" -> function((Handle) insn.bsmArgs[1], returned.getInternalName(), insn.name, arguments);
            case "java/lang/invoke/StringConcatFactory" -> concatenate(insn, types, arguments);
            case "java/lang/runtime/ObjectMethods" -> recordMethod(insn, arguments);
            default -> linkAndCall(f, insn, arguments);
        };
        f.pushTyped(result, returned);
    }

    /** Runs the program's own bootstrap method, the way the JVM would the first time. */
    private Object linkAndCall(Frame f, InvokeDynamicInsnNode insn, Object[] arguments) {
        EmuObject.CallSite site = callSite(f.owner.name, insn);
        if (site.target == null) {
            throw new EmulationException("The call site for " + insn.name + " has no target");
        }
        return invokeFunction(site.target, insn.desc, arguments);
    }

    private EmuObject.CallSite callSite(String caller, InvokeDynamicInsnNode insn) {
        EmuObject.CallSite site = callSites.get(insn);
        if (site == null) {
            if (!isEmulated(insn.bsm.getOwner())) {
                throw new EmulationException("The code links a call through " + Disassembler.method(insn.bsm.getOwner(), insn.bsm.getName(), insn.bsm.getDesc()));
            }
            List<Object> values = new ArrayList<>(List.of(new EmuObject.Lookup(caller), insn.name, new EmuObject.MethodTypeValue(insn.desc)));
            for (Object argument : insn.bsmArgs) {
                values.add(constant(argument));
            }
            Type[] wanted = Type.getArgumentTypes(insn.bsm.getDesc());
            boolean collects = wanted.length > 0 && wanted[wanted.length - 1].getDescriptor().equals("[Ljava/lang/Object;")
                    && (values.size() != wanted.length || !(values.get(values.size() - 1) instanceof Object[]));
            if (collects) {
                List<Object> rest = new ArrayList<>(values.subList(wanted.length - 1, values.size()));
                values = new ArrayList<>(values.subList(0, wanted.length - 1));
                values.add(rest.toArray());
            }
            Object linked = invokeStatic(insn.bsm.getOwner(), insn.bsm.getName(), insn.bsm.getDesc(), values.toArray());
            if (!(linked instanceof EmuObject.CallSite created)) {
                throw new EmulationException("The bootstrap method " + insn.bsm.getName() + " did not produce a call site");
            }
            site = created;
            callSites.put(insn, site);
        }
        return site;
    }

    private String concatenate(InvokeDynamicInsnNode insn, Type[] types, Object[] arguments) {
        StringBuilder text = new StringBuilder();
        if (!insn.bsm.getName().equals("makeConcatWithConstants")) {
            for (int i = 0; i < arguments.length; i++) {
                text.append(stringOf(arguments[i], types[i]));
            }
            return text.toString();
        }
        int argument = 0;
        int constant = 1;
        for (char c : ((String) insn.bsmArgs[0]).toCharArray()) {
            if (c == 1) {
                text.append(stringOf(arguments[argument], types[argument]));
                argument++;
            } else if (c == 2) {
                text.append(insn.bsmArgs[constant++]);
            } else {
                text.append(c);
            }
        }
        return text.toString();
    }

    private String stringOf(Object value, Type type) {
        if (value instanceof Integer number && type.getSort() < Type.ARRAY) {
            return type.getSort() == Type.BOOLEAN ? String.valueOf(number != 0) : type.getSort() == Type.CHAR ? String.valueOf((char) number.intValue()) : number.toString();
        }
        if (value instanceof EmuObject.Instance) {
            return (String) invokeVirtual(Hierarchy.OBJECT, "toString", "()Ljava/lang/String;", value, new Object[0]);
        }
        return String.valueOf(value);
    }

    private Object recordMethod(InvokeDynamicInsnNode insn, Object[] arguments) {
        EmuObject.Instance self = (EmuObject.Instance) arguments[0];
        String[] names = ((String) insn.bsmArgs[1]).split(";");
        List<Object> values = new ArrayList<>();
        List<Type> types = new ArrayList<>();
        for (int i = 2; i < insn.bsmArgs.length; i++) {
            Handle getter = (Handle) insn.bsmArgs[i];
            types.add(Type.getType(getter.getDesc()));
            Object value = self.fields.get(getter.getOwner() + '.' + getter.getName());
            values.add(value == null ? defaultValue(getter.getDesc()) : value);
        }
        switch (insn.name) {
            case "toString" -> {
                String simple = Names.simple(self.type());
                StringBuilder text = new StringBuilder(simple.substring(simple.lastIndexOf('$') + 1)).append('[');
                for (int i = 0; i < values.size(); i++) {
                    text.append(i == 0 ? "" : ", ").append(names[i]).append('=').append(stringOf(values.get(i), types.get(i)));
                }
                return text.append(']').toString();
            }
            case "equals" -> {
                if (!(arguments[1] instanceof EmuObject.Instance other) || !other.type().equals(self.type())) {
                    return 0;
                }
                for (int i = 2; i < insn.bsmArgs.length; i++) {
                    Handle getter = (Handle) insn.bsmArgs[i];
                    if (!equal(self.fields.get(getter.getOwner() + '.' + getter.getName()), other.fields.get(getter.getOwner() + '.' + getter.getName()))) {
                        return 0;
                    }
                }
                return 1;
            }
            default -> {
                int hash = 0;
                for (Object value : values) {
                    hash = hash * 31 + (value == null ? 0 : hash(value));
                }
                return hash;
            }
        }
    }

    private boolean equal(Object a, Object b) {
        if (a instanceof EmuObject.Instance) {
            return ((Integer) invokeVirtual(Hierarchy.OBJECT, "equals", "(Ljava/lang/Object;)Z", a, new Object[] {b})) != 0;
        }
        return a == null ? b == null : a.equals(b);
    }

    private int hash(Object value) {
        return value instanceof EmuObject.Instance ? (Integer) invokeVirtual(Hierarchy.OBJECT, "hashCode", "()I", value, new Object[0]) : value.hashCode();
    }

    /** Methods of MethodHandle itself. */
    private Object handleIntrinsic(EmuObject.Function function, String name, String desc, Object[] arguments) {
        if (!function.type().equals("java/lang/invoke/MethodHandle")) {
            return NOT_HANDLED;
        }
        return switch (name) {
            case "invoke", "invokeExact" -> invokeFunction(function, desc, arguments);
            case "invokeWithArguments" -> {
                Object[] values = arguments[0] instanceof Object[] array ? array : ((List<?>) arguments[0]).toArray();
                yield invokeFunction(function, "()Ljava/lang/Object;", values);
            }
            case "asType", "asFixedArity" -> function;
            case "bindTo" -> bind(function, arguments[0]);
            default -> throw new EmulationException("The code uses MethodHandle." + name + ", which the emulator does not imitate");
        };
    }

    private static EmuObject.Function bind(EmuObject.Function function, Object... values) {
        Object[] captured = new Object[function.captured().length + values.length];
        System.arraycopy(function.captured(), 0, captured, 0, function.captured().length);
        System.arraycopy(values, 0, captured, function.captured().length, values.length);
        return new EmuObject.Function(function.type(), function.method(), function.kind(), function.owner(), function.name(), function.desc(), captured);
    }

    // ---- platform methods with an emulated meaning

    private String property(String name, String fallback) {
        boolean known = imaginaryComputer || name.endsWith(".separator");
        return known ? PROPERTIES.getOrDefault(name, fallback) : fallback;
    }

    private Object staticIntrinsic(String owner, String name, String desc, Object[] a) {
        switch (owner) {
            case "java/lang/System":
                return switch (name) {
                    case "arraycopy" -> {
                        copyArray(a[0], (Integer) a[1], a[2], (Integer) a[3], (Integer) a[4]);
                        yield null;
                    }
                    case "currentTimeMillis" -> System.currentTimeMillis();
                    case "nanoTime" -> System.nanoTime();
                    case "identityHashCode" -> System.identityHashCode(a[0]);
                    case "lineSeparator" -> "\n";
                    case "getProperty" -> property(String.valueOf(a[0]), a.length > 1 ? (String) a[1] : null);
                    case "getenv", "getSecurityManager" -> null;
                    case "gc" -> null;
                    case "exit" -> throw new EmulationException("The code tried to end the program with exit code " + a[0]);
                    default -> NOT_HANDLED;
                };
            case "java/lang/Thread":
                return switch (name) {
                    case "currentThread" -> EmuObject.ThreadValue.CURRENT;
                    case "sleep", "yield", "onSpinWait" -> null;
                    case "interrupted" -> 0;
                    default -> NOT_HANDLED;
                };
            case "java/lang/Class":
                return name.equals("forName") ? forName((String) requireNonNull(a[0])) : NOT_HANDLED;
            case "java/lang/String":
                // The only String methods that call back into their arguments.
                return name.equals("valueOf") && desc.equals("(Ljava/lang/Object;)Ljava/lang/String;") && a[0] instanceof EmuObject.Instance
                        ? stringOf(a[0], Type.getObjectType(Hierarchy.OBJECT)) : NOT_HANDLED;
            case "java/util/Objects":
                if (a.length > 0 && a[0] instanceof EmuObject) {
                    return switch (name) {
                        case "requireNonNull" -> a[0];
                        case "toString" -> stringOf(a[0], Type.getObjectType(Hierarchy.OBJECT));
                        case "hashCode" -> hash(a[0]);
                        case "equals" -> equal(a[0], a[1]) ? 1 : 0;
                        default -> NOT_HANDLED;
                    };
                }
                return NOT_HANDLED;
            case "java/lang/Enum":
                return name.equals("valueOf") ? enumConstant(a[0], (String) a[1]) : NOT_HANDLED;
            case "java/util/Arrays":
                return name.equals("copyOf") && a[0] instanceof EmuObject.Array array
                        ? new EmuObject.Array(array.elementDesc(), Arrays.copyOf(array.values(), (Integer) a[1])) : NOT_HANDLED;
            case "java/lang/invoke/MethodHandles":
                return switch (name) {
                    case "lookup", "publicLookup" -> new EmuObject.Lookup(frames.isEmpty() ? Hierarchy.OBJECT : frames.peek().owner.name);
                    case "privateLookupIn" -> new EmuObject.Lookup(((EmuObject.ClassValue) a[0]).name());
                    case "insertArguments" -> {
                        if ((Integer) a[1] != ((EmuObject.Function) a[0]).captured().length && (Integer) a[1] != 0) {
                            throw new EmulationException("The code binds handle arguments out of order");
                        }
                        yield bind((EmuObject.Function) a[0], (Object[]) a[2]);
                    }
                    default -> NOT_HANDLED;
                };
            case "java/lang/invoke/MethodType":
                return switch (name) {
                    case "fromMethodDescriptorString" -> new EmuObject.MethodTypeValue((String) a[0]);
                    case "methodType" -> methodType(a);
                    default -> NOT_HANDLED;
                };
            default:
                return NOT_HANDLED;
        }
    }

    private Object methodType(Object[] a) {
        StringBuilder desc = new StringBuilder("(");
        for (int i = 1; i < a.length; i++) {
            Object[] group = a[i] instanceof Object[] array ? array : new Object[] {a[i]};
            for (Object type : group) {
                desc.append(descriptorOf(type));
            }
        }
        return new EmuObject.MethodTypeValue(desc.append(')').append(descriptorOf(a[0])).toString());
    }

    private static String descriptorOf(Object type) {
        return type instanceof EmuObject.ClassValue emulated ? (emulated.name().startsWith("[") ? emulated.name() : "L" + emulated.name() + ";") : Type.getDescriptor((Class<?>) type);
    }

    private Object forName(String name) {
        String internal = name.replace('.', '/');
        if (isEmulated(internal)) {
            initialize(internal);
            return new EmuObject.ClassValue(internal);
        }
        if (Platform.isTrusted(internal)) {
            return Platform.load(internal);
        }
        throw thrown(new ClassNotFoundException(name));
    }

    private Object enumConstant(Object type, String name) {
        String owner = ((EmuObject.ClassValue) requireNonNull(type)).name();
        initialize(owner);
        for (Object value : state(owner).statics.values()) {
            if (value instanceof EmuObject.Instance constant && name.equals(constant.fields.get(ENUM_NAME))) {
                return constant;
            }
        }
        throw thrown(new IllegalArgumentException("No enum constant " + Names.dotted(owner) + "." + name));
    }

    private void copyArray(Object from, int fromIndex, Object to, int toIndex, int count) {
        requireNonNull(from);
        requireNonNull(to);
        if (fromIndex < 0 || toIndex < 0 || count < 0 || fromIndex + count > length(from) || toIndex + count > length(to)) {
            throw thrown(new ArrayIndexOutOfBoundsException("arraycopy: last index is out of bounds"));
        }
        Object source = from instanceof EmuObject.Array array ? array.values() : from;
        Object target = to instanceof EmuObject.Array array ? array.values() : to;
        try {
            System.arraycopy(source, fromIndex, target, toIndex, count);
        } catch (ArrayStoreException e) {
            throw thrown(new ArrayStoreException(e.getMessage()));
        }
    }

    private Object instanceIntrinsic(String owner, String name, String desc, Object self, Object[] a) {
        if (name.equals("getClass") && a.length == 0) {
            return self instanceof EmuObject.Array array ? new EmuObject.ClassValue(array.type())
                    : self instanceof EmuObject emulated ? classValue(Type.getObjectType(emulated.type())) : self.getClass();
        }
        if (name.equals("clone") && a.length == 0) {
            if (self instanceof EmuObject.Array array) {
                return new EmuObject.Array(array.elementDesc(), array.values().clone());
            }
            if (self.getClass().isArray()) {
                int length = Array.getLength(self);
                Object copy = Array.newInstance(self.getClass().getComponentType(), length);
                System.arraycopy(self, 0, copy, 0, length);
                return copy;
            }
        }
        if (self instanceof StringBuilder builder && name.equals("append") && a.length == 1 && a[0] instanceof EmuObject.Instance) {
            return builder.append(stringOf(a[0], Type.getObjectType(Hierarchy.OBJECT)));
        }
        if (self instanceof Throwable exception && name.equals("printStackTrace")) {
            output.println(exception);
            return null;
        }
        return switch (self) {
            case EmuObject.ThreadValue thread -> threadMethod(name);
            case EmuObject.ClassValue type -> classMethod(type, name, a);
            case Class<?> type -> realClassMethod(type, name, a);
            case EmuObject.CallSite site -> switch (name) {
                case "setTarget" -> {
                    site.target = (EmuObject.Function) a[0];
                    yield null;
                }
                case "getTarget", "dynamicInvoker" -> site.target;
                default -> NOT_HANDLED;
            };
            case EmuObject.Lookup lookup -> lookupMethod(lookup, name, a);
            case EmuObject.MethodTypeValue type -> switch (name) {
                case "toMethodDescriptorString", "descriptorString", "toString" -> type.desc();
                case "parameterCount" -> Type.getArgumentTypes(type.desc()).length;
                case "returnType" -> classValue(Type.getReturnType(type.desc()));
                case "parameterType" -> classValue(Type.getArgumentTypes(type.desc())[(Integer) a[0]]);
                default -> NOT_HANDLED;
            };
            case EmuObject.Instance instance -> instanceMethod(instance, name, desc, a);
            default -> NOT_HANDLED;
        };
    }

    private Object threadMethod(String name) {
        return switch (name) {
            case "getStackTrace" -> {
                StackTraceElement[] emulated = stackTrace(null);
                StackTraceElement[] full = new StackTraceElement[emulated.length + 1];
                full[0] = new StackTraceElement("java.lang.Thread", "getStackTrace", "Thread.java", 1559);
                System.arraycopy(emulated, 0, full, 1, emulated.length);
                yield full;
            }
            case "getName" -> "main";
            case "getId", "threadId" -> 1L;
            case "getContextClassLoader", "interrupt" -> null;
            case "isInterrupted" -> 0;
            default -> NOT_HANDLED;
        };
    }

    private Object classMethod(EmuObject.ClassValue type, String name, Object[] a) {
        String simple = Names.simple(type.name());
        return switch (name) {
            case "getName", "getTypeName", "getCanonicalName" -> Names.dotted(type.name());
            case "getSimpleName" -> simple.substring(simple.lastIndexOf('$') + 1);
            case "getPackageName" -> Names.dotted(Names.packageOf(type.name()));
            case "toString" -> type.toString();
            case "hashCode" -> type.name().hashCode();
            case "equals" -> type.equals(a[0]) ? 1 : 0;
            case "desiredAssertionStatus", "isArray", "isPrimitive" -> 0;
            case "getClassLoader" -> null;
            case "getSuperclass" -> hierarchy.superOf(type.name()) == null ? null : classValue(Type.getObjectType(hierarchy.superOf(type.name())));
            case "isInstance" -> a[0] != null && isInstance(a[0], type.name()) ? 1 : 0;
            case "cast" -> a[0];
            case "getEnumConstants" -> invokeStatic(type.name(), "values", "()[L" + type.name() + ";", new Object[0]);
            case "getResourceAsStream" -> resource(type, (String) requireNonNull(a[0]));
            default -> NOT_HANDLED;
        };
    }

    private Object realClassMethod(Class<?> type, String name, Object[] a) {
        return switch (name) {
            case "getName" -> type.getName();
            case "getSimpleName" -> type.getSimpleName();
            case "hashCode" -> type.hashCode();
            case "equals" -> type.equals(a[0]) ? 1 : 0;
            case "toString" -> type.toString();
            case "isInstance" -> type.isInstance(a[0]) ? 1 : 0;
            case "getClassLoader" -> null;
            default -> NOT_HANDLED;
        };
    }

    /** Decryption keys are often kept in files next to the classes. */
    private Object resource(EmuObject.ClassValue type, String name) {
        String path = name.startsWith("/") ? name.substring(1) : Names.packageOf(type.name()) + "/" + name;
        for (Container container : workspace.containers()) {
            Entry entry = container.entry(path);
            if (entry != null) {
                return new ByteArrayInputStream(entry.bytes().clone());
            }
        }
        return null;
    }

    private Object lookupMethod(EmuObject.Lookup lookup, String name, Object[] a) {
        int kind = switch (name) {
            case "findStatic" -> Opcodes.H_INVOKESTATIC;
            case "findVirtual" -> Opcodes.H_INVOKEVIRTUAL;
            case "findSpecial" -> Opcodes.H_INVOKESPECIAL;
            case "findConstructor" -> Opcodes.H_NEWINVOKESPECIAL;
            case "findGetter" -> Opcodes.H_GETFIELD;
            case "findStaticGetter" -> Opcodes.H_GETSTATIC;
            case "findSetter" -> Opcodes.H_PUTFIELD;
            case "findStaticSetter" -> Opcodes.H_PUTSTATIC;
            default -> 0;
        };
        if (kind == 0) {
            return name.equals("lookupClass") ? new EmuObject.ClassValue(lookup.caller()) : name.equals("in") ? new EmuObject.Lookup(((EmuObject.ClassValue) a[0]).name()) : NOT_HANDLED;
        }
        String ownerDesc = descriptorOf(requireNonNull(a[0]));
        String owner = ownerDesc.startsWith("L") ? ownerDesc.substring(1, ownerDesc.length() - 1) : ownerDesc;
        boolean constructor = kind == Opcodes.H_NEWINVOKESPECIAL;
        Object type = a[constructor ? 1 : 2];
        String desc = kind <= Opcodes.H_PUTSTATIC ? descriptorOf(type) : ((EmuObject.MethodTypeValue) type).desc();
        return new EmuObject.Function("java/lang/invoke/MethodHandle", "invokeExact", kind, owner, constructor ? "<init>" : (String) a[1], desc, new Object[0]);
    }

    private Object instanceMethod(EmuObject.Instance self, String name, String desc, Object[] a) {
        if (self.fields.containsKey(ENUM_NAME)) {
            switch (name) {
                case "name", "toString" -> {
                    return self.fields.get(ENUM_NAME);
                }
                case "ordinal" -> {
                    return self.fields.get(ENUM_ORDINAL);
                }
                case "compareTo" -> {
                    return (Integer) self.fields.get(ENUM_ORDINAL) - (Integer) ((EmuObject.Instance) a[0]).fields.get(ENUM_ORDINAL);
                }
                case "getDeclaringClass" -> {
                    return new EmuObject.ClassValue(self.type());
                }
                default -> {
                }
            }
        }
        if (hierarchy.isSubtype(self.type(), "java/lang/Throwable")) {
            switch (name) {
                case "getMessage", "getLocalizedMessage" -> {
                    return self.message;
                }
                case "getCause" -> {
                    return self.cause;
                }
                case "initCause" -> {
                    self.cause = a[0];
                    return self;
                }
                case "getStackTrace" -> {
                    return self.trace.clone();
                }
                case "setStackTrace" -> {
                    self.trace = (StackTraceElement[]) a[0];
                    return null;
                }
                case "fillInStackTrace" -> {
                    self.trace = stackTrace(self);
                    return self;
                }
                case "printStackTrace", "addSuppressed" -> {
                    output.println(self);
                    return null;
                }
                case "toString" -> {
                    return Names.dotted(self.type()) + (self.message == null ? "" : ": " + self.message);
                }
                default -> {
                }
            }
        }
        return switch (name + desc) {
            case "hashCode()I" -> System.identityHashCode(self);
            case "equals(Ljava/lang/Object;)Z" -> self == a[0] ? 1 : 0;
            case "toString()Ljava/lang/String;" -> Names.dotted(self.type()) + "@" + Integer.toHexString(System.identityHashCode(self));
            default -> NOT_HANDLED;
        };
    }
}
