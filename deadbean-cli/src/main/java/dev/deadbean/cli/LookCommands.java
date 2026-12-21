package dev.deadbean.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

import dev.deadbean.Reports;
import dev.deadbean.analysis.CallGraph;
import dev.deadbean.analysis.Compare;
import dev.deadbean.analysis.Triage;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.cli.Cli.Input;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.SourceExporter;
import dev.deadbean.query.BeanQuery;
import dev.deadbean.query.QueryException;
import dev.deadbean.search.SearchService;
import dev.deadbean.search.TextMatch;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.ClassNode;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Commands that only look at files. */
final class LookCommands {
    private static final String TARGET = "Class, such as com.example.Main or just Main. Add a member as Main.run or \"Main.run(int)\"";

    private LookCommands() {
    }

    /** Options shared by everything that searches. */
    static final class Where {
        @Option(names = {"-p", "--package"}, paramLabel = "<package>", description = "Only look in this package, class or pattern, such as com.example.**")
        String packages;

        @Option(names = {"-n", "--limit"}, paramLabel = "<number>", defaultValue = "200", description = "Most results to show; ${DEFAULT-VALUE} by default")
        int limit;

        SearchService.Scope scope() {
            return new SearchService.Scope(packages, true);
        }

        int most() {
            return Math.max(1, limit);
        }
    }

