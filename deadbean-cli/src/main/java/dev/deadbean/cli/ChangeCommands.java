package dev.deadbean.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.deadbean.Reports;
import dev.deadbean.analysis.VersionMatcher;
import dev.deadbean.asm.Assembler;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.cli.Cli.Input;
import dev.deadbean.compile.CompileService;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.emulate.Values;
import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.project.ProjectFile;
import dev.deadbean.script.ScriptService;
import dev.deadbean.search.SearchService;
import dev.deadbean.source.JavaOutline;
import dev.deadbean.transform.TransformService;
import dev.deadbean.transform.Transformer;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Type;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Commands that make something new. The file they start from is never touched. */
final class ChangeCommands {
    private ChangeCommands() {
    }

    /** Where the result goes. */
    static final class Output {
        @Option(names = {"-o", "--output"}, paramLabel = "<file>", description = "Where to write the result. By default next to you, under a name that says what was done")
        Path file;

        @Option(names = "--force", description = "Replace existing files")
        boolean force;
    }

    private static void saveMappings(Session session, Mappings names, Path file, String format, boolean force) throws IOException {
        if (file == null) {
            return;
        }
        if (names.isEmpty()) {
            session.say("Nothing was renamed, so no mappings were written");
            return;
        }
        MappingFormat chosen = session.app.mappingFormats().byId(format);
        Path target = session.output(file, file, "", force);
        if (target.toAbsolutePath().getParent() != null) {
            Files.createDirectories(target.toAbsolutePath().getParent());
        }
        Files.writeString(target, chosen.write(names));
        session.say("Saved " + Reports.count(names.size(), "name", "names") + " as " + chosen.displayName() + " to " + target);
    }

    @Command(name = "patch", mixinStandardHelpOptions = true, description = "Puts changed .java and .jasm files back into a program",
            footer = {"", "Decompile or disassemble a class, change the text, and patch it back in. Members you did not", "change keep their original bytecode. New classes are added.", "",
                    "Example:", "  deadbean decompile app.jar Main -o Main.java", "  (edit Main.java)", "  deadbean patch app.jar Main.java -o patched.jar"})
    static final class Patch implements Callable<Integer> {
        private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", arity = "1..*", paramLabel = "<change>", description = "Files ending in .java or .jasm, or folders with such files")
        List<Path> changes;

        @Option(names = {"-e", "--engine"}, paramLabel = "<engine>", defaultValue = DecompileService.AUTO, description = "The decompiler the source came from, if you chose one")
        String engine;

        @Mixin
        Output output;

        Patch(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Path target = session.output(output.file, input.file, "-patched", output.force);
            Workspace workspace = session.open(input.file, input.libraries);
            List<Path> files = new ArrayList<>();
            for (Path change : changes) {
                Session.requireExisting(change);
                try (Stream<Path> found = Files.walk(change)) {
                    found.filter(file -> file.toString().endsWith(".java") || file.toString().endsWith(".jasm")).sorted().forEach(files::add);
                }
            }
            if (files.isEmpty()) {
                throw new IllegalArgumentException("There are no .java or .jasm files among the changes");
            }
            for (Path file : files) {
                String text = Files.readString(file);
                String done = file.toString().endsWith(".java") ? java(workspace, file, text) : assembly(workspace, file, text);
                session.say(file + ": " + done);
            }
            if (!workspace.isModified()) {
                session.say("Nothing is different from the original, so nothing was written.");
                return 0;
            }
            session.save(workspace, target);
            return 0;
        }

        private String java(Workspace workspace, Path file, String source) {
            JavaOutline.Node type = JavaOutline.parse(source).stream().filter(node -> node.kind() == JavaOutline.Kind.CLASS).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(file + " contains no class"));
            Matcher pack = PACKAGE.matcher(source);
            String name = (pack.find() ? pack.group(1).replace('.', '/') + "/" : "") + type.name();
            if (workspace.find(name) == null) {
                int version = workspace.classes(false).stream().collect(Collectors.groupingBy(entry -> entry.info().major(), Collectors.counting())).entrySet().stream()
                        .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(52);
                CompileService.Output result = session.app.compiler().compile(Map.of(name, source), workspace, version, session.work);
                if (!result.ok()) {
                    throw broken(file, result.diagnostics(), source);
                }
                workspace.edit("Add " + Names.dotted(name), edit -> result.classes().values().forEach(edit::putClass));
                return "added " + Names.dotted(name);
            }
            Decompilation original = session.app.decompilers().decompile(workspace, name, engine, session.work);
            SourcePatcher.Result result = session.app.patcher().patch(workspace, original, source, session.work);
            if (!result.ok()) {
                throw broken(file, result.diagnostics(), source);
            }
            if (result.isEmpty()) {
                return "no changes";
            }
            result.apply(workspace, "Edit " + Names.dotted(name));
            return "changed " + (result.whole() ? "the whole class " + Names.dotted(name) : Names.preview(result.changed(), 8) + " in " + Names.dotted(name));
        }

