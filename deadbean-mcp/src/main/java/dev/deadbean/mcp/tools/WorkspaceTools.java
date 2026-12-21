package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;
import static dev.deadbean.mcp.tools.Common.path;
import static dev.deadbean.mcp.tools.Common.place;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

import dev.deadbean.DeadBean;
import dev.deadbean.Reports;
import dev.deadbean.analysis.Compare;
import dev.deadbean.analysis.Triage;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.SourceExporter;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.plugin.Tool;
import dev.deadbean.project.ProjectFile;
import dev.deadbean.search.SearchService;
import dev.deadbean.search.TextMatch;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ChangeSet;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Notes;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;
import dev.deadbean.workspace.WorkspaceLoader;
import org.objectweb.asm.tree.ClassNode;

/** Opening, looking around, saving and comparing. */
public final class WorkspaceTools {
    private WorkspaceTools() {
    }

    /** Everything that is open, as text. */
    public static String describeAll(DeadBean app) {
        if (app.workspaces().isEmpty()) {
            return "Nothing is open yet. Use open_file with the path of a jar, class file or folder.";
        }
        StringBuilder text = new StringBuilder();
        for (Workspace workspace : app.workspaces()) {
            text.append(Reports.workspace(workspace));
            if (workspace == app.active()) {
                text.append("  used when no workspace is given\n");
            }
        }
        return text.toString();
    }

    static List<Tool> opening() {
        return List.of(
                Tool.named("open_file", "Opens a compiled Java program: a jar, war, zip, class file, folder or .bean project. Returns the handle other tools use for it. "
                                + "The program is only read, never run")
                        .text("path", "Path of the file or folder", true)
                        .texts("libraries", "Jars the program depends on. They help to resolve types, above all when code is compiled again", false)
                        .readOnly()
                        .run(WorkspaceTools::open),

                Tool.named("list_workspaces", "Lists the programs that are open, with their size and whether they were changed")
                        .readOnly()
                        .run(call -> describeAll(call.app())),

                inWorkspace(Tool.named("add_library", "Adds a jar the open program depends on, so that types from it are known")
                        .text("path", "Path of the jar", true))
                        .readOnly()
                        .run(call -> {
                            Container library = call.app().addLibrary(call.workspace(), existing(call, "path"), call.work());
                            return "Added " + library.name() + " with " + Reports.count(library.classes().size(), "class", "classes");
                        }),

                inWorkspace(Tool.named("overview", "A first look at a program: what it is, where it starts, what it can do (network, files, other programs, cryptography ...), "
                                + "notable strings, and how it is protected against analysis. Start here"))
                        .readOnly()
                        .run(call -> Triage.of(call.workspace(), call.work()).toMarkdown()),

                inWorkspace(Tool.named("list_classes", "Lists classes with their declaration. Large programs are listed by package first; then ask for one package")
                        .text("package", "Only this package, or a pattern such as com.example.** or *Service", false)
                        .number("offset", "How many classes to skip", false)
                        .number("limit", "How many classes to list; 300 by default", false))
                        .readOnly()
                        .run(WorkspaceTools::listClasses),

                inWorkspace(Tool.named("list_files", "Lists the files in a program that are not classes, such as configuration and other resources")
                        .text("name", "Only paths that contain this text or match this pattern, such as *.properties", false)
                        .number("limit", "How many files to list; 300 by default", false))
                        .readOnly()
                        .run(WorkspaceTools::listFiles),

                inWorkspace(Tool.named("read_file", "Reads a file from the open program, such as META-INF/MANIFEST.MF. Binary files are shown as a hex dump")
                        .text("path", "Path inside the program. For files in an archive inside the program: inner.jar!/path", true)
                        .text("lines", "Only these lines, such as 100-200", false))
                        .readOnly()
                        .run(WorkspaceTools::readFile));
    }

