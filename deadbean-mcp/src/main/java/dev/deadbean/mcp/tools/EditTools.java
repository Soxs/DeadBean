package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;
import static dev.deadbean.mcp.tools.Common.refused;
import static dev.deadbean.mcp.tools.Common.withClass;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.deadbean.Reports;
import dev.deadbean.asm.Assembler;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.compile.CompileService;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.plugin.Tool;
import dev.deadbean.source.JavaOutline;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Workspace;

/** Changing code, as Java or as assembly. */
final class EditTools {
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    private EditTools() {
    }

    static List<Tool> create() {
        return List.of(
                inWorkspace(withClass("edit_method", "Replaces one method, constructor or field with new Java source, or adds one. Only this member is compiled; "
                                + "everything else keeps its original bytecode, so the rest of the class does not have to decompile cleanly. Read the member with decompile first")
                        .text("member", "Method or field to replace, written as name, name(int, String) or name(I)V. Leave it out to add a new member", false)
                        .text("source", "The complete new source of the member, with its modifiers and signature. Write types from other packages in full", true)
                        .flag("check_only", "Only check whether it compiles"))
                        .run(EditTools::editMethod),

                inWorkspace(Tool.named("compile_class", "Compiles the full source of a class. For an existing class pass the text from decompile with your changes: "
                                + "members you did not change keep their original bytecode. A class that does not exist yet is added to the program")
                        .text("source", "Complete Java source file, with package and imports", true)
                        .text("engine", "The decompiler the source came from, if you chose one", false)
                        .number("java", "Java version for a new class, such as 8 or 17. By default the same as the rest of the program", false)
                        .flag("check_only", "Only check whether it compiles"))
                        .run(EditTools::compileClass),

                inWorkspace(Tool.named("assemble", "Changes or creates a class with DeadBean's assembly language, the notation of disassemble. Pass a whole class, or only the methods and fields "
                                + "to replace or add. The result is checked like the JVM would. The help topic assembly explains the language")
                        .text("text", "Assembly text", true)
                        .text("class", "Class to change. Needed when the text contains only members", false)
                        .flag("force", "Write the class even when it would not pass the JVM's checks")
                        .flag("check_only", "Only check whether it assembles"))
                        .run(EditTools::assemble));
    }

    private static Object editMethod(Tool.Call call) {
        Workspace workspace = call.workspace();
        Lookup.Target target = Common.target(call).requireEditable();
        String owner = target.type().name();
        String source = call.text("source");
        Decompilation original = call.app().decompilers().decompile(workspace, owner, DecompileService.AUTO, call.work());
        SourcePatcher.Result result = target.member() == null
                ? call.app().patcher().patchMember(workspace, original, owner, null, null, source, call.work())
                : call.app().patcher().patchMember(workspace, original, owner, target.member().name(), target.member().desc(), source, call.work());
        return finish(call, result, source, (target.member() == null ? "Add to " : "Edit ") + target);
    }

    private static Object finish(Tool.Call call, SourcePatcher.Result result, String source, String label) {
        if (!result.ok()) {
            throw refused("The source does not compile, so nothing was changed.\n\n" + Reports.diagnostics(result.diagnostics().stream().filter(Diagnostic::isError).toList(), source));
        }
        if (result.isEmpty()) {
            return "Nothing changed: this is what the code does already.";
        }
        String classes = Names.preview(result.classes().keySet().stream().map(Names::dotted).toList(), 10);
        if (call.flag("check_only", false)) {
            return "It compiles. This would change " + classes + ".";
        }
        result.apply(call.workspace(), label);
        StringBuilder text = new StringBuilder("Changed ").append(String.join(", ", result.changed())).append(" in ").append(classes).append(".\n");
        if (result.whole()) {
            text.append("note: the whole class had to be compiled, so all of its methods have new bytecode.\n");
        }
        if (!result.removed().isEmpty()) {
            text.append("note: removed ").append(Names.preview(result.removed().stream().map(Names::dotted).toList(), 10)).append(", which nothing needs any more.\n");
        }
        List<Diagnostic> warnings = result.diagnostics().stream().filter(problem -> !problem.isError()).toList();
        return text.append(Reports.diagnostics(warnings, source)).toString();
    }

