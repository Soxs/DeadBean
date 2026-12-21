package dev.deadbean;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import dev.deadbean.attach.JvmService;
import dev.deadbean.compile.CompileService;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.mapping.MappingFormats;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.project.ProjectFile;
import dev.deadbean.script.ScriptService;
import dev.deadbean.transform.TransformService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Importer;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceLoader;

/**
 * The application: open workspaces and every service that works on them. The workbench, the command line and the MCP
 * server are different faces of one of these.
 */
public final class DeadBean implements AutoCloseable {
    private static final String VERSION = readVersion();
    private static final long LARGEST_LOG = 2 << 20;

    private final Path home;
    private final Settings settings;
    private final DecompileService decompilers = new DecompileService();
    private final CompileService compiler = new CompileService();
    private final SourcePatcher patcher = new SourcePatcher(compiler);
    private final TransformService transformers = new TransformService();
    private final MappingFormats mappingFormats = new MappingFormats();
    private final ScriptService scripts = new ScriptService(this);
    private final JvmService jvms;
    private final PluginManager plugins;
    private final List<Importer> importers = new CopyOnWriteArrayList<>();
    private final List<Workspace> workspaces = new CopyOnWriteArrayList<>();
    private final List<Consumer<Workspace>> workspaceListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> logListeners = new CopyOnWriteArrayList<>();
    private volatile Workspace active;

    /** @param home folder for settings, plugins and logs */
    public DeadBean(Path home) {
        this.home = home;
        this.settings = new Settings(home.resolve("settings.json"));
        this.plugins = new PluginManager(this, home.resolve("plugins"), home.resolve("cache"));
        this.jvms = new JvmService(home.resolve("cache"));
        applySettings();
        settings.addListener(key -> applySettings());
    }

    private void applySettings() {
        decompilers.setTimeoutSeconds(settings.get("decompile.timeout", 60));
        compiler.setEngine(CompileService.Engine.valueOf(settings.get("compile.engine", "auto").toUpperCase(Locale.ROOT)));
    }

    /** The home folder to use unless told otherwise: DEADBEAN_HOME, or {@code .deadbean} in the user's folder. */
    public static Path defaultHome() {
        String chosen = System.getProperty("deadbean.home", System.getenv("DEADBEAN_HOME"));
        return chosen == null || chosen.isBlank() ? Path.of(System.getProperty("user.home"), ".deadbean") : Path.of(chosen);
    }

    private static String readVersion() {
        try (InputStream in = DeadBean.class.getResourceAsStream("version.txt")) {
            return in == null ? "development" : new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "development";
        }
    }

    public static String version() {
        return VERSION;
    }

    /** Starts installed plugins. @param extra jars to load in addition to those in the plugin folder */
    public DeadBean startPlugins(Collection<Path> extra) {
        plugins.startAll(extra);
        return this;
    }

    public Path home() {
        return home;
    }

    public Settings settings() {
        return settings;
    }

    public DecompileService decompilers() {
        return decompilers;
    }

    public CompileService compiler() {
        return compiler;
    }

    /** Turns edited Java back into bytecode. */
    public SourcePatcher patcher() {
        return patcher;
    }

    public TransformService transformers() {
        return transformers;
    }

    public MappingFormats mappingFormats() {
        return mappingFormats;
    }

    public ScriptService scripts() {
        return scripts;
    }

    public JvmService jvms() {
        return jvms;
    }

    public PluginManager plugins() {
        return plugins;
    }

    /** File formats added by plugins. */
    public List<Importer> importers() {
        return importers;
    }

    // ---- workspaces

    /** Opens a file or project and makes it the active workspace. */
    public Workspace open(Path file, Work work) throws IOException {
        Workspace workspace = ProjectFile.isProject(file) ? ProjectFile.open(file, new WorkspaceLoader(importers), work)
                : new WorkspaceLoader(importers).open(file, work);
        add(workspace);
        return workspace;
    }

    /** Takes in a workspace that did not come from a file, such as a dump of a running JVM. */
    public void add(Workspace workspace) {
        workspaces.add(workspace);
        active = workspace;
        log("Opened " + workspace.name());
        workspaceListeners.forEach(listener -> listener.accept(workspace));
    }

    /** Adds a jar that only helps to resolve references. */
    public Container addLibrary(Workspace workspace, Path file, Work work) throws IOException {
        Container library = new WorkspaceLoader(importers).openLibrary(file, work);
        workspace.addLibrary(library);
        return library;
    }

    public List<Workspace> workspaces() {
        return workspaces;
    }

    /** The workspace the user is looking at, or null when nothing is open. */
    public Workspace active() {
        return active;
    }

    public void setActive(Workspace workspace) {
        if (workspaces.contains(workspace)) {
            active = workspace;
        }
    }

    /** @param id a handle such as {@code w1}, or null for the active workspace */
    public Workspace workspace(String id) {
        if (id == null || id.isBlank()) {
            if (active == null) {
                throw new IllegalArgumentException("Nothing is open yet. Open a jar, class file or folder first");
            }
            return active;
        }
        for (Workspace workspace : workspaces) {
            if (workspace.id().equals(id) || workspace.name().equals(id)) {
                return workspace;
            }
        }
        List<String> open = new ArrayList<>();
        workspaces.forEach(workspace -> open.add(workspace.toString()));
        throw new IllegalArgumentException("There is no workspace " + id + ". Open: " + (open.isEmpty() ? "none" : String.join(", ", open)));
    }

    public void close(Workspace workspace) {
        if (workspaces.remove(workspace)) {
            if (active == workspace) {
                active = workspaces.isEmpty() ? null : workspaces.get(workspaces.size() - 1);
            }
            workspace.close();
            log("Closed " + workspace.name());
        }
    }

    /** @param listener runs whenever a workspace has been opened */
    public void addWorkspaceListener(Consumer<Workspace> listener) {
        workspaceListeners.add(listener);
    }

    public void removeWorkspaceListener(Consumer<Workspace> listener) {
        workspaceListeners.remove(listener);
    }

    // ---- log

    public void log(String message) {
        logListeners.forEach(listener -> listener.accept(message));
        synchronized (logListeners) {
            try {
                Path file = home.resolve("logs").resolve("deadbean.log");
                Files.createDirectories(file.getParent());
                if (Files.exists(file) && Files.size(file) > LARGEST_LOG) {
                    Files.move(file, file.resolveSibling("deadbean.old.log"), StandardCopyOption.REPLACE_EXISTING);
                }
                Files.writeString(file, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + "  " + message + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                // Logging must never be the reason something fails.
            }
        }
    }

    public void addLogListener(Consumer<String> listener) {
        logListeners.add(listener);
    }

    public void removeLogListener(Consumer<String> listener) {
        logListeners.remove(listener);
    }

    @Override
    public void close() {
        plugins.stopAll();
        List.copyOf(workspaces).forEach(this::close);
        jvms.close();
    }
}