        private static String assembly(Workspace workspace, Path file, String text) {
            String name = Assembler.declaredClass(text);
            Workspace.Location existing = name == null ? null : workspace.find(name);
            Assembler.Result result = Assembler.assemble(text, existing == null ? null : existing.entry().node(), workspace.hierarchy(), false);
            if (!result.ok()) {
                throw broken(file, result.diagnostics(), text);
            }
            if (existing != null && result.changed().isEmpty()) {
                return "no changes";
            }
            workspace.edit("Assemble " + Names.dotted(result.node().name), edit -> edit.putClass(result.bytes()));
            return (existing == null ? "added " : "changed " + Names.preview(result.changed(), 8) + " in ") + Names.dotted(result.node().name);
        }
    }

    private static IllegalArgumentException broken(Path file, List<Diagnostic> problems, String source) {
        return new IllegalArgumentException(file + " has errors, so nothing was written.\n" + Reports.diagnostics(problems.stream().filter(Diagnostic::isError).toList(), source).stripTrailing());
    }

    @Command(name = "assemble", mixinStandardHelpOptions = true, description = "Turns assembly text into class files")
    static final class Assemble implements Callable<Integer> {
        private final Session session;

        @Parameters(arity = "1..*", paramLabel = "<file>", description = "Files in DeadBean's assembly language")
        List<Path> files;

        @Option(names = {"-l", "--library"}, paramLabel = "<jar>", description = "A jar with classes the code uses. Can be repeated")
        List<Path> libraries = List.of();

        @Option(names = {"-o", "--output"}, paramLabel = "<folder>", defaultValue = ".", description = "Folder for the class files; the current one by default")
        Path output;

        @Option(names = "--no-checks", description = "Write classes even when the JVM would refuse them")
        boolean force;

        Assemble(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = new Workspace(new Container("new", "new", Container.Role.PRIMARY, null, null, List.of(), List.of()), List.of());
            for (Path library : libraries) {
                Session.requireExisting(library);
                session.app.addLibrary(workspace, library, session.work);
            }
            for (Path file : files) {
                String text = Files.readString(file);
                Assembler.Result result = Assembler.assemble(text, null, workspace.hierarchy(), force);
                if (!result.ok()) {
                    throw broken(file, result.diagnostics(), text);
                }
                Path target = output.resolve(result.node().name + ".class");
                Files.createDirectories(target.toAbsolutePath().getParent());
                Files.write(target, result.bytes());
                session.say("Wrote " + target);
            }
            return 0;
        }
    }

    @Command(name = "deobfuscate", mixinStandardHelpOptions = true, description = "Makes obfuscated code readable",
            footer = {"", "deadbean docs deobfuscation explains what each pass does."})
    static final class Deobfuscate implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Option(names = "--only", split = ",", paramLabel = "<pass>", description = "Run only these passes")
        List<String> only = List.of();

        @Option(names = "--skip", split = ",", paramLabel = "<pass>", description = "Leave these passes out")
        List<String> skip = List.of();

        @Option(names = {"-p", "--package"}, paramLabel = "<package>", description = "Only this package, class or pattern")
        String packages;

        @Option(names = "--names", description = "Also give meaningless names a readable replacement")
        boolean names;

        @Option(names = "--save-mappings", paramLabel = "<file>", description = "Write down what was renamed")
        Path mappings;

        @Option(names = "--preview", description = "Only report what would change")
        boolean preview;

        @Mixin
        Output output;

        Deobfuscate(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            TransformService service = session.app.transformers();
            List<Transformer> excluded = skip.isEmpty() ? List.of() : service.select(skip);
            List<Transformer> passes = service.select(only).stream().filter(pass -> !excluded.contains(pass)).toList();
            Path target = preview ? null : session.output(output.file, input.file, "-deobfuscated", output.force);
            Workspace workspace = session.open(input.file, input.libraries);
            SearchService.Scope scope = new SearchService.Scope(packages, true);
            TransformService.Result result = service.run(workspace, passes, scope, session.work);
            session.say(Reports.transforms(result, passes).stripTrailing());
            if (preview) {
                return 0;
            }
            if (!result.changes().isEmpty()) {
                result.apply(workspace);
            }
            if (names || mappings != null) {
                NameGenerator.Proposal proposal = NameGenerator.propose(workspace, new NameGenerator.Options(false, scope), session.work);
                MappingApplier.Result renamed = MappingApplier.apply(workspace, proposal.mappings(), "Suggest names", MappingApplier.Options.DEFAULT, session.work);
                session.say(Reports.renames(renamed).stripTrailing());
                saveMappings(session, renamed.applied(), mappings, "tiny2", output.force);
            }
            session.save(workspace, target);
            return 0;
        }
    }

    @Command(name = "rename", mixinStandardHelpOptions = true, description = "Applies names from a mapping file, or suggests names",
            footer = {"", "Reads and writes tiny2, tiny1, enigma, proguard, srg, tsrg and simple."})
    static final class Rename implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Option(names = {"-m", "--mappings"}, paramLabel = "<file>", description = "File with the new names")
        Path mappings;

        @Option(names = "--format", paramLabel = "<format>", description = "Format of that file. Recognized automatically by default")
        String format;

        @Option(names = "--reverse", description = "Apply the names in the other direction")
        boolean reverse;

        @Option(names = "--suggest", description = "Make up readable names for obfuscated ones")
        boolean suggest;

        @Option(names = "--save-mappings", paramLabel = "<file>", description = "Write down what was renamed")
        Path saved;

        @Option(names = "--save-format", paramLabel = "<format>", defaultValue = "tiny2", description = "Format for --save-mappings; ${DEFAULT-VALUE} by default")
        String savedFormat;

        @Mixin
        Output output;

        Rename(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            if (suggest == (mappings != null)) {
                throw new IllegalArgumentException("Pass either --mappings with a file, or --suggest");
            }
            Path target = session.output(output.file, input.file, "-renamed", output.force);
            Workspace workspace = session.open(input.file, input.libraries);
            Mappings names;
            if (suggest) {
                names = NameGenerator.propose(workspace, NameGenerator.Options.DEFAULT, session.work).mappings();
            } else {
                String text = Files.readString(mappings);
                MappingFormat chosen = format == null ? session.app.mappingFormats().detect(text) : session.app.mappingFormats().byId(format);
                names = chosen.read(text);
                names = reverse ? names.reversed() : names;
                session.say("Read " + Reports.count(names.size(), "name", "names") + " as " + chosen.displayName());
            }
            MappingApplier.Result result = MappingApplier.apply(workspace, names, "Rename", MappingApplier.Options.DEFAULT, session.work);
            session.say(Reports.renames(result).stripTrailing());
            saveMappings(session, result.applied(), saved, savedFormat, output.force);
            session.save(workspace, target);
            return 0;
        }
    }

    @Command(name = "match", mixinStandardHelpOptions = true, description = "Carries names from an old version of a program over to a new one")
    static final class Match implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<old>", description = "The version with the good names. Can be a .bean project")
        Path before;

        @Parameters(index = "1", paramLabel = "<new>", description = "The version that gets the names")
        Path after;

        @Option(names = "--save-mappings", paramLabel = "<file>", description = "Write down what was renamed")
        Path mappings;

        @Mixin
        Output output;

        Match(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Path target = session.output(output.file, after, "-named", output.force);
            Workspace old = session.open(before, List.of());
            Workspace fresh = session.open(after, List.of());
            VersionMatcher.Result match = VersionMatcher.match(old, fresh, session.work);
            session.say("Recognized " + match.classes().size() + " of " + Reports.count(match.classes().size() + match.unmatched().size(), "class", "classes"));
            if (!match.unmatched().isEmpty()) {
                session.say("New or changed too much: " + Names.preview(match.unmatched().stream().map(Names::dotted).toList(), 20));
            }
            MappingApplier.Result result = MappingApplier.apply(fresh, match.mappings(), "Match versions", MappingApplier.Options.DEFAULT, session.work);
            session.say(Reports.renames(result).stripTrailing());
            saveMappings(session, result.applied(), mappings, "tiny2", output.force);
            session.save(fresh, target);
            return 0;
        }
    }

    @Command(name = "export", mixinStandardHelpOptions = true, description = "Saves a .bean project as a program, or a program as a project")
    static final class Export implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Option(names = "--save-mappings", paramLabel = "<file>", description = "Write down everything that was renamed in the project")
        Path mappings;

        @Mixin
        Output output;

        Export(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            boolean fromProject = ProjectFile.isProject(input.file);
            Path target = session.output(output.file, input.file, fromProject ? "-exported.jar" : ProjectFile.EXTENSION, output.force);
            Workspace workspace = session.open(input.file, input.libraries);
            saveMappings(session, workspace.renames(), mappings, "tiny2", output.force);
            if (target.toString().endsWith(ProjectFile.EXTENSION)) {
                ProjectFile.save(workspace, target);
                session.say("Saved " + target);
            } else {
                session.save(workspace, target);
            }
            return 0;
        }
    }

    @Command(name = "run", mixinStandardHelpOptions = true, description = "Calls a method in a safe emulator",
            footer = {"", "The code cannot reach files, the network or other programs.", "", "Examples:", "  deadbean run app.jar Secrets.reveal khoor", "  deadbean run app.jar License.isValid --new trial"})
    static final class Run implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<method>", description = "Method, such as Main.run or \"Main.run(int)\"")
        String method;

        @Parameters(index = "2..*", paramLabel = "<argument>", description = "Arguments: 42, true, \"text\", {1, 2}, hex:cafe, null")
        List<String> arguments = List.of();

        @Option(names = "--new", paramLabel = "<argument>", description = "For methods of an object: an argument for creating it. Can be repeated")
        List<String> constructor;

        @Option(names = "--trace", paramLabel = "<number>", defaultValue = "0", description = "List up to this many executed instructions")
        int trace;

        Run(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            Lookup.Target target = Lookup.findMethod(workspace, method, null);
            Emulator emulator = new Emulator(workspace, Emulator.Limits.DEFAULT);
            MemberInfo info = target.member();
            Object receiver = null;
            if (!info.isStatic() && !info.name().equals("<init>")) {
                receiver = create(emulator, target);
            }
            emulator.setTraceLimit(trace);
            Emulator.Outcome outcome = emulator.call(target.type().name(), info.name(), info.desc(), receiver, parse(info.desc(), arguments, target.toString()));
            session.print(Reports.outcome(outcome, info.desc(), 20_000));
            return outcome.returned() ? 0 : Cli.FAILED;
        }

        private Object create(Emulator emulator, Lookup.Target target) {
            List<String> texts = constructor == null ? List.of() : constructor;
            for (MemberInfo candidate : target.type().info().methods()) {
                if (candidate.name().equals("<init>") && Type.getArgumentTypes(candidate.desc()).length == texts.size()) {
                    Emulator.Outcome outcome = emulator.construct(target.type().name(), candidate.desc(), parse(candidate.desc(), texts, "The constructor"));
                    if (outcome.returned()) {
                        return outcome.value();
                    }
                    session.say("note: the constructor did not finish. " + Reports.outcome(outcome, candidate.desc(), 500).lines().findFirst().orElse(""));
                }
            }
            session.say("note: the object was created without running a constructor; use --new to pass arguments to one");
            return null;
        }

        private static List<Object> parse(String desc, List<String> texts, String what) {
            Type[] types = Type.getArgumentTypes(desc);
            if (types.length != texts.size()) {
                throw new IllegalArgumentException(what + " takes " + Reports.count(types.length, "argument", "arguments") + (types.length == 0 ? "" : " ("
                        + Stream.of(types).map(Type::getClassName).collect(Collectors.joining(", ")) + ")") + ", but got " + texts.size());
            }
            List<Object> values = new ArrayList<>();
            for (int i = 0; i < types.length; i++) {
                values.add(Values.parse(texts.get(i), types[i]));
            }
            return values;
        }
    }

    @Command(name = "script", mixinStandardHelpOptions = true, description = "Runs a Java script on a program",
            footer = {"", "Scripts are not sandboxed. Read a script before you run it.", "deadbean docs scripts shows what they can do."})
    static final class Script implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<script>", description = "File with Java statements or a class with a run method")
        Path script;

        @Parameters(index = "1..*", paramLabel = "<argument>", description = "Passed to the script")
        List<String> arguments = List.of();

        @Option(names = {"-f", "--file"}, paramLabel = "<file>", description = "The program to work on")
        Path file;

        @Option(names = {"-o", "--output"}, paramLabel = "<file>", description = "Save the program here afterwards")
        Path output;

        @Option(names = "--force", description = "Replace existing files")
        boolean force;

        Script(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Session.requireExisting(script);
            if (output != null && file == null) {
                throw new IllegalArgumentException("There is nothing to save without --file");
            }
            Path target = output == null ? null : session.output(output, file, "", force);
            Workspace workspace = file == null ? null : session.open(file, List.of());
            String source = Files.readString(script);
            ScriptService.Result result = session.app.scripts().run(source, workspace, arguments, session.work);
            if (!result.ok() && result.failure() == null) {
                throw new IllegalArgumentException("The script does not compile.\n" + Reports.diagnostics(result.diagnostics(), source).stripTrailing());
            }
            result.output().forEach(session::print);
            if (result.failure() != null) {
                throw new IllegalArgumentException(result.describe().lines().skip(result.output().stream().mapToLong(line -> line.lines().count()).sum()).collect(Collectors.joining("\n")));
            }
            if (target != null) {
                session.save(workspace, target);
            }
            return 0;
        }
    }
}
