package dev.deadbean;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

import dev.deadbean.analysis.CallGraph;
import dev.deadbean.analysis.Compare;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.emulate.EmuObject;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.emulate.Values;
import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.query.QueryException;
import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.transform.TransformService;
import dev.deadbean.transform.Transformer;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;

/** Results as plain text, worded the same for people in a terminal and for agents. */
public final class Reports {
    private Reports() {
    }

    /** {@code 1 class}, {@code 2 classes}, {@code 1,234 classes} */
    public static String count(long number, String one, String many) {
        return number(number) + " " + (number == 1 ? one : many);
    }

    private static String number(long number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    // ---- workspaces

    /** What a workspace contains, in a few lines. */
    public static String workspace(Workspace workspace) {
        Container primary = workspace.primary();
        StringBuilder text = new StringBuilder(workspace.id()).append(": ").append(workspace.name()).append('\n');
        text.append("  ").append(count(primary.classes().size(), "class", "classes")).append(" and ").append(count(primary.files().size(), "other file", "other files"));
        int newest = primary.classes().values().stream().mapToInt(entry -> entry.info().major()).max().orElse(0);
        if (newest > 0) {
            text.append(", for Java ").append(RawClass.javaVersion(newest));
        }
        String main = mainClass(primary);
        if (main != null) {
            text.append(", starts in ").append(main);
        }
        text.append('\n');
        if (primary.origin() != null) {
            text.append("  from ").append(primary.origin()).append('\n');
        }
        if (!workspace.embedded().isEmpty()) {
            text.append("  contains ").append(count(workspace.embedded().size(), "more archive", "more archives")).append(": ")
                    .append(Names.preview(workspace.embedded().stream().map(inner -> inner.id() + " (" + count(inner.classes().size(), "class", "classes") + ")").toList(), 8)).append('\n');
        }
        if (!workspace.libraries().isEmpty()) {
            text.append("  libraries: ").append(Names.preview(workspace.libraries().stream().map(Container::name).toList(), 12)).append('\n');
        }
        if (workspace.isModified()) {
            int entries = workspace.originals().values().stream().mapToInt(Map::size).sum();
            text.append("  changed since it was opened: ").append(count(entries, "entry", "entries")).append(" in ")
                    .append(count(workspace.history().size(), "step", "steps")).append('\n');
        }
        for (Container container : workspace.editable()) {
            container.notes().stream().limit(10).forEach(note -> text.append("  note: ").append(note).append('\n'));
        }
        return text.toString();
    }

    /** The class named by the manifest, or null. */
    public static String mainClass(Container container) {
        Entry entry = container.entry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return null;
        }
        try {
            return new Manifest(new ByteArrayInputStream(entry.bytes())).getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Classes with their declaration, one per line. */
    public static String classes(List<ClassEntry> classes) {
        StringBuilder text = new StringBuilder();
        for (ClassEntry entry : classes) {
            text.append(Describe.declaration(entry.info(), true)).append('\n');
        }
        return text.toString();
    }

    /** Packages with the number of classes in each. */
    public static String packages(List<ClassEntry> classes) {
        Map<String, Integer> sizes = new TreeMap<>();
        classes.forEach(entry -> sizes.merge(Names.packageOf(entry.name()), 1, Integer::sum));
        StringBuilder text = new StringBuilder();
        sizes.forEach((name, size) -> text.append(name.isEmpty() ? "(no package)" : Names.dotted(name)).append("  ").append(count(size, "class", "classes")).append('\n'));
        return text.toString();
    }

    public static String files(List<FileEntry> files) {
        StringBuilder text = new StringBuilder();
        files.forEach(file -> text.append(file.path()).append("  ").append(size(file.bytes().length)).append('\n'));
        return text.toString();
    }

    public static String size(long bytes) {
        if (bytes < 1024) {
            return count(bytes, "byte", "bytes");
        }
        return bytes < 1 << 20 ? String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0) : String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    // ---- classes

    /** Declaration, fields and methods of a class, without code. */
    public static String outline(ClassEntry entry) {
        ClassInfo info = entry.info();
        StringBuilder text = new StringBuilder(Describe.declaration(info, true)).append('\n');
        text.append("Java ").append(RawClass.javaVersion(info.major()));
        if (info.sourceFile() != null) {
            text.append(", from ").append(info.sourceFile());
        }
        if (info.outer() != null) {
            text.append(", inside ").append(Names.dotted(info.outer()));
        }
        text.append('\n');
        entry.repairs().stream().limit(5).forEach(repair -> text.append("note: ").append(repair).append('\n'));
        if (!info.fields().isEmpty()) {
            text.append("\nFields\n");
            info.fields().forEach(field -> text.append("  ").append(Describe.declaration(info, field, true)).append('\n'));
        }
        if (!info.methods().isEmpty()) {
            text.append("\nMethods\n");
            // Obfuscators like methods that differ in nothing but the return type.
            Map<String, Integer> alike = new LinkedHashMap<>();
            info.methods().stream().filter(method -> !method.isSynthetic()).forEach(method -> alike.merge(parameters(method), 1, Integer::sum));
            for (MemberInfo method : info.methods()) {
                text.append("  ").append(Describe.declaration(info, method, true));
                if (method.codeLength() > 0) {
                    text.append("  // ").append(count(method.codeLength(), "byte", "bytes"));
                }
                if (alike.getOrDefault(parameters(method), 0) > 1) {
                    text.append(", ").append(method.id());
                }
                text.append('\n');
            }
        }
        return text.toString();
    }

    private static String parameters(MemberInfo method) {
        return method.name() + method.desc().substring(0, method.desc().indexOf(')'));
    }

    /** What a class is built on and what is built on it. */
    public static String hierarchy(Workspace workspace, ClassEntry entry) {
        Hierarchy hierarchy = workspace.hierarchy();
        List<String> line = new ArrayList<>();
        for (String name = entry.name(); name != null && line.size() < 200 && !line.contains(name); name = hierarchy.superOf(name)) {
            line.add(0, name);
        }
        StringBuilder text = new StringBuilder();
        String indent = "";
        if (entry.info().isInterface()) {
            line = List.of(entry.name());
        }
        for (String name : line) {
            text.append(indent).append(Names.dotted(name)).append(name.equals(entry.name()) ? "   <-- this one" : hierarchy.isKnown(name) ? "" : "   (not available)").append('\n');
            indent += "  ";
        }
        int[] budget = {300};
        subtypes(hierarchy, entry.name(), indent, new TreeSet<>(), budget, text);
        if (budget[0] <= 0) {
            text.append(indent).append("...\n");
        }
        Set<String> interfaces = new TreeSet<>();
        hierarchy.ancestors(entry.name()).stream().filter(name -> !name.equals(Hierarchy.OBJECT))
                .filter(name -> hierarchy.isInterface(name) || entry.info().interfaces().contains(name)).forEach(interfaces::add);
        if (!interfaces.isEmpty()) {
            text.append(entry.info().isInterface() ? "\nExtends: " : "\nImplements: ").append(String.join(", ", interfaces.stream()
                    .map(name -> Names.dotted(name) + (entry.info().interfaces().contains(name) ? "" : " (inherited)")).toList())).append('\n');
        }
        return text.toString();
    }

    private static void subtypes(Hierarchy hierarchy, String name, String indent, Set<String> seen, int[] budget, StringBuilder text) {
        for (String sub : new TreeSet<>(hierarchy.directSubtypes(name))) {
            if (budget[0]-- <= 0) {
                return;
            }
            boolean fresh = seen.add(sub);
            text.append(indent).append(Names.dotted(sub)).append(fresh ? "" : "   (see above)").append('\n');
            if (fresh) {
                subtypes(hierarchy, sub, indent + "  ", seen, budget, text);
            }
        }
    }

    /** Which classes above and below declare the same method. */
    public static String overrides(Workspace workspace, ClassEntry owner, MemberInfo method) {
        Hierarchy hierarchy = workspace.hierarchy();
        List<String> above = declaring(workspace, hierarchy.ancestors(owner.name()), owner, method);
        List<String> below = declaring(workspace, hierarchy.descendants(owner.name()), owner, method);
        return (above.isEmpty() ? "Overrides nothing" : "Overrides the one in " + Names.preview(above, 40)) + "\n"
                + (below.isEmpty() ? "Overridden nowhere" : "Overridden in " + Names.preview(below, 100)) + "\n";
    }

    private static List<String> declaring(Workspace workspace, Set<String> types, ClassEntry owner, MemberInfo method) {
        List<String> found = new ArrayList<>();
        for (String type : new TreeSet<>(types)) {
            ClassEntry entry = type.equals(owner.name()) ? null : workspace.resolve(type);
            if (entry != null && entry.info().method(method.name(), method.desc()) != null) {
                found.add(Names.dotted(type));
            }
        }
        return found;
    }

    /** Problems with the source line each one is about. */
    public static String diagnostics(List<Diagnostic> diagnostics, String source) {
        String[] lines = source == null ? new String[0] : source.split("\r?\n", -1);
        StringBuilder text = new StringBuilder();
        for (Diagnostic problem : diagnostics.stream().sorted((a, b) -> Boolean.compare(b.isError(), a.isError())).limit(30).toList()) {
            text.append(problem).append('\n');
            if (problem.line() >= 1 && problem.line() <= lines.length && !lines[problem.line() - 1].isBlank()) {
                String line = lines[problem.line() - 1];
                // Tabs stay tabs, so that the mark ends up below the right character.
                String before = line.substring(0, Math.min(line.length(), Math.max(0, problem.column() - 1))).replaceAll("[^\t]", " ");
                text.append("    ").append(line).append("\n    ").append(before).append("^\n");
            }
        }
        if (diagnostics.size() > 30) {
            text.append("and ").append(diagnostics.size() - 30).append(" more problems\n");
        }
        return text.toString();
    }

    // ---- searching

    /** Search results grouped by class. */
    public static String hits(SearchService.Results results) {
        if (results.total() == 0) {
            return "Nothing found.\n";
        }
        StringBuilder text = new StringBuilder();
        text.append(results.truncated() ? "The first " + number(results.hits().size()) + " of " + count(results.total(), "match", "matches")
                : count(results.total(), "match", "matches")).append('\n');
        String group = null;
        for (Hit hit : results.hits()) {
            String type = hit.kind().equals("text") ? hit.className() : Names.dotted(hit.className());
            if (hit.member() == null && hit.text().startsWith(type)) {
                // The class itself was found.
                text.append(type).append("  ").append(hit.kind()).append(hit.text().substring(type.length())).append('\n');
                group = hit.className();
                continue;
            }
            if (!hit.className().equals(group)) {
                group = hit.className();
                text.append(type).append('\n');
            }
            boolean declaration = hit.kind().equals("method") || hit.kind().equals("field");
            text.append("  ").append(hit.member() == null || declaration ? "" : Describe.member(hit.member()) + "  ")
                    .append(hit.line() > 0 && !declaration ? "line " + hit.line() + "  " : "").append(hit.kind()).append("  ")
                    .append(declaration && hit.text().startsWith(type + ".") ? hit.text().substring(type.length() + 1) : hit.text()).append('\n');
        }
        return text.toString();
    }

    /** What is wrong with a query, and where. */
    public static String queryError(String query, QueryException problem) {
        String line = query.replaceAll("\\s", " ");
        return problem.getMessage() + "\n    " + line + "\n    " + " ".repeat(Math.clamp(problem.position(), 0, line.length())) + "^\n";
    }

    /** Callers or callees as an indented tree. */
    public static String calls(CallGraph.Tree tree) {
        StringBuilder text = new StringBuilder();
        calls(tree, "", text);
        return text.toString();
    }

    private static void calls(CallGraph.Tree tree, String indent, StringBuilder text) {
        text.append(indent).append(tree.method()).append(tree.repeated() ? "   (see above)" : "").append('\n');
        tree.children().forEach(child -> calls(child, indent + "  ", text));
    }

    // ---- changes

    /** What differs between two programs. */
    public static String difference(Compare.Difference difference, int limit) {
        if (difference.isEmpty()) {
            return "No differences.\n";
        }
        StringBuilder text = new StringBuilder();
        Map<Compare.Status, Integer> totals = new TreeMap<>();
        difference.classes().forEach(type -> totals.merge(type.status(), 1, Integer::sum));
        if (!totals.isEmpty()) {
            text.append("Classes: ").append(String.join(", ", totals.entrySet().stream().map(e -> e.getValue() + " " + e.getKey().name().toLowerCase()).toList())).append('\n');
        }
        int shown = 0;
        for (Compare.ClassDifference type : difference.classes()) {
            if (shown++ >= limit) {
                text.append("and ").append(difference.classes().size() - limit).append(" more\n");
                break;
            }
            text.append(sign(type.status())).append(' ').append(Names.dotted(type.name())).append('\n');
            type.members().entrySet().stream().limit(30).forEach(member -> text.append("    ").append(sign(member.getValue())).append(' ').append(member.getKey()).append('\n'));
            if (type.members().size() > 30) {
                text.append("    and ").append(type.members().size() - 30).append(" more\n");
            }
        }
        if (!difference.files().isEmpty()) {
            text.append("Other files:\n");
            difference.files().entrySet().stream().limit(limit).forEach(file -> text.append(sign(file.getValue())).append(' ').append(file.getKey()).append('\n'));
            if (difference.files().size() > limit) {
                text.append("and ").append(difference.files().size() - limit).append(" more\n");
            }
        }
        return text.toString();
    }

    private static char sign(Compare.Status status) {
        return switch (status) {
            case ADDED -> '+';
            case REMOVED -> '-';
            case CHANGED -> '~';
        };
    }

    /** What the deobfuscation passes did. */
    public static String transforms(TransformService.Result result, List<Transformer> passes) {
        StringBuilder text = new StringBuilder();
        if (result.changes().isEmpty()) {
            text.append("There was nothing to clean up.\n");
        } else {
            text.append(count(result.total(), "change", "changes")).append(" in ").append(count(result.changes().size(), "class", "classes")).append('\n');
            result.counts().forEach((id, number) -> text.append("  ").append(passes.stream().filter(pass -> pass.id().equals(id)).map(Transformer::displayName).findFirst().orElse(id))
                    .append(" (").append(id).append("): ").append(number(number)).append('\n'));
        }
        warnings(text, result.warnings());
        return text.toString();
    }

    /** What renaming did. */
    public static String renames(MappingApplier.Result result) {
        StringBuilder text = new StringBuilder();
        if (result.applied().isEmpty()) {
            text.append("Nothing was renamed.\n");
        } else {
            text.append("Renamed ").append(count(result.applied().classes().size(), "class", "classes")).append(", ")
                    .append(count(result.applied().fields().size(), "field", "fields")).append(" and ")
                    .append(count(result.applied().methods().size(), "method", "methods")).append("; updated ")
                    .append(count(result.classesChanged(), "class", "classes"));
            if (result.filesChanged() > 0) {
                text.append(" and ").append(count(result.filesChanged(), "other file", "other files"));
            }
            text.append(".\n");
        }
        warnings(text, result.warnings());
        return text.toString();
    }

    private static void warnings(StringBuilder text, List<String> warnings) {
        warnings.stream().limit(20).forEach(warning -> text.append("note: ").append(warning).append('\n'));
        if (warnings.size() > 20) {
            text.append("and ").append(warnings.size() - 20).append(" more notes\n");
        }
    }

    /** How a call in the emulator ended. */
    public static String outcome(Emulator.Outcome outcome, String desc, int limit) {
        StringBuilder text = new StringBuilder();
        if (outcome.returned()) {
            text.append(desc.endsWith(")V") ? "It finished" : "It returned " + Values.describe(Values.present(outcome.value(), desc), limit));
        } else if (outcome.exception() != null) {
            text.append("It threw ").append(thrown(outcome.exception(), limit)).append(outcome.origin() == null ? "" : " (in " + outcome.origin() + ")");
        } else {
            text.append("It was stopped: ").append(outcome.problem());
        }
        text.append("\nInstructions: ").append(number(outcome.instructions())).append('\n');
        if (!outcome.output().isEmpty()) {
            text.append("\nPrinted:\n").append(outcome.output().stripTrailing()).append('\n');
        }
        if (!outcome.trace().isEmpty()) {
            text.append("\nTrace:\n").append(String.join("\n", outcome.trace())).append('\n');
        }
        return text.toString();
    }

    private static String thrown(Object exception, int limit) {
        if (exception instanceof EmuObject.Instance instance) {
            return Names.dotted(instance.type()) + (instance.message() == null ? "" : ": " + instance.message());
        }
        return Values.describe(exception, limit);
    }
}
