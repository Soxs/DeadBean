package dev.deadbean.ui;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import javax.swing.Icon;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.plugin.MenuAction;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ChangeSet;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Notes;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.ClassNode;

/** Everything a person can do, for menus, buttons, keys and the command palette. */
final class Actions {
    /**
     * @param group the menu it belongs to
     * @param key   null when there is no shortcut
     * @param icon  null when it has none
     */
    record Command(String id, String title, String group, KeyStroke key, Icon icon, BooleanSupplier enabled, Runnable run) {
    }

    private static final int MOST_USAGES = 5_000;

    private final Workbench bench;
    private final List<Command> commands = new ArrayList<>();

    Actions(Workbench bench) {
        this.bench = bench;
        BooleanSupplier always = () -> true;
        BooleanSupplier open = () -> bench.app.active() != null;
        BooleanSupplier editor = () -> bench.editors.current() != null;
        BooleanSupplier type = () -> bench.editors.current() instanceof ClassEditor;
        BooleanSupplier member = () -> member() != null;
        BooleanSupplier method = () -> member() != null && member()[2] != null && member()[2].startsWith("(");

        add("open", "Open...", "File", ctrl(KeyEvent.VK_O), Icons.OPEN, always, () -> bench.dialogs.open());
        add("attach", "Attach to a running program...", "File", null, Icons.LINK, always, () -> bench.dialogs.attach());
        add("library", "Add library...", "File", null, null, open, () -> bench.dialogs.addLibrary());
        separator("File");
        add("save", "Save changes in this tab", "File", ctrl(KeyEvent.VK_S), null, () -> bench.editors.current() != null && bench.editors.current().isDirty(), () -> bench.editors.current().save());
        add("export", "Save program as...", "File", ctrl(KeyEvent.VK_S, InputEvent.SHIFT_DOWN_MASK), Icons.SAVE, open, () -> bench.dialogs.saveProgram());
        add("project", "Save project...", "File", null, null, open, () -> bench.dialogs.saveProject());
        add("sources", "Save sources...", "File", null, null, open, () -> bench.dialogs.saveSources());
        add("push", "Send changes to the running program", "File", null, null, () -> open.getAsBoolean() && bench.app.jvms().isConnected(bench.app.active()), this::push);
        separator("File");
        add("close-program", "Close program", "File", null, null, open, () -> bench.closeProgram(bench.app.active()));
        add("settings", "Settings...", "File", ctrl(KeyEvent.VK_COMMA), Icons.SETTINGS, always, () -> bench.dialogs.settings());
        add("quit", "Quit", "File", null, null, always, () -> bench.quit());

        add("undo", "Undo the last change", "Edit", ctrl(KeyEvent.VK_Z, InputEvent.ALT_DOWN_MASK), Icons.UNDO, () -> open.getAsBoolean() && !bench.app.active().history().isEmpty(), this::undo);
        add("redo", "Redo", "Edit", ctrl(KeyEvent.VK_Y, InputEvent.ALT_DOWN_MASK), Icons.REDO, () -> open.getAsBoolean() && !bench.app.active().undone().isEmpty(), this::redo);
        separator("Edit");
        add("rename", "Rename...", "Edit", key(KeyEvent.VK_F2), Icons.NAMES, () -> member() != null || type.getAsBoolean(), this::renameHere);
        add("add-member", "Add a method or field...", "Edit", null, null, type, () -> bench.dialogs.addMember((ClassEditor) bench.editors.current()));
        add("note", "Write a note...", "Edit", null, Icons.NOTE, () -> member() != null || type.getAsBoolean(), this::noteHere);

        add("find-class", "Go to class...", "Go", ctrl(KeyEvent.VK_N), null, open, () -> bench.frame.palette("@"));
        add("palette", "Search commands...", "Go", ctrl(KeyEvent.VK_P, InputEvent.SHIFT_DOWN_MASK), null, always, () -> bench.frame.palette(">"));
        add("search", "Search in the program", "Go", ctrl(KeyEvent.VK_F, InputEvent.SHIFT_DOWN_MASK), Icons.SEARCH, open, () -> bench.frame.search(selection()));
        separator("Go");
        add("back", "Back", "Go", alt(KeyEvent.VK_LEFT), Icons.BACK, () -> bench.navigator.canGoBack(), () -> bench.navigator.back());
        add("forward", "Forward", "Go", alt(KeyEvent.VK_RIGHT), Icons.FORWARD, () -> bench.navigator.canGoForward(), () -> bench.navigator.forward());
        separator("Go");
        add("usages", "Find usages", "Go", alt(KeyEvent.VK_F7), null, () -> member() != null || type.getAsBoolean(), this::usagesHere);
        add("calls", "Call graph", "Go", ctrl(KeyEvent.VK_H, InputEvent.ALT_DOWN_MASK), Icons.GRAPH, method, () -> callGraph(workspace(), member()[0], member()[1], member()[2]));
        add("hierarchy", "Class hierarchy", "Go", ctrl(KeyEvent.VK_H), null, type, () -> hierarchy(workspace(), member() == null ? current().outermost() : member()[0]));
        separator("Go");
        add("next-tab", "Next tab", "Go", KeyStroke.getKeyStroke(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK), null, editor, () -> bench.editors.next(1));
        add("previous-tab", "Previous tab", "Go", KeyStroke.getKeyStroke(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), null, editor, () -> bench.editors.next(-1));
        add("close-tab", "Close tab", "Go", ctrl(KeyEvent.VK_W), null, editor, () -> bench.editors.close(bench.editors.current()));

        int digit = KeyEvent.VK_1;
        for (String view : ClassEditor.VIEWS) {
            add("view-" + view.toLowerCase(), "Show as " + view.toLowerCase().replace("java", "Java"), "View", ctrl(digit++), null, type, () -> current().select(view));
        }
        separator("View");
        add("tools", "Show or hide the lower panel", "View", ctrl(KeyEvent.VK_J), null, always, () -> bench.frame.toggleTools());
        add("outline", "Show or hide the outline", "View", ctrl(KeyEvent.VK_J, InputEvent.SHIFT_DOWN_MASK), null, always, () -> bench.frame.toggleOutline());
        add("theme", "Switch between dark and light", "View", null, null, always, () -> bench.switchTheme());

        add("overview", "Overview", "Analyze", ctrl(KeyEvent.VK_I), Icons.LIST, open, () -> bench.overview(bench.app.active()));
        add("deobfuscate", "Deobfuscate...", "Analyze", ctrl(KeyEvent.VK_D, InputEvent.SHIFT_DOWN_MASK), Icons.WAND, open, () -> bench.dialogs.deobfuscate(null));
        add("suggest-names", "Suggest names...", "Analyze", null, Icons.NAMES, open, () -> bench.dialogs.suggestNames());
        add("run-method", "Run method safely...", "Analyze", ctrl(KeyEvent.VK_R), Icons.RUN, method, () -> bench.dialogs.runMethod(workspace(), member()[0], member()[1], member()[2]));
        separator("Analyze");
        add("compare", "Compare with another version...", "Analyze", null, Icons.COMPARE, open, () -> bench.dialogs.compare());
        add("changes", "Show all changes", "Analyze", null, null, () -> open.getAsBoolean() && !bench.app.active().history().isEmpty(), this::compareWithOriginal);
        add("match", "Take names from another version...", "Analyze", null, null, open, () -> bench.dialogs.matchVersions());
        separator("Analyze");
        add("import-mappings", "Import mappings...", "Analyze", null, null, open, () -> bench.dialogs.importMappings());
        add("export-mappings", "Export mappings...", "Analyze", null, null, open, () -> bench.dialogs.exportMappings());

        add("script", "New script", "Tools", null, Icons.TERMINAL, always, () -> bench.editors.open(new ScriptEditor(bench, null)));
        add("open-script", "Open script...", "Tools", null, null, always, () -> bench.dialogs.openScript());
        separator("Tools");
        add("agents", "Connect an AI agent...", "Tools", null, Icons.AGENT, always, () -> bench.dialogs.agents());
        add("plugins", "Manage plugins...", "Tools", null, Icons.PLUGIN, always, () -> bench.dialogs.plugins());

        for (String topic : dev.deadbean.Guides.topics()) {
            add("guide-" + topic, dev.deadbean.Guides.title(topic), "Help", null, null, always, () -> bench.showGuide(topic));
        }
        separator("Help");
        add("website", "DeadBean on GitHub", "Help", null, null, always, () -> bench.browse("https://github.com/Soxs/DeadBean"));
        add("about", "About DeadBean", "Help", null, null, always, () -> bench.dialogs.about());
    }

