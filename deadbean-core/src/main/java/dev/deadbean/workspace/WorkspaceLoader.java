package dev.deadbean.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import dev.deadbean.archive.ZipImage;
import dev.deadbean.classfile.ClassFileException;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;

/** Turns files and folders into workspaces. */
public final class WorkspaceLoader {
    /** Archives inside archives are opened this many levels deep. */
    private static final int MAX_NESTING = 3;

    private final List<Importer> importers;

    /** Where Android apps keep their code, which only a plugin can read. */
    public static final String ANDROID_CODE = "classes.dex";

    /** @param importers asked first, before the built-in formats */
    public WorkspaceLoader(List<Importer> importers) {
        this.importers = importers;
    }

    /** Opens a jar, war, ear, zip, jmod, class file, folder, or any format an importer understands. */
    public Workspace open(Path path, Work work) throws IOException {
        Path file = requireExisting(path);
        List<String> notes = new ArrayList<>();
        List<Entry> entries = read(file, notes, work);
        Container primary = new Container(file.getFileName().toString(), file.getFileName().toString(),
                Container.Role.PRIMARY, file, null, entries, notes);
        List<Container> embedded = new ArrayList<>();
        openNested(primary, embedded, 1, work);
        return new Workspace(primary, embedded);
    }

    /** Opens an archive held in memory. */
    public Workspace openArchive(String name, byte[] data, Path origin, Work work) throws IOException {
        List<String> notes = new ArrayList<>();
        Container primary = new Container(name, name, Container.Role.PRIMARY, origin, null, readArchive(data, notes, work), notes);
        List<Container> embedded = new ArrayList<>();
        openNested(primary, embedded, 1, work);
        return new Workspace(primary, embedded);
    }

    /** Loads a file that only helps to resolve references. */
    public Container openLibrary(Path path, Work work) throws IOException {
        Path file = requireExisting(path);
        List<String> notes = new ArrayList<>();
        List<Entry> entries = read(file, notes, work);
        String name = file.getFileName().toString();
        return new Container("lib:" + name, name, Container.Role.LIBRARY, file, null, entries, notes);
    }

    private static Path requireExisting(Path path) throws IOException {
        Path file = path.toAbsolutePath().normalize();
        if (!Files.exists(file)) {
            throw new NoSuchFileException(file.toString(), null, "no such file or folder");
        }
        return file;
    }

    private List<Entry> read(Path file, List<String> notes, Work work) throws IOException {
        if (Files.isDirectory(file)) {
            return readFolder(file, notes, work);
        }
        work.progress(0, 0, "Reading " + file.getFileName());
        if (Files.size(file) > Integer.MAX_VALUE - 16) {
            throw new IOException(file.getFileName() + " is larger than 2 GB, which is not supported");
        }
        byte[] data = Files.readAllBytes(file);
        for (Importer importer : importers) {
            if (importer.accepts(file, data)) {
                Importer.Imported imported = importer.load(file, data, work);
                notes.addAll(imported.notes());
                return imported.entries();
            }
        }
        if (RawClass.looksLikeClass(data)) {
            return List.of(ClassEntry.of(data));
        }
        if (ZipImage.looksLikeZip(data) || hasZipEnding(data)) {
            List<Entry> entries = readArchive(data, notes, work);
            if (entries.stream().anyMatch(entry -> entry.path().equals(ANDROID_CODE))) {
                notes.add("This is an Android app. The Android plugin makes its code readable: deadbean plugin install android");
            }
            return entries;
        }
        if (data.length > 4 && data[0] == 'd' && data[1] == 'e' && data[2] == 'x' && data[3] == '\n') {
            throw new IOException(file.getFileName() + " is Android code. DeadBean opens it once the Android plugin is installed: deadbean plugin install android");
        }
        throw new IOException(file.getFileName() + " is not a jar, class file or other format DeadBean can open");
    }

    /** Self-extracting archives and launchers start with something else but end like a zip. */
    private static boolean hasZipEnding(byte[] data) {
        for (int i = data.length - 22; i >= Math.max(0, data.length - 22 - 0xFFFF); i--) {
            if (data[i] == 'P' && data[i + 1] == 'K' && data[i + 2] == 5 && data[i + 3] == 6) {
                return true;
            }
        }
        return false;
    }

    private static List<Entry> readFolder(Path root, List<String> notes, Work work) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                return folder.getFileName() != null && folder.getFileName().toString().equals(".git")
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                work.check();
                if (attributes.isRegularFile()) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                notes.add("Skipped " + root.relativize(file) + ": " + e.getMessage());
                return FileVisitResult.CONTINUE;
            }
        });
        List<String> damaged = Collections.synchronizedList(new ArrayList<>());
        List<Entry> entries = Parallel.map(files, work, "Reading files", file -> {
            String path = root.relativize(file).toString().replace('\\', '/');
            if (path.endsWith(".class")) {
                try {
                    return toEntry(path, Files.readAllBytes(file), Entry.Meta.DEFAULT, damaged);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return new FileEntry(path, () -> {
                try {
                    return Files.readAllBytes(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, Entry.Meta.DEFAULT);
        });
        noteDamaged(damaged, notes);
        return entries;
    }

    /** Reads an archive held in memory. */
    public static List<Entry> readArchive(byte[] data, List<String> notes, Work work) throws IOException {
        ZipImage image = ZipImage.read(data);
        notes.addAll(image.notes());
        List<String> damaged = Collections.synchronizedList(new ArrayList<>());
        List<Entry> entries = Parallel.map(image.items(), work, "Reading classes", item -> {
            Entry.Meta meta = new Entry.Meta(item.stored(), item.dosTime());
            if (item.name().endsWith(".class")) {
                try {
                    return toEntry(item.name(), item.read(), meta, damaged);
                } catch (IOException e) {
                    damaged.add(item.name());
                    return new FileEntry(item.name(), () -> new byte[0], meta);
                }
            }
            return new FileEntry(item.name(), () -> {
                try {
                    return item.read();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, meta);
        });
        noteDamaged(damaged, notes);
        return entries;
    }

    private static Entry toEntry(String path, byte[] bytes, Entry.Meta meta, List<String> damaged) {
        try {
            return ClassEntry.of(path, bytes, meta);
        } catch (ClassFileException e) {
            damaged.add(path);
            return new FileEntry(path, () -> bytes, meta);
        }
    }

    private static void noteDamaged(List<String> damaged, List<String> notes) {
        if (!damaged.isEmpty()) {
            Collections.sort(damaged);
            notes.add(damaged.size() + " files are named .class but are not readable classes: " + Names.preview(damaged, 5));
        }
    }

    private static void openNested(Container parent, List<Container> found, int depth, Work work) {
        if (depth > MAX_NESTING) {
            return;
        }
        for (FileEntry file : parent.files()) {
            String lower = file.path().toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".jar") && !lower.endsWith(".war") && !lower.endsWith(".aar")) {
                continue;
            }
            work.check();
            try {
                byte[] data = file.bytes();
                if (!ZipImage.looksLikeZip(data)) {
                    continue;
                }
                List<String> notes = new ArrayList<>();
                List<Entry> entries = readArchive(data, notes, Work.NONE);
                String id = parent.role() == Container.Role.EMBEDDED ? parent.id() + "!/" + file.path() : file.path();
                Container nested = new Container(id, file.path(), Container.Role.EMBEDDED, null, parent, entries, notes);
                found.add(nested);
                openNested(nested, found, depth + 1, work);
            } catch (IOException | UncheckedIOException e) {
                // Stays a plain file, which is all that can be done with it.
            }
        }
    }
}
