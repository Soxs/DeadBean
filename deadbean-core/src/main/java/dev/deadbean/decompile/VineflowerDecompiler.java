package dev.deadbean.decompile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.regex.Pattern;

import org.jetbrains.java.decompiler.main.decompiler.BaseDecompiler;
import org.jetbrains.java.decompiler.main.extern.IContextSource;
import org.jetbrains.java.decompiler.main.extern.IFernflowerLogger;
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences;
import org.jetbrains.java.decompiler.main.extern.IResultSaver;
import org.jetbrains.java.decompiler.main.extern.TextTokenVisitor;
import org.jetbrains.java.decompiler.struct.gen.FieldDescriptor;
import org.jetbrains.java.decompiler.struct.gen.MethodDescriptor;
import org.jetbrains.java.decompiler.util.token.TextRange;

/** <a href="https://vineflower.org">Vineflower</a>, a maintained successor of Fernflower. */
final class VineflowerDecompiler implements Decompiler {
    private static final Pattern FAILURE = Pattern.compile("\\$VF: Couldn't be decompiled|\\$VF: Unable to decompile class");

    @Override
    public String id() {
        return "vineflower";
    }

    @Override
    public String displayName() {
        return "Vineflower";
    }

    @Override
    public String description() {
        return "The most readable output, with support for the newest Java features";
    }

    @Override
    public List<Option> options() {
        return List.of(
                new Option(IFernflowerPreferences.REMOVE_SYNTHETIC, "Hide members the compiler generated", "1"),
                new Option(IFernflowerPreferences.REMOVE_BRIDGE, "Hide bridge methods", "1"),
                new Option(IFernflowerPreferences.PATTERN_MATCHING, "Rebuild pattern matching", "1"),
                new Option(IFernflowerPreferences.SWITCH_EXPRESSIONS, "Rebuild switch expressions", "1"),
                new Option(IFernflowerPreferences.LAMBDA_TO_ANONYMOUS_CLASS, "Show lambdas as anonymous classes", "0"),
                new Option(IFernflowerPreferences.SHOW_HIDDEN_STATEMENTS, "Show statements that are normally left out", "0"),
                new Option(IFernflowerPreferences.MAX_PROCESSING_METHOD, "Seconds to spend on one method", "20"));
    }

    @Override
    public int failures(String text) {
        return (int) FAILURE.matcher(text).results().count();
    }

    @Override
    public Output decompile(Request request) throws Exception {
        Map<String, Object> options = new HashMap<>();
        options.put(IFernflowerPreferences.INDENT_STRING, "    ");
        options.put(IFernflowerPreferences.NEW_LINE_SEPARATOR, "1");
        options.put(IFernflowerPreferences.THREADS, "1");
        options.put(IFernflowerPreferences.MAX_PROCESSING_METHOD, "20");
        options.put(IFernflowerPreferences.ASCII_STRING_CHARACTERS, "0");
        options.put(IFernflowerPreferences.SOURCE_FILE_COMMENTS, "0");
        options.put(IFernflowerPreferences.DECOMPILER_COMMENTS, "1");
        options.put(IFernflowerPreferences.INCLUDE_JAVA_RUNTIME, "0");
        options.put(IFernflowerPreferences.INCLUDE_ENTIRE_CLASSPATH, "0");
        options.putAll(request.options());

        Source source = new Source(request);
        List<Symbol> symbols = new ArrayList<>();
        String[] tokenText = new String[1];
        BaseDecompiler engine = new BaseDecompiler(new NoFiles(), options, IFernflowerLogger.NO_OP);
        // Belongs to this run only: visitors are stored in the context the constructor just created.
        TextTokenVisitor.addVisitor(next -> new Recorder(next, symbols, tokenText));
        engine.addSource(source);
        engine.addLibrary(new Library(request));
        engine.decompileContext();
        if (source.result == null) {
            throw new IllegalStateException("Vineflower produced no output");
        }
        boolean positionsMatch = source.result.equals(tokenText[0]);
        return positionsMatch ? DollarNames.correct(source.result, symbols, request.classes()) : new Output(source.result, List.of());
    }

    /** Collects what Vineflower knows about every name it printed. */
    private static final class Recorder extends TextTokenVisitor {
        private final List<Symbol> symbols;
        private final String[] text;

