package dev.deadbean.ui;

import java.nio.file.Files;
import java.nio.file.Path;

import dev.deadbean.workspace.Workspace;

/** Takes the pictures for the documentation: {@code Screenshots <program> <folder> [theme]}. */
final class Screenshots {
    private Screenshots() {
    }

    public static void main(String[] arguments) throws Exception {
        Path program = Path.of(arguments[0]);
        Path folder = Path.of(arguments[1]);
        String theme = arguments.length > 2 ? arguments[2] : "dark";
        Path home = Files.createTempDirectory("deadbean-pictures");
        try (Driver driver = new Driver(home, theme)) {
            Workbench bench = driver.bench;
            Driver.pause(300);
            Driver.picture(bench.frame, folder.resolve(theme + "-welcome.png"));
            driver.open(program);
            driver.settle();
            Driver.pause(500);
            Driver.picture(bench.frame, folder.resolve(theme + "-overview.png"));
            Workspace workspace = driver.app.active();
            String type = "com/google/gson/JsonPrimitive";
            ClassEditor editor = driver.show(type);
            Driver.run(() -> editor.show(type, "getAsNumber", "()Ljava/lang/Number;"));
            Driver.run(() -> bench.frame.tree().reveal(workspace, type));
            Driver.pause(700);
            Driver.picture(bench.frame, folder.resolve(theme + "-java.png"));
            Driver.run(() -> editor.select(ClassEditor.ASSEMBLY));
            Driver.pause(900);
            Driver.picture(bench.frame, folder.resolve(theme + "-assembly.png"));
            Driver.run(() -> editor.select(ClassEditor.GRAPH));
            Driver.pause(400);
            Driver.picture(bench.frame, folder.resolve(theme + "-graph.png"));
            Driver.run(() -> editor.select(ClassEditor.STRUCTURE));
            Driver.pause(300);
            Driver.picture(bench.frame, folder.resolve(theme + "-structure.png"));
            Driver.run(() -> {
                editor.select(ClassEditor.JAVA);
                bench.frame.search(null);
                bench.frame.searchPanel().run("Expected", "Everywhere");
            });
            driver.settle();
            Driver.pause(300);
            Driver.picture(bench.frame, folder.resolve(theme + "-search.png"));
            Driver.run(() -> bench.frame.palette("getasn"));
            Driver.pause(500);
            Driver.picture(bench.frame, folder.resolve(theme + "-palette.png"));
        } catch (Throwable e) {
            e.printStackTrace();
        }
        System.exit(0);
    }
}
