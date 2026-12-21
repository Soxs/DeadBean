package dev.deadbean.script;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.DeadBean;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.compile.CompileService;
import dev.deadbean.source.JavaOutline;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;

/**
 * Runs small Java programs against a workspace. A script is either a class with
 * {@code public static void run(ScriptContext ctx)}, or just the statements that would go inside it.
 */
public final class ScriptService {
    /**
     * @param output      everything the script printed
     * @param diagnostics problems found while compiling
     * @param failure     what the script threw, or null
     */
    public record Result(List<String> output, List<Diagnostic> diagnostics, Throwable failure) {
        public boolean ok() {
            return failure == null && diagnostics.stream().noneMatch(Diagnostic::isError);
        }

        /** Output and problems as text. */
        public String describe() {
            StringBuilder text = new StringBuilder();
            output.forEach(line -> text.append(line).append('\n'));
            diagnostics.stream().filter(Diagnostic::isError).forEach(problem -> text.append(problem).append('\n'));
            if (failure != null) {
                text.append("The script failed: ").append(failure).append('\n');
                for (StackTraceElement frame : failure.getStackTrace()) {
                    if (frame.getClassName().startsWith(WRAPPER) || frame.getMethodName().equals("run") && frame.getClassName().indexOf('.') < 0) {
                        text.append("    at line ").append(frame.getLineNumber()).append('\n');
                        break;
                    }
                }
            }
            return text.isEmpty() ? "Done." : text.toString().stripTrailing();
        }
    }

    private static final String WRAPPER = "DeadBeanScript";
    private static final Pattern IMPORT = Pattern.compile("(?m)^[ \\t]*import\\s+(static\\s+)?[\\w.]+(\\.\\*)?\\s*;");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    /** Packages scripts use all the time. */
    private static final String IMPORTS = "import java.util.*; import java.util.function.*; import java.util.stream.*; import java.nio.file.*;"
            + " import dev.deadbean.*; import dev.deadbean.workspace.*; import dev.deadbean.analysis.*; import dev.deadbean.asm.*; import dev.deadbean.bytecode.*;"
            + " import dev.deadbean.decompile.*; import dev.deadbean.mapping.*; import dev.deadbean.query.*; import dev.deadbean.search.*; import dev.deadbean.script.*;"
            + " import dev.deadbean.transform.*; import dev.deadbean.emulate.*; import dev.deadbean.util.*; import org.objectweb.asm.*; import org.objectweb.asm.tree.*;";

    private final DeadBean app;

    public ScriptService(DeadBean app) {
        this.app = app;
    }

    /**
     * Compiles and runs a script. Scripts have the same rights as DeadBean itself.
     *
     * @param workspace may be null when nothing is open
     */
    public Result run(String source, Workspace workspace, List<String> arguments, Work work) {
        Prepared script = Prepared.of(source);
        String name = script.className();
        CompileService.Output compiled = app.compiler().compileForHost(Map.of(name.replace('.', '/'), script.text()), List.of());
        List<Diagnostic> diagnostics = compiled.diagnostics().stream().map(script::locate).toList();
        if (!compiled.ok()) {
            return new Result(List.of(), diagnostics, null);
        }
        List<String> output = Collections.synchronizedList(new ArrayList<>());
        ScriptContext context = new ScriptContext() {
            @Override
            public DeadBean app() {
                return app;
            }

            @Override
            public Workspace workspace() {
                return workspace;
            }

            @Override
            public List<String> arguments() {
                return arguments;
            }

            @Override
            public Work work() {
                return work;
            }

            @Override
            public void print(Object line) {
                output.add(String.valueOf(line));
            }
        };
        Throwable failure = null;
        try {
            Class<?> type = new ScriptLoader(compiled.classes()).loadClass(name);
            Method run = type.getMethod("run", ScriptContext.class);
            run.invoke(null, context);
        } catch (InvocationTargetException e) {
            failure = e.getCause();
        } catch (NoSuchMethodException e) {
            failure = new IllegalArgumentException("The class " + name + " needs a method public static void run(ScriptContext ctx)");
        } catch (ReflectiveOperationException | LinkageError e) {
            failure = e;
        }
        return new Result(List.copyOf(output), diagnostics, failure);
    }

    /**
     * A script as it is compiled. Every line stays where it was, so that errors point at the right place.
     *
     * @param line   where something was put in
     * @param column where it begins
     * @param length how long it is
     */
    private record Prepared(String className, String text, int line, int column, int length) {
        static Prepared of(String source) {
            for (JavaOutline.Node node : JavaOutline.parse(source)) {
                boolean runs = node.members().stream().anyMatch(member -> member.kind() == JavaOutline.Kind.METHOD && member.name().equals("run"));
                if (node.kind() == JavaOutline.Kind.CLASS && runs) {
                    Matcher pack = PACKAGE.matcher(source);
                    boolean named = pack.find();
                    String before = named ? source.substring(0, pack.end()) : "";
                    return new Prepared((named ? pack.group(1) + "." : "") + node.name(), before + IMPORTS + source.substring(before.length()),
                            (int) before.chars().filter(c -> c == '\n').count() + 1, before.length() - before.lastIndexOf('\n'), IMPORTS.length());
                }
            }
            StringBuilder start = new StringBuilder(IMPORTS);
            IMPORT.matcher(source).results().forEach(found -> start.append(' ').append(found.group().strip()));
            start.append(" public class ").append(WRAPPER).append(" { public static void run(ScriptContext ctx) throws Exception { ");
            return new Prepared(WRAPPER, start + IMPORT.matcher(source).replaceAll("") + "\n} }", 1, 1, start.length());
        }

        /** The place in the text the author knows. */
        Diagnostic locate(Diagnostic problem) {
            boolean moved = problem.line() == line && problem.column() >= column + length;
            return moved ? new Diagnostic(problem.severity(), line, problem.column() - length, problem.length(), problem.message(), problem.hint()) : problem;
        }
    }

    private static final class ScriptLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        ScriptLoader(Map<String, byte[]> classes) {
            super(ScriptService.class.getClassLoader());
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(Names.internal(name));
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
