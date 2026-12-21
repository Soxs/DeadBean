package dev.deadbean.secrets;

import dev.deadbean.plugin.Command;
import dev.deadbean.plugin.MenuAction;
import dev.deadbean.plugin.Plugin;
import dev.deadbean.plugin.PluginContext;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Work;

/** Adds the scanner to the command line, the workbench and the tools for agents. */
public final class SecretsPlugin implements Plugin {
    @Override
    public void start(PluginContext context) {
        // deadbean secrets --file app.jar [reveal]
        context.add(new Command("secrets", "Finds passwords, API keys and tokens",
                call -> call.print(SecretScanner.report(SecretScanner.scan(call.app().workspace(null), call.work()), call.arguments().contains("reveal")))));

        context.add(new MenuAction("Find secrets", MenuAction.Place.MENU, target -> {
            if (target.workspace() == null) {
                target.message("Open a program first");
            } else {
                target.showText("Secrets", SecretScanner.report(SecretScanner.scan(target.workspace(), Work.NONE), false));
            }
        }));

        context.add(Tool.named("find_secrets", "Finds passwords, API keys, tokens and private keys in the text constants and files of a program. Values are shortened unless reveal is set")
                .text("workspace", "Handle such as w1. By default the program that was opened last", false)
                .flag("reveal", "Show the values in full")
                .readOnly()
                .run(call -> SecretScanner.report(SecretScanner.scan(call.workspace(), call.work()), call.flag("reveal", false))));
    }
}
