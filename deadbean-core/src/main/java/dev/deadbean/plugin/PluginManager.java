package dev.deadbean.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

import dev.deadbean.DeadBean;
import dev.deadbean.Settings;
import dev.deadbean.decompile.Decompiler;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.transform.Transformer;
import dev.deadbean.workspace.Actor;
import dev.deadbean.workspace.Importer;
import dev.deadbean.workspace.Workspace;

/**
 * Finds, starts and stops plugins. Each runs in a class loader of its own, and everything it adds is taken back
 * when it stops, so plugins can be installed, updated and removed while DeadBean is running.
 */
public final class PluginManager {
    public enum State { RUNNING, DISABLED, FAILED }

    /** @param problem why it is not running, or null */
    public record Loaded(PluginInfo info, Path jar, State state, String problem) {
    }

    private static final class Running {
        final PluginInfo info;
        final Path jar;
        final PluginLoader loader;
        final Deque<Runnable> cleanup = new ArrayDeque<>();
        Plugin instance;

        Running(PluginInfo info, Path jar, PluginLoader loader) {
            this.info = info;
            this.jar = jar;
            this.loader = loader;
        }
    }

    /** Looks in the application, then in the plugin itself, then in the plugins it requires. */
    private static final class PluginLoader extends URLClassLoader {
        private final List<PluginLoader> required;

