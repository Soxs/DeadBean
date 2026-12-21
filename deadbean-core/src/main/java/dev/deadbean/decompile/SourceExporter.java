package dev.deadbean.decompile;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;

/** Writes the source of a whole program. */
public final class SourceExporter {
    /** @param problems classes that could not be decompiled, with the reason */
    public record Result(Path target, int files, List<String> problems) {
    }

    private SourceExporter() {
    }

    /**
     * Decompiles every class.
     *
     * @param target a zip or jar file, or otherwise a folder
     * @param engine an engine's identifier or {@link DecompileService#AUTO}
     */
    public static Result export(DecompileService decompilers, Workspace workspace, Path target, String engine, Work work) throws IOException {
        List<String> names = workspace.classes(false).stream().map(ClassEntry::name).map(name -> DecompileService.outermost(workspace, name)).distinct().toList();
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        Map<String, byte[]> files = new TreeMap<>();
        for (FileEntry file : workspace.primary().files()) {
            files.put(file.path(), file.bytes());
        }
        List<Map.Entry<String, String>> sources = Parallel.map(names, work, "Decompiling", name -> {
            try {
                return Map.entry(name + ".java", decompilers.decompile(workspace, name, engine, work).text());
            } catch (DecompileException e) {
                problems.add(Names.dotted(name) + ": " + e.getMessage());
                return null;
            }
        });
        sources.forEach(source -> files.put(source.getKey(), source.getValue().getBytes(StandardCharsets.UTF_8)));

        String lower = target.toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip") || lower.endsWith(".jar")) {
            Files.createDirectories(target.toAbsolutePath().getParent());
            try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
                for (Map.Entry<String, byte[]> file : files.entrySet()) {
                    zip.putNextEntry(new ZipEntry(file.getKey()));
                    zip.write(file.getValue());
                    zip.closeEntry();
                }
            }
        } else {
            Path root = target.toAbsolutePath().normalize();
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                Path path = safe(root, file.getKey());
                if (path == null) {
                    problems.add(file.getKey() + ": the name cannot be used for a file here");
                    continue;
                }
                Files.createDirectories(path.getParent());
                Files.write(path, file.getValue());
            }
        }
        return new Result(target, sources.size(), problems.stream().sorted().toList());
    }

    /** Names in an archive are untrusted: they may point outside the folder, or be impossible on this system. */
    private static Path safe(Path root, String name) {
        try {
            Path path = root.resolve(name).normalize();
            return path.startsWith(root) && !path.equals(root) ? path : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }
}
