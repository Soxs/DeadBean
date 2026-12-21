package dev.deadbean.ui;

import java.awt.Desktop;
import java.awt.Frame;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.analysis.Triage;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.mcp.AgentSettings;
import dev.deadbean.mcp.HttpTransport;
import dev.deadbean.mcp.LocalLink;
import dev.deadbean.mcp.McpServer;
import dev.deadbean.plugin.Command;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;
import dev.deadbean.workspace.WorkspaceLoader;

/** The desktop application. Brings the engine, the window and connected agents together. */
public final class Workbench {
    private static final int MOST_RECENT = 12;

    final DeadBean app;
    final McpServer server;
    final AgentSettings agentSettings;
    final Tasks tasks;
    final Navigator navigator;
    final Dialogs dialogs;
    final Actions actions;
    final AgentPanel agentPanel;
    final EditorTabs editors;
    final MainFrame frame;
    private final WelcomePanel welcome;
    private final CountDownLatch closed = new CountDownLatch(1);
    private LocalLink link;
    private HttpTransport http;

    Workbench(DeadBean app) {
        this.app = app;
        this.agentSettings = new AgentSettings(app.settings());
        this.server = new McpServer(app, agentSettings.access());
        this.tasks = new Tasks(failure -> fail(failure.title(), failure.problem()));
        this.navigator = new Navigator(this);
        this.dialogs = new Dialogs(this);
        this.agentPanel = new AgentPanel(this);
        this.welcome = new WelcomePanel(this);
        this.editors = new EditorTabs(this, welcome);
        this.actions = new Actions(this);
        this.frame = new MainFrame(this);
        server.addCallListener(agentPanel);
        app.addLogListener(line -> SwingUtilities.invokeLater(() -> frame.addLog(line)));
        app.addWorkspaceListener(workspace -> {
            workspace.addListener(event -> SwingUtilities.invokeLater(() -> changed(event)));
            SwingUtilities.invokeLater(() -> opened(workspace));
        });
        app.plugins().addListener(() -> SwingUtilities.invokeLater(frame::pluginsChanged));
        new Timer(1_000, e -> frame.updateAgents()).start();
    }

    /**
     * Opens the workbench, and waits until it is closed. When one is open already, the files go there.
     *
     * @param files what to open in it
     */
    public static void run(List<Path> files) throws Exception {
        Path home = DeadBean.defaultHome();
        List<Path> absolute = files.stream().map(file -> file.toAbsolutePath().normalize()).toList();
        if (LocalLink.forward(home, absolute)) {
            return;
        }
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        System.setProperty("apple.awt.application.name", "DeadBean");
        System.setProperty("apple.awt.application.appearance", "system");
        DeadBean app = new DeadBean(home);
        Workbench[] bench = new Workbench[1];
        SwingUtilities.invokeAndWait(() -> {
            AssemblyTokens.register();
            Themes.install(app.settings());
            bench[0] = new Workbench(app);
            bench[0].frame.setVisible(true);
        });
        Thread.setDefaultUncaughtExceptionHandler((thread, problem) -> {
            app.log("Unexpected problem in " + thread.getName() + ": " + problem);
            for (StackTraceElement line : problem.getStackTrace()) {
                app.log("    at " + line);
            }
        });
        bench[0].start(absolute);
        bench[0].closed.await();
    }

