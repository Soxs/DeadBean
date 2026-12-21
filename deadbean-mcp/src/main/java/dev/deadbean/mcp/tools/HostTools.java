package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.deadbean.DeadBean;
import dev.deadbean.Reports;
import dev.deadbean.attach.JvmService;
import dev.deadbean.plugin.PluginCatalog;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.plugin.PluginProject;
import dev.deadbean.plugin.PluginSource;
import dev.deadbean.plugin.Tool;
import dev.deadbean.script.ScriptService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Workspace;

/** Tools that run code on this computer or reach other programs. */
final class HostTools {
    private HostTools() {
    }

    static List<Tool> create() {
        return List.of(
                Tool.named("jvm_list", "Lists the Java programs running on this computer that can be attached to")
                        .reachesHost()
                        .run(call -> {
                            List<JvmService.Jvm> running = call.app().jvms().list();
                            return running.isEmpty() ? "No other Java program is running." : running.stream().map(jvm -> jvm.pid() + "  " + jvm.name()).collect(Collectors.joining("\n"));
                        }),

                Tool.named("jvm_attach", "Attaches to a running Java program and opens the classes it has loaded, including those created or decrypted at run time")
                        .text("pid", "Process id from jvm_list", true)
                        .text("package", "Only classes of this package or pattern. By default everything except the platform's own classes", false)
                        .reachesHost()
                        .run(call -> {
                            Workspace workspace = call.app().jvms().open(call.text("pid"), call.text("package", null), call.work());
                            call.app().add(workspace);
                            return Reports.workspace(workspace) + "\nChanges take effect in the running program with jvm_push.";
                        }),

                inWorkspace(Tool.named("jvm_push", "Sends changed classes back into the running program they came from. Method bodies can change, but members cannot be added or removed"))
                        .reachesHost()
                        .run(HostTools::push),

                inWorkspace(Tool.named("run_script", "Runs a piece of Java against the open program, for anything the other tools do not cover. The variable ctx gives access to everything: "
                                + "ctx.workspace(), ctx.app(), ctx.print(...). The script is not sandboxed. The help topic scripts has examples")
                        .text("source", "Java statements, or a class with public static void run(ScriptContext ctx)", false)
                        .text("path", "File to read the script from instead", false)
                        .texts("arguments", "Passed to the script as ctx.arguments()", false))
                        .reachesHost()
                        .run(HostTools::script),

                Tool.named("plugin_list", "Lists the installed plugins, or those that can be installed")
                        .flag("catalog", "List what can be installed from the online catalog instead")
                        .reachesHost()
                        .run(HostTools::plugins),

                Tool.named("plugin_install", "Installs or updates a plugin. Plugins have full access to this computer, so the user has to agree")
                        .text("source", "Id from the catalog, a GitHub repository written owner/repository, or the path of a jar", true)
                        .flag("confirmed", "The user has agreed to install this plugin")
                        .reachesHost()
                        .run(HostTools::install),

                Tool.named("plugin_remove", "Removes a plugin")
                        .text("id", "Id of the plugin", true)
                        .reachesHost()
                        .run(call -> {
                            call.app().plugins().uninstall(call.text("id"));
                            return "Removed " + call.text("id");
                        }),

                Tool.named("plugin_create", "Creates the project of a new plugin: a small working example with everything it needs. Plugins can add tools, decompilers, deobfuscation passes, "
                                + "file formats, commands and more. The help topic plugins explains how")
                        .text("folder", "New folder for the project", true)
                        .text("id", "Lowercase letters, digits and dashes, such as string-stats", true)
                        .text("name", "Name for people, such as String statistics", false)
                        .reachesHost()
                        .run(HostTools::createPlugin),

                Tool.named("plugin_build", "Compiles a plugin project and installs the result, replacing the running version. Its tools are available right away")
                        .text("folder", "Folder of the project", true)
                        .flag("install", "On by default. Turn it off to only build the jar")
                        .reachesHost()
                        .run(HostTools::buildPlugin));
    }