    static List<Tool> saving() {
        return List.of(
                inWorkspace(Tool.named("compare", "Shows what is different: by default between the open program and how it was when opened. Can also compare with another version of the program. "
                                + "Without a class it lists which classes and members differ; with a class it shows the changed lines")
                        .text("with", "original (the default), the handle of another open program, or the path of a file", false)
                        .text("class", "Show the differences inside this class", false)
                        .choice("view", "What to compare inside the class; java by default", false, "java", "assembly"))
                        .readOnly()
                        .run(WorkspaceTools::compare),

                inWorkspace(Tool.named("history", "Lists all changes to the open program, takes back the last ones or applies them again")
                        .choice("action", "list by default", false, "list", "undo", "redo")
                        .number("steps", "How many steps to undo or redo; 1 by default", false))
                        .run(WorkspaceTools::history),

                inWorkspace(Tool.named("note", "Attaches a note to a class or member, for example what you found out about it. Notes are kept in projects and shown in the workbench. "
                                + "Without a class it lists all notes")
                        .text("class", "Class the note is about", false)
                        .text("member", "Method or field the note is about", false)
                        .text("text", "The note. Leave it out to read the note, or pass an empty text to delete it", false))
                        .run(WorkspaceTools::note),

                inWorkspace(Tool.named("write_file", "Adds or replaces a file in the open program that is not a class, such as a configuration file")
                        .text("path", "Path inside the program", true)
                        .text("text", "The new content", false)
                        .text("base64", "The new content of a binary file", false))
                        .run(WorkspaceTools::writeFile),

                inWorkspace(Tool.named("delete", "Removes a class, a method, a field or a file from the open program")
                        .text("class", "Class to remove, together with the classes nested in it", false)
                        .text("member", "Remove only this method or field of the class", false)
                        .text("path", "File to remove", false))
                        .run(WorkspaceTools::delete),

                inWorkspace(Tool.named("save", "Writes the open program or something made from it to disk. Until then all changes exist only in DeadBean")
                        .text("path", "File to write. For sources this can also be a folder", true)
                        .choice("what", "program (the default): the changed jar or class file. project: a .bean file to continue later, with history, names and notes. "
                                + "sources: all classes decompiled. mappings: the names that were changed", false, "program", "project", "sources", "mappings")
                        .text("format", "Format of mappings: tiny2 (the default), tiny1, enigma, proguard, srg, tsrg or simple", false)
                        .flag("overwrite", "Replace the file if it exists"))
                        .run(WorkspaceTools::save),

                Tool.named("close_workspace", "Closes a program. Unsaved changes are lost")
                        .text("workspace", "Handle of the program, such as w1", true)
                        .flag("discard_changes", "Close it although there are unsaved changes")
                        .run(call -> {
                            Workspace workspace = call.workspace();
                            if (workspace.isModified()) {
                                call.confirm(workspace.name() + " has unsaved changes. Close it anyway?", "discard_changes");
                            }
                            call.app().close(workspace);
                            return "Closed " + workspace.name();
                        }));
    }

