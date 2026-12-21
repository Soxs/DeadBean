package dev.deadbean.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.util.Work;

/** Writes a workspace back to disk. */
public final class WorkspaceExporter {
    /** @param notes things done on the user's behalf, such as removing a signature that no longer matches */
    public record Result(Path target, int files, List<String> notes) {
    }

    private WorkspaceExporter() {
    }

    /**
     * Saves the opened file with all edits. The target is replaced only once everything has been written, so a
     * failure never leaves a half-written file behind.
     */
    public static Result export(Workspace workspace, Path target, Work work) throws IOException {
        Path file = target.toAbsolutePath().normalize();
        if (Files.isDirectory(file)) {
            throw new IOException(file + " is a folder; choose a file name");
        }
        Container primary = workspace.primary();
        List<String> notes = new ArrayList<>();
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".deadbean", ".tmp");
        int count;
        try {
            if (file.toString().toLowerCase(Locale.ROOT).endsWith(".class")) {
                if (primary.classes().size() != 1) {
                    throw new IOException("Only a workspace with exactly one class can be saved as a .class file");
                }
                Files.write(temporary, primary.classes().values().iterator().next().bytes());
                count = 1;
            } else {
                Set<Container> touched = workspace.originals().keySet();
                try (OutputStream out = Files.newOutputStream(temporary)) {
                    count = write(workspace, primary, touched, out, notes, work);
                }
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        workspace.markSaved();
        workspace.fireSaved();
        return new Result(file, count, notes);
    }

    private static int write(Workspace workspace, Container container, Set<Container> touched, OutputStream target,
                             List<String> notes, Work work) throws IOException {
        Map<String, Container> nested = new HashMap<>();
        for (Container child : workspace.embedded()) {
            if (child.parent() == container && isTouched(workspace, child, touched)) {
                nested.put(child.name(), child);
            }
        }
        boolean unsign = touched.contains(container) && container.entries().keySet().stream().anyMatch(WorkspaceExporter::isSignature);
        if (unsign) {
            notes.add("Removed the signature from " + container.name() + ", because it no longer matches the edited classes");
        }
        int total = container.entries().size();
        int written = 0;
        try (ZipOutputStream zip = new ZipOutputStream(target)) {
            for (Entry entry : container.entries().values()) {
                work.check();
                work.progress(++written, total, "Writing " + container.name());
                if (unsign && isSignature(entry.path())) {
                    continue;
                }
                byte[] content;
                Container child = nested.get(entry.path());
                if (child != null) {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    write(workspace, child, touched, buffer, notes, Work.NONE);
                    content = buffer.toByteArray();
                } else if (unsign && entry.path().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                    content = withoutDigests(entry.bytes());
                } else {
                    content = entry.bytes();
                }
                zip.putNextEntry(header(entry, content));
                zip.write(content);
                zip.closeEntry();
            }
        }
        return written;
    }

    /** Writes entries to an archive exactly as they are. */
    public static void writeArchive(Collection<Entry> entries, OutputStream target) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(target)) {
            for (Entry entry : entries) {
                byte[] content = entry.bytes();
                zip.putNextEntry(header(entry, content));
                zip.write(content);
                zip.closeEntry();
            }
        }
    }

    private static boolean isTouched(Workspace workspace, Container container, Set<Container> touched) {
        return touched.contains(container)
                || workspace.embedded().stream().anyMatch(c -> c.parent() == container && isTouched(workspace, c, touched));
    }

    private static ZipEntry header(Entry entry, byte[] content) {
        ZipEntry header = new ZipEntry(entry.path());
        LocalDateTime time = fromDos(entry.meta().dosTime());
        header.setTimeLocal(time != null ? time : LocalDateTime.of(1980, 2, 1, 0, 0));
        if (entry.meta().stored()) {
            CRC32 crc = new CRC32();
            crc.update(content);
            header.setMethod(ZipEntry.STORED);
            header.setSize(content.length);
            header.setCompressedSize(content.length);
            header.setCrc(crc.getValue());
        }
        return header;
    }

    private static LocalDateTime fromDos(int packed) {
        if (packed == 0) {
            return null;
        }
        int date = packed >>> 16;
        int time = packed & 0xFFFF;
        try {
            return LocalDateTime.of(1980 + (date >> 9), date >> 5 & 0xF, date & 0x1F, time >> 11, time >> 5 & 0x3F, (time & 0x1F) * 2);
        } catch (DateTimeException e) {
            return null;
        }
    }

    static boolean isSignature(String path) {
        String upper = path.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("META-INF/") || upper.indexOf('/', 9) >= 0) {
            return false;
        }
        return upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC") || upper.startsWith("META-INF/SIG-");
    }

    private static byte[] withoutDigests(byte[] manifest) throws IOException {
        Manifest parsed = new Manifest(new ByteArrayInputStream(manifest));
        parsed.getEntries().values().removeIf(attributes -> {
            attributes.keySet().removeIf(key -> ((Attributes.Name) key).toString().toLowerCase(Locale.ROOT).contains("-digest"));
            return attributes.isEmpty();
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        parsed.write(out);
        return out.toByteArray();
    }
}