    private static Object push(Tool.Call call) throws IOException {
        Workspace workspace = call.workspace();
        int changed = workspace.originals().getOrDefault(workspace.primary(), Map.of()).size();
        if (changed == 0) {
            return "Nothing has been changed.";
        }
        Map<String, String> problems = call.app().jvms().push(workspace);
        StringBuilder text = new StringBuilder("Updated ").append(changed - problems.size()).append(" of ").append(Reports.count(changed, "class", "classes")).append(".\n");
        problems.forEach((name, problem) -> text.append(Names.dotted(name)).append(": ").append(problem).append('\n'));
        return text.toString();
    }

    private static Object script(Tool.Call call) throws IOException {
        if (call.has("source") == call.has("path")) {
            throw new IllegalArgumentException("Pass the script either as source or as path");
        }
        String source = call.has("source") ? call.text("source") : Files.readString(Common.path(call, "path"));
        DeadBean app = call.app();
        Workspace workspace = call.has("workspace") || app.active() != null ? call.workspace() : null;
        ScriptService.Result result = app.scripts().run(source, workspace, call.texts("arguments"), call.work());
        if (!result.diagnostics().isEmpty() && !result.ok() && result.failure() == null) {
            throw Common.refused("The script does not compile.\n\n" + Reports.diagnostics(result.diagnostics(), source));
        }
        if (!result.ok()) {
            throw Common.refused(result.describe());
        }
        return result.describe();
    }

    private static Object plugins(Tool.Call call) throws IOException {
        PluginManager manager = call.app().plugins();
        if (call.flag("catalog", false)) {
            List<PluginCatalog.Item> items = PluginSource.catalog(call.app()).fetch();
            return items.isEmpty() ? "The catalog is empty." : items.stream().map(item -> item.id() + " " + item.version() + "  " + item.name() + ": " + item.description())
                    .collect(Collectors.joining("\n"));
        }
        List<PluginManager.Loaded> installed = manager.plugins();
        return installed.isEmpty() ? "No plugins are installed. Pass catalog=true to see what is available." : installed.stream().map(plugin -> plugin.info().id() + " " + plugin.info().version()
                + "  " + plugin.info().name() + "  " + plugin.state().name().toLowerCase() + (plugin.problem() == null ? "" : ": " + plugin.problem())).collect(Collectors.joining("\n"));
    }

    private static Object install(Tool.Call call) throws IOException {
        String source = call.text("source");
        call.confirm("Install the plugin " + source + "? Plugins can do everything you can do on this computer.", "confirmed");
        return installed(PluginSource.install(call.app(), source));
    }

    private static String installed(PluginManager.Loaded plugin) {
        if (plugin.state() == PluginManager.State.FAILED) {
            throw new IllegalArgumentException(plugin.info().name() + " was installed but does not start: " + plugin.problem());
        }
        return plugin.info().name() + " " + plugin.info().version() + " is installed and " + plugin.state().name().toLowerCase() + ".";
    }

    private static Object createPlugin(Tool.Call call) throws IOException {
        String id = call.text("id");
        String name = call.text("name", Character.toUpperCase(id.charAt(0)) + id.substring(1).replace('-', ' '));
        List<Path> files = PluginProject.create(Common.path(call, "folder"), id, name, null);
        return "Created these files. Build and install the plugin with plugin_build.\n\n" + files.stream().map(Path::toString).collect(Collectors.joining("\n"));
    }

    private static Object buildPlugin(Tool.Call call) throws IOException {
        Path jar;
        try {
            jar = PluginProject.build(call.app(), Common.path(call, "folder"));
        } catch (IOException e) {
            throw Common.refused("The plugin was not built.\n\n" + e.getMessage());
        }
        return "Built " + jar + ".\n" + (call.flag("install", true) ? installed(call.app().plugins().install(jar)) : "");
    }
}
