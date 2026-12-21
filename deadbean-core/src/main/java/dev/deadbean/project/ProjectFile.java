package dev.deadbean.project;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.deadbean.classfile.ClassFileException;
import dev.deadbean.mapping.MappingFormats;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;
import dev.deadbean.workspace.WorkspaceLoader;

/**
 * Saves work in progress. A project contains the original file, everything that was changed, the renames, the notes
 * and which libraries were added, so it can be continued later or on another computer.
 */
public final class ProjectFile {
    public static final String EXTENSION = ".bean";

    private static final int FORMAT = 1;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ProjectFile() {
    }

    public static boolean isProject(Path file) {
        return file.getFileName() != null && file.getFileName().toString().endsWith(EXTENSION) && Files.isRegularFile(file);
    }

    public static void save(Workspace workspace, Path target) throws IOException {
        Path file = target.toAbsolutePath().normalize();
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".deadbean", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temporary); ZipOutputStream zip = new ZipOutputStream(out)) {
                write(workspace, zip);
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void write(Workspace workspace, ZipOutputStream zip) throws IOException {
        Map<Container, Map<String, Entry>> originals = workspace.originals();
        JsonObject project = new JsonObject();
        project.addProperty("format", FORMAT);
        project.addProperty("name", workspace.name());
        JsonArray libraries = new JsonArray();
        for (Container library : workspace.libraries()) {
            if (library.origin() != null) {
                libraries.add(library.origin().toString());
            }
        }
        project.add("libraries", libraries);
        JsonObject notes = new JsonObject();
        workspace.notes().all().forEach(notes::addProperty);
        project.add("notes", notes);

        JsonArray changes = new JsonArray();
        List<byte[]> contents = new ArrayList<>();
        originals.forEach((container, paths) -> paths.keySet().forEach(path -> {
            JsonObject change = new JsonObject();
            change.addProperty("container", container == workspace.primary() ? "" : container.id());
            change.addProperty("path", path);
            Entry current = container.entry(path);
            if (current != null) {
                change.addProperty("content", contents.size());
                contents.add(current.bytes());
            }
            changes.add(change);
        }));
        project.add("changes", changes);

        put(zip, "project.json", GSON.toJson(project).getBytes(StandardCharsets.UTF_8));
        put(zip, "renames.txt", new MappingFormats().byId("simple").write(workspace.renames()).getBytes(StandardCharsets.UTF_8));
        put(zip, "original/" + workspace.name(), original(workspace, originals.getOrDefault(workspace.primary(), Map.of())));
        for (int i = 0; i < contents.size(); i++) {
            put(zip, "changes/" + i, contents.get(i));
        }
    }

    private static void put(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    /** An archive of everything as it was before the first edit. */
    private static byte[] original(Workspace workspace, Map<String, Entry> before) throws IOException {
        Map<String, Entry> entries = new LinkedHashMap<>(workspace.primary().entries());
        before.forEach((path, entry) -> {
            if (entry == null) {
                entries.remove(path);
            } else {
                entries.put(path, entry);
            }
        });
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        WorkspaceExporter.writeArchive(entries.values(), buffer);
        return buffer.toByteArray();
    }

    public static Workspace open(Path file, WorkspaceLoader loader, Work work) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            JsonObject project = JsonParser.parseString(new String(read(zip, "project.json"), StandardCharsets.UTF_8)).getAsJsonObject();
            if (project.get("format").getAsInt() > FORMAT) {
                throw new IOException(file.getFileName() + " was saved by a newer DeadBean");
            }
            String name = project.get("name").getAsString();
            Workspace workspace = loader.openArchive(name, read(zip, "original/" + name), file, work);
            for (JsonElement library : project.getAsJsonArray("libraries")) {
                Path path = Path.of(library.getAsString());
                if (Files.exists(path)) {
                    workspace.addLibrary(loader.openLibrary(path, work));
                }
            }
            JsonArray changes = project.getAsJsonArray("changes");
            Map<String, Container> containers = new HashMap<>();
            containers.put("", workspace.primary());
            workspace.embedded().forEach(container -> containers.put(container.id(), container));
            String renames = new String(read(zip, "renames.txt"), StandardCharsets.UTF_8);
            Map<Integer, byte[]> contents = new HashMap<>();
            for (JsonElement change : changes) {
                if (change.getAsJsonObject().has("content")) {
                    int index = change.getAsJsonObject().get("content").getAsInt();
                    contents.put(index, read(zip, "changes/" + index));
                }
            }
            workspace.edit("Changes from " + file.getFileName(), edit -> {
                edit.renames(new MappingFormats().byId("simple").read(renames));
                for (JsonElement element : changes) {
                    JsonObject change = element.getAsJsonObject();
                    Container container = containers.get(change.get("container").getAsString());
                    String path = change.get("path").getAsString();
                    if (container == null) {
                        continue;
                    }
                    Entry before = container.entry(path);
                    Entry.Meta meta = before == null ? Entry.Meta.DEFAULT : before.meta();
                    if (!change.has("content")) {
                        edit.remove(container, path);
                    } else {
                        edit.put(container, toEntry(path, contents.get(change.get("content").getAsInt()), meta));
                    }
                }
            });
            Map<String, String> notes = new TreeMap<>();
            project.getAsJsonObject("notes").entrySet().forEach(note -> notes.put(note.getKey(), note.getValue().getAsString()));
            workspace.notes().putAll(notes);
            return workspace;
        } catch (JsonParseException | IllegalStateException | NullPointerException e) {
            throw new IOException(file.getFileName() + " is not a DeadBean project, or it is damaged", e);
        }
    }

    private static Entry toEntry(String path, byte[] content, Entry.Meta meta) {
        if (path.endsWith(".class")) {
            try {
                return ClassEntry.of(path, content, meta);
            } catch (ClassFileException e) {
                // Kept as a plain file, as it was before.
            }
        }
        return new FileEntry(path, () -> content, meta);
    }

    private static byte[] read(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            throw new IOException("The project has no " + name);
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