    private static KeyStroke ctrl(int key) {
        return CodeArea.control(key, 0);
    }

    private static KeyStroke ctrl(int key, int more) {
        return CodeArea.control(key, more);
    }

    private static KeyStroke alt(int key) {
        return CodeArea.alt(key);
    }

    private static KeyStroke key(int key) {
        return KeyStroke.getKeyStroke(key, 0);
    }

    private void add(String id, String title, String group, KeyStroke key, Icon icon, BooleanSupplier enabled, Runnable run) {
        commands.add(new Command(id, title, group, key, icon, enabled, run));
    }

    private void separator(String group) {
        commands.add(new Command("", "", group, null, null, () -> false, () -> { }));
    }

    /** All commands. Those without a title are separators. */
    List<Command> commands() {
        return commands;
    }

    Command command(String id) {
        return commands.stream().filter(command -> command.id().equals(id)).findFirst().orElseThrow();
    }

    // ---- where the person is

    private ClassEditor current() {
        return bench.editors.current() instanceof ClassEditor editor ? editor : null;
    }

    private Workspace workspace() {
        return current() == null ? bench.app.active() : current().workspace;
    }

    /** Owner, name and descriptor of what the caret is on, or of the member around it. */
    private String[] member() {
        ClassEditor editor = current();
        if (editor == null) {
            return null;
        }
        String[] symbol = editor.symbolAtCaret();
        return symbol != null ? symbol : editor.currentMember();
    }

