package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.deadbean.DeadBean;
import dev.deadbean.Reports;
import dev.deadbean.analysis.VersionMatcher;
import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceLoader;

/** Giving things better names. */
final class NameTools {
    private static final JsonObject RENAMES = JsonParser.parseString("""
            {"type": "array", "description": "Several renames at once, applied together as one step", "items": {"type": "object", "properties": {
            "class": {"type": "string", "description": "Current class name"},
            "member": {"type": "string", "description": "Method or field of the class, if that is what gets the new name"},
            "to": {"type": "string", "description": "New name"}}, "required": ["class", "to"], "additionalProperties": false}}""").getAsJsonObject();

    private NameTools() {
    }

    static List<Tool> create() {
        return List.of(
                inWorkspace(Tool.named("rename", "Renames classes, methods, fields or a package everywhere they are used, including overriding methods, reflection strings and resource files. "
                                + "Rename many things in one call with 'renames'; use the names as they are now")
                        .text("class", "Class to rename, or the class of the member", false)
                        .text("member", "Method or field to rename, written as name, name(int, String) or name(I)V", false)
                        .text("package", "Package to rename instead, with everything below it", false)
                        .text("to", "New name. A class keeps its package unless the new name contains one", false)
                        .property("renames", RENAMES, false))
                        .run(NameTools::rename),

                inWorkspace(Tool.named("suggest_names", "Gives obfuscated classes, methods and fields readable names. Real names are recovered where the program still reveals them, "
                                + "everything else gets a unique name such as a type and a number. A good base before renaming by hand")
                        .text("package", "Only this package or pattern", false)
                        .flag("everything", "Also replace names that look fine")
                        .flag("preview", "Only show what would be renamed"))
                        .run(NameTools::suggest),

                inWorkspace(Tool.named("import_mappings", "Applies names from a mapping file. Reads Tiny v1 and v2, Enigma, ProGuard, SRG and TSRG")
                        .text("path", "The mapping file", true)
                        .text("format", "tiny2, tiny1, enigma, proguard, srg, tsrg or simple. Recognized automatically by default", false)
                        .flag("reversed", "Apply the names in the other direction"))
                        .run(NameTools::importMappings),

                Tool.named("match_versions", "Recognizes the classes of one version of a program in another one, whatever they are called there, and carries the names over. "
                                + "Use it when a new version of an obfuscated program comes out")
                        .text("old", "The version with the good names: handle of an open program, or a path", true)
                        .text("new", "Handle of the program that gets the names. By default the one that was opened last", false)
                        .flag("preview", "Only show what was recognized")
                        .run(NameTools::matchVersions));
    }

    private static Object rename(Tool.Call call) {
        Workspace workspace = call.workspace();
        Mappings names = new Mappings();
        String label;
        if (call.arguments().get("renames") instanceof JsonArray renames) {
            if (call.has("to") || call.has("class") || call.has("package")) {
                throw new IllegalArgumentException("Pass either one rename or a list of renames");
            }
            for (JsonElement item : renames) {
                if (!(item instanceof JsonObject rename) || !rename.has("class") || !rename.has("to")) {
                    throw new IllegalArgumentException("Each rename needs a class and a new name: " + item);
                }
                add(workspace, names, rename.get("class").getAsString(), rename.has("member") && !rename.get("member").isJsonNull() ? rename.get("member").getAsString() : null,
                        rename.get("to").getAsString());
            }
            label = "Rename " + Reports.count(names.size(), "thing", "things");
        } else if (call.has("package")) {
            String from = Names.internal(call.text("package"));
            String to = Names.internal(call.text("to"));
            requireName(to, true);
            for (ClassEntry entry : workspace.classes(true)) {
                if (entry.name().startsWith(from + "/")) {
                    names.mapClass(entry.name(), to + entry.name().substring(from.length()));
                }
            }
            if (names.isEmpty()) {
                throw new IllegalArgumentException("There are no classes in " + Names.dotted(from));
            }
            label = "Rename " + Names.dotted(from) + " to " + Names.dotted(to);
        } else {
            label = "Rename " + add(workspace, names, call.text("class"), call.text("member", null), call.text("to")) + " to " + call.text("to");
        }
        MappingApplier.Result result = MappingApplier.apply(workspace, names, label, MappingApplier.Options.DEFAULT, call.work());
        return Reports.renames(result);
    }

    private static String add(Workspace workspace, Mappings names, String type, String member, String to) {
        Lookup.Target target = Lookup.find(workspace, type, member).requireEditable();
        String name = to.strip();
        String owner = target.type().name();
        if (target.member() == null) {
            requireName(Names.internal(name), true);
            names.renameClass(owner, name);
        } else if (target.member().method()) {
            if (target.member().name().startsWith("<")) {
                throw new IllegalArgumentException("Constructors are named after their class; rename the class instead");
            }
            requireName(name, false);
            names.mapMethod(owner, target.member().name(), target.member().desc(), name);
        } else {
            requireName(name, false);
            names.mapField(owner, target.member().name(), target.member().desc(), name);
        }
        return target.toString();
    }

