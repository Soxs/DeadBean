package dev.deadbean.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

import dev.deadbean.DeadBean;
import dev.deadbean.plugin.Command;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.util.Work;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** The command line. */
@CommandLine.Command(name = "deadbean", mixinStandardHelpOptions = true, versionProvider = Cli.Version.class, sortOptions = false,
        description = {"Takes compiled Java apart and puts it back together.", ""},
        synopsisHeading = "", customSynopsis = {"deadbean [<file>...]", "       deadbean <command> [<options>]", ""},
        commandListHeading = "%nCommands:%n",
        footer = {"", "Without a command, the workbench opens.", "deadbean <command> --help explains a command, deadbean docs the languages and plugins."},
        subcommands = {OpenCommand.class,
                LookCommands.Info.class, LookCommands.ListClasses.class, LookCommands.Outline.class, LookCommands.Decompile.class, LookCommands.Disassemble.class,
                LookCommands.Search.class, LookCommands.Query.class, LookCommands.Usages.class, LookCommands.Calls.class, LookCommands.CompareFiles.class,
                ChangeCommands.Patch.class, ChangeCommands.Assemble.class, ChangeCommands.Deobfuscate.class, ChangeCommands.Rename.class, ChangeCommands.Match.class,
                ChangeCommands.Export.class, ChangeCommands.Run.class, ChangeCommands.Script.class,
                HostCommands.Jvm.class, AgentCommands.Mcp.class, AgentCommands.Connect.class, HostCommands.Plugins.class, HostCommands.Docs.class})
public final class Cli {
    static final int FAILED = 1;

    /** Opens the desktop workbench. The application provides it, so that this module does not depend on it. */
    @FunctionalInterface
    public interface Workbench {
        void open(List<Path> files) throws Exception;
    }