    private String selection() {
        ClassEditor editor = current();
        return editor == null ? null : editor.selectedText();
    }

    // ---- menus

    /** Fills a menu for a class or member. */
    void fillMenu(JPopupMenu menu, Workspace workspace, String owner, String name, String desc, boolean elsewhere) {
        Workspace.Location location = workspace.find(owner);
        ClassEntry entry = workspace.resolve(owner);
        boolean method = desc != null && desc.startsWith("(");
        boolean own = location != null && location.container().role() != Container.Role.LIBRARY;
        if (elsewhere && entry != null) {
            menu.add(Swing.item("Go to declaration", key(KeyEvent.VK_F12), () -> {
                bench.navigator.remember();
                bench.openDeclaration(workspace, owner, name, desc);
            }));
        }
        menu.add(Swing.item("Find usages", alt(KeyEvent.VK_F7), () -> usages(workspace, owner, name, desc)));
        if (method) {
            menu.add(Swing.item("Call graph", null, () -> callGraph(workspace, owner, name, desc)));
        }
        if (name == null) {
            menu.add(Swing.item("Class hierarchy", null, () -> hierarchy(workspace, owner)));
        }
        if (own) {
            menu.addSeparator();
            if (name == null || !name.startsWith("<")) {
                menu.add(Swing.item("Rename...", key(KeyEvent.VK_F2), () -> rename(workspace, owner, name, desc)));
            }
            menu.add(Swing.item("Write a note...", null, () -> note(workspace, owner, name, desc)));
            if (method && entry.info().method(name, desc) != null && entry.info().method(name, desc).codeLength() > 0) {
                menu.add(Swing.item("Run safely...", null, () -> bench.dialogs.runMethod(workspace, owner, name, desc)));
            }
            if (name == null) {
                menu.add(Swing.item("Deobfuscate this class...", null, () -> bench.dialogs.deobfuscate(Names.dotted(owner))));
            }
            menu.add(Swing.item("Delete", null, () -> delete(workspace, owner, name, desc)));
        }
        List<MenuAction> more = bench.app.plugins().menuActions().stream().filter(action -> action.place() == (name == null ? MenuAction.Place.CLASS : MenuAction.Place.MEMBER)).toList();
        if (!more.isEmpty()) {
            menu.addSeparator();
            more.forEach(action -> menu.add(Swing.item(action.title(), null, () -> runPluginAction(action, workspace, owner, name == null ? null : method ? name + desc : name))));
        }
        menu.addSeparator();
        String reference = Names.dotted(owner) + (name == null ? "" : "." + Describe.member(method ? name + desc : name));
        menu.add(Swing.item("Copy name", null, () -> {
            Swing.copy(reference);
            bench.status("Copied " + reference);
        }));
    }