    @Command(name = "info", mixinStandardHelpOptions = true, description = "A first look: what a program is, where it starts and what it can do")
    static final class Info implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        Info(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            session.print(Triage.of(session.open(input.file, input.libraries), session.work).toMarkdown());
            return 0;
        }
    }

    @Command(name = "list", mixinStandardHelpOptions = true, description = "Lists classes or other files")
    static final class ListClasses implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", arity = "0..1", paramLabel = "<package>", description = "Only this package or pattern, such as com.example.**")
        String packages;

        @Option(names = "--files", description = "List the files that are not classes")
        boolean files;

        @Option(names = "--packages", description = "List packages with their number of classes")
        boolean onlyPackages;

        ListClasses(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            if (files) {
                session.print(Reports.files(workspace.primary().files()));
                return 0;
            }
            List<ClassEntry> classes = new SearchService.Scope(packages, true).classes(workspace);
            session.print(onlyPackages ? Reports.packages(classes) : Reports.classes(classes));
            return 0;
        }
    }

    @Command(name = "outline", mixinStandardHelpOptions = true, description = "Lists the fields and methods of a class")
    static final class Outline implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<class>", description = "Class, such as com.example.Main or just Main")
        String type;

        Outline(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            ClassEntry entry = Lookup.type(workspace, type).type();
            session.print(Reports.outline(entry) + "\n" + Reports.hierarchy(workspace, entry));
            return 0;
        }
    }

    @Command(name = "decompile", mixinStandardHelpOptions = true, description = "Turns classes into Java source",
            footer = {"", "Examples:", "  deadbean decompile app.jar                 all classes, into the folder app-sources",
                    "  deadbean decompile app.jar Main            one class, to the terminal", "  deadbean decompile app.jar Main.run -e cfr one method, with another decompiler"})
    static final class Decompile implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", arity = "0..1", paramLabel = "<class>", description = TARGET + ". Leave it out for all classes")
        String target;

        @Option(names = {"-o", "--output"}, paramLabel = "<path>", description = "Where to write: a folder, a .zip, or a file for a single class")
        Path output;

        @Option(names = {"-e", "--engine"}, paramLabel = "<engine>", defaultValue = DecompileService.AUTO,
                description = "vineflower, cfr, procyon, one from a plugin, or auto (the default) to use the first that succeeds")
        String engine;

        @Option(names = {"-d", "--deobfuscate"}, description = "Clean up obfuscated code first")
        boolean deobfuscate;

        @Option(names = "--force", description = "Replace existing files")
        boolean force;

        Decompile(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            if (deobfuscate) {
                var passes = session.app.transformers().select(List.of());
                var result = session.app.transformers().run(workspace, passes, new SearchService.Scope(null, true), session.work);
                if (!result.changes().isEmpty()) {
                    result.apply(workspace);
                }
                session.say(Reports.transforms(result, passes).stripTrailing());
            }
            if (target == null) {
                Path folder = session.output(output, input.file, "-sources/", force);
                SourceExporter.Result result = SourceExporter.export(session.app.decompilers(), workspace, folder, engine, session.work);
                result.problems().forEach(problem -> session.say("not decompiled: " + problem));
                session.say("Wrote " + Reports.count(result.files(), "source file", "source files") + " to " + folder);
                return 0;
            }
            Lookup.Target found = Lookup.find(workspace, target, null);
            String name = found.type().name();
            Decompilation result = session.app.decompilers().decompile(workspace, name, engine, session.work);
            result.warnings().forEach(warning -> session.say("note: " + warning));
            String text = result.text();
            if (found.member() != null) {
                text = result.member(name, found.member().name(), found.member().desc());
                if (text == null) {
                    throw new IllegalArgumentException("The decompiler leaves " + found + " out; deadbean disassemble shows it");
                }
            }
            write(session, text, output, input.file, force);
            return 0;
        }
    }

    private static void write(Session session, String text, Path output, Path input, boolean force) throws IOException {
        if (output == null) {
            session.print(text);
            return;
        }
        Path target = session.output(output, input, "", force);
        if (target.toAbsolutePath().getParent() != null) {
            Files.createDirectories(target.toAbsolutePath().getParent());
        }
        Files.writeString(target, text);
        session.say("Wrote " + target);
    }

    @Command(name = "disassemble", mixinStandardHelpOptions = true, description = "Shows bytecode in DeadBean's assembly language",
            footer = {"", "Examples:", "  deadbean disassemble app.jar Main.run      one method, to the terminal", "  deadbean disassemble app.jar               all classes, into the folder app-assembly"})
    static final class Disassemble implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", arity = "0..1", paramLabel = "<class>", description = TARGET + ". Leave it out for all classes")
        String target;

        @Option(names = {"-o", "--output"}, paramLabel = "<path>", description = "Where to write: a folder, or a file for a single class")
        Path output;

        @Option(names = "--stack", description = "Show what is on the stack before each instruction")
        boolean stack;

        @Option(names = "--debug-info", description = "Show line numbers and variable ranges")
        boolean debugInfo;

        @Option(names = "--force", description = "Replace existing files")
        boolean force;

        Disassemble(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            Disassembler.Options options = new Disassembler.Options(debugInfo, stack);
            if (target == null) {
                Path folder = session.output(output, input.file, "-assembly/", force).toAbsolutePath().normalize();
                int count = 0;
                for (ClassEntry entry : workspace.classes(false)) {
                    Path file = folder.resolve(entry.name() + ".jasm").normalize();
                    if (!entry.isReadable() || !file.startsWith(folder)) {
                        session.say("left out: " + Names.dotted(entry.name()));
                        continue;
                    }
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, Disassembler.disassemble(entry.node(), options, workspace.hierarchy()).text());
                    session.work.progress(++count, workspace.classes(false).size(), "Disassembling");
                }
                session.say("Wrote " + Reports.count(count, "file", "files") + " to " + folder);
                return 0;
            }
            Lookup.Target found = Lookup.find(workspace, target, null);
            ClassNode node = found.type().node();
            MemberInfo member = found.member();
            String text;
            if (member == null) {
                text = Disassembler.disassemble(node, options, workspace.hierarchy()).text();
            } else if (member.method()) {
                text = Disassembler.disassemble(node, ClassNodes.method(node, member.name(), member.desc()), options, workspace.hierarchy()).text();
            } else {
                text = Disassembler.disassemble(node, node.fields.stream().filter(field -> field.name.equals(member.name()) && field.desc.equals(member.desc())).findFirst().orElseThrow()).text();
            }
            write(session, text, output, input.file, force);
            return 0;
        }
    }

    @Command(name = "search", mixinStandardHelpOptions = true, description = "Searches text constants, names, used methods and files",
            footer = {"", "Examples:", "  deadbean search app.jar https", "  deadbean search app.jar \"^jdbc:\" --regex --in strings", "  deadbean search app.jar 0xCAFEBABE --in numbers"})
    static final class Search implements Callable<Integer> {
        enum Place { STRINGS, NAMES, REFERENCES, FILES, NUMBERS }

        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<text>", description = "What to look for")
        String text;

        @Option(names = "--in", split = ",", paramLabel = "<place>", description = "Where to look: ${COMPLETION-CANDIDATES}. Everywhere but in numbers by default")
        List<Place> places = List.of(Place.NAMES, Place.STRINGS, Place.REFERENCES, Place.FILES);

        @Option(names = {"-r", "--regex"}, description = "The text is a regular expression")
        boolean regex;

        @Option(names = "--exact", description = "Match the whole text only")
        boolean exact;

        @Option(names = {"-s", "--case-sensitive"}, description = "Distinguish upper and lower case")
        boolean caseSensitive;

        @Mixin
        Where where;

        Search(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Predicate<String> filter = (regex ? TextMatch.REGEX : exact ? TextMatch.EXACT : TextMatch.CONTAINS).compile(text, caseSensitive);
            Workspace workspace = session.open(input.file, input.libraries);
            int total = 0;
            for (Place place : places) {
                SearchService.Results results = switch (place) {
                    case STRINGS -> SearchService.strings(workspace, filter, where.scope(), where.most(), session.work);
                    case NAMES -> SearchService.declarations(workspace, filter, where.scope(), where.most(), session.work);
                    case REFERENCES -> SearchService.references(workspace, filter, where.scope(), where.most(), session.work);
                    case FILES -> SearchService.files(workspace, filter, true, where.most(), session.work);
                    case NUMBERS -> SearchService.numbers(workspace, SearchService.numberFilter(text), where.scope(), where.most(), session.work);
                };
                if (results.total() > 0) {
                    String name = place.name().toLowerCase(Locale.ROOT);
                    session.print((total > 0 ? "\n" : "") + (places.size() > 1 ? Character.toUpperCase(name.charAt(0)) + name.substring(1) + ": " : "") + Reports.hits(results));
                    total += results.total();
                }
            }
            if (total == 0) {
                session.say("Nothing found.");
            }
            return total > 0 ? 0 : Cli.FAILED;
        }
    }

    @Command(name = "query", mixinStandardHelpOptions = true, description = "Finds code by what it does, with a small query language",
            footer = {"", "Examples:", "  deadbean query app.jar \"methods where calls ~ 'Runtime.exec' and strings has 'cmd'\"", "  deadbean query app.jar \"classes where extends = java.lang.ClassLoader\"",
                    "", "deadbean docs query-language describes everything a query can ask for."})
    static final class Query implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<query>", description = "The query")
        String query;

        @Mixin
        Where where;

        Query(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            BeanQuery parsed;
            try {
                parsed = BeanQuery.parse(query);
            } catch (QueryException e) {
                throw new IllegalArgumentException(Reports.queryError(query, e).stripTrailing());
            }
            SearchService.Results results = parsed.run(session.open(input.file, input.libraries), where.scope(), where.most(), session.work);
            session.print(Reports.hits(results));
            return results.total() > 0 ? 0 : Cli.FAILED;
        }
    }

    @Command(name = "usages", mixinStandardHelpOptions = true, description = "Finds everything that uses a class, method or field")
    static final class Usages implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<class>", description = TARGET)
        String target;

        @Mixin
        Where where;

        Usages(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            Lookup.Target found = Lookup.find(workspace, target, null);
            MemberInfo member = found.member();
            session.print(Reports.hits(member == null ? SearchService.usagesOfClass(workspace, found.type().name(), where.scope(), where.most(), session.work)
                    : SearchService.usagesOfMember(workspace, found.type().name(), member.name(), member.desc(), where.scope(), where.most(), session.work)));
            return 0;
        }
    }

    @Command(name = "calls", mixinStandardHelpOptions = true, description = "Follows calls: who calls a method, or what it calls",
            footer = {"", "Examples:", "  deadbean calls app.jar Main.run                     who calls it, up to 3 steps away", "  deadbean calls app.jar Main.main --to Secrets.reveal how one method leads to another"})
    static final class Calls implements Callable<Integer> {
        private final Session session;

        @Mixin
        Input input;

        @Parameters(index = "1", paramLabel = "<method>", description = "Method, such as Main.run or \"Main.run(int)\"")
        String method;

        @Option(names = "--callees", description = "Show what the method calls instead of who calls it")
        boolean callees;

        @Option(names = "--depth", paramLabel = "<steps>", defaultValue = "3", description = "How many steps to follow; ${DEFAULT-VALUE} by default")
        int depth;

        @Option(names = "--to", paramLabel = "<method>", description = "Show the shortest way from the first method to this one")
        String to;

        Calls(Session session) {
            this.session = session;
        }

        private static CallGraph.Method method(Workspace workspace, String text) {
            Lookup.Target target = Lookup.findMethod(workspace, text, null);
            return new CallGraph.Method(target.type().name(), target.member().name(), target.member().desc());
        }

        @Override
        public Integer call() throws Exception {
            Workspace workspace = session.open(input.file, input.libraries);
            CallGraph.Method start = method(workspace, method);
            CallGraph.Method end = to == null ? null : method(workspace, to);
            CallGraph graph = CallGraph.build(workspace, true, session.work);
            if (end != null) {
                List<CallGraph.Method> path = graph.path(start, end);
                if (path.isEmpty()) {
                    session.say("No chain of calls leads from " + start + " to " + end);
                    return Cli.FAILED;
                }
                session.print(String.join("\n  -> ", path.stream().map(CallGraph.Method::toString).toList()));
                return 0;
            }
            session.print(Reports.calls(graph.tree(start, !callees, Math.clamp(depth, 1, 50), 2_000)));
            return 0;
        }
    }

    @Command(name = "compare", mixinStandardHelpOptions = true, description = "Shows what is different between two versions of a program")
    static final class CompareFiles implements Callable<Integer> {
        private final Session session;

        @Parameters(index = "0", paramLabel = "<old>", description = "The earlier version")
        Path before;

        @Parameters(index = "1", paramLabel = "<new>", description = "The later version")
        Path after;

        @Parameters(index = "2", arity = "0..1", paramLabel = "<class>", description = "Show the changed lines of this class")
        String type;

        @Option(names = "--assembly", description = "Compare bytecode instead of decompiled source")
        boolean assembly;

        @Option(names = "--exit-code", description = "Exit with code 1 when there are differences")
        boolean exitCode;

        CompareFiles(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            Workspace old = session.open(before, List.of());
            Workspace fresh = session.open(after, List.of());
            boolean same;
            if (type == null) {
                Compare.Difference difference = Compare.containers(old.primary(), fresh.primary());
                session.print(Reports.difference(difference, 100_000));
                same = difference.isEmpty();
            } else {
                List<String> texts = new ArrayList<>();
                for (Workspace side : List.of(old, fresh)) {
                    ClassEntry entry = Lookup.type(side, type).type();
                    texts.add(assembly ? Disassembler.disassemble(entry.node(), Disassembler.Options.COMPACT, null).text()
                            : session.app.decompilers().decompile(side, entry.name(), DecompileService.AUTO, session.work).text());
                }
                String difference = Compare.unified(texts.get(0), texts.get(1), before.toString(), after.toString(), 3);
                same = difference.isEmpty();
                session.print(same ? "No differences." : difference);
            }
            return exitCode && !same ? 1 : 0;
        }
    }
}
