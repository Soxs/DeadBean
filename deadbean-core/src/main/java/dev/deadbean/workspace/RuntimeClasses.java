package dev.deadbean.workspace;

import java.io.IOException;
import java.net.URI;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Classes of the Java runtime DeadBean itself runs on, used to resolve references to the platform. */
public final class RuntimeClasses {
    private static final RuntimeClasses INSTANCE = new RuntimeClasses();

    private final Map<String, Optional<ClassEntry>> cache = new ConcurrentHashMap<>();
    private final FileSystem image;

    private RuntimeClasses() {
        FileSystem found = null;
        try {
            URI root = URI.create("jrt:/");
            try {
                found = FileSystems.getFileSystem(root);
            } catch (FileSystemNotFoundException e) {
                found = FileSystems.newFileSystem(root, Map.of());
            }
        } catch (IOException | RuntimeException e) {
            // Without a runtime image, platform types simply stay unresolved.
        }
        image = found;
    }

    public static RuntimeClasses get() {
        return INSTANCE;
    }

    /** The platform class, or null. */
    public ClassEntry find(String internalName) {
        return cache.computeIfAbsent(internalName, this::load).orElse(null);
    }

    private Optional<ClassEntry> load(String internalName) {
        int slash = internalName.lastIndexOf('/');
        if (image == null || slash < 0) {
            return Optional.empty();
        }
        try {
            // /packages/<name> lists the modules that contain a package.
            Path pack = image.getPath("/packages", internalName.substring(0, slash).replace('/', '.'));
            if (!Files.isDirectory(pack)) {
                return Optional.empty();
            }
            try (DirectoryStream<Path> modules = Files.newDirectoryStream(pack)) {
                for (Path module : modules) {
                    Path file = image.getPath("/modules", module.getFileName().toString(), internalName + ".class");
                    if (Files.isRegularFile(file)) {
                        return Optional.of(ClassEntry.of(Files.readAllBytes(file)));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            // Names from obfuscated code may not even be valid paths.
        }
        return Optional.empty();
    }
}
