package dev.deadbean.decompile;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.benf.cfr.reader.api.CfrDriver;
import org.benf.cfr.reader.api.ClassFileSource;
import org.benf.cfr.reader.api.OutputSinkFactory;
import org.benf.cfr.reader.api.SinkReturns;
import org.benf.cfr.reader.bytecode.analysis.parse.utils.Pair;

/** <a href="https://www.benf.org/other/cfr/">CFR</a> by Lee Benfield. */
final class CfrDecompiler implements Decompiler {
    private static final Pattern FAILURE = Pattern.compile("This method has failed to decompile|Exception decompiling|Unable to fully structure code");

    @Override
    public String id() {
        return "cfr";
    }

    @Override
    public String displayName() {
        return "CFR";
    }

    @Override
    public String description() {
        return "Fast and dependable, and often copes with obfuscated control flow";
    }

    @Override
    public List<Option> options() {
        return List.of(
                new Option("decodelambdas", "Rebuild lambda expressions", "true"),
                new Option("decodestringswitch", "Rebuild switches on strings", "true"),
                new Option("sugarenums", "Rebuild enums", "true"),
                new Option("hidebridgemethods", "Hide bridge methods", "true"),
                new Option("removeboilerplate", "Hide code the compiler generated", "true"),
                new Option("forcetopsort", "Reorder code blocks aggressively, for obfuscated code", "false"),
                new Option("aexagg", "Merge exception handlers aggressively, for obfuscated code", "false"));
    }

    @Override
    public int failures(String text) {
        return (int) FAILURE.matcher(text).results().count();
    }

    @Override
    public Output decompile(Request request) throws Exception {
        StringBuilder text = new StringBuilder();
        String[] problem = new String[1];
        OutputSinkFactory sinks = new OutputSinkFactory() {
            @Override
            public List<SinkClass> getSupportedSinks(SinkType type, Collection<SinkClass> available) {
                return switch (type) {
                    case JAVA -> List.of(SinkClass.DECOMPILED, SinkClass.STRING);
                    case EXCEPTION -> List.of(SinkClass.EXCEPTION_MESSAGE, SinkClass.STRING);
                    default -> List.of(SinkClass.STRING);
                };
            }

            @Override
            public <T> Sink<T> getSink(SinkType type, SinkClass sinkClass) {
                return value -> {
                    if (type == SinkType.JAVA) {
                        text.append(value instanceof SinkReturns.Decompiled java ? java.getJava() : String.valueOf(value));
                    } else if (type == SinkType.EXCEPTION) {
                        problem[0] = value instanceof SinkReturns.ExceptionMessage message ? message.getMessage() : String.valueOf(value);
                    }
                };
            }
        };
        ClassFileSource source = new ClassFileSource() {
            @Override
            public void informAnalysisRelativePathDetail(String usePath, String classFilePath) {
            }

            @Override
            public Collection<String> addJar(String path) {
                return List.of();
            }

            @Override
            public String getPossiblyRenamedPath(String path) {
                return path;
            }

            @Override
            public Pair<byte[], String> getClassFileContent(String path) throws IOException {
                request.work().check();
                byte[] bytes = request.classes().bytes(path.endsWith(".class") ? path.substring(0, path.length() - 6) : path);
                if (bytes == null) {
                    throw new IOException("Class not found: " + path);
                }
                return Pair.make(bytes, path);
            }
        };
        Map<String, String> options = new HashMap<>(Map.of("showversion", "false", "silent", "true", "hideutf", "false", "comments", "true"));
        options.putAll(request.options());
        new CfrDriver.Builder().withClassFileSource(source).withOutputSink(sinks).withOptions(options).build()
                .analyse(List.of(request.className() + ".class"));
        if (text.isEmpty()) {
            throw new IllegalStateException(problem[0] == null ? "CFR produced no output" : problem[0]);
        }
        // CFR starts every file with a banner about itself.
        String java = text.toString().replaceFirst("(?s)^/\\*\\s*\\* Decompiled with CFR[^*]*(\\*(?!/)[^*]*)*\\*/\\s*", "");
        return new Output(java, List.of());
    }
}
