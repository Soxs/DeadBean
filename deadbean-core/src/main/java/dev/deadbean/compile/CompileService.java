package dev.deadbean.compile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

import javax.lang.model.SourceVersion;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;
import org.eclipse.jdt.internal.compiler.tool.EclipseCompiler;

/**
 * Compiles Java source against a workspace. Uses the JDK's compiler when DeadBean runs on a JDK, and the bundled
 * Eclipse compiler otherwise, so editing source also works on a plain runtime. Missing libraries are imitated.
 */
public final class CompileService {
    public enum Engine { AUTO, JAVAC, ECJ }

    /** @param classes compiled classes by internal name; empty when there are errors */
    public record Output(Map<String, byte[]> classes, List<Diagnostic> diagnostics) {
        public boolean ok() {
            return diagnostics.stream().noneMatch(Diagnostic::isError);
        }
    }

    private record Phantoms(long version, boolean everything, Map<String, byte[]> classes) {
    }

    /** Oldest version current compilers can produce. */
    private static final int OLDEST = 52;

    private static final Pattern MISSING_LIBRARY = Pattern.compile("cannot access|class file for .* not found|cannot be resolved|indirectly referenced");
    private static final Pattern MISSING_PLATFORM = Pattern.compile("package (sun|com\\.sun|jdk|javax)\\.|is not visible|The import (sun|com\\.sun|jdk|javax)");

    private final Map<Workspace, Phantoms> phantoms = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile Engine engine = Engine.AUTO;

    public void setEngine(Engine engine) {
        this.engine = engine;
    }

    /** Which compiler {@link Engine#AUTO} means here. */
    public static Engine available() {
        return ToolProvider.getSystemJavaCompiler() != null ? Engine.JAVAC : Engine.ECJ;
    }

    private JavaCompiler compiler() {
        JavaCompiler javac = engine == Engine.ECJ ? null : ToolProvider.getSystemJavaCompiler();
        if (javac == null && engine == Engine.JAVAC) {
            throw new IllegalStateException("The JDK compiler is only there when DeadBean runs on a JDK");
        }
        return javac != null ? javac : new EclipseCompiler();
    }

    /**
     * @param sources  source text by class name, such as {@code com/example/Main}
     * @param majorVersion class file version to aim for
     */
    public Output compile(Map<String, String> sources, Workspace workspace, int majorVersion, Work work) {
        Output output = attempt(sources, workspace, majorVersion, phantoms(workspace, false, work), true, work);
        if (!output.ok() && mentions(output, MISSING_LIBRARY)) {
            Map<String, byte[]> more = phantoms(workspace, true, work);
            if (!more.isEmpty()) {
                output = better(output, attempt(sources, workspace, majorVersion, more, true, work));
            }
        }
        if (!output.ok() && mentions(output, MISSING_PLATFORM)) {
            // Internal platform classes are only visible without a strict release setting.
            output = better(output, attempt(sources, workspace, majorVersion, phantoms(workspace, false, work), false, work));
        }
        return output;
    }

    /** What a method consists of when the Eclipse compiler could not make sense of it. */
    static final String PLACEHOLDER = "Unresolved compilation problem";

    /**
     * Compiles as much as possible. Methods with mistakes only throw an error that says {@link #PLACEHOLDER}, and
     * all others are complete. The result may contain classes and errors at the same time.
     */
    Output compileDespiteErrors(Map<String, String> sources, Workspace workspace, int majorVersion, Work work) {
        return attempt(new EclipseCompiler(), true, sources, workspace, majorVersion, phantoms(workspace, true, work), true, work);
    }

    private static boolean mentions(Output output, Pattern pattern) {
        return output.diagnostics().stream().anyMatch(d -> d.isError() && pattern.matcher(d.message()).find());
    }

    private static Output better(Output first, Output second) {
        long before = first.diagnostics().stream().filter(Diagnostic::isError).count();
        long after = second.diagnostics().stream().filter(Diagnostic::isError).count();
        return after < before ? second : first;
    }

    private Map<String, byte[]> phantoms(Workspace workspace, boolean everything, Work work) {
        Phantoms known = phantoms.get(workspace);
        if (known != null && known.version() == workspace.version() && (known.everything() || !everything)) {
            return known.classes();
        }
        List<ClassEntry> users = new ArrayList<>();
        for (Container container : everything ? workspace.containers() : workspace.editable()) {
            users.addAll(container.classes().values());
        }
        Phantoms fresh = new Phantoms(workspace.version(), everything, PhantomGenerator.generate(workspace, users, work));
        phantoms.put(workspace, fresh);
        return fresh.classes();
    }