    static final class Version implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"DeadBean " + DeadBean.version(), "Java " + Runtime.version() + " (" + System.getProperty("java.vendor") + ")"};
        }
    }

    /** A file to work on, with what it needs. */
    static final class Input {
        @Parameters(index = "0", paramLabel = "<file>", description = "Jar, class file, folder or .bean project")
        Path file;

        @Option(names = {"-l", "--library"}, paramLabel = "<jar>", description = "A jar the program depends on. Can be repeated")
        List<Path> libraries = List.of();
    }

    @Option(names = "--debug", scope = CommandLine.ScopeType.INHERIT, description = "Show the technical details of errors")
    boolean debug;

    private Cli() {
    }

    /** Whether the arguments ask for a command, as opposed to files for the workbench. */
    public static boolean isCommand(String[] arguments) {
        if (arguments.length == 0) {
            return false;
        }
        for (String argument : arguments) {
            if (argument.startsWith("-") || !Files.exists(Path.of(argument))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs a command.
     *
     * @return the exit code
     */
    public static int run(String[] arguments, Workbench workbench) {
        boolean terminal = Session.isTerminal();
        // Files and other programs expect UTF-8, but an old terminal may not.
        Charset charset = terminal ? Charset.forName(System.getProperty("stdout.encoding", "UTF-8")) : StandardCharsets.UTF_8;
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, charset);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, charset);
        return run(arguments, new DeadBean(DeadBean.defaultHome()), out, err, workbench);
    }

    static int run(String[] arguments, DeadBean app, PrintStream out, PrintStream err, Workbench workbench) {
        int code;
        List<Path> files;
        try (Session session = new Session(app, out, err)) {
            app.startPlugins(List.of());
            for (PluginManager.Loaded plugin : app.plugins().plugins()) {
                if (plugin.state() == PluginManager.State.FAILED) {
                    session.say("note: the plugin " + plugin.info().name() + " does not start: " + plugin.problem());
                }
            }
            Cli root = new Cli();
            CommandLine line = new CommandLine(root, new Factory(session));
            app.plugins().commands().stream().filter(command -> !line.getSubcommands().containsKey(command.name())).forEach(command -> line.addSubcommand(command.name(), spec(command, session)));
            line.addSubcommand("help", new CommandLine.HelpCommand());
            line.setOut(new PrintWriter(out, true)).setErr(new PrintWriter(err, true));
            line.setCaseInsensitiveEnumValuesAllowed(true).setUsageHelpWidth(110).setUsageHelpLongOptionsMaxWidth(34);
            boolean colors = Session.isTerminal() && System.getenv("NO_COLOR") == null;
            line.setColorScheme(CommandLine.Help.defaultColorScheme(colors ? CommandLine.Help.Ansi.AUTO : CommandLine.Help.Ansi.OFF));
            CommandLine.IParameterExceptionHandler usual = line.getParameterExceptionHandler();
            line.setParameterExceptionHandler((problem, given) -> {
                if (problem instanceof CommandLine.UnmatchedArgumentException unmatched && problem.getCommandLine() == line && !given[0].startsWith("-")) {
                    err.println(line.getColorScheme().errorText("There is no command or file called " + given[0]));
                    List<String> similar = unmatched.getSuggestions();
                    err.println(similar.isEmpty() ? "deadbean --help lists all commands" : "Did you mean " + String.join(" or ", similar) + "?");
                    return CommandLine.ExitCode.USAGE;
                }
                return usual.handleParseException(problem, given);
            });
            line.setExecutionExceptionHandler((problem, command, parsed) -> {
                session.work.clear();
                if (root.debug) {
                    problem.printStackTrace(err);
                } else {
                    err.println(command.getColorScheme().errorText(describe(problem)));
                }
                return FAILED;
            });
            code = line.execute(arguments);
            files = session.workbenchFiles;
        }
        if (files != null) {
            try {
                workbench.open(files);
            } catch (Exception e) {
                err.println(describe(e));
                return FAILED;
            }
        }
        return code;
    }

    private static String describe(Throwable problem) {
        String message = problem.getMessage();
        boolean expected = problem instanceof IllegalArgumentException || problem instanceof IOException || problem.getClass().getName().startsWith("dev.deadbean.");
        if (message == null || message.isBlank()) {
            return "Something went wrong: " + problem + ". Add --debug for details";
        }
        if (problem instanceof NoSuchFileException) {
            return "There is no file " + message;
        }
        if (problem instanceof AccessDeniedException) {
            return "Access to " + message + " was denied";
        }
        return expected ? message : problem.getClass().getSimpleName() + ": " + message + ". Add --debug for details";
    }

    /** Hands the session to every command that wants it. */
    private record Factory(Session session) implements CommandLine.IFactory {
        @Override
        public <K> K create(Class<K> type) throws Exception {
            try {
                return type.cast(type.getDeclaredConstructor(Session.class).newInstance(session));
            } catch (NoSuchMethodException e) {
                return CommandLine.defaultFactory().create(type);
            }
        }
    }

    // ---- commands from plugins

    private static CommandLine spec(Command command, Session session) {
        CommandSpec[] own = new CommandSpec[1];
        Callable<Integer> action = () -> {
            CommandLine.ParseResult parsed = own[0].commandLine().getParseResult();
            Path file = parsed.matchedOptionValue("file", null);
            if (file != null) {
                session.open(file, List.of());
            }
            List<String> arguments = parsed.matchedPositionalValue(0, List.of());
            command.action().run(new Command.Call() {
                @Override
                public DeadBean app() {
                    return session.app;
                }

                @Override
                public List<String> arguments() {
                    return arguments;
                }

                @Override
                public Work work() {
                    return session.work;
                }

                @Override
                public void print(Object line) {
                    session.print(String.valueOf(line));
                }
            });
            return 0;
        };
        own[0] = CommandSpec.wrapWithoutInspection(action);
        own[0].usageMessage().description(command.description() + " (from a plugin)");
        own[0].mixinStandardHelpOptions(true);
        own[0].addOption(OptionSpec.builder("-f", "--file").type(Path.class).paramLabel("<file>").description("The program to work on").build());
        own[0].addPositional(PositionalParamSpec.builder().index("0..*").type(List.class).auxiliaryTypes(String.class).paramLabel("<argument>").description("Passed to the command").build());
        return new CommandLine(own[0]);
    }
}
