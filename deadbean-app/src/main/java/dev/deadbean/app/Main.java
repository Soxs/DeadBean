package dev.deadbean.app;

import dev.deadbean.cli.Cli;

/** Decides between the workbench and the command line. */
public final class Main {
    private Main() {
    }

    public static void main(String[] arguments) {
        // Commands never open windows, and some systems would show an icon as soon as graphics are touched.
        System.setProperty("java.awt.headless", "true");
        System.exit(Cli.run(arguments, files -> {
            throw new IllegalStateException("The workbench is not part of this build");
        }));
    }
}
