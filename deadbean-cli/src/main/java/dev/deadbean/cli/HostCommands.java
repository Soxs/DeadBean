package dev.deadbean.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

import dev.deadbean.Guides;
import dev.deadbean.Reports;
import dev.deadbean.attach.JvmService;
import dev.deadbean.plugin.PluginCatalog;
import dev.deadbean.plugin.PluginInfo;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.plugin.PluginProject;
import dev.deadbean.plugin.PluginSource;
import dev.deadbean.workspace.Workspace;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Running programs, plugins and documentation. */
final class HostCommands {
    private HostCommands() {
    }

    @Command(name = "docs", mixinStandardHelpOptions = true, description = "Shows the guides: assembly language, query language, scripts, plugins ...")
    static final class Docs implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", arity = "0..1", paramLabel = "<topic>", description = "What to read about")
        String topic;

        Docs(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() {
            String text = topic == null ? null : Guides.text(topic);
            if (topic != null && text == null) {
                throw new IllegalArgumentException("There is no guide to " + topic + ". Topics: " + String.join(", ", Guides.topics()));
            }
            if (text == null) {
                StringBuilder list = new StringBuilder("Guides:\n");
                Guides.topics().forEach(known -> list.append(String.format("  %-16s %s%n", known, Guides.title(known))));
                text = list.append("\nRead one with deadbean docs <topic>.").toString();
            }
            session.print(text);
            return 0;
        }
    }

    // ---- running JVMs

    @Command(name = "jvm", mixinStandardHelpOptions = true, description = "Looks into Java programs that are running", synopsisSubcommandLabel = "(list | dump)",
            subcommands = {JvmList.class, JvmDump.class})
    static final class Jvm implements Callable<Integer> {
        private final Session session;

        Jvm(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            return new JvmList(session).call();
        }
    }

    @Command(name = "list", mixinStandardHelpOptions = true, description = "Lists running Java programs")
    static final class JvmList implements Callable<Integer> {
        private final Session session;

        JvmList(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            List<JvmService.Jvm> running = session.app.jvms().list();
            if (running.isEmpty()) {
                session.say("No other Java program is running.");
            }
            running.forEach(jvm -> session.print(String.format("%-8s %s", jvm.pid(), jvm.name())));
            return 0;
        }
    }

    @Command(name = "dump", mixinStandardHelpOptions = true, description = "Saves the classes a running program has loaded, including those created at run time")
    static final class JvmDump implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<pid>", description = "Process id from deadbean jvm list")
        String pid;

        @Option(names = {"-p", "--package"}, paramLabel = "<package>", description = "Only classes of this package or pattern")
        String packages;

        @Option(names = {"-o", "--output"}, paramLabel = "<file>", description = "Where to write the jar; jvm-<pid>.jar by default")
        Path output;

        @Option(names = "--force", description = "Replace existing files")
        boolean force;