    /** Everything that can wait until the window is there. */
    private void start(List<Path> files) {
        app.startPlugins(List.of());
        startLink();
        SwingUtilities.invokeLater(() -> {
            if (app.settings().get("mcp.http", false)) {
                serveHttp(true);
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_OPEN_FILE)) {
                Desktop.getDesktop().setOpenFileHandler(e -> open(e.getFiles().stream().map(File::toPath).toList()));
            }
            open(files);
        });
    }

    /** Lets agents and further starts of DeadBean find this window. */
    void startLink() {
        try {
            link = LocalLink.listen(app, server, wanted -> SwingUtilities.invokeLater(() -> {
                open(wanted);
                frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
                frame.toFront();
            }));
        } catch (IOException e) {
            app.log("Agents cannot reach this window: " + e.getMessage());
        }
    }

    // ---- opening

    void open(List<Path> files) {
        for (Path file : files) {
            Workspace present = app.workspaces().stream().filter(workspace -> file.equals(workspace.primary().origin())).findFirst().orElse(null);
            if (present != null) {
                app.setActive(present);
                activeChanged();
                continue;
            }
            tasks.run("Opening " + file.getFileName(), work -> app.open(file, work), workspace -> remember(file));
        }
    }

    /** Called for every program that was opened, by the person, an agent or a plugin. */
    private void opened(Workspace workspace) {
        frame.tree().refresh();
        activeChanged();
        List<String> notes = new ArrayList<>();
        workspace.editable().forEach(container -> notes.addAll(container.notes()));
        if (!notes.isEmpty()) {
            app.log(workspace.name() + ": " + String.join("; ", notes));
        }
        if (workspace.primary().entry(WorkspaceLoader.ANDROID_CODE) != null) {
            dialogs.offerPlugin(workspace, "android", "This is an Android app. DeadBean needs the Android plugin to read its code.");
            return;
        }
        List<ClassEntry> classes = workspace.classes(false);
        if (classes.size() == 1) {
            openClass(workspace, classes.get(0).name(), null, null);
        } else if (app.settings().get("ui.overview", true)) {
            overview(workspace);
        }
    }

    private void changed(WorkspaceEvent event) {
        editors.workspaceChanged(event);
        if (event.change() != null && event.change().renames() != null) {
            frame.tree().follow(event.workspace(), event.change().renames());
        }
        switch (event.kind()) {
            case CLOSED -> {
                navigator.forget(event.workspace());
                frame.tree().refresh();
            }
            case EDITED, LIBRARIES_CHANGED, SAVED -> frame.tree().refresh();
            case NOTES_CHANGED -> { }
        }
        if (event.kind() == WorkspaceEvent.Kind.EDITED && editors.current() instanceof ClassEditor editor) {
            frame.outline().show(editor);
        }
        frame.showProgram(app.active());
    }

    void activeChanged() {
        frame.showProgram(app.active());
    }

    /** Opens a class of the program, and moves to one of its members when a name is given. */
    ClassEditor openClass(Workspace workspace, String className, String name, String desc) {
        if (workspace.find(className) == null) {
            openLibraryClass(workspace, className, name, desc);
            return null;
        }
        ClassEditor editor = editors.find(ClassEditor.class, open -> open.covers(workspace, className));
        if (editor == null) {
            editor = new ClassEditor(this, workspace, className);
        }
        editors.open(editor);
        editor.show(className, name, desc);
        return editor;
    }

    /** Opens the class or member a name leads to. Inherited members are shown where they are declared. */
    void openDeclaration(Workspace workspace, String owner, String name, String desc) {
        String real = owner;
        if (name != null) {
            Hierarchy.Declaration declaration = desc != null && desc.startsWith("(") ? workspace.hierarchy().findMethod(owner, name, desc) : workspace.hierarchy().findField(owner, name, desc);
            real = declaration == null ? owner : declaration.owner().name();
        }
        openClass(workspace, real, name, desc);
    }

    /** Classes of the platform and of libraries can be read, but not changed. */
    private void openLibraryClass(Workspace workspace, String className, String name, String desc) {
        if (workspace.resolve(className) == null) {
            status(Names.dotted(className) + " is not available. Add the library it belongs to with File > Add library");
            return;
        }
        String title = Names.simple(className) + " (library)";
        tasks.run("Decompiling " + Names.simple(className), work -> app.decompilers().decompile(workspace, className, DecompileService.AUTO, work), (Decompilation source) -> {
            TextEditor editor = editors.find(TextEditor.class, open -> open.title().equals(title));
            if (editor == null) {
                editor = TextEditor.java(title, source.text(), workspace);
            }
            editors.open(editor);
            Symbol declaration = source.declaration(className, name, desc);
            if (declaration != null && editor.component() instanceof CodeArea area) {
                area.goTo(declaration.start());
            }
        });
    }

    void openFile(Workspace workspace, Container container, String path) {
        openFile(workspace, container, path, -1);
    }

    void openFile(Workspace workspace, Container container, String path, int line) {
        FileEditor editor = editors.find(FileEditor.class, open -> open.covers(workspace, container, path));
        if (editor == null) {
            if (container.entry(path) == null) {
                return;
            }
            editor = new FileEditor(this, workspace, container, path);
        }
        editors.open(editor);
        if (line > 0) {
            editor.goToLine(line);
        }
    }

    void overview(Workspace workspace) {
        String title = "Overview: " + workspace.name();
        tasks.run("Reading the program", work -> Triage.of(workspace, work).toMarkdown(), text -> {
            TextEditor before = editors.find(TextEditor.class, open -> open.title().equals(title) && open.workspace() == workspace);
            if (before != null) {
                editors.close(before);
            }
            editors.open(TextEditor.markdown(title, text, workspace, code -> {
                try {
                    Lookup.Target target = Lookup.find(workspace, code, null);
                    return target.isEditable() ? "class:" + code : null;
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }, address -> follow(workspace, address)));
        });
    }

    private void follow(Workspace workspace, String address) {
        if (address.startsWith("class:")) {
            Lookup.Target target = Lookup.find(workspace, address.substring(6), null);
            openClass(workspace, target.type().name(), target.member() == null ? null : target.member().name(), target.member() == null ? null : target.member().desc());
        } else if (address.endsWith(".md") && Guides.text(address.replace(".md", "")) != null) {
            showGuide(address.replace(".md", ""));
        } else if (address.startsWith("https://")) {
            browse(address);
        }
    }

    void showGuide(String topic) {
        String title = Guides.title(topic);
        TextEditor editor = editors.find(TextEditor.class, open -> open.title().equals(title));
        editors.open(editor != null ? editor : TextEditor.markdown(title, Guides.text(topic), null, code -> null, address -> follow(null, address)));
    }

    void browse(String address) {
        try {
            Desktop.getDesktop().browse(URI.create(address));
        } catch (IOException | RuntimeException e) {
            Swing.copy(address);
            status("Copied " + address);
        }
    }

    // ---- told by the parts

    void editorChanged(Editor editor) {
        if (editor != null && editor.workspace() != null && app.workspaces().contains(editor.workspace())) {
            app.setActive(editor.workspace());
        }
        boolean type = editor instanceof ClassEditor;
        frame.outline().show(type ? (ClassEditor) editor : null);
        frame.showOutline(type && app.settings().get("ui.outline", true));
        activeChanged();
    }

    void memberChanged(ClassEditor editor, String owner, String name, String desc) {
        if (editors.current() == editor) {
            frame.outline().show(editor);
            frame.outline().follow(owner, name, desc);
            frame.updateActions();
        }
    }

    void status(String text) {
        frame.status(text);
    }

    void fail(String title, Throwable problem) {
        app.log(title + ": " + problem);
        for (StackTraceElement line : problem.getStackTrace()) {
            if (line.getClassName().startsWith("dev.deadbean.")) {
                app.log("    at " + line);
            }
        }
        dialogs.failure(title, problem);
    }

    void runPluginCommand(Command command) {
        String typed = (String) JOptionPane.showInputDialog(frame, command.description() + ".\nArguments, if it needs any:", command.name(), JOptionPane.PLAIN_MESSAGE, null, null, "");
        if (typed == null) {
            return;
        }
        List<String> arguments = typed.isBlank() ? List.of() : List.of(typed.strip().split("\\s+"));
        StringBuilder output = new StringBuilder();
        tasks.run(command.name(), work -> {
            command.action().run(new Command.Call() {
                @Override
                public DeadBean app() {
                    return app;
                }

                @Override
                public List<String> arguments() {
                    return arguments;
                }

                @Override
                public Work work() {
                    return work;
                }

                @Override
                public void print(Object line) {
                    synchronized (output) {
                        output.append(line).append('\n');
                    }
                }
            });
            return null;
        }, done -> editors.open(TextEditor.plain(command.name(), output.isEmpty() ? "Done." : output.toString(), app.active())));
    }

    // ---- appearance

    void setTheme(String name) {
        app.settings().set("ui.theme", name);
        Themes.apply(name);
        welcome.refresh();
        updateCodeAreas();
    }

    void switchTheme() {
        setTheme(Themes.isDark() ? "light" : "dark");
    }

    void updateCodeAreas() {
        update(frame);
    }

    private static void update(java.awt.Container parent) {
        for (java.awt.Component child : parent.getComponents()) {
            if (child instanceof CodeArea area) {
                area.updateTheme();
            } else if (child instanceof java.awt.Container container) {
                update(container);
            }
        }
    }

    // ---- recent files

    List<Path> recentFiles() {
        List<Path> files = new ArrayList<>();
        for (String text : app.settings().list("ui.recent")) {
            try {
                files.add(Path.of(text));
            } catch (InvalidPathException e) {
                // The settings came from another system.
            }
        }
        return files;
    }

    void remember(Path file) {
        List<String> all = new ArrayList<>(app.settings().list("ui.recent"));
        String text = file.toAbsolutePath().normalize().toString();
        all.remove(text);
        all.add(0, text);
        app.settings().set("ui.recent", all.subList(0, Math.min(MOST_RECENT, all.size())));
        welcome.refresh();
    }

    // ---- agents

    boolean isServingHttp() {
        return http != null;
    }

    String httpUrl() {
        return http == null ? "" : http.url();
    }

    void serveHttp(boolean on) {
        if (http != null) {
            http.close();
            http = null;
        }
        app.settings().set("mcp.http", on);
        if (!on) {
            return;
        }
        try {
            http = new HttpTransport(server, agentSettings.port(), agentSettings.token());
        } catch (IOException taken) {
            try {
                http = new HttpTransport(server, 0, agentSettings.token());
                status("Port " + agentSettings.port() + " is in use, so agents find DeadBean at " + http.url());
            } catch (IOException e) {
                app.settings().set("mcp.http", false);
                fail("Accept connections", e);
            }
        }
    }

    // ---- closing

    /** Asks what to do with changes that would be lost. Returns false when the program should stay open. */
    boolean closeProgram(Workspace workspace) {
        if (!editors.closeAll(editor -> editor.workspace() == workspace)) {
            return false;
        }
        if (workspace.isModified()) {
            int answer = JOptionPane.showOptionDialog(frame, workspace.name() + " has changes that exist only here.", "Close " + workspace.name(), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                    null, new String[] {"Save program...", "Save project...", "Discard changes", "Cancel"}, "Cancel");
            if (answer == 0 || answer == 1) {
                app.setActive(workspace);
                if (answer == 0) {
                    dialogs.saveProgram();
                } else {
                    dialogs.saveProject();
                }
                return false;
            }
            if (answer != 2) {
                return false;
            }
        }
        app.close(workspace);
        activeChanged();
        return true;
    }

    void quit() {
        for (Workspace workspace : List.copyOf(app.workspaces())) {
            if (!closeProgram(workspace)) {
                return;
            }
        }
        if (!editors.closeAll(editor -> true)) {
            return;
        }
        frame.storeBounds();
        frame.dispose();
        shutDown();
    }

    void shutDown() {
        try {
            if (link != null) {
                link.close();
            }
        } catch (IOException e) {
            app.log("The agent link was not closed properly: " + e.getMessage());
        }
        if (http != null) {
            http.close();
        }
        server.close();
        app.close();
        closed.countDown();
    }
}
