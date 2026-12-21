package dev.deadbean.cli;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import dev.deadbean.DeadBean;
import dev.deadbean.Reports;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;

/** What every command works with. Results go to {@code out}; everything said along the way goes to {@code err}. */
final class Session implements AutoCloseable {
    final DeadBean app;
    final PrintStream out;
    final PrintStream err;
    final Progress work;
    /** Files to open in the workbench once the command line is done, or null. */
    List<Path> workbenchFiles;

    Session(DeadBean app, PrintStream out, PrintStream err) {
        this.app = app;
        this.out = out;
        this.err = err;
        this.work = new Progress(err, isTerminal());
    }

    /** Whether a person is watching, as opposed to output going to a file or another program. */
    static boolean isTerminal() {
        Console console = System.console();
        if (console == null) {
            return false;
        }
        try {
            // Since Java 22 there is always a console, and it has to be asked.
            return (Boolean) Console.class.getMethod("isTerminal").invoke(console);
        } catch (ReflectiveOperationException e) {
            return true;
        }
    }

    /** One line that shows how far a long operation is. */
    static final class Progress implements Work {
        private final PrintStream err;
        private final boolean visible;
        private int width;
        private long last;

        Progress(PrintStream err, boolean visible) {
            this.err = err;
            this.visible = visible;
        }

        @Override
        public synchronized void progress(long done, long total, String message) {
            long now = System.nanoTime();
            if (!visible || now - last < 80_000_000) {
                return;
            }
            last = now;
            String text = total > 0 ? message + " " + done * 100 / total + "%" : message;
            err.print("\r" + text + " ".repeat(Math.max(0, width - text.length())));
            err.flush();
            width = text.length();
        }

        @Override
        public boolean cancelled() {
            return false;
        }

        /** Makes room for something that stays. */
        synchronized void clear() {
            if (width > 0) {
                err.print("\r" + " ".repeat(width) + "\r");
                err.flush();
                width = 0;
            }
        }
    }

    /** Tells the person something that is not part of the result. */
    void say(String text) {
        work.clear();
        err.println(text);
    }

    /** Prints the result. */
    void print(String text) {
        work.clear();
        out.print(text);
        if (!text.endsWith("\n")) {
            out.println();
        }
        out.flush();
    }

    Workspace open(Path file, List<Path> libraries) throws IOException {
        requireExisting(file);
        Workspace workspace = app.open(file, work);
        for (Path library : libraries) {
            requireExisting(library);
            app.addLibrary(workspace, library, work);
        }
        workspace.editable().forEach(container -> container.notes().stream().limit(5).forEach(note -> say("note: " + note)));
        return workspace;
    }

    static void requireExisting(Path file) {
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("There is no file " + file);
        }
    }

    /**
     * Where to write to.
     *
     * @param given  what the person asked for, or null to choose a name
     * @param input  the file it is made from
     * @param suffix what to add to the name of the input, such as {@code -patched.jar}. The original ending is used when
     *               this has none
     */
    Path output(Path given, Path input, String suffix, boolean force) throws IOException {
        Path target = given;
        if (target == null) {
            String name = input.toAbsolutePath().normalize().getFileName().toString();
            int dot = name.lastIndexOf('.');
            String ending = dot > 0 && !Files.isDirectory(input) ? name.substring(dot) : ".jar";
            String stem = dot > 0 && !Files.isDirectory(input) ? name.substring(0, dot) : name;
            boolean savable = List.of(".class", ".jar", ".war", ".zip").contains(ending.toLowerCase(Locale.ROOT));
            target = Path.of(stem + suffix + (suffix.contains(".") || suffix.endsWith("/") ? "" : savable ? ending : ".jar"));
        }
        if (!force && Files.isRegularFile(target)) {
            throw new IllegalArgumentException(target + " already exists. Use --force to replace it, or -o to write somewhere else");
        }
        if (!force && Files.isDirectory(target)) {
            try (Stream<Path> content = Files.list(target)) {
                if (content.findAny().isPresent()) {
                    throw new IllegalArgumentException("The folder " + target + " is not empty. Use --force to write into it anyway, or -o to choose another one");
                }
            }
        }
        return target;
    }

    void save(Workspace workspace, Path target) throws IOException {
        WorkspaceExporter.Result result = WorkspaceExporter.export(workspace, target, work);
        result.notes().forEach(note -> say("note: " + note));
        say("Saved " + target + " (" + Reports.size(Files.size(target)) + ")");
    }

    /** Asks a yes-or-no question. Without a person to ask, the answer is no. */
    boolean agree(String question) throws IOException {
        if (!isTerminal()) {
            return false;
        }
        err.print(question + " [y/N] ");
        err.flush();
        String answer = new BufferedReader(new InputStreamReader(System.in)).readLine();
        return answer != null && answer.strip().toLowerCase(Locale.ROOT).matches("y|yes");
    }

    @Override
    public void close() {
        work.clear();
        out.flush();
        app.close();
    }
}
