package dev.deadbean.boot;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.swing.JOptionPane;

/**
 * The first class to run. When the Java that started DeadBean is too old, it looks for a newer one on this
 * computer and starts again with that. Compiled for Java 8, so that even an old Java gets this far.
 */
public final class Boot {
    static final int REQUIRED = 21;

    private static final String MAIN = "dev.deadbean.app.Main";

    private Boot() {
    }

    public static void main(String[] arguments) throws Throwable {
        if (majorVersion(System.getProperty("java.specification.version")) >= REQUIRED) {
            try {
                Class.forName(MAIN).getMethod("main", String[].class).invoke(null, (Object) arguments);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            return;
        }
        File java = findJava();
        if (java == null) {
            explain(arguments);
            System.exit(1);
        }
        List<String> command = new ArrayList<>();
        command.add(java.getPath());
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(MAIN);
        Collections.addAll(command, arguments);
        // Shares this process's input and output, so terminals and MCP clients notice no difference.
        final Process process = new ProcessBuilder(command).inheritIO().start();
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                process.destroy();
            }
        }));
        System.exit(process.waitFor());
    }

    /** {@code 1.8} is 8, {@code 21.0.3} is 21, and anything unreadable is 0. */
    static int majorVersion(String version) {
        if (version == null) {
            return 0;
        }
        String[] parts = version.replace("\"", "").trim().split("[^0-9]+");
        try {
            int first = parts.length == 0 || parts[0].isEmpty() ? 0 : Integer.parseInt(parts[0]);
            return first == 1 && parts.length > 1 ? Integer.parseInt(parts[1]) : first;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The java command of the newest suitable installation, or null. */
    private static File findJava() {
        List<File> homes = new ArrayList<>();
        for (String variable : new String[] {"DEADBEAN_JAVA_HOME", "JAVA_HOME", "JDK_HOME"}) {
            String home = System.getenv(variable);
            if (home != null && !home.isEmpty()) {
                homes.add(new File(home));
            }
        }
        String user = System.getProperty("user.home");
        String programs = System.getenv("ProgramFiles");
        List<String> folders = new ArrayList<>();
        if (programs != null) {
            for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Microsoft", "Zulu", "BellSoft", "Amazon Corretto", "Semeru", "AdoptOpenJDK", "RedHat"}) {
                folders.add(programs + "\\" + vendor);
            }
        }
        Collections.addAll(folders, user + "/.jdks", user + "/.gradle/jdks", user + "/.sdkman/candidates/java", "/usr/lib/jvm", "/usr/java", "/opt/java",
                "/Library/Java/JavaVirtualMachines", user + "/Library/Java/JavaVirtualMachines", "/opt/homebrew/opt", "/usr/local/opt");
        for (String folder : folders) {
            File[] children = new File(folder).listFiles();
            if (children != null) {
                Collections.addAll(homes, children);
            }
        }
        File best = null;
        int bestVersion = 0;
        for (File home : homes) {
            for (File candidate : new File[] {home, new File(home, "Contents/Home"), new File(home, "libexec/openjdk.jdk/Contents/Home")}) {
                int version = installedVersion(candidate);
                File java = new File(candidate, System.getProperty("os.name").startsWith("Windows") ? "bin/java.exe" : "bin/java");
                if (version >= REQUIRED && version > bestVersion && java.canExecute()) {
                    best = java;
                    bestVersion = version;
                }
            }
        }
        return best;
    }

    private static int installedVersion(File home) {
        File release = new File(home, "release");
        if (!release.isFile()) {
            return 0;
        }
        try {
            for (String line : Files.readAllLines(release.toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("JAVA_VERSION=")) {
                    return majorVersion(line.substring(13));
                }
            }
        } catch (IOException e) {
            // Not a usable installation.
        }
        return 0;
    }

    private static void explain(String[] arguments) {
        String message = "DeadBean needs Java " + REQUIRED + " or newer, but this is Java " + System.getProperty("java.version") + ".\n"
                + "Get a free one from https://adoptium.net and start DeadBean again.";
        System.err.println(message);
        if (arguments.length == 0 && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "DeadBean", JOptionPane.WARNING_MESSAGE);
        }
    }
}