    private Output attempt(Map<String, String> sources, Workspace workspace, int majorVersion, Map<String, byte[]> phantoms, boolean strict, Work work) {
        return attempt(compiler(), false, sources, workspace, majorVersion, phantoms, strict, work);
    }

    /** @param tolerant keep what was compiled when there are errors, which only the Eclipse compiler can do */
    private static Output attempt(JavaCompiler compiler, boolean tolerant, Map<String, String> sources, Workspace workspace, int majorVersion,
                                  Map<String, byte[]> phantoms, boolean strict, Work work) {
        work.check();
        int newest = compiler.getSourceVersions().stream().mapToInt(SourceVersion::ordinal).max().orElse(SourceVersion.latest().ordinal()) + 44;
        int target = Math.clamp(majorVersion, OLDEST, newest);
        List<String> options = new ArrayList<>(List.of("-g", "-proc:none", "-nowarn"));
        options.addAll(forJava(target - 44, strict));
        if (tolerant) {
            options.add("-proceedOnError");
        }

        DiagnosticCollector<JavaFileObject> problems = new DiagnosticCollector<>();
        List<JavaFileObject> units = new ArrayList<>();
        sources.forEach((name, text) -> units.add(new SourceFile(name, text)));
        StringWriter log = new StringWriter();
        try (MemoryFiles files = new MemoryFiles(compiler.getStandardFileManager(problems, Locale.ENGLISH, null), workspace, phantoms, newest)) {
            Boolean success = compiler.getTask(log, files, problems, options, null, units).call();
            List<Diagnostic> diagnostics = new ArrayList<>();
            for (javax.tools.Diagnostic<? extends JavaFileObject> problem : problems.getDiagnostics()) {
                if (problem.getKind() == javax.tools.Diagnostic.Kind.ERROR || problem.getKind() == javax.tools.Diagnostic.Kind.WARNING) {
                    diagnostics.add(convert(problem));
                }
            }
            boolean failed = !Boolean.TRUE.equals(success);
            if (failed && diagnostics.stream().noneMatch(Diagnostic::isError)) {
                String detail = log.toString().strip();
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, detail.isEmpty() ? "The compiler failed without saying why" : detail, null));
            }
            return new Output(failed && !tolerant ? Map.of() : files.results(), diagnostics);
        } catch (IOException e) {
            throw new IllegalStateException("Compiling in memory failed", e);
        } catch (RuntimeException e) {
            // Broken class files on the class path can crash a compiler outright.
            return new Output(Map.of(), List.of(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, "The compiler crashed: " + e, null)));
        }
    }

    /**
     * Options that choose a version of Java. The strict form also hides everything that version did not have yet. It
     * needs a list of what was there, and runtimes that are not a full JDK only know their own version.
     */
    private static List<String> forJava(int feature, boolean strict) {
        String version = String.valueOf(feature);
        boolean known = feature == Runtime.version().feature() || Files.exists(Path.of(System.getProperty("java.home"), "lib", "ct.sym"));
        return strict && known ? List.of("--release", version) : List.of("-source", version, "-target", version);
    }

    /**
     * Compiles source that uses DeadBean itself, such as scripts and plugins.
     *
     * @param sources   source text by class name, with slashes
     * @param libraries jars to compile against in addition to DeadBean
     */
    public Output compileForHost(Map<String, String> sources, List<Path> libraries) {
        JavaCompiler compiler = compiler();
        List<String> path = new ArrayList<>(List.of(System.getProperty("java.class.path")));
        libraries.forEach(library -> path.add(library.toString()));
        List<String> options = new ArrayList<>(List.of("-g", "-proc:none", "-nowarn", "-classpath", String.join(File.pathSeparator, path)));
        options.addAll(forJava(21, true));
        DiagnosticCollector<JavaFileObject> problems = new DiagnosticCollector<>();
        List<JavaFileObject> units = new ArrayList<>();
        sources.forEach((name, text) -> units.add(new SourceFile(name, text)));
        try (HostFiles files = new HostFiles(compiler.getStandardFileManager(problems, Locale.ENGLISH, StandardCharsets.UTF_8))) {
            StringWriter log = new StringWriter();
            boolean success = Boolean.TRUE.equals(compiler.getTask(log, files, problems, options, null, units).call());
            List<Diagnostic> diagnostics = new ArrayList<>();
            problems.getDiagnostics().stream().filter(problem -> problem.getKind() == javax.tools.Diagnostic.Kind.ERROR).forEach(problem -> diagnostics.add(convert(problem)));
            if (!success && diagnostics.isEmpty()) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, log.toString().strip(), null));
            }
            return new Output(success ? files.results() : Map.of(), diagnostics);
        } catch (IOException e) {
            throw new IllegalStateException("Compiling in memory failed", e);
        }
    }

    /** Reads the real class path and keeps the results in memory. */
    private static final class HostFiles extends ForwardingJavaFileManager<JavaFileManager> {
        private final Map<String, OutputFile> outputs = new TreeMap<>();

        HostFiles(JavaFileManager platform) {
            super(platform);
        }

        Map<String, byte[]> results() {
            Map<String, byte[]> classes = new TreeMap<>();
            outputs.forEach((name, file) -> classes.put(name, file.bytes.toByteArray()));
            return classes;
        }

        @Override
        public boolean hasLocation(Location location) {
            return location == StandardLocation.SOURCE_PATH || super.hasLocation(location);
        }

        @Override
        public boolean contains(Location location, FileObject file) throws IOException {
            return location == StandardLocation.SOURCE_PATH ? file instanceof SourceFile : super.contains(location, file);
        }

        @Override
        public Iterable<JavaFileObject> list(Location location, String packageName, Set<JavaFileObject.Kind> kinds, boolean recurse) throws IOException {
            return location == StandardLocation.SOURCE_PATH ? List.of() : super.list(location, packageName, kinds, recurse);
        }

        @Override
        public JavaFileObject getJavaFileForInput(Location location, String className, JavaFileObject.Kind kind) throws IOException {
            return location == StandardLocation.SOURCE_PATH ? null : super.getJavaFileForInput(location, className, kind);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
            String name = className.replace('.', '/');
            OutputFile file = new OutputFile(name);
            outputs.put(name, file);
            return file;
        }
    }

    private static Diagnostic convert(javax.tools.Diagnostic<? extends JavaFileObject> problem) {
        Diagnostic.Severity severity = problem.getKind() == javax.tools.Diagnostic.Kind.ERROR ? Diagnostic.Severity.ERROR : Diagnostic.Severity.WARNING;
        long length = problem.getEndPosition() - problem.getStartPosition();
        String message = problem.getMessage(Locale.ENGLISH).strip().replaceAll("\\s*\\R\\s*", "; ");
        return new Diagnostic(severity, (int) Math.max(1, problem.getLineNumber()), (int) Math.max(1, problem.getColumnNumber()),
                (int) Math.clamp(length, 1, 200), message, null);
    }

    private static final class SourceFile extends SimpleJavaFileObject {
        private final String text;

        SourceFile(String className, String text) {
            super(URI.create("memory:///" + encode(className) + ".java"), Kind.SOURCE);
            this.text = text;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return text;
        }

        @Override
        public boolean isNameCompatible(String simpleName, Kind kind) {
            return kind == Kind.SOURCE;
        }
    }

    /** Obfuscated names may contain characters a URI does not allow. */
    private static String encode(String className) {
        StringBuilder encoded = new StringBuilder();
        for (char c : className.toCharArray()) {
            encoded.append(c < 128 && (Character.isLetterOrDigit(c) || c == '/' || c == '$' || c == '_' || c == '-') ? String.valueOf(c) : "%u" + Integer.toHexString(c));
        }
        return encoded.toString().replace("%u", "_u");
    }

    private static final class ClassFile extends SimpleJavaFileObject {
        private final String name;
        private final byte[] bytes;

        ClassFile(String name, byte[] bytes) {
            super(URI.create("memory:///classes/" + encode(name) + ".class"), Kind.CLASS);
            this.name = name;
            this.bytes = bytes;
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(bytes);
        }
    }

    private static final class OutputFile extends SimpleJavaFileObject {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        OutputFile(String name) {
            super(URI.create("memory:///output/" + encode(name) + ".class"), Kind.CLASS);
        }

        @Override
        public OutputStream openOutputStream() {
            return bytes;
        }
    }

    /** Presents the workspace as a class path and keeps the results in memory. */
    private static final class MemoryFiles extends ForwardingJavaFileManager<JavaFileManager> {
        private final Map<String, Map<String, byte[]>> packages = new HashMap<>();
        private final Map<String, OutputFile> outputs = new TreeMap<>();
        private final int newestVersion;

        MemoryFiles(JavaFileManager platform, Workspace workspace, Map<String, byte[]> phantoms, int newestVersion) {
            super(platform);
            this.newestVersion = newestVersion;
            phantoms.forEach(this::offer);
            List<Container> containers = workspace.containers();
            // Later entries replace earlier ones, so go from the least to the most important.
            for (Container container : containers.reversed()) {
                for (ClassEntry entry : container.classes().values()) {
                    // The Eclipse compiler would treat the whole class path as this module and hide what it does not export.
                    if (entry.isReadable() && !entry.name().equals("module-info")) {
                        offer(entry.name(), entry.readable());
                    }
                }
            }
        }

        private void offer(String name, byte[] bytes) {
            packages.computeIfAbsent(Names.packageOf(name).replace('/', '.'), k -> new HashMap<>()).put(name, bytes);
        }

        Map<String, byte[]> results() {
            Map<String, byte[]> classes = new TreeMap<>();
            outputs.forEach((name, file) -> classes.put(name, file.bytes.toByteArray()));
            return classes;
        }

        /** Compilers refuse class files newer than themselves, although nearly all of them would be fine. */
        private byte[] readable(byte[] bytes) {
            int major = (bytes[6] & 0xFF) << 8 | bytes[7] & 0xFF;
            boolean preview = bytes[4] != 0 || bytes[5] != 0;
            if (major <= newestVersion && !preview) {
                return bytes;
            }
            byte[] copy = bytes.clone();
            copy[4] = 0;
            copy[5] = 0;
            copy[6] = 0;
            copy[7] = (byte) Math.min(major, newestVersion);
            return copy;
        }

        @Override
        public boolean hasLocation(Location location) {
            return location == StandardLocation.CLASS_PATH || location == StandardLocation.SOURCE_PATH || super.hasLocation(location);
        }

        /** The Eclipse compiler looks for sources on disk unless told that they are here. */
        @Override
        public boolean contains(Location location, FileObject file) throws IOException {
            return location == StandardLocation.SOURCE_PATH ? file instanceof SourceFile : super.contains(location, file);
        }

        @Override
        public Iterable<JavaFileObject> list(Location location, String wanted, Set<JavaFileObject.Kind> kinds, boolean recurse) throws IOException {
            if (location != StandardLocation.CLASS_PATH) {
                return location == StandardLocation.SOURCE_PATH ? List.of() : super.list(location, wanted, kinds, recurse);
            }
            if (!kinds.contains(JavaFileObject.Kind.CLASS)) {
                return List.of();
            }
            // The Eclipse compiler asks for a/b, although the interface says a.b.
            String packageName = wanted.replace('/', '.');
            List<JavaFileObject> found = new ArrayList<>();
            packages.getOrDefault(packageName, Map.of()).forEach((name, bytes) -> found.add(new ClassFile(name, readable(bytes))));
            if (recurse) {
                packages.forEach((name, classes) -> {
                    if (name.startsWith(packageName + ".") || packageName.isEmpty() && !name.isEmpty()) {
                        classes.forEach((type, bytes) -> found.add(new ClassFile(type, readable(bytes))));
                    }
                });
            }
            return found;
        }

        @Override
        public String inferBinaryName(Location location, JavaFileObject file) {
            return file instanceof ClassFile type ? type.name.replace('/', '.') : super.inferBinaryName(location, file);
        }

        @Override
        public JavaFileObject getJavaFileForInput(Location location, String className, JavaFileObject.Kind kind) throws IOException {
            if (location == StandardLocation.SOURCE_PATH) {
                return null;
            }
            if (location != StandardLocation.CLASS_PATH) {
                return super.getJavaFileForInput(location, className, kind);
            }
            String name = className.replace('.', '/');
            byte[] bytes = packages.getOrDefault(Names.packageOf(name).replace('/', '.'), Map.of()).get(name);
            return bytes == null || kind != JavaFileObject.Kind.CLASS ? null : new ClassFile(name, readable(bytes));
        }

        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
            String name = className.replace('.', '/');
            OutputFile file = new OutputFile(name);
            outputs.put(name, file);
            return file;
        }

        @Override
        public boolean isSameFile(FileObject a, FileObject b) {
            return a.toUri().equals(b.toUri());
        }
    }
}
