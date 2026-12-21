package dev.deadbean.android;

import dev.deadbean.plugin.Command;
import dev.deadbean.plugin.MenuAction;
import dev.deadbean.plugin.Plugin;
import dev.deadbean.plugin.PluginContext;
import dev.deadbean.plugin.Tool;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;

/** Opens Android apps, and summarizes what they may do. */
public final class AndroidPlugin implements Plugin {
    private static final String MANIFEST = "AndroidManifest.xml";

    @Override
    public void start(PluginContext context) {
        context.add(new ApkImporter());
        context.add(new Command("android", "Summarizes an Android app: permissions, entry points and settings", call -> call.print(overview(call.app().workspace(null)))));
        context.add(new MenuAction("Android overview", MenuAction.Place.MENU, target -> {
            if (target.workspace() == null) {
                target.message("Open an app first");
            } else {
                target.showText("Android overview", overview(target.workspace()));
            }
        }));
        context.add(Tool.named("android_overview", "Summarizes an Android app: version, where it starts, permissions, risky settings, and the components other apps can reach. "
                        + "Open the APK with open_file first")
                .text("workspace", "Handle such as w1. By default the program that was opened last", false)
                .readOnly()
                .run(call -> overview(call.workspace())));
    }

    static String overview(Workspace workspace) {
        if (!(workspace.primary().entry(MANIFEST) instanceof FileEntry file) || file.text() == null) {
            throw new IllegalArgumentException(workspace.name() + " has no readable " + MANIFEST + ", so it is probably not an Android app");
        }
        return Manifest.parse(file.text()).toMarkdown();
    }
}