    void runPluginAction(MenuAction action, Workspace workspace, String className, String member) {
        bench.tasks.run(action.title(), work -> {
            action.action().run(new PluginTarget(bench, workspace, className, member));
            return null;
        }, done -> { });
    }

    JPopupMenu menuFor(ProgramTree.Item item) {
        JPopupMenu menu = new JPopupMenu();
        if (item == null) {
            menu.add(Swing.item("Open...", ctrl(KeyEvent.VK_O), () -> bench.dialogs.open()));
            return menu;
        }
        Workspace workspace = item.workspace();
        switch (item.kind()) {
            case CLASS -> {
                menu.add(Swing.item("Open", null, () -> bench.openClass(workspace, item.name(), null, null)));
                menu.addSeparator();
                fillMenu(menu, workspace, item.name(), null, null, false);
            }
            case PROGRAM -> {
                menu.add(Swing.item("Overview", null, () -> bench.overview(workspace)));
                menu.add(Swing.item("Search...", null, () -> bench.frame.search(null)));
                menu.addSeparator();
                menu.add(Swing.item("Deobfuscate...", null, () -> bench.dialogs.deobfuscate(null)));
                menu.add(Swing.item("Suggest names...", null, () -> bench.dialogs.suggestNames()));
                menu.add(Swing.item("Compare with another version...", null, () -> bench.dialogs.compare()));
                menu.addSeparator();
                menu.add(Swing.item("Add library...", null, () -> bench.dialogs.addLibrary()));
                menu.add(Swing.item("Save program as...", null, () -> bench.dialogs.saveProgram()));
                menu.add(Swing.item("Save project...", null, () -> bench.dialogs.saveProject()));
                menu.add(Swing.item("Save sources...", null, () -> bench.dialogs.saveSources()));
                menu.addSeparator();
                menu.add(Swing.item("Close", null, () -> bench.closeProgram(workspace)));
            }
            case PACKAGE -> {
                menu.add(Swing.item("Rename package...", key(KeyEvent.VK_F2), () -> rename(item)));
                menu.add(Swing.item("Deobfuscate this package...", null, () -> bench.dialogs.deobfuscate(Names.dotted(item.name()))));
                menu.add(Swing.item("Delete", key(KeyEvent.VK_DELETE), () -> delete(item)));
                menu.addSeparator();
                menu.add(Swing.item("Copy name", null, () -> Swing.copy(Names.dotted(item.name()))));
            }
            case FILE -> {
                menu.add(Swing.item("Open", null, () -> bench.openFile(workspace, item.container(), item.name())));
                menu.add(Swing.item("Save a copy...", null, () -> {
                    Path target = bench.dialogs.saveAs("Save a copy", item.label());
                    if (target != null) {
                        bench.tasks.run("Saving", work -> Files.write(target, item.container().entry(item.name()).bytes()), done -> bench.status("Saved " + target));
                    }
                }));
                menu.add(Swing.item("Replace with a file...", null, () -> bench.dialogs.replaceFile(item)));
                menu.add(Swing.item("Delete", key(KeyEvent.VK_DELETE), () -> delete(item)));
                menu.addSeparator();
                menu.add(Swing.item("Copy path", null, () -> Swing.copy(item.name())));
            }
            case LIBRARY -> menu.add(Swing.item("Remove library", null, () -> workspace.removeLibrary(item.container())));
            case LIBRARIES -> menu.add(Swing.item("Add library...", null, () -> bench.dialogs.addLibrary()));
            default -> menu.add(Swing.item("Search...", null, () -> bench.frame.search(null)));
        }
        return menu;
    }

    // ---- finding

    private void usagesHere() {
        String[] member = member();
        if (member != null) {
            usages(workspace(), member[0], member[1], member[2]);
        } else if (current() != null) {
            usages(workspace(), current().outermost(), null, null);
        }
    }

