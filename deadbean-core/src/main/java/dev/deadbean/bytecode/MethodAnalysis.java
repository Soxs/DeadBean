package dev.deadbean.bytecode;

import java.util.ArrayList;
import java.util.List;

import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** What is on the stack and in the local variables before each instruction. */
public final class MethodAnalysis {
    /** @param instruction where the problem is, or null for the method as a whole */
    public record Problem(AbstractInsnNode instruction, String message) {
    }

    private final MethodNode method;
    private final Frame<BasicValue>[] frames;
    private final Problem problem;

    private MethodAnalysis(MethodNode method, Frame<BasicValue>[] frames, Problem problem) {
        this.method = method;
        this.frames = frames;
        this.problem = problem;
    }

    /** Runs type checking over the method. Never throws for bad bytecode; the result says what is wrong. */
    public static MethodAnalysis of(ClassNode owner, MethodNode method, Hierarchy hierarchy) {
        // A copy that shares the instructions, because the analyzer records the limits it finds in the method.
        MethodNode subject = new MethodNode(method.access, method.name, method.desc, null, null);
        subject.instructions = method.instructions;
        subject.tryCatchBlocks = method.tryCatchBlocks == null ? List.of() : method.tryCatchBlocks;
        Analyzer<BasicValue> analyzer = new Analyzer<>(new TypeVerifier(owner, hierarchy));
        try {
            return new MethodAnalysis(method, analyzer.analyzeAndComputeMaxs(owner.name, subject), null);
        } catch (AnalyzerException e) {
            return new MethodAnalysis(method, analyzer.getFrames(), new Problem(e.node, explain(e)));
        } catch (RuntimeException e) {
            return new MethodAnalysis(method, null, new Problem(null, "The method could not be analysed: " + e));
        }
    }

    /** Turns the library's wording into something that says what to fix. */
    private static String explain(AnalyzerException e) {
        String message = e.getMessage() == null ? "Invalid instruction" : e.getMessage();
        message = message.replaceFirst("^Error at instruction \\d+: ", "");
        if (message.contains("Cannot pop operand off an empty stack")) {
            return "This needs more values on the stack than there are";
        }
        if (message.contains("Insufficient maximum stack size")) {
            return "The stack grows without limit here; check for a loop that pushes on every pass";
        }
        if (message.contains("Incompatible stack heights")) {
            return "Paths that meet here leave a different number of values on the stack";
        }
        if (message.contains("Execution can fall off the end of the code")) {
            return "The method can run past its last instruction; end it with a return, athrow or goto";
        }
        return message.replaceFirst("^Expected (.*), but found (.*)$", "expected $1 but found $2");
    }

    /** Null when the method type-checks. */
    public Problem problem() {
        return problem;
    }

    /** The state before the instruction, or null when it cannot be reached. */
    public Frame<BasicValue> before(AbstractInsnNode instruction) {
        int index = method.instructions.indexOf(instruction);
        return frames == null || index >= frames.length ? null : frames[index];
    }

    public boolean isReachable(AbstractInsnNode instruction) {
        return before(instruction) != null;
    }

    /** Types on the stack, bottom first, in Java notation. */
    public static List<String> stack(Frame<BasicValue> frame) {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < frame.getStackSize(); i++) {
            types.add(describe(frame.getStack(i)));
        }
        return types;
    }

    public static String describe(BasicValue value) {
        Type type = value.getType();
        if (type == null) {
            return "?";
        }
        return type.getDescriptor().equals("Lnull;") ? "null" : type.getClassName();
    }
}
