package dev.deadbean.plugin;

import java.nio.file.Path;
import java.util.function.Consumer;

import dev.deadbean.DeadBean;
import dev.deadbean.Settings;
import dev.deadbean.decompile.Decompiler;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.transform.Transformer;
import dev.deadbean.workspace.Importer;
import dev.deadbean.workspace.Workspace;

/** Everything a plugin can reach and add. */
public interface PluginContext {
    PluginInfo info();

    /** The running application, with all its services. */
    DeadBean app();

    /** Preferences that belong to this plugin alone. */
    Settings.Scoped settings();

    /** A folder for this plugin's files. Created on first use. */
    Path dataFolder();

    /** Writes a line to DeadBean's log. */
    void log(String message);

    /** Another way to turn bytecode into source. */
    void add(Decompiler decompiler);

    /** Another deobfuscation pass. */
    void add(Transformer transformer);

    /** Another mapping file format. */
    void add(MappingFormat format);

    /** Another kind of file DeadBean can open. */
    void add(Importer importer);

    /** A tool for AI agents, offered by the MCP server. */
    void add(Tool tool);

    /** A command for the command line, also found in the workbench's command palette. */
    void add(Command command);

    /** An entry in the workbench's menus. */
    void add(MenuAction action);

    /** A tool window in the workbench. */
    void add(Panel panel);

    /** Runs whenever a workspace is opened, and right away for those already open. */
    void onWorkspaceOpened(Consumer<Workspace> listener);

    /** Runs when the plugin stops. */
    void onStop(Runnable action);
}
