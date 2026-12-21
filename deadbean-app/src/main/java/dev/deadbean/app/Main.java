package dev.deadbean.app;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import dev.deadbean.cli.Cli;
import dev.deadbean.ui.Workbench;

/** Decides between the workbench and the command line. */
public final class Main {
    private Main() {
    }

    public static void main(String[] arguments) throws Exception {
        if (!Cli.isCommand(arguments)) {
            openWorkbench(Stream.of(arguments).map(Path::of).toList());
            System.exit(0);
        }
        if (!arguments[0].equals("open")) {
            // Commands never open windows, and some systems would show an icon as soon as graphics are touched.
            System.setProperty("java.awt.headless", "true");
        }
        System.exit(Cli.run(arguments, Main::openWorkbench));
    }

    private static void openWorkbench(List<Path> files) throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("The workbench needs a display, and there is none here. deadbean --help lists the commands that work without one");
        }
        Workbench.run(files);
    }
}