    void usages(Workspace workspace, String owner, String name, String desc) {
        String title = "Usages: " + (name == null || name.equals("<init>") ? Names.simple(owner) : name);
        bench.tasks.run("Finding usages", work -> name == null ? SearchService.usagesOfClass(workspace, owner, SearchService.Scope.ALL, MOST_USAGES, work)
                : SearchService.usagesOfMember(workspace, owner, name, desc, SearchService.Scope.ALL, MOST_USAGES, work), results -> {
                    if (results.total() == 0) {
                        bench.status("Nothing in the program uses " + (name == null ? Names.simple(owner) : name));
                        return;
                    }
                    ResultsPanel panel = new ResultsPanel(bench, workspace);
                    panel.show(results);
                    bench.frame.showResults(title, panel);
                });
    }

    void callGraph(Workspace workspace, String owner, String name, String desc) {
        bench.editors.open(new CallGraphEditor(bench, workspace, owner, name, desc));
    }

    void hierarchy(Workspace workspace, String className) {
        bench.frame.showResults("Hierarchy: " + Names.simple(className), new HierarchyPanel(bench, workspace, className));
    }

    // ---- changing

    void undo() {
        step("Undoing", true);
    }

    void redo() {
        step("Redoing", false);
    }

    private void step(String title, boolean back) {
        Workspace workspace = bench.app.active();
        if (workspace == null) {
            return;
        }
        bench.tasks.run(title, work -> back ? workspace.undo() : workspace.redo(), (ChangeSet change) -> bench.status(change == null ? "There is nothing to " + (back ? "undo" : "redo")
                : (back ? "Undone: " : "Applied again: ") + change.label()));
    }

    void compareWithOriginal() {
        Workspace workspace = bench.app.active();
        if (workspace != null) {
            bench.editors.open(new CompareEditor(bench, "Changes", workspace.original(), workspace));
        }
    }

    private void renameHere() {
        String[] member = member();
        if (member != null) {
            rename(workspace(), member[0], member[1], member[2]);
        } else if (current() != null) {
            rename(workspace(), current().outermost(), null, null);
        }
    }

    void rename(ProgramTree.Item item) {
        if (item == null) {
            return;
        }
        if (item.kind() == ProgramTree.Kind.CLASS) {
            rename(item.workspace(), item.name(), null, null);
        } else if (item.kind() == ProgramTree.Kind.PACKAGE) {
            String from = Names.dotted(item.name());
            String to = bench.dialogs.name("Rename package", from, from, text -> Names.isJavaClassName(Names.internal(text)) ? null : "Not a valid package name");
            if (to != null) {
                Mappings names = new Mappings();
                String target = Names.internal(to);
                for (ClassEntry entry : item.workspace().classes(true)) {
                    if (entry.name().startsWith(item.name() + "/")) {
                        names.mapClass(entry.name(), target + entry.name().substring(item.name().length()));
                    }
                }
                apply(item.workspace(), names, "Rename " + from + " to " + to);
            }
        }
    }

    void rename(Workspace workspace, String owner, String name, String desc) {
        Workspace.Location location = workspace.find(owner);
        if (location == null || location.container().role() == Container.Role.LIBRARY) {
            bench.status(Names.dotted(owner) + " is not part of the program, so it cannot be renamed");
            return;
        }
        boolean type = name == null || name.equals("<init>");
        // Inherited members are renamed where they are declared.
        var declaration = type ? null : desc != null && desc.startsWith("(") ? workspace.hierarchy().findMethod(owner, name, desc) : workspace.hierarchy().findField(owner, name, desc);
        String realOwner = declaration == null ? owner : declaration.owner().name();
        String current = type ? Names.dotted(owner) : name;
        String to = bench.dialogs.name(type ? "Rename class" : desc != null && desc.startsWith("(") ? "Rename method" : "Rename field", current, type ? Names.simple(owner).substring(Names.simple(owner).lastIndexOf('$') + 1) : name,
                text -> (type ? Names.isJavaClassName(Names.internal(text)) : Names.isJavaIdentifier(text)) ? null : "Not a valid Java name");
        if (to == null) {
            return;
        }
        Mappings names = new Mappings();
        if (type) {
            names.renameClass(owner, to);
        } else if (desc != null && desc.startsWith("(")) {
            names.mapMethod(realOwner, name, desc, to);
        } else {
            names.mapField(realOwner, name, desc, to);
        }
        apply(workspace, names, "Rename " + (type ? Names.dotted(owner) : Names.simple(realOwner) + "." + name) + " to " + to);
    }