        JvmDump(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Path target = session.output(output == null ? Path.of("jvm-" + pid + ".jar") : output, Path.of("jvm"), "", force);
            Workspace workspace = session.app.jvms().open(pid, packages, session.work);
            session.app.add(workspace);
            session.say("Found " + Reports.count(workspace.classes(false).size(), "class", "classes"));
            session.save(workspace, target);
            return 0;
        }
    }

    // ---- plugins

    @Command(name = "plugin", mixinStandardHelpOptions = true, description = "Finds, installs and creates plugins", synopsisSubcommandLabel = "<command>",
            subcommands = {PluginList.class, PluginSearch.class, PluginInstall.class, PluginUpdate.class, PluginRemove.class, PluginEnable.class, PluginDisable.class,
                    PluginNew.class, PluginBuild.class})
    static final class Plugins implements Callable<Integer> {
        private final Session session;

        Plugins(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() {
            return new PluginList(session).call();
        }
    }

    private static void report(Session session, PluginManager.Loaded plugin, String done) {
        if (plugin.state() == PluginManager.State.FAILED) {
            throw new IllegalArgumentException(plugin.info().name() + " does not start: " + plugin.problem());
        }
        session.say(done + " " + plugin.info().name() + " " + plugin.info().version());
    }

    @Command(name = "list", mixinStandardHelpOptions = true, description = "Lists the installed plugins")
    static final class PluginList implements Callable<Integer> {
        private final Session session;

        PluginList(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() {
            List<PluginManager.Loaded> plugins = session.app.plugins().plugins();
            if (plugins.isEmpty()) {
                session.say("No plugins are installed. deadbean plugin search shows what is available.");
            }
            for (PluginManager.Loaded plugin : plugins) {
                PluginInfo info = plugin.info();
                session.print(String.format("%-20s %-10s %-9s %s", info.id(), info.version(), plugin.state().name().toLowerCase(Locale.ROOT), plugin.problem() != null ? plugin.problem() : info.description()));
            }
            return 0;
        }
    }

    @Command(name = "search", mixinStandardHelpOptions = true, description = "Shows plugins from the catalog")
    static final class PluginSearch implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", arity = "0..1", paramLabel = "<text>", description = "Only those that mention this")
        String text;

        PluginSearch(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            String wanted = text == null ? "" : text.toLowerCase(Locale.ROOT);
            List<PluginCatalog.Item> items = PluginSource.catalog(session.app).fetch().stream()
                    .filter(item -> (item.id() + " " + item.name() + " " + item.description() + " " + item.tags()).toLowerCase(Locale.ROOT).contains(wanted)).toList();
            if (items.isEmpty()) {
                session.say("Nothing found.");
                return Cli.FAILED;
            }
            items.forEach(item -> session.print(String.format("%-20s %-10s %s", item.id(), item.version(), item.description())));
            return 0;
        }
    }

    @Command(name = "install", mixinStandardHelpOptions = true, description = "Installs a plugin")
    static final class PluginInstall implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<plugin>", description = "Id from the catalog, a GitHub repository as owner/repository, or a jar")
        String source;

        @Option(names = {"-y", "--yes"}, description = "Do not ask")
        boolean yes;

        PluginInstall(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            if (!yes && !session.agree("Plugins can do everything you can do on this computer. Install " + source + "?")) {
                throw new IllegalArgumentException("Nothing was installed." + (Session.isTerminal() ? "" : " Add --yes to install without being asked"));
            }
            report(session, PluginSource.install(session.app, source), "Installed");
            return 0;
        }
    }

    @Command(name = "update", mixinStandardHelpOptions = true, description = "Installs newer versions from the catalog")
    static final class PluginUpdate implements Callable<Integer> {
        private final Session session;

        PluginUpdate(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            List<PluginCatalog.Item> items = PluginSource.catalog(session.app).fetch();
            int updated = 0;
            for (PluginManager.Loaded plugin : session.app.plugins().plugins()) {
                for (PluginCatalog.Item item : items) {
                    if (item.id().equals(plugin.info().id()) && PluginInfo.compareVersions(item.version(), plugin.info().version()) > 0) {
                        report(session, PluginSource.install(session.app, item.id()), "Updated");
                        updated++;
                    }
                }
            }
            if (updated == 0) {
                session.say("Everything is up to date.");
            }
            return 0;
        }
    }

    /** Commands that take the id of an installed plugin. */
    private abstract static class OnPlugin implements Callable<Integer> {
        final Session session;

        @Parameters(index = "0", paramLabel = "<id>", description = "Id of an installed plugin")
        String id;

        OnPlugin(Session session) {
            this.session = session;
        }

        abstract void act() throws IOException;

        @Override
        public Integer call() throws Exception {
            act();
            return 0;
        }
    }

    @Command(name = "remove", mixinStandardHelpOptions = true, description = "Removes a plugin")
    static final class PluginRemove extends OnPlugin {
        PluginRemove(Session session) {
            super(session);
        }

        @Override
        void act() throws IOException {
            session.app.plugins().uninstall(id);
            session.say("Removed " + id);
        }
    }

    @Command(name = "enable", mixinStandardHelpOptions = true, description = "Turns a plugin on")
    static final class PluginEnable extends OnPlugin {
        PluginEnable(Session session) {
            super(session);
        }

        @Override
        void act() {
            session.app.plugins().setEnabled(id, true);
            session.say("Enabled " + id);
        }
    }

    @Command(name = "disable", mixinStandardHelpOptions = true, description = "Turns a plugin off without removing it")
    static final class PluginDisable extends OnPlugin {
        PluginDisable(Session session) {
            super(session);
        }

        @Override
        void act() {
            session.app.plugins().setEnabled(id, false);
            session.say("Disabled " + id);
        }
    }

    @Command(name = "new", mixinStandardHelpOptions = true, description = "Creates the project of a new plugin")
    static final class PluginNew implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<folder>", description = "New folder. Its name becomes the plugin's id")
        Path folder;

        @Option(names = "--name", paramLabel = "<name>", description = "Name for people")
        String name;

        @Option(names = "--package", paramLabel = "<package>", description = "Java package")
        String packageName;

        PluginNew(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            String id = folder.toAbsolutePath().normalize().getFileName().toString();
            String title = name != null ? name : Character.toUpperCase(id.charAt(0)) + id.substring(1).replace('-', ' ');
            PluginProject.create(folder, id, title, packageName).forEach(file -> session.say("Created " + file));
            session.say("\nBuild and install it with:\n  deadbean plugin build " + folder + " --install");
            return 0;
        }
    }

    @Command(name = "build", mixinStandardHelpOptions = true, description = "Builds a plugin project")
    static final class PluginBuild implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", arity = "0..1", defaultValue = ".", paramLabel = "<folder>", description = "Folder of the project; the current one by default")
        Path folder;

        @Option(names = {"-i", "--install"}, description = "Install the result")
        boolean install;

        PluginBuild(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Path jar = PluginProject.build(session.app, folder);
            session.say("Built " + jar);
            if (install) {
                report(session, session.app.plugins().install(jar), "Installed");
            }
            return 0;
        }
    }
}
