package dev.deadbean.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.compile.CompileService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;

/** Builds small programs from source for tests. */
public final class Sources {
    private static final Pattern PACKAGE = Pattern.compile("package\\s+([\\w.]+)\\s*;");
    private static final Pattern TYPE = Pattern.compile("(?:class|interface|enum|record|@interface)\\s+([\\w$]+)");

    private Sources() {
    }

    /** Compiles each source and puts the classes, plus any extra files, in one workspace. */
    public static Workspace compile(int version, Map<String, String> files, String... sources) {
        Map<String, String> named = new TreeMap<>();
        for (String source : sources) {
            Matcher pack = PACKAGE.matcher(source);
            Matcher type = TYPE.matcher(source);
            if (!type.find()) {
                throw new IllegalArgumentException("No type in: " + source);
            }
            named.put((pack.find() ? pack.group(1).replace('.', '/') + "/" : "") + type.group(1), source);
        }
        Workspace empty = new Workspace(new Container("empty", "empty", Container.Role.PRIMARY, null, null, List.of(), List.of()), List.of());
        CompileService.Output output = new CompileService().compile(named, empty, version, Work.NONE);
        if (!output.ok()) {
            throw new IllegalStateException(output.diagnostics().toString());
        }
        List<Entry> entries = new ArrayList<>();
        output.classes().values().forEach(bytes -> entries.add(ClassEntry.of(bytes)));
        files.forEach((path, text) -> entries.add(new FileEntry(path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        return new Workspace(new Container("app", "app.jar", Container.Role.PRIMARY, null, null, entries, List.of()), List.of());
    }

    public static Workspace compile(String... sources) {
        return compile(61, Map.of(), sources);
    }
}
