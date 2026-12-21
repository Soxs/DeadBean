package dev.deadbean.asm;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import dev.deadbean.asm.Lexer.Token;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.bytecode.MethodAnalysis;
import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.RecordComponentNode;

/**
 * Turns assembly text into class files.
 *
 * <p>The text may be a whole class, or just the fields and methods to replace in an existing one. Methods whose
 * code did not change keep their original bytes, frames included.
 */
public final class Assembler {
    /**
     * @param bytes       the finished class, or null when there are errors
     * @param node        the finished tree, or null when there are errors
     * @param changed     what was added, altered or removed, such as {@code run()V} or {@code count}; {@code (class)}
     *                    stands for the declaration
     */
    public record Result(byte[] bytes, ClassNode node, List<Diagnostic> diagnostics, List<String> changed) {
        public boolean ok() {
            return bytes != null;
        }

        public List<Diagnostic> errors() {
            return diagnostics.stream().filter(Diagnostic::isError).toList();
        }
    }

    private static final Pattern COMMENT_LINES = Pattern.compile("(?m)^\\s*//.*\\R");

    private Assembler() {
    }

    /**
     * @param original  the class being edited, or null to create a new one. Required when the text has members only
     * @param hierarchy used to check types and compute frames
     * @param force     write the class even when it fails type checking
     */
    public static Result assemble(String text, ClassNode original, Hierarchy hierarchy, boolean force) {
        Parser parser;
        try {
            parser = new Parser(text, original != null ? original.version : Opcodes.V1_8);
        } catch (Lexer.LexerException e) {
            return failed(List.of(e.diagnostic));
        }
        parser.parse();
        List<Diagnostic> diagnostics = parser.diagnostics;
        if (parser.type == null && parser.fields.isEmpty() && parser.methods.isEmpty() && diagnostics.isEmpty()) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, "There is nothing here to assemble", null));
        }
        if (parser.type == null && original == null && diagnostics.stream().noneMatch(Diagnostic::isError)) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, "These members have no class to go in", "write the class declaration around them"));
        }
        if (diagnostics.stream().anyMatch(Diagnostic::isError)) {
            return failed(diagnostics);
        }
        ClassNode node = parser.type != null ? parser.type : withMembers(original, parser);
        findDuplicates(node, parser);
        List<String> changed = new ArrayList<>();
        List<MethodNode> changedMethods = original == null ? allMethods(node, changed) : keepUntouched(original, node, changed);
        for (MethodNode method : changedMethods) {
            verify(node, method, hierarchy, parser, force);
        }
        if (diagnostics.stream().anyMatch(Diagnostic::isError)) {
            return failed(diagnostics);
        }
        try {
            byte[] bytes = ClassNodes.write(node, hierarchy, changedMethods);
            ClassNode finished = new ClassNode(Opcodes.ASM9);
            new ClassReader(bytes).accept(finished, ClassReader.EXPAND_FRAMES);
            return new Result(bytes, finished, diagnostics, changed);
        } catch (RuntimeException e) {
            diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, "The class could not be written: " + e.getMessage(), null));
            return failed(diagnostics);
        }
    }

    /** The internal name of the class the text declares, or null when it only has members or cannot be read. */
    public static String declaredClass(String text) {
        try {
            Parser parser = new Parser(text, Opcodes.V1_8);
            parser.parse();
            return parser.type == null ? null : parser.type.name;
        } catch (Lexer.LexerException e) {
            return null;
        }
    }

    private static Result failed(List<Diagnostic> diagnostics) {
        return new Result(null, null, diagnostics, List.of());
    }

    /** The original class with the parsed members swapped in or added. */
    private static ClassNode withMembers(ClassNode original, Parser parser) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        original.accept(node);
        for (FieldNode field : parser.fields) {
            int index = -1;
            for (int i = 0; i < node.fields.size(); i++) {
                if (node.fields.get(i).name.equals(field.name)) {
                    index = i;
                }
            }
            if (index >= 0) {
                node.fields.set(index, field);
            } else {
                node.fields.add(field);
            }
        }
        for (MethodNode method : parser.methods) {
            int index = -1;
            for (int i = 0; i < node.methods.size(); i++) {
                if (node.methods.get(i).name.equals(method.name) && node.methods.get(i).desc.equals(method.desc)) {
                    index = i;
                }
            }
            if (index >= 0) {
                node.methods.set(index, method);
            } else {
                node.methods.add(method);
            }
        }
        return node;
    }

    private static void findDuplicates(ClassNode node, Parser parser) {
        for (int i = 0; i < node.methods.size(); i++) {
            MethodNode method = node.methods.get(i);
            for (int j = 0; j < i; j++) {
                if (node.methods.get(j).name.equals(method.name) && node.methods.get(j).desc.equals(method.desc)) {
                    parser.diagnostics.add(at(parser.positions.get(method), "Method " + method.name + AsmText.signature(method.desc)
                            + " is declared twice", null, false));
                }
            }
        }
    }

    private static List<MethodNode> allMethods(ClassNode node, List<String> changed) {
        node.fields.forEach(field -> changed.add(field.name));
        node.methods.forEach(method -> changed.add(method.name + method.desc));
        return node.methods;
    }

    /**
     * Reuses the original node of every method that reads the same, and carries over what the text cannot express.
     *
     * @return the methods that really changed
     */
    private static List<MethodNode> keepUntouched(ClassNode original, ClassNode node, List<String> changed) {
        node.attrs = original.attrs;
        if (node.module == null) {
            node.module = original.module;
        }
        node.visibleTypeAnnotations = original.visibleTypeAnnotations;
        node.invisibleTypeAnnotations = original.invisibleTypeAnnotations;
        for (RecordComponentNode component : Disassembler.orEmpty(node.recordComponents)) {
            for (RecordComponentNode before : Disassembler.orEmpty(original.recordComponents)) {
                if (before.name.equals(component.name)) {
                    component.visibleTypeAnnotations = before.visibleTypeAnnotations;
                    component.invisibleTypeAnnotations = before.invisibleTypeAnnotations;
                    component.attrs = before.attrs;
                }
            }
        }
        for (FieldNode field : node.fields) {
            FieldNode before = original.fields.stream().filter(f -> f.name.equals(field.name) && f.desc.equals(field.desc)).findFirst().orElse(null);
            if (before == null) {
                changed.add(field.name);
                continue;
            }
            field.visibleTypeAnnotations = before.visibleTypeAnnotations;
            field.invisibleTypeAnnotations = before.invisibleTypeAnnotations;
            field.attrs = before.attrs;
            if (!Disassembler.disassemble(original, before).text().equals(Disassembler.disassemble(node, field).text())) {
                changed.add(field.name);
            }
        }
        List<MethodNode> changedMethods = new ArrayList<>();
        for (int i = 0; i < node.methods.size(); i++) {
            MethodNode method = node.methods.get(i);
            MethodNode before = ClassNodes.method(original, method.name, method.desc);
            if (before != null && (canonical(original, before).equals(canonical(node, method))
                    || !hasDebugInfo(method) && withoutDebugInfo(original, before).equals(withoutDebugInfo(node, method)))) {
                node.methods.set(i, before);
                continue;
            }
            if (before != null) {
                method.visibleTypeAnnotations = before.visibleTypeAnnotations;
                method.invisibleTypeAnnotations = before.invisibleTypeAnnotations;
                method.attrs = before.attrs;
            }
            changed.add(method.name + method.desc);
            changedMethods.add(method);
        }
        original.fields.stream().filter(field -> node.fields.stream().noneMatch(f -> f.name.equals(field.name) && f.desc.equals(field.desc)))
                .forEach(field -> changed.add(field.name));
        original.methods.stream().filter(method -> ClassNodes.method(node, method.name, method.desc) == null)
                .forEach(method -> changed.add(method.name + method.desc));
        if (!header(original).equals(header(node))) {
            changed.add("(class)");
        }
        return changedMethods;
    }

    /** The class without its members. */
    private static String header(ClassNode node) {
        List<FieldNode> fields = node.fields;
        List<MethodNode> methods = node.methods;
        node.fields = List.of();
        node.methods = List.of();
        try {
            return Disassembler.disassemble(node, Disassembler.Options.COMPACT, null).text();
        } finally {
            node.fields = fields;
            node.methods = methods;
        }
    }

    private static String canonical(ClassNode owner, MethodNode method) {
        String text = Disassembler.disassemble(owner, method, Disassembler.Options.DEFAULT, null).text();
        return COMMENT_LINES.matcher(text).replaceAll("");
    }

    private static boolean hasDebugInfo(MethodNode method) {
        if (method.localVariables != null && !method.localVariables.isEmpty()) {
            return true;
        }
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof LineNumberNode) {
                return true;
            }
        }
        return false;
    }

    /** People often work on a listing without line numbers and variable ranges. Leaving those out is not an edit. */
    private static String withoutDebugInfo(ClassNode owner, MethodNode method) {
        MethodNode copy = ClassNodes.copy(method);
        copy.localVariables = null;
        copy.parameters = null;
        String text = Disassembler.disassemble(owner, copy, Disassembler.Options.COMPACT, null).text();
        return COMMENT_LINES.matcher(text).replaceAll("");
    }

    private static void verify(ClassNode node, MethodNode method, Hierarchy hierarchy, Parser parser, boolean force) {
        if (method.instructions.size() == 0 || ClassNodes.hasSubroutines(method)) {
            return;
        }
        MethodAnalysis.Problem problem = MethodAnalysis.of(node, method, hierarchy).problem();
        if (problem != null) {
            Token token = problem.instruction() == null ? null : parser.positions.get(problem.instruction());
            if (token == null) {
                token = parser.positions.get(method);
            }
            parser.diagnostics.add(at(token, problem.message(), null, force));
        }
    }

    private static Diagnostic at(Token token, String message, String hint, boolean warning) {
        Diagnostic.Severity severity = warning ? Diagnostic.Severity.WARNING : Diagnostic.Severity.ERROR;
        return token == null ? new Diagnostic(severity, 1, 1, 1, message, hint)
                : new Diagnostic(severity, token.line(), token.column(), Math.max(1, token.end() - token.start()), message, hint);
    }
}
