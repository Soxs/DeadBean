package dev.deadbean.ui;

import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.JDialog;

import com.google.gson.JsonParser;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Actor;
import dev.deadbean.workspace.Workspace;

/** Takes the pictures for the documentation: {@code Screenshots <gson.jar> <folder> [theme]}. */
final class Screenshots {
    private static final String TYPE = "com/google/gson/JsonPrimitive";

    private Screenshots() {
    }

    public static void main(String[] arguments) throws Exception {
        Path program = Path.of(arguments[0]);
        Path folder = Path.of(arguments[1]);
        String theme = arguments.length > 2 ? arguments[2] : "dark";
        Path home = Files.createTempDirectory("deadbean-pictures");
        try (Driver driver = new Driver(home, theme)) {
            new Object() {
                private void picture(String name) {
                    Driver.pause(350);
                    Driver.picture(driver.bench.frame, folder.resolve(theme + "-" + name + ".png"));
                }

                private void dialog(String name, JDialog dialog) {
                    Driver.run(() -> {
                        dialog.setFocusableWindowState(false);
                        dialog.setLocation(-6000, -6000);
                        dialog.setVisible(true);
                    });
                    Driver.pause(350);
                    Driver.picture(dialog, folder.resolve(theme + "-" + name + ".png"));
                    Driver.run(dialog::dispose);
                }

                void take() throws Exception {
                    Workbench bench = driver.bench;
                    picture("welcome");
                    driver.open(program);
                    picture("overview");
                    Workspace workspace = driver.app.active();
                    ClassEditor editor = driver.show(TYPE);
                    Driver.run(() -> editor.show(TYPE, "getAsNumber", "()Ljava/lang/Number;"));
                    Driver.run(() -> bench.frame.tree().reveal(workspace, TYPE));
                    picture("java");
                    Driver.run(() -> editor.select(ClassEditor.ASSEMBLY));
                    Driver.await("the listing is there", () -> !editor.assembly().isLoading());
                    Driver.pause(300);
                    Driver.run(() -> {
                        String text = editor.assembly().area.text();
                        int at = text.indexOf("invokespecial", text.indexOf("getAsNumber()"));
                        editor.assembly().area.goTo(at);
                    });
                    picture("assembly");
                    Driver.run(() -> editor.select(ClassEditor.GRAPH));
                    picture("graph");
                    Driver.run(() -> editor.select(ClassEditor.STRUCTURE));
                    picture("structure");
                    Driver.run(() -> {
                        editor.select(ClassEditor.JAVA);
                        bench.frame.search(null);
                        bench.frame.searchPanel().run("Expected", "Everywhere");
                    });
                    driver.settle();
                    picture("search");
                    Driver.run(() -> bench.frame.palette("getasn"));
                    Driver.pause(300);
                    picture("palette");
                    Driver.run(() -> bench.frame.palettePanel().close());
                    Driver.run(() -> bench.actions.callGraph(workspace, TYPE, "getAsNumber", "()Ljava/lang/Number;"));
                    driver.settle();
                    picture("calls");

                    // What an agent does shows up while it happens.
                    Actor.call(Actor.AGENT, () -> {
                        var original = driver.app.decompilers().decompile(workspace, TYPE, "auto", Work.NONE);
                        driver.app.patcher().patchMember(workspace, original, TYPE, "isNumber", "()Z", "public boolean isNumber() {\n    return value instanceof Number && !(value instanceof Double);\n}",
                                Work.NONE).apply(workspace, "Edit com.google.gson.JsonPrimitive.isNumber()Z");
                        return null;
                    });
                    bench.agentPanel.finished("overview", JsonParser.parseString("{}").getAsJsonObject(), 212, null);
                    bench.agentPanel.finished("search", JsonParser.parseString("{\"text\": \"Number\", \"in\": \"references\"}").getAsJsonObject(), 38, null);
                    bench.agentPanel.finished("decompile", JsonParser.parseString("{\"class\": \"JsonPrimitive\", \"member\": \"isNumber\"}").getAsJsonObject(), 141, null);
                    bench.agentPanel.finished("edit_method", JsonParser.parseString("{\"class\": \"JsonPrimitive\", \"member\": \"isNumber\", \"source\": \"public boolean isNumber() { ... }\"}").getAsJsonObject(), 418, null);
                    Driver.run(() -> {
                        bench.actions.compareWithOriginal();
                        bench.frame.showAgents();
                    });
                    driver.settle();
                    picture("agents");
                    Driver.run(() -> bench.frame.showHistory());
                    picture("history");
                    Driver.run(() -> bench.showGuide("assembly"));
                    picture("guide");
                    Driver.run(() -> bench.editors.open(new ScriptEditor(bench, null)));
                    picture("script");

                    dialog("connect", Driver.get(() -> new AgentDialog(bench)));
                    dialog("deobfuscate", Driver.get(() -> new DeobfuscateDialog(bench, null)));
                    dialog("settings", Driver.get(() -> new SettingsDialog(bench)));
                    dialog("plugins", Driver.get(() -> new PluginDialog(bench)));
                    RunDialog run = Driver.get(() -> new RunDialog(bench, workspace, "com/google/gson/internal/JavaVersion", "getMajorJavaVersion", "(Ljava/lang/String;)I"));
                    Driver.run(() -> run.runWith("1.8.0_202"));
                    Driver.await("the method has run", () -> run.output().startsWith("It "));
                    dialog("run", run.window());
                }
            }.take();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        System.exit(0);
    }
}