    private static Path existing(Tool.Call call, String name) {
        Path file = path(call, name);
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("There is no file " + file);
        }
        return file;
    }

    private static Object open(Tool.Call call) throws IOException {
        Path file = existing(call, "path");
        for (Workspace open : call.app().workspaces()) {
            if (file.equals(open.primary().origin())) {
                call.app().setActive(open);
                return "This file was open already.\n\n" + Reports.workspace(open);
            }
        }
        List<Path> libraries = call.texts("libraries").stream().map(Common::path).toList();
        Workspace workspace = call.app().open(file, call.work());
        List<String> problems = new ArrayList<>();
        for (Path library : libraries) {
            try {
                call.app().addLibrary(workspace, library, call.work());
            } catch (IOException e) {
                problems.add("note: the library " + library + " could not be read: " + e.getMessage());
            }
        }
        return Reports.workspace(workspace) + String.join("\n", problems) + "\nUse overview for a first impression.";
    }

    private static Object listClasses(Tool.Call call) {
        String filter = call.text("package", null);
        List<ClassEntry> classes = new SearchService.Scope(filter, true).classes(call.workspace());
        if (classes.isEmpty()) {
            return filter == null ? "There are no classes." : "No class matches " + filter + ".";
        }
        int limit = Math.max(1, call.number("limit", 300));
        int offset = Math.max(0, call.number("offset", 0));
        if (filter == null && classes.size() > limit && offset == 0) {
            return Reports.count(classes.size(), "class", "classes") + " in these packages:\n\n" + Reports.packages(classes);
        }
        List<ClassEntry> shown = classes.stream().skip(offset).limit(limit).toList();
        int rest = classes.size() - offset - shown.size();
        return Reports.classes(shown) + (rest > 0 ? "\n" + rest + " more; continue with offset=" + (offset + shown.size()) : "");
    }

    private static Object listFiles(Tool.Call call) {
        String name = call.text("name", "");
        boolean pattern = name.contains("*") || name.contains("?");
        Predicate<String> filter = pattern ? Names.glob(name.contains("/") || name.contains("**") ? name : "**" + name).asMatchPredicate() : TextMatch.CONTAINS.compile(name, false);
        List<String> lines = new ArrayList<>();
        for (Container container : call.workspace().editable()) {
            String prefix = container.role() == Container.Role.EMBEDDED ? container.id() + "!/" : "";
            container.files().stream().filter(file -> filter.test(file.path())).forEach(file -> lines.add(prefix + file.path() + "  " + Reports.size(file.bytes().length)));
        }
        int limit = Math.max(1, call.number("limit", 300));
        return lines.isEmpty() ? "There are no such files." : String.join("\n", lines.subList(0, Math.min(limit, lines.size())))
                + (lines.size() > limit ? "\n\n" + (lines.size() - limit) + " more" : "");
    }

    private static Object readFile(Tool.Call call) {
        Common.Place place = place(call.workspace(), call.text("path")).require();
        if (place.entry() instanceof ClassEntry type) {
            return "This is the class " + Names.dotted(type.name()) + ". Use decompile or disassemble to read it.";
        }
        String text = ((FileEntry) place.entry()).text();
        return text != null ? Common.lines(call, text) : Reports.size(place.entry().bytes().length) + " of binary data\n\n" + hexDump(place.entry().bytes(), 512);
    }

    private static String hexDump(byte[] bytes, int limit) {
        StringBuilder text = new StringBuilder();
        for (int row = 0; row < Math.min(limit, bytes.length); row += 16) {
            StringBuilder hex = new StringBuilder();
            StringBuilder ascii = new StringBuilder();
            for (int i = row; i < Math.min(bytes.length, row + 16); i++) {
                hex.append(String.format("%02x ", bytes[i] & 0xFF));
                ascii.append(bytes[i] >= 32 && bytes[i] < 127 ? (char) bytes[i] : '.');
            }
            text.append(String.format("%08x  %-48s %s%n", row, hex, ascii));
        }
        return text.append(bytes.length > limit ? "...\n" : "").toString();
    }

    private static Object writeFile(Tool.Call call) {
        if (call.has("text") == call.has("base64")) {
            throw new IllegalArgumentException("Pass the content either as text or as base64");
        }
        byte[] content = call.has("text") ? call.text("text").getBytes(StandardCharsets.UTF_8) : Base64.getMimeDecoder().decode(call.text("base64"));
        Workspace workspace = call.workspace();
        Common.Place place = place(workspace, call.text("path"));
        if (place.path().isBlank() || place.path().endsWith("/")) {
            throw new IllegalArgumentException("The path must name a file");
        }
        if (place.path().endsWith(".class")) {
            workspace.edit("Write " + place.path(), edit -> edit.put(place.container(), ClassEntry.of(place.path(), content, Entry.Meta.DEFAULT)));
        } else {
            workspace.edit("Write " + place.path(), edit -> edit.put(place.container(), new FileEntry(place.path(), content)));
        }
        return (place.entry() == null ? "Added " : "Replaced ") + place.path() + ", " + Reports.size(content.length);
    }

    private static Object delete(Tool.Call call) {
        Workspace workspace = call.workspace();
        if (call.has("path") == call.has("class")) {
            throw new IllegalArgumentException("Say what to delete: a class, a class and a member, or a path");
        }
        if (call.has("path")) {
            Common.Place place = place(workspace, call.text("path")).require();
            workspace.edit("Delete " + place.path(), edit -> edit.remove(place.container(), place.entry().path()));
            return "Deleted " + place.path();
        }
        Lookup.Target target = Common.target(call).requireEditable();
        String name = target.type().name();
        if (target.member() != null) {
            ClassNode node = target.type().node();
            if (target.member().method()) {
                node.methods.removeIf(method -> method.name.equals(target.member().name()) && method.desc.equals(target.member().desc()));
            } else {
                node.fields.removeIf(field -> field.name.equals(target.member().name()) && field.desc.equals(target.member().desc()));
            }
            byte[] bytes = ClassNodes.write(node, workspace.hierarchy(), List.of());
            workspace.edit("Delete " + target, edit -> edit.replaceClass(target.container(), target.type(), bytes));
            return "Deleted " + target;
        }
        List<ClassEntry> doomed = target.container().classes().values().stream().filter(entry -> entry.name().equals(name) || entry.name().startsWith(name + "$")).toList();
        workspace.edit("Delete " + Names.dotted(name), edit -> doomed.forEach(entry -> edit.remove(target.container(), entry.path())));
        return "Deleted " + Names.preview(doomed.stream().map(entry -> Names.dotted(entry.name())).toList(), 20);
    }

    private static Object save(Tool.Call call) throws IOException {
        Workspace workspace = call.workspace();
        Path target = path(call, "path");
        String what = call.text("what", target.toString().endsWith(ProjectFile.EXTENSION) ? "project" : "program");
        boolean folder = what.equals("sources") && !target.toString().toLowerCase(Locale.ROOT).matches(".*\\.(zip|jar)");
        if (!folder) {
            Common.confirmReplacing(call, target);
        } else if (Files.isDirectory(target)) {
            try (Stream<Path> content = Files.list(target)) {
                if (content.findAny().isPresent()) {
                    call.confirm(target + " is not empty. Write into it anyway?", "overwrite");
                }
            }
        }
        switch (what) {
            case "project" -> {
                ProjectFile.save(workspace, target);
                return "Saved the project as " + target;
            }
            case "sources" -> {
                SourceExporter.Result result = SourceExporter.export(call.app().decompilers(), workspace, target, DecompileService.AUTO, call.work());
                return "Wrote " + Reports.count(result.files(), "source file", "source files") + " to " + target
                        + (result.problems().isEmpty() ? "" : "\nNot decompiled:\n" + String.join("\n", result.problems()));
            }
            case "mappings" -> {
                Mappings names = workspace.renames();
                if (names.isEmpty()) {
                    throw new IllegalArgumentException("Nothing has been renamed, so there are no mappings to save");
                }
                MappingFormat format = call.app().mappingFormats().byId(call.text("format", "tiny2"));
                Files.createDirectories(target.getParent());
                Files.writeString(target, format.write(names));
                return "Saved " + Reports.count(names.size(), "name", "names") + " as " + format.displayName() + " to " + target;
            }
            default -> {
                WorkspaceExporter.Result result = WorkspaceExporter.export(workspace, target, call.work());
                StringBuilder text = new StringBuilder("Saved ").append(target).append(" (").append(Reports.size(Files.size(target))).append(")\n");
                result.notes().forEach(note -> text.append("note: ").append(note).append('\n'));
                return text.toString();
            }
        }
    }

    private static Object history(Tool.Call call) {
        Workspace workspace = call.workspace();
        String action = call.text("action", "list");
        if (!action.equals("list")) {
            List<String> done = new ArrayList<>();
            for (int i = 0; i < Math.max(1, call.number("steps", 1)); i++) {
                ChangeSet change = action.equals("undo") ? workspace.undo() : workspace.redo();
                if (change == null) {
                    break;
                }
                done.add(change.label());
            }
            return done.isEmpty() ? "There is nothing to " + action + "." : (action.equals("undo") ? "Undone: " : "Applied again: ") + String.join("; ", done);
        }
        List<ChangeSet> steps = workspace.history().reversed();
        if (steps.isEmpty()) {
            return "Nothing has been changed.";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) {
            ChangeSet step = steps.get(i);
            LocalTime when = LocalTime.ofInstant(step.when(), ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS);
            text.append(i + 1).append(". ").append(step.label()).append("  (").append(step.actor()).append(", ").append(when).append(")\n");
        }
        if (!workspace.undone().isEmpty()) {
            text.append(Reports.count(workspace.undone().size(), "step", "steps")).append(" can be applied again with redo\n");
        }
        return text.toString();
    }

    private static Object note(Tool.Call call) {
        Notes notes = call.workspace().notes();
        if (!call.has("class")) {
            Map<String, String> all = notes.all();
            StringBuilder text = new StringBuilder();
            all.forEach((key, note) -> text.append(key.replace('/', '.')).append("\n    ").append(note.replace("\n", "\n    ")).append('\n'));
            return all.isEmpty() ? "There are no notes." : text.toString();
        }
        Lookup.Target target = Common.target(call);
        String key = Notes.key(target.type().name(), target.member() == null ? null : target.member().id());
        if (!call.has("text")) {
            String note = notes.get(key);
            return note == null ? "There is no note on " + target + "." : note;
        }
        notes.put(key, call.text("text"));
        return call.text("text").isBlank() ? "Deleted the note on " + target : "Noted on " + target;
    }

    private static Object compare(Tool.Call call) throws IOException {
        Workspace workspace = call.workspace();
        String other = call.text("with", "original");
        Workspace before;
        boolean own = other.equals("original");
        if (own) {
            before = workspace.original();
        } else {
            Workspace open = call.app().workspaces().stream().filter(candidate -> candidate.id().equals(other)).findFirst().orElse(null);
            // Opened only for this comparison, so it does not show up among the open programs.
            before = open != null ? open : new WorkspaceLoader(call.app().importers()).open(Common.path(other), call.work());
        }
        if (!call.has("class")) {
            StringBuilder text = new StringBuilder(own ? "Changes since the program was opened\n\n" : "From " + before.name() + " to " + workspace.name() + "\n\n");
            List<Container> now = own ? workspace.editable() : List.of(workspace.primary());
            List<Container> then = own ? before.editable() : List.of(before.primary());
            boolean same = true;
            for (int i = 0; i < now.size(); i++) {
                Compare.Difference difference = Compare.containers(then.get(i), now.get(i));
                if (!difference.isEmpty()) {
                    same = false;
                    text.append(i == 0 ? "" : "In " + now.get(i).id() + ":\n").append(Reports.difference(difference, 200));
                }
            }
            return same ? "No differences." : text.toString();
        }
        String view = call.text("view", "java");
        String name = call.text("class");
        String[] texts = new String[2];
        IllegalArgumentException missing = null;
        for (int i = 0; i < 2; i++) {
            Workspace side = i == 0 ? before : workspace;
            try {
                ClassEntry entry = Lookup.type(side, name).type();
                texts[i] = view.equals("java") ? call.app().decompilers().decompile(side, entry.name(), DecompileService.AUTO, call.work()).text()
                        : Disassembler.disassemble(entry.node(), Disassembler.Options.COMPACT, null).text();
            } catch (IllegalArgumentException e) {
                missing = e;
                texts[i] = "";
            }
        }
        if (texts[0].isEmpty() && texts[1].isEmpty()) {
            throw missing;
        }
        String difference = Compare.unified(texts[0], texts[1], own ? "original" : before.name(), workspace.name(), 3);
        return difference.isEmpty() ? "The class is the same on both sides." : difference;
    }
}
