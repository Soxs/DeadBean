package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;
import static dev.deadbean.mcp.tools.Common.target;
import static dev.deadbean.mcp.tools.Common.withClass;
import static dev.deadbean.mcp.tools.Common.withMember;

import java.util.List;

import dev.deadbean.Reports;
import dev.deadbean.analysis.ControlFlow;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Notes;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Reading single classes in every form there is. */
final class ReadTools {
    private static final String LINES = "Only these lines of the result, such as 200-400";

    private ReadTools() {
    }

    static List<Tool> create() {
        return List.of(
                inWorkspace(withClass("outline", "Lists the fields and methods of a class with their full signatures, but no code. A quick way to see what a class is about, "
                                + "and which methods are worth reading"))
                        .readOnly()
                        .run(call -> Reports.outline(target(call).type())),

                inWorkspace(withMember("decompile", "Shows a class or one member of it as Java source. Ask for a single method when the class is large", false)
                        .text("engine", "auto (the default) tries several decompilers until one succeeds. Or choose one: vineflower, cfr, procyon", false)
                        .text("lines", LINES, false))
                        .readOnly()
                        .run(ReadTools::decompile),

                inWorkspace(withMember("disassemble", "Shows the bytecode of a class or one member in DeadBean's assembly language. This is exactly what is there, "
                                + "also where decompilers fail or leave something out. The assemble tool takes the same notation", false)
                        .flag("stack", "Also show what is on the stack before each instruction")
                        .flag("debug", "Also show line numbers and variable ranges")
                        .text("lines", LINES, false))
                        .readOnly()
                        .run(ReadTools::disassemble),

                inWorkspace(withMember("control_flow", "Shows a method as blocks of instructions with the jumps between them, which helps with code full of goto", true)
                        .choice("format", "text (the default), mermaid for a diagram many clients draw, or dot for Graphviz", false, "text", "mermaid", "dot"))
                        .readOnly()
                        .run(ReadTools::controlFlow),

                inWorkspace(withMember("hierarchy", "Shows what a class is built on and which classes are built on it. For a method, also where it is overridden", false))
                        .readOnly()
                        .run(call -> {
                            Lookup.Target target = target(call);
                            String text = Reports.hierarchy(call.workspace(), target.type());
                            return target.member() == null || !target.member().method() ? text
                                    : target + "\n" + Reports.overrides(call.workspace(), target.type(), target.member()) + "\n" + text;
                        }));
    }

    private static Object decompile(Tool.Call call) {
        Workspace workspace = call.workspace();
        Lookup.Target target = target(call);
        ClassInfo info = target.type().info();
        Decompilation result = call.app().decompilers().decompile(workspace, info.name(), call.text("engine", DecompileService.AUTO), call.work());
        String text = result.text();
        StringBuilder notes = new StringBuilder();
        if (target.member() != null) {
            text = result.member(info.name(), target.member().name(), target.member().desc());
            if (text == null) {
                return "The decompiler leaves this member out" + (target.member().isSynthetic() ? ", because the compiler created it" : "")
                        + ". This is its bytecode:\n\n" + assembly(target, Disassembler.Options.COMPACT, workspace);
            }
        } else if (!info.name().equals(result.className())) {
            String nested = result.member(info.name(), null, null);
            if (nested != null) {
                text = nested;
                notes.append("// Nested in ").append(Names.dotted(result.className())).append('\n');
            }
        }
        result.warnings().forEach(warning -> notes.append("// Note: ").append(warning).append('\n'));
        String note = workspace.notes().get(Notes.key(info.name(), target.member() == null ? null : target.member().id()));
        if (note != null) {
            notes.append("// Your note: ").append(note.replace("\n", "\n// ")).append('\n');
        }
        return notes + Common.lines(call, text);
    }

    private static Object disassemble(Tool.Call call) {
        Lookup.Target target = target(call);
        Disassembler.Options options = new Disassembler.Options(call.flag("debug", false), call.flag("stack", false));
        return Common.lines(call, assembly(target, options, call.workspace()));
    }

    private static String assembly(Lookup.Target target, Disassembler.Options options, Workspace workspace) {
        ClassNode node = target.type().node();
        MemberInfo member = target.member();
        if (member == null) {
            return Disassembler.disassemble(node, options, workspace.hierarchy()).text();
        }
        if (member.method()) {
            return Disassembler.disassemble(node, ClassNodes.method(node, member.name(), member.desc()), options, workspace.hierarchy()).text();
        }
        return Disassembler.disassemble(node, node.fields.stream().filter(field -> field.name.equals(member.name()) && field.desc.equals(member.desc()))
                .findFirst().orElseThrow()).text();
    }

    private static Object controlFlow(Tool.Call call) {
        Lookup.Target target = Common.method(call);
        ClassNode node = target.type().node();
        MethodNode method = ClassNodes.method(node, target.member().name(), target.member().desc());
        if (method.instructions.size() == 0) {
            return "This method has no code.";
        }
        ControlFlow graph = ControlFlow.of(node, method);
        return switch (call.text("format", "text")) {
            case "mermaid" -> "```mermaid\n" + graph.toMermaid() + "```";
            case "dot" -> graph.toDot();
            default -> graph.toText();
        };
    }
}