        Recorder(TextTokenVisitor next, List<Symbol> symbols, String[] text) {
            super(next);
            this.symbols = symbols;
            this.text = text;
        }

        @Override
        public void start(String content) {
            text[0] = content;
            super.start(content);
        }

        private void add(TextRange range, Symbol.Kind kind, boolean declaration, String owner, String name, String desc) {
            if (owner != null && range.length > 0) {
                symbols.add(new Symbol(range.start, range.getEnd(), kind, declaration, owner, name, desc));
            }
        }

        @Override
        public void visitClass(TextRange range, boolean declaration, String name) {
            add(range, Symbol.Kind.CLASS, declaration, name, null, null);
        }

        @Override
        public void visitField(TextRange range, boolean declaration, String owner, String name, FieldDescriptor desc) {
            add(range, Symbol.Kind.FIELD, declaration, owner, name, desc.descriptorString);
        }

        @Override
        public void visitMethod(TextRange range, boolean declaration, String owner, String name, MethodDescriptor desc) {
            add(range, Symbol.Kind.METHOD, declaration, owner, name, desc.toString());
        }

        @Override
        public void visitParameter(TextRange range, boolean declaration, String owner, String method, MethodDescriptor desc, int index, String name) {
            add(range, Symbol.Kind.VARIABLE, declaration, owner, name, null);
        }

        @Override
        public void visitLocal(TextRange range, boolean declaration, String owner, String method, MethodDescriptor desc, int index, String name) {
            add(range, Symbol.Kind.VARIABLE, declaration, owner, name, null);
        }
    }

    /** The class to decompile, with everything nested in it. */
    private static final class Source implements IContextSource {
        private final Request request;
        private String result;

        Source(Request request) {
            this.request = request;
        }

        @Override
        public String getName() {
            return request.className();
        }

        @Override
        public Entries getEntries() {
            return new Entries(request.family().stream().map(Entry::atBase).toList(), List.of(), List.of());
        }

        @Override
        public InputStream getInputStream(String resource) {
            byte[] bytes = request.classes().bytes(resource.substring(0, resource.length() - CLASS_SUFFIX.length()));
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        }

        @Override
        public IOutputSink createOutputSink(IResultSaver saver) {
            return new IOutputSink() {
                @Override
                public void begin() {
                }

                @Override
                public void acceptClass(String qualifiedName, String fileName, String content, int[] mapping) {
                    if (qualifiedName.equals(request.className()) && content != null) {
                        result = content;
                    }
                }

                @Override
                public void acceptDirectory(String directory) {
                }

                @Override
                public void acceptOther(String path) {
                }

                @Override
                public void close() {
                }
            };
        }
    }

    /** Everything else, looked up only when Vineflower asks for it. */
    private record Library(Request request) implements IContextSource {
        @Override
        public String getName() {
            return "workspace";
        }

        @Override
        public Entries getEntries() {
            return Entries.EMPTY;
        }

        @Override
        public boolean isLazy() {
            return true;
        }

        @Override
        public boolean hasClass(String name) {
            return request.classes().entry(name) != null;
        }

        @Override
        public byte[] getClassBytes(String name) {
            request.work().check();
            return request.classes().bytes(name);
        }

        @Override
        public InputStream getInputStream(String resource) throws IOException {
            String name = resource.endsWith(CLASS_SUFFIX) ? resource.substring(0, resource.length() - CLASS_SUFFIX.length()) : resource;
            byte[] bytes = request.classes().bytes(name);
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        }
    }

    /** Vineflower can write to disk; here results are taken from the sink instead. */
    private static final class NoFiles implements IResultSaver {
        @Override
        public void saveFolder(String path) {
        }

        @Override
        public void copyFile(String source, String path, String entryName) {
        }

        @Override
        public void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping) {
        }

        @Override
        public void createArchive(String path, String archiveName, Manifest manifest) {
        }

        @Override
        public void saveDirEntry(String path, String archiveName, String entryName) {
        }

        @Override
        public void copyEntry(String source, String path, String archiveName, String entry) {
        }

        @Override
        public void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName, String content) {
        }

        @Override
        public void closeArchive(String path, String archiveName) {
        }
    }
}
