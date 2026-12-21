package dev.deadbean.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceLoader;

/** Real classes to test against. */
public final class TestClasses {
    private TestClasses() {
    }

    /** Classes of a JDK module below a path, such as {@code java/util}. */
    public static List<ClassEntry> jdk(String module, String path) {
        FileSystem image = FileSystems.getFileSystem(URI.create("jrt:/"));
        try (Stream<Path> files = Files.walk(image.getPath("/modules", module, path))) {
            return files.filter(file -> file.toString().endsWith(".class") && !file.toString().endsWith("module-info.class")).map(file -> {
                try {
                    return ClassEntry.of(Files.readAllBytes(file));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The jar on the class path that a class came from. */
    public static Path jarOf(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static Workspace open(Path path) {
        try {
            return new WorkspaceLoader(List.of()).open(path, Work.NONE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A workspace holding the given compiled classes. */
    public static Workspace of(Class<?>... types) {
        List<ClassEntry> entries = Stream.of(types).map(TestClasses::entry).toList();
        return new Workspace(new Container("test", "test.jar", Container.Role.PRIMARY, null, null, entries, List.of()), List.of());
    }

    public static ClassEntry entry(Class<?> type) {
        String path = type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getClassLoader().getResourceAsStream(path)) {
            return ClassEntry.of(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