    private static void requireName(String name, boolean isClass) {
        if (isClass ? !Names.isJavaClassName(name) : !Names.isJavaIdentifier(name)) {
            throw new IllegalArgumentException("'" + Names.dotted(name) + "' is not a valid Java name");
        }
    }

    private static Object suggest(Tool.Call call) {
        Workspace workspace = call.workspace();
        NameGenerator.Proposal proposal = NameGenerator.propose(workspace, new NameGenerator.Options(call.flag("everything", false), Common.scope(call)), call.work());
        if (proposal.mappings().isEmpty()) {
            return "All names look fine already.";
        }
        StringBuilder text = new StringBuilder();
        if (call.flag("preview", false)) {
            text.append("This would rename ").append(Reports.count(proposal.mappings().classes().size(), "class", "classes")).append(", ")
                    .append(Reports.count(proposal.mappings().fields().size(), "field", "fields")).append(" and ")
                    .append(Reports.count(proposal.mappings().methods().size(), "method", "methods")).append(".\n");
        } else {
            text.append(Reports.renames(MappingApplier.apply(workspace, proposal.mappings(), "Suggest names", MappingApplier.Options.DEFAULT, call.work())));
        }
        if (!proposal.recovered().isEmpty()) {
            text.append("\nNames the program itself reveals:\n");
            proposal.recovered().stream().limit(100).forEach(name -> text.append("  ").append(Names.dotted(name.from())).append(" -> ").append(Names.dotted(name.to()))
                    .append(name.reason() == null ? "" : "  (" + name.reason() + ")").append('\n'));
            if (proposal.recovered().size() > 100) {
                text.append("  and ").append(proposal.recovered().size() - 100).append(" more\n");
            }
        }
        return text.toString();
    }

    private static Object importMappings(Tool.Call call) throws IOException {
        Path file = Common.path(call, "path");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("There is no file " + file);
        }
        String text = Files.readString(file);
        DeadBean app = call.app();
        MappingFormat format = call.has("format") ? app.mappingFormats().byId(call.text("format")) : app.mappingFormats().detect(text);
        Mappings names = format.read(text);
        if (call.flag("reversed", false)) {
            names = names.reversed();
        }
        MappingApplier.Result result = MappingApplier.apply(call.workspace(), names, "Apply " + file.getFileName(), MappingApplier.Options.DEFAULT, call.work());
        if (result.applied().isEmpty()) {
            return "None of the " + Reports.count(names.size(), "name", "names") + " in this " + format.displayName() + " file occurs in the program. "
                    + "Try reversed=true, or check that it belongs to this version.";
        }
        return "Read " + Reports.count(names.size(), "name", "names") + " as " + format.displayName() + ".\n" + Reports.renames(result);
    }

    private static Object matchVersions(Tool.Call call) throws IOException {
        DeadBean app = call.app();
        Workspace target = app.workspace(call.text("new", null));
        String old = call.text("old");
        Workspace source = app.workspaces().stream().filter(open -> open.id().equals(old)).findFirst().orElse(null);
        if (source == null) {
            Path file = Common.path(old);
            if (!Files.exists(file)) {
                throw new IllegalArgumentException(old + " is neither the handle of an open program nor a file");
            }
            source = new WorkspaceLoader(app.importers()).open(file, call.work());
        }
        if (source == target) {
            throw new IllegalArgumentException("Both versions are the same program");
        }
        VersionMatcher.Result match = VersionMatcher.match(source, target, call.work());
        int all = match.classes().size() + match.unmatched().size();
        StringBuilder text = new StringBuilder("Recognized ").append(match.classes().size()).append(" of ").append(Reports.count(all, "class", "classes")).append(".\n");
        if (!match.unmatched().isEmpty()) {
            text.append("New or changed too much: ").append(Names.preview(match.unmatched().stream().map(Names::dotted).toList(), 40)).append('\n');
        }
        List<VersionMatcher.Match> doubtful = match.classes().stream().filter(pair -> pair.similarity() < 0.75).toList();
        if (!doubtful.isEmpty()) {
            text.append("Least certain:\n");
            doubtful.reversed().stream().limit(20).forEach(pair -> text.append("  ").append(Names.dotted(pair.newName())).append(" = ").append(Names.dotted(pair.oldName()))
                    .append(String.format(Locale.ROOT, "  (%.0f%% alike)%n", pair.similarity() * 100)));
        }
        if (call.flag("preview", false)) {
            return text.append("This would change ").append(Reports.count(match.mappings().size(), "name", "names")).append(".").toString();
        }
        return text.append(Reports.renames(MappingApplier.apply(target, match.mappings(), "Take names from " + source.name(), MappingApplier.Options.DEFAULT, call.work()))).toString();
    }
}