        PluginLoader(URL url, ClassLoader parent, List<PluginLoader> required) {
            super(new URL[] {url}, parent);
            this.required = required;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException e) {
                for (PluginLoader other : required) {
                    try {
                        return other.loadClass(name);
                    } catch (ClassNotFoundException missing) {
                        // Try the next one.
                    }
                }
                throw e;
            }
        }
    }

    private final DeadBean app;
    private final Path folder;
    private final Path cache;
    private final Map<String, Running> running = new LinkedHashMap<>();
    private final Map<String, Loaded> known = new TreeMap<>();

    private final List<Tool> tools = new CopyOnWriteArrayList<>();
    private final List<Command> commands = new CopyOnWriteArrayList<>();
    private final List<MenuAction> menuActions = new CopyOnWriteArrayList<>();
    private final List<Panel> panels = new CopyOnWriteArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** Called by {@link DeadBean}. */
    public PluginManager(DeadBean app, Path folder, Path cache) {
        this.app = app;
        this.folder = folder;
        this.cache = cache;
    }

    public Path folder() {
        return folder;
    }

    public List<Tool> tools() {
        return tools;
    }

    public List<Command> commands() {
        return commands;
    }

    public List<MenuAction> menuActions() {
        return menuActions;
    }

    public List<Panel> panels() {
        return panels;
    }

    /** Runs after plugins started, stopped or changed. */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** Every installed plugin, by name. */
    public synchronized List<Loaded> plugins() {
        return known.values().stream().sorted(Comparator.comparing(loaded -> loaded.info().name(), String.CASE_INSENSITIVE_ORDER)).toList();
    }

    public static PluginInfo readInfo(Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            ZipEntry entry = file.getEntry(PluginInfo.FILE);
            if (entry == null) {
                throw new IOException(jar.getFileName() + " is not a DeadBean plugin: it has no " + PluginInfo.FILE);
            }
            try (InputStream in = file.getInputStream(entry)) {
                return PluginInfo.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IllegalArgumentException e) {
            throw new IOException(jar.getFileName() + ": " + e.getMessage(), e);
        }
    }

    // ---- starting

    /** Starts every enabled plugin in the plugin folder, plus any extra jars. */
    public void startAll(Collection<Path> extra) {
        synchronized (this) {
            clearCache();
            Map<String, Path> jars = new TreeMap<>();
            Map<String, PluginInfo> infos = new TreeMap<>();
            List<Path> found = new ArrayList<>(extra);
            if (Files.isDirectory(folder)) {
                try (Stream<Path> files = Files.list(folder)) {
                    files.filter(file -> file.toString().endsWith(".jar")).sorted().forEach(found::add);
                } catch (IOException e) {
                    app.log("The plugin folder could not be read: " + e.getMessage());
                }
            }
            for (Path jar : found) {
                try {
                    PluginInfo info = readInfo(jar);
                    PluginInfo other = infos.get(info.id());
                    if (other == null || PluginInfo.compareVersions(info.version(), other.version()) > 0 && !extra.contains(jars.get(info.id()))) {
                        infos.put(info.id(), info);
                        jars.put(info.id(), jar);
                    }
                } catch (IOException e) {
                    app.log(e.getMessage());
                }
            }
            infos.forEach((id, info) -> known.put(id, new Loaded(info, jars.get(id), State.DISABLED, null)));
            infos.keySet().forEach(id -> {
                if (!isDisabled(id)) {
                    start(id, new ArrayList<>());
                }
            });
        }
        changed();
    }

    private boolean isDisabled(String id) {
        return app.settings().list("plugins.disabled").contains(id);
    }

    private void start(String id, List<String> path) {
        if (running.containsKey(id)) {
            return;
        }
        Loaded plugin = known.get(id);
        PluginInfo info = plugin.info();
        try {
            if (info.api() > Plugin.API_VERSION) {
                throw new IllegalStateException("it needs a newer DeadBean");
            }
            List<PluginLoader> required = new ArrayList<>();
            for (String other : info.requires()) {
                if (path.contains(other)) {
                    throw new IllegalStateException("it and " + other + " require each other");
                }
                if (known.containsKey(other) && !isDisabled(other)) {
                    List<String> deeper = new ArrayList<>(path);
                    deeper.add(id);
                    start(other, deeper);
                }
                if (!running.containsKey(other)) {
                    throw new IllegalStateException("it needs the plugin " + other);
                }
                required.add(running.get(other).loader);
            }
            Path copy = copyToCache(plugin.jar(), id);
            PluginLoader loader = new PluginLoader(copy.toUri().toURL(), PluginManager.class.getClassLoader(), required);
            Running started = new Running(info, plugin.jar(), loader);
            try {
                Object instance = Class.forName(info.main(), true, loader).getDeclaredConstructor().newInstance();
                if (!(instance instanceof Plugin main)) {
                    throw new IllegalStateException(info.main() + " does not implement " + Plugin.class.getName());
                }
                started.instance = main;
                running.put(id, started);
                Actor.call(info.name(), () -> {
                    main.start(new Context(started));
                    return null;
                });
            } catch (Throwable e) {
                stop(started);
                throw e;
            }
            known.put(id, new Loaded(info, plugin.jar(), State.RUNNING, null));
            app.log("Started " + info.name() + " " + info.version());
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError fatal && !(e instanceof StackOverflowError)) {
                throw fatal;
            }
            Throwable cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            String problem = cause instanceof ClassNotFoundException ? "its main class " + info.main() + " is missing"
                    : cause.getMessage() == null ? cause.toString() : cause.getMessage();
            known.put(id, new Loaded(info, plugin.jar(), State.FAILED, problem));
            app.log(info.name() + " could not be started: " + problem);
        }
    }

    /** Plugins run from a copy, because an open jar cannot be replaced on Windows. */
    private Path copyToCache(Path jar, String id) throws IOException {
        Files.createDirectories(cache);
        Path copy = Files.createTempFile(cache, id + "-", ".jar");
        Files.copy(jar, copy, StandardCopyOption.REPLACE_EXISTING);
        copy.toFile().deleteOnExit();
        return copy;
    }

    private void clearCache() {
        if (!Files.isDirectory(cache)) {
            return;
        }
        try (Stream<Path> files = Files.list(cache)) {
            files.filter(file -> file.toString().endsWith(".jar")).forEach(file -> {
                try {
                    Files.delete(file);
                } catch (IOException e) {
                    // Another DeadBean is using it.
                }
            });
        } catch (IOException e) {
            // The copies are small and will be cleaned up another time.
        }
    }

    // ---- stopping

    private void stop(Running plugin) {
        running.remove(plugin.info.id());
        if (plugin.instance != null) {
            try {
                plugin.instance.stop();
            } catch (Exception | LinkageError e) {
                app.log(plugin.info.name() + " had trouble stopping: " + e);
            }
        }
        while (!plugin.cleanup.isEmpty()) {
            try {
                plugin.cleanup.pop().run();
            } catch (RuntimeException e) {
                app.log(plugin.info.name() + " had trouble cleaning up: " + e);
            }
        }
        try {
            plugin.loader.close();
        } catch (IOException e) {
            // The copy stays behind until the next start.
        }
    }

    /** Stops a plugin and everything that needs it. Returns what was stopped, so it can be started again. */
    private List<String> stopWithDependents(String id) {
        List<String> stopped = new ArrayList<>();
        for (Running other : List.copyOf(running.values())) {
            if (other.info.requires().contains(id)) {
                stopped.addAll(stopWithDependents(other.info.id()));
            }
        }
        Running plugin = running.get(id);
        if (plugin != null) {
            stop(plugin);
            stopped.add(id);
        }
        return stopped;
    }

    public void stopAll() {
        synchronized (this) {
            List<String> ids = new ArrayList<>(running.keySet());
            ids.reversed().forEach(this::stopWithDependents);
        }
    }

    // ---- managing

    /** Copies a plugin into the plugin folder and starts it. Replaces an older version of the same plugin. */
    public Loaded install(Path jar) throws IOException {
        PluginInfo info = readInfo(jar);
        Loaded result;
        synchronized (this) {
            Files.createDirectories(folder);
            Path target = folder.resolve(info.id() + ".jar");
            List<String> again = stopWithDependents(info.id());
            Loaded previous = known.get(info.id());
            if (!Files.exists(target) || !Files.isSameFile(jar, target)) {
                Path incoming = Files.createTempFile(folder, info.id(), ".tmp");
                Files.copy(jar, incoming, StandardCopyOption.REPLACE_EXISTING);
                Files.move(incoming, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (previous != null && previous.jar().startsWith(folder) && !previous.jar().equals(target)) {
                Files.deleteIfExists(previous.jar());
            }
            known.put(info.id(), new Loaded(info, target, State.DISABLED, null));
            setDisabled(info.id(), false);
            start(info.id(), new ArrayList<>());
            again.forEach(id -> start(id, new ArrayList<>()));
            result = known.get(info.id());
        }
        changed();
        return result;
    }

    public void uninstall(String id) throws IOException {
        synchronized (this) {
            Loaded plugin = require(id);
            stopWithDependents(id);
            known.remove(id);
            if (plugin.jar().startsWith(folder)) {
                Files.deleteIfExists(plugin.jar());
            }
            setDisabled(id, false);
        }
        changed();
    }

    public void setEnabled(String id, boolean enabled) {
        synchronized (this) {
            Loaded plugin = require(id);
            setDisabled(id, !enabled);
            if (enabled) {
                start(id, new ArrayList<>());
            } else {
                stopWithDependents(id);
                known.put(id, new Loaded(plugin.info(), plugin.jar(), State.DISABLED, null));
            }
        }
        changed();
    }

    /** Stops and starts a plugin, picking up a changed jar. */
    public Loaded reload(String id) throws IOException {
        return install(require(id).jar());
    }

    private Loaded require(String id) {
        Loaded plugin = known.get(id);
        if (plugin == null) {
            throw new IllegalArgumentException("There is no plugin called " + id);
        }
        return plugin;
    }

    private void setDisabled(String id, boolean disabled) {
        List<String> all = new ArrayList<>(app.settings().list("plugins.disabled"));
        if (disabled ? !all.contains(id) && all.add(id) : all.remove(id)) {
            app.settings().set("plugins.disabled", all);
        }
    }

    private void changed() {
        listeners.forEach(Runnable::run);
    }

    /** What one plugin sees. Remembers how to undo each thing it adds. */
    private final class Context implements PluginContext {
        private final Running plugin;

        Context(Running plugin) {
            this.plugin = plugin;
        }

        @Override
        public PluginInfo info() {
            return plugin.info;
        }

        @Override
        public DeadBean app() {
            return app;
        }

        @Override
        public Settings.Scoped settings() {
            return app.settings().scoped("plugin." + plugin.info.id() + ".");
        }

        @Override
        public Path dataFolder() {
            Path data = folder.resolve(plugin.info.id());
            try {
                return Files.createDirectories(data);
            } catch (IOException e) {
                throw new IllegalStateException("The folder " + data + " could not be created", e);
            }
        }

        @Override
        public void log(String message) {
            app.log("[" + plugin.info.name() + "] " + message);
        }

        @Override
        public void add(Decompiler decompiler) {
            app.decompilers().register(decompiler);
            onStop(() -> app.decompilers().unregister(decompiler));
        }

        @Override
        public void add(Transformer transformer) {
            app.transformers().register(transformer);
            onStop(() -> app.transformers().unregister(transformer));
        }

        @Override
        public void add(MappingFormat format) {
            app.mappingFormats().register(format);
            onStop(() -> app.mappingFormats().unregister(format));
        }

        @Override
        public void add(Importer importer) {
            put(app.importers(), importer);
        }

        @Override
        public void add(Tool tool) {
            if (tools.stream().anyMatch(other -> other.name().equals(tool.name()))) {
                throw new IllegalArgumentException("There is already a tool called " + tool.name());
            }
            put(tools, tool);
        }

        @Override
        public void add(Command command) {
            if (commands.stream().anyMatch(other -> other.name().equals(command.name()))) {
                throw new IllegalArgumentException("There is already a command called " + command.name());
            }
            put(commands, command);
        }

        @Override
        public void add(MenuAction action) {
            put(menuActions, action);
        }

        @Override
        public void add(Panel panel) {
            put(panels, panel);
        }

        private <T> void put(List<T> list, T item) {
            list.add(item);
            onStop(() -> list.remove(item));
        }

        @Override
        public void onWorkspaceOpened(Consumer<Workspace> listener) {
            app.addWorkspaceListener(listener);
            onStop(() -> app.removeWorkspaceListener(listener));
            app.workspaces().forEach(listener);
        }

        @Override
        public void onStop(Runnable action) {
            plugin.cleanup.push(action);
        }
    }
}