    private static Object compileClass(Tool.Call call) {
        Workspace workspace = call.workspace();
        String source = call.text("source");
        JavaOutline.Node type = JavaOutline.parse(source).stream().filter(node -> node.kind() == JavaOutline.Kind.CLASS).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The source contains no class"));
        Matcher pack = PACKAGE.matcher(source);
        String name = (pack.find() ? pack.group(1).replace('.', '/') + "/" : "") + type.name();
        Workspace.Location existing = workspace.find(name);
        if (existing != null) {
            new Lookup.Target(existing.container(), existing.entry(), null).requireEditable();
            Decompilation original = call.app().decompilers().decompile(workspace, name, call.text("engine", DecompileService.AUTO), call.work());
            if (!original.className().equals(name)) {
                throw new IllegalArgumentException(Names.dotted(name) + " is nested in " + Names.dotted(original.className()) + "; compile that class instead");
            }
            return finish(call, call.app().patcher().patch(workspace, original, source, call.work()), source, "Edit " + Names.dotted(name));
        }
        int major = call.has("java") ? Math.max(1, call.number("java", 8)) + 44 : usualVersion(workspace);
        CompileService.Output output = call.app().compiler().compile(Map.of(name, source), workspace, major, call.work());
        if (!output.ok()) {
            throw refused("The source does not compile, so nothing was added.\n\n" + Reports.diagnostics(output.diagnostics().stream().filter(Diagnostic::isError).toList(), source));
        }
        String classes = Names.preview(output.classes().keySet().stream().map(Names::dotted).sorted().toList(), 10);
        if (call.flag("check_only", false)) {
            return "It compiles. This would add " + classes + ".";
        }
        workspace.edit("Add " + Names.dotted(name), edit -> output.classes().values().forEach(edit::putClass));
        return "Added " + classes + ", for Java " + RawClass.javaVersion(major) + ".";
    }

    /** The class file version most classes have, so that additions run wherever the program does. */
    private static int usualVersion(Workspace workspace) {
        return workspace.classes(false).stream().collect(Collectors.groupingBy(entry -> entry.info().major(), Collectors.counting())).entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(52);
    }

    private static Object assemble(Tool.Call call) {
        Workspace workspace = call.workspace();
        String text = call.text("text");
        String declared = Assembler.declaredClass(text);
        Lookup.Target target = null;
        if (call.has("class")) {
            target = Lookup.type(workspace, call.text("class")).requireEditable();
            if (declared != null && !declared.equals(target.type().name())) {
                throw new IllegalArgumentException("The text declares " + Names.dotted(declared) + ", but the class to change is " + Names.dotted(target.type().name())
                        + ". Use rename to give a class another name");
            }
        } else if (declared != null) {
            Workspace.Location location = workspace.find(declared);
            target = location == null ? null : new Lookup.Target(location.container(), location.entry(), null).requireEditable();
        }
        ClassEntry before = target == null ? null : target.type();
        Assembler.Result result = Assembler.assemble(text, before == null ? null : before.node(), workspace.hierarchy(), call.flag("force", false));
        if (!result.ok()) {
            throw refused("The text does not assemble, so nothing was changed.\n\n" + Reports.diagnostics(result.errors(), text));
        }
        String name = Names.dotted(result.node().name);
        String notes = Reports.diagnostics(result.diagnostics(), text);
        if (before != null && result.changed().isEmpty()) {
            return "Nothing changed: this is what the class contains already.";
        }
        if (call.flag("check_only", false)) {
            return "It assembles. This would " + (before == null ? "add " + name : "change " + describe(result.changed()) + " in " + name) + ".\n" + notes;
        }
        workspace.edit((before == null ? "Add " : "Assemble ") + name, edit -> edit.putClass(result.bytes()));
        return (before == null ? "Added " + name : "Changed " + describe(result.changed()) + " in " + name) + ".\n" + notes;
    }

    private static String describe(List<String> changed) {
        return Names.preview(changed.stream().map(name -> name.equals("(class)") ? "the declaration" : name).toList(), 10);
    }
}
