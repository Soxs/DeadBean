package dev.deadbean.plugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.DeadBean;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.compile.CompileService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.WorkspaceLoader;

/** Creates new plugins, and builds them without any tools besides DeadBean. */
public final class PluginProject {
    private static final Map<String, String> TEMPLATE = Map.of(
            "deadbean-plugin.json", "src/main/resources/" + PluginInfo.FILE,
            "build.gradle.kts.txt", "build.gradle.kts",
            "settings.gradle.kts.txt", "settings.gradle.kts",
            "README.md", "README.md",
            "gitignore.txt", ".gitignore");

    private PluginProject() {
    }

    /**
     * Writes a small working plugin to a new folder.
     *
     * @param packageName Java package, or null to derive one from the identifier
     * @return the created files
     */
    public static List<Path> create(Path folder, String id, String name, String packageName) throws IOException {
        if (Files.exists(folder) && !isEmpty(folder)) {
            throw new IOException(folder + " already exists and is not empty");
        }
        if (!id.matches("[a-z][a-z0-9]*(-[a-z0-9]+)*") || id.length() > 64) {
            throw new IllegalArgumentException("The id must consist of lowercase letters, digits and dashes, like my-plugin");
        }
        String pack = packageName != null ? packageName : "plugin." + id.replace("-", "");
        String className = Stream.of(id.split("-")).map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1))
                .collect(Collectors.joining()).replaceFirst("(Plugin)?$", "Plugin");
        Map<String, String> values = Map.of("@ID@", id, "@NAME@", name, "@PACKAGE@", pack, "@CLASS@", className, "@TOOL@", id.replace('-', '_'),
                "@API@", String.valueOf(Plugin.API_VERSION), "@VERSION@", DeadBean.version());
        Map<String, String> files = new TreeMap<>(TEMPLATE);
        files.put("Plugin.java.txt", "src/main/java/" + pack.replace('.', '/') + "/" + className + ".java");
        List<Path> created = new ArrayList<>();
        for (Map.Entry<String, String> file : files.entrySet()) {
            String text = template(file.getKey());
            for (Map.Entry<String, String> value : values.entrySet()) {
                text = text.replace(value.getKey(), value.getValue());
            }
            Path target = folder.resolve(file.getValue());
            Files.createDirectories(target.getParent());
            Files.writeString(target, text);
            created.add(target);
        }
        return created.stream().sorted().toList();
    }

    private static boolean isEmpty(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.findAny().isEmpty();
        }
    }

    private static String template(String name) throws IOException {
        try (InputStream in = PluginProject.class.getResourceAsStream("template/" + name)) {
            if (in == null) {
                throw new IOException("The plugin template " + name + " is missing from this build");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    /**
     * Compiles a plugin project and packs it into a jar. Jars in the project's {@code lib} folder are compiled
     * against and packed in as well.
     *
     * @throws IOException listing the compiler's errors when the source is wrong
     */
    public static Path build(DeadBean app, Path folder) throws IOException {
        Path sources = folder.resolve("src/main/java");
        Path resources = folder.resolve("src/main/resources");
        Path descriptor = resources.resolve(PluginInfo.FILE);
        if (!Files.isRegularFile(descriptor)) {
            throw new IOException(folder + " is not a plugin project: there is no src/main/resources/" + PluginInfo.FILE);
        }
        PluginInfo info = PluginInfo.parse(Files.readString(descriptor));
        Map<String, String> texts = new TreeMap<>();
        for (Path file : files(sources, ".java")) {
            String path = relative(sources, file);
            texts.put(path.substring(0, path.length() - 5), Files.readString(file));
        }
        List<Path> libraries = files(folder.resolve("lib"), ".jar");
        List<Path> classPath = new ArrayList<>(libraries);
        for (PluginManager.Loaded plugin : app.plugins().plugins()) {
            if (info.requires().contains(plugin.info().id())) {
                classPath.add(plugin.jar());
            }
        }
        CompileService.Output output = app.compiler().compileForHost(texts, classPath);
        if (!output.ok()) {
            throw new IOException(output.diagnostics().stream().filter(Diagnostic::isError).map(Diagnostic::toString).collect(Collectors.joining("\n")));
        }
        Map<String, byte[]> content = new TreeMap<>();
        for (Path library : libraries) {
            for (Entry entry : new WorkspaceLoader(List.of()).openLibrary(library, Work.NONE).entries().values()) {
                if (!entry.path().startsWith("META-INF/") || entry.path().startsWith("META-INF/services/")) {
                    content.put(entry.path(), entry.bytes());
                }
            }
        }
        output.classes().forEach((name, bytes) -> content.put(name + ".class", bytes));
        for (Path file : files(resources, "")) {
            content.put(relative(resources, file), Files.readAllBytes(file));
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Map.Entry<String, byte[]> entry : content.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        Path jar = folder.resolve("build/libs/" + info.id() + "-" + info.version() + ".jar");
        Files.createDirectories(jar.getParent());
        Files.write(jar, buffer.toByteArray());
        return jar;
    }

    private static String relative(Path folder, Path file) {
        return folder.relativize(file).toString().replace('\\', '/');
    }

    private static List<Path> files(Path folder, String ending) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(folder)) {
            return files.filter(file -> Files.isRegularFile(file) && file.toString().endsWith(ending)).sorted().toList();
        }
    }
}