    void apply(Workspace workspace, Mappings names, String label) {
        bench.tasks.run("Renaming", work -> MappingApplier.apply(workspace, names, label, MappingApplier.Options.DEFAULT, work), result -> {
            if (result.applied().isEmpty()) {
                bench.dialogs.message("Nothing was renamed", result.warnings().isEmpty() ? "The names are the same as before." : String.join("\n", result.warnings()));
            } else if (!result.warnings().isEmpty()) {
                bench.dialogs.message("Renamed, with notes", String.join("\n", result.warnings().subList(0, Math.min(12, result.warnings().size()))));
            } else {
                bench.status(dev.deadbean.Reports.renames(result).strip());
            }
        });
    }

    private void noteHere() {
        String[] member = member();
        if (member != null) {
            note(workspace(), member[0], member[1], member[2]);
        } else if (current() != null) {
            note(workspace(), current().outermost(), null, null);
        }
    }

    void note(Workspace workspace, String owner, String name, String desc) {
        String key = Notes.key(owner, name == null ? null : desc != null && desc.startsWith("(") ? name + desc : name);
        String text = bench.dialogs.text("Note on " + (name == null ? Names.simple(owner) : name), workspace.notes().get(key));
        if (text != null) {
            workspace.notes().put(key, text);
        }
    }

    void delete(ProgramTree.Item item) {
        if (item == null) {
            return;
        }
        Workspace workspace = item.workspace();
        switch (item.kind()) {
            case CLASS -> delete(workspace, item.name(), null, null);
            case FILE -> workspace.edit("Delete " + item.label(), edit -> edit.remove(item.container(), item.name()));
            case PACKAGE -> {
                List<ClassEntry> doomed = item.container().classes().values().stream().filter(entry -> entry.name().startsWith(item.name() + "/")).toList();
                int answer = JOptionPane.showConfirmDialog(bench.frame, "Delete " + doomed.size() + " classes in " + Names.dotted(item.name()) + "? You can undo this.", "Delete package", JOptionPane.OK_CANCEL_OPTION);
                if (answer == JOptionPane.OK_OPTION) {
                    workspace.edit("Delete " + Names.dotted(item.name()), edit -> doomed.forEach(entry -> edit.remove(item.container(), entry.path())));
                }
            }
            default -> { }
        }
    }

    private void delete(Workspace workspace, String owner, String name, String desc) {
        Workspace.Location location = workspace.find(owner);
        if (location == null) {
            return;
        }
        if (name == null) {
            workspace.edit("Delete " + Names.dotted(owner), edit -> location.container().classes().values().stream()
                    .filter(entry -> entry.name().equals(owner) || entry.name().startsWith(owner + "$")).forEach(entry -> edit.remove(location.container(), entry.path())));
            bench.status("Deleted " + Names.dotted(owner) + ". Undo brings it back");
            return;
        }
        MemberInfo member = desc != null && desc.startsWith("(") ? location.entry().info().method(name, desc) : location.entry().info().field(name, desc);
        if (member == null) {
            return;
        }
        bench.tasks.run("Deleting", work -> {
            ClassNode node = location.entry().node();
            if (member.method()) {
                node.methods.removeIf(method -> method.name.equals(name) && method.desc.equals(member.desc()));
            } else {
                node.fields.removeIf(field -> field.name.equals(name) && field.desc.equals(member.desc()));
            }
            byte[] bytes = ClassNodes.write(node, workspace.hierarchy(), List.of());
            return workspace.edit("Delete " + Names.dotted(owner) + "." + name, edit -> edit.replaceClass(location.container(), location.entry(), bytes));
        }, done -> bench.status("Deleted " + name + ". Undo brings it back"));
    }

    private void push() {
        Workspace workspace = bench.app.active();
        bench.tasks.run("Sending changes", work -> bench.app.jvms().push(workspace), problems -> {
            if (problems.isEmpty()) {
                bench.status("The running program uses your changes now");
            } else {
                StringBuilder text = new StringBuilder();
                problems.forEach((name, problem) -> text.append(Names.dotted(name)).append(": ").append(problem).append('\n'));
                bench.dialogs.message("Some classes were refused", text.toString().strip());
            }
        });
    }
}
