package dev.deadbean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import dev.deadbean.asm.Assembler;
import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.project.ProjectFile;
import dev.deadbean.samples.Shop;
import dev.deadbean.script.ScriptService;
import dev.deadbean.support.Sources;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeadBeanTest {
    @TempDir
    Path folder;
    private DeadBean app;

    @BeforeEach
    void start() {
        app = new DeadBean(folder.resolve("home"));
    }

    @AfterEach
    void stop() {
        app.close();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** A jar with a class, a text file, a signature and another jar inside. */
    private Path sampleJar() throws IOException {
        Path inner = folder.resolve("inner.jar");
        write(inner, Map.of("in/Inner.class", Sources.compile("package in; public class Inner { public static int v() { return 1; } }").find("in/Inner").entry().bytes()));
        Map<String, byte[]> entries = new TreeMap<>();
        entries.put("META-INF/MANIFEST.MF", utf8("Manifest-Version: 1.0\r\nMain-Class: a.B\r\n\r\nName: a/B.class\r\nSHA-256-Digest: xyz=\r\n\r\n"));
        entries.put("META-INF/X.SF", new byte[] {1});
        entries.put("META-INF/X.RSA", new byte[] {2});
        entries.put("notes.txt", utf8("hello"));
        entries.put("lib/inner.jar", Files.readAllBytes(inner));
        entries.put("a/B.class", Sources.compile("package a; public class B { public static int v() { return 5; } }").find("a/B").entry().bytes());
        Path outer = folder.resolve("outer.jar");
        write(outer, entries);
        return outer;
    }

    private static void write(Path file, Map<String, byte[]> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                ZipEntry header = new ZipEntry(entry.getKey());
                if (entry.getKey().endsWith(".jar")) {
                    CRC32 crc = new CRC32();
                    crc.update(entry.getValue());
                    header.setMethod(ZipEntry.STORED);
                    header.setSize(entry.getValue().length);
                    header.setCrc(crc.getValue());
                }
                zip.putNextEntry(header);
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private static void assemble(Workspace workspace, String owner, String member) {
        Assembler.Result result = Assembler.assemble(member, workspace.find(owner).entry().node(), workspace.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        workspace.edit("Assemble " + owner, edit -> edit.putClass(result.bytes()));
    }

    @Test
    void editedArchivesAreSavedWithEverythingElseIntact() throws Exception {
        Workspace workspace = app.open(sampleJar(), Work.NONE);
        assertEquals(1, workspace.embedded().size());
        assertNotNull(workspace.find("in/Inner"), "Classes in nested archives can be found");
        assemble(workspace, "a/B", "public static int v() { push 6\n ireturn }");
        assemble(workspace, "in/Inner", "public static int v() { push 2\n ireturn }");
        assertTrue(workspace.isModified());
        WorkspaceExporter.Result result = WorkspaceExporter.export(workspace, folder.resolve("out.jar"), Work.NONE);
        assertFalse(workspace.isModified());
        assertTrue(result.notes().get(0).contains("signature"), result.notes().toString());
        try (ZipFile zip = new ZipFile(folder.resolve("out.jar").toFile())) {
            assertNull(zip.getEntry("META-INF/X.SF"));
            assertEquals(ZipEntry.STORED, zip.getEntry("lib/inner.jar").getMethod(), "Nested jars must stay uncompressed");
            String manifest = new String(zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(manifest.contains("Main-Class: a.B") && !manifest.contains("Digest"), manifest);
            assertEquals("hello", new String(zip.getInputStream(zip.getEntry("notes.txt")).readAllBytes(), StandardCharsets.UTF_8));
        }
        Workspace again = app.open(folder.resolve("out.jar"), Work.NONE);
        assertArrayEquals(workspace.find("in/Inner").entry().bytes(), again.find("in/Inner").entry().bytes());
        assertArrayEquals(workspace.find("a/B").entry().bytes(), again.find("a/B").entry().bytes());
        assertEquals(again, app.active());
        assertEquals(workspace, app.workspace(workspace.id()));
    }

    @Test
    void undoRedoAndHistory() throws Exception {
        Workspace workspace = app.open(sampleJar(), Work.NONE);
        ClassEntry original = workspace.find("a/B").entry();
        assemble(workspace, "a/B", "public static int v() { push 6\n ireturn }");
        ClassEntry edited = workspace.find("a/B").entry();
        assertEquals("you", workspace.history().get(0).actor());
        assertEquals("Assemble a/B", workspace.undo().label());
        assertEquals(original, workspace.find("a/B").entry());
        assertEquals("Assemble a/B", workspace.redo().label());
        assertEquals(edited, workspace.find("a/B").entry());
        assertNull(workspace.redo());
        assertNull(workspace.edit("nothing", edit -> { }));
        assertEquals(1, workspace.history().size());
    }

    @Test
    void projectsKeepEverything() throws Exception {
        Workspace workspace = app.open(sampleJar(), Work.NONE);
        app.addLibrary(workspace, TestClasses.jarOf(com.google.gson.Gson.class), Work.NONE);
        MappingApplier.apply(workspace, new Mappings().renameClass("a.B", "app.Main"), "Rename", MappingApplier.Options.DEFAULT, Work.NONE);
        assemble(workspace, "in/Inner", "public static int v() { push 2\n ireturn }");
        workspace.edit("file", edit -> edit.put(workspace.primary(), new FileEntry("new.txt", new byte[] {'x'})).remove(workspace.primary(), "notes.txt"));
        workspace.notes().put("app/Main.v()I", "the answer");
        Path project = folder.resolve("work.bean");
        ProjectFile.save(workspace, project);

        Workspace again = app.open(project, Work.NONE);
        assertEquals("outer.jar", again.name());
        assertNotNull(again.find("app/Main"));
        assertNull(again.find("a/B"));
        assertNull(again.primary().entry("notes.txt"));
        assertNotNull(again.primary().entry("new.txt"));
        assertArrayEquals(workspace.find("in/Inner").entry().bytes(), again.find("in/Inner").entry().bytes());
        assertEquals("the answer", again.notes().get("app/Main.v()I"));
        assertEquals(1, again.libraries().size());
        assertEquals("app/Main", again.renames().mapClass("a/B"));
        again.undo();
        assertNotNull(again.find("a/B"), "The original is still there");
        assertTrue(again.renames().isEmpty());
    }

    @Test
    void scriptsRunAndExplainTheirMistakes() {
        Workspace workspace = TestClasses.of(Shop.class);
        ScriptService.Result result = app.scripts().run("import java.time.Year;\nctx.print(ctx.workspace().classes(false).size() + \" \" + ctx.arguments() + Year.of(2000).isLeap());\n"
                + "for (ClassEntry c : ctx.workspace().classes(false)) ctx.print(c.name());", workspace, List.of("x"), Work.NONE);
        assertTrue(result.ok(), result.describe());
        assertEquals("1 [x]true\ndev/deadbean/samples/Shop", result.describe());
        ScriptService.Result wrong = app.scripts().run("ctx.print(1);\nctx.prnt(2);", workspace, List.of(), Work.NONE);
        assertEquals(2, wrong.diagnostics().get(0).line());
        ScriptService.Result failing = app.scripts().run("ctx.print(1);\n\nif (true) throw new IllegalStateException(\"no\");", workspace, List.of(), Work.NONE);
        assertTrue(failing.describe().contains("no") && failing.describe().contains("at line 3"), failing.describe());
        ScriptService.Result whole = app.scripts().run("import dev.deadbean.script.*;\npublic class Mine { static int twice(int x) { return x * 2; } "
                + "public static void run(ScriptContext ctx) { ctx.print(twice(21)); } }", workspace, List.of(), Work.NONE);
        assertEquals("42", whole.describe());
    }

    @Test
    void settingsSurviveRestartsAndDamage() throws Exception {
        app.settings().set("a", "text");
        app.settings().set("b", 7);
        app.settings().set("c", List.of("x", "y"));
        app.settings().scoped("plugin.z.").set("on", true);
        Settings again = new Settings(folder.resolve("home/settings.json"));
        assertEquals("text", again.get("a", ""));
        assertEquals(7, again.get("b", 0));
        assertEquals(List.of("x", "y"), again.list("c"));
        assertTrue(again.get("plugin.z.on", false));
        assertEquals(3, again.get("a", 3), "A wrong type falls back");
        Files.writeString(folder.resolve("home/settings.json"), "{ broken");
        assertEquals("fallback", new Settings(folder.resolve("home/settings.json")).get("a", "fallback"));
        assertTrue(Files.exists(folder.resolve("home/settings.json.damaged")));
    }

    @Test
    void unusableFilesAreExplained() throws Exception {
        Path text = Files.writeString(folder.resolve("x.txt"), "just text that is long enough to not be anything else");
        assertTrue(assertThrows(IOException.class, () -> app.open(text, Work.NONE)).getMessage().contains("not a jar"));
        assertThrows(IOException.class, () -> app.open(folder.resolve("missing.jar"), Work.NONE));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> app.workspace(null)).getMessage().contains("Nothing is open yet"));
    }

    @Test
    void foldersAndSingleClassesOpen() throws Exception {
        Path tree = folder.resolve("tree/classes/a");
        Files.createDirectories(tree);
        Files.write(tree.resolve("B.class"), Sources.compile("package a; public class B { }").find("a/B").entry().bytes());
        assertEquals("classes/", app.open(folder.resolve("tree"), Work.NONE).find("a/B").entry().prefix());
        Workspace single = app.open(tree.resolve("B.class"), Work.NONE);
        assertEquals(1, single.classes(false).size());
        WorkspaceExporter.export(single, folder.resolve("Out.class"), Work.NONE);
        assertArrayEquals(Files.readAllBytes(tree.resolve("B.class")), Files.readAllBytes(folder.resolve("Out.class")));
    }
}
