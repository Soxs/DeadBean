package dev.deadbean.asm;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.util.TraceClassVisitor;

/** Disassembles a class, assembles the text from nothing, and compares with an independent printer. */
final class RoundTrip {
    private RoundTrip() {
    }

    /** Null when the class survives unchanged, otherwise a description of the first difference. */
    static String check(ClassEntry entry, Hierarchy hierarchy) {
        ClassNode original = entry.node(ClassReader.EXPAND_FRAMES);
        String text = Disassembler.disassemble(original, Disassembler.Options.DEFAULT, null).text();
        Assembler.Result result = Assembler.assemble(text, null, hierarchy, false);
        if (!result.ok()) {
            Diagnostic first = result.errors().get(0);
            String[] lines = text.split("\n");
            return entry.name() + ": " + first + "\n    " + lines[Math.min(first.line(), lines.length) - 1].strip();
        }
        List<String> expected = dump(entry.node(ClassReader.SKIP_FRAMES));
        ClassNode actualNode = new ClassNode();
        new ClassReader(result.bytes()).accept(actualNode, ClassReader.SKIP_FRAMES);
        List<String> actual = dump(actualNode);
        for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
            String before = i < expected.size() ? expected.get(i) : "<end>";
            String after = i < actual.size() ? actual.get(i) : "<end>";
            if (!before.equals(after)) {
                return entry.name() + ": expected '" + before.strip() + "' but got '" + after.strip() + "'";
            }
        }
        return null;
    }

    private static List<String> dump(ClassNode node) {
        node.attrs = null;
        node.visibleTypeAnnotations = null;
        node.invisibleTypeAnnotations = null;
        node.fields.forEach(field -> {
            field.attrs = null;
            field.visibleTypeAnnotations = null;
            field.invisibleTypeAnnotations = null;
        });
        if (node.recordComponents != null) {
            node.recordComponents.forEach(component -> {
                component.visibleTypeAnnotations = null;
                component.invisibleTypeAnnotations = null;
            });
        }
        node.methods.forEach(RoundTrip::normalize);
        StringWriter text = new StringWriter();
        node.accept(new TraceClassVisitor(new PrintWriter(text)));
        List<String> lines = new ArrayList<>();
        for (String line : text.toString().split("\n")) {
            if (!line.contains("MAXSTACK") && !line.contains("MAXLOCALS")) {
                lines.add(line.stripTrailing());
            }
        }
        return lines;
    }

    /** Removes labels nothing refers to, because the text form has no reason to keep them. */
    private static void normalize(MethodNode method) {
        method.attrs = null;
        method.visibleTypeAnnotations = null;
        method.invisibleTypeAnnotations = null;
        method.visibleLocalVariableAnnotations = null;
        method.invisibleLocalVariableAnnotations = null;
        Set<LabelNode> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode insn : method.instructions) {
            insn.visibleTypeAnnotations = null;
            insn.invisibleTypeAnnotations = null;
            switch (insn) {
                case JumpInsnNode jump -> used.add(jump.label);
                case TableSwitchInsnNode table -> {
                    used.add(table.dflt);
                    used.addAll(table.labels);
                }
                case LookupSwitchInsnNode lookup -> {
                    used.add(lookup.dflt);
                    used.addAll(lookup.labels);
                }
                case LineNumberNode line -> used.add(line.start);
                default -> {
                }
            }
        }
        if (method.tryCatchBlocks != null) {
            method.tryCatchBlocks.forEach(block -> {
                used.add(block.start);
                used.add(block.end);
                used.add(block.handler);
                block.visibleTypeAnnotations = null;
                block.invisibleTypeAnnotations = null;
            });
        }
        if (method.localVariables != null) {
            method.localVariables.forEach(variable -> {
                used.add(variable.start);
                used.add(variable.end);
            });
        }
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof LabelNode label && !used.contains(label)) {
                method.instructions.remove(insn);
            }
        }
    }
}
