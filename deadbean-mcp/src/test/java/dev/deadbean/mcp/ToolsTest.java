package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonParser;
import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.fixtures.SampleProgram;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Uses the tools the way an agent does: only through the protocol. */
class ToolsTest {
    @TempDir
    Path folder;
    private DeadBean app;
    private McpServer server;
    private Client client;
    private Path jar;
    private String handle;

    @BeforeEach
    void open() throws Exception {
        app = new DeadBean(folder.resolve("home")).startPlugins(List.of());
        server = new McpServer(app, Access.FULL);
        client = Client.connect(server, Access.FULL, true);
        jar = SampleProgram.create(folder);
        String opened = client.call("open_file", "path", jar.toString());
        assertContains(opened, "3 classes and 3 other files", "starts in com.example.Main");
        handle = opened.substring(0, opened.indexOf(':'));
    }

    @AfterEach
    void close() {
        client.close();
        server.close();
        app.close();
    }

    private static void assertContains(String text, String... parts) {
        for (String part : parts) {
            assertTrue(text.contains(part), () -> "'" + part + "' is missing in:\n" + text);
        }
    }

    /** Runs a saved jar in a JVM of its own. */
    private static String run(Path jar, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElse("java"), "-jar", jar.toString()));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        return output;
    }

    @Test
    void lookingAround() {
        assertContains(client.call("overview"), "sample.jar", "com.example.Main", "https://licenses.example.com/check");
        assertContains(client.call("list_classes"), "public class com.example.License", "public final class com.example.Secrets", "public class com.example.Main implements Runnable");
        assertContains(client.call("list_classes", "package", "**Sec*"), "com.example.Secrets");
        assertContains(client.call("list_classes", "limit", 1), "com.example  3 classes");
        assertContains(client.call("list_classes", "limit", 1, "offset", 1), "1 more; continue with offset=2");
        assertContains(client.call("list_files"), "config/app.properties", "icon.bin  5 bytes");
        assertContains(client.call("list_files", "name", "*.properties"), "config/app.properties");
        assertContains(client.call("read_file", "path", "config/app.properties", "lines", "2-2"), "timeout=30", "[Lines 2 to 2 of 3]");
        assertContains(client.call("read_file", "path", "icon.bin"), "01 02 03 00 ff");
        assertContains(client.fail("read_file", "path", "config/app.propertie"), "did you mean config/app.properties?");
        assertContains(client.call("outline", "class", "Main"), "private static final int LIMIT", "static String greet(String)", "public int total(java.util.List)", "Main()", "bytes");
        assertContains(client.call("hierarchy", "class", "com.example.Main"), "Object", "Implements: java.lang.Runnable");
        assertContains(client.call("hierarchy", "class", "com.example.Main", "member", "run"), "Overrides the one in java.lang.Runnable");
        assertContains(client.call("list_workspaces"), "sample.jar", "used when no workspace is given");
    }

    @Test
    void readingCode() {
        assertContains(client.call("decompile", "class", "com.example.Secrets"), "class Secrets", "- 3");
        String greet = client.call("decompile", "class", "com/example/Main", "member", "greet");
        assertContains(greet, "Hello ");
        assertFalse(greet.contains("class Main"), greet);
        assertContains(client.call("decompile", "class", "Main", "member", "total(int, int)", "engine", "cfr"), "return");
        assertContains(client.fail("decompile", "class", "Main", "member", "total"), "Several members", "total(II)I", "total(Ljava/util/List;)I");
        assertContains(client.fail("decompile", "class", "Main", "member", "gret"), "did you mean greet?");
        assertContains(client.fail("decompile", "class", "com.example.Lisence"), "did you mean com.example.License?");
        assertContains(client.call("disassemble", "class", "Main.greet(String)"), "java.lang.String greet(java.lang.String");
        assertContains(client.call("disassemble", "class", "Secrets", "member", "reveal", "stack", true), "//", "areturn");
        assertContains(client.call("disassemble", "class", "Secrets", "member", "URL"), "https://licenses.example.com/check");
        assertContains(client.call("control_flow", "class", "Main", "member", "run", "format", "mermaid"), "```mermaid\nflowchart TD");
        assertContains(client.call("control_flow", "class", "Main", "member", "run"), "B0", "->");
    }

    @Test
    void finding() {
        assertContains(client.call("search", "text", "licens"), "## Names", "## Strings", "## Files", "config/app.properties");
        assertContains(client.call("search", "text", "https?://", "in", "strings", "match", "regex"), "licenses.example.com");
        assertContains(client.call("search", "text", "3", "in", "numbers"), "com.example.Secrets", "com.example.Main");
        assertContains(client.call("search", "text", "nowhere to be found"), "Nothing found");
        assertContains(client.fail("search", "text", "(", "match", "regex"), "Bad regular expression");
        assertContains(client.call("query", "query", "methods where calls ~ 'reveal'"), "isValid() : boolean");
        assertContains(client.fail("query", "query", "methods where cals ~ 'reveal'"), "did you mean calls?", "\n                  ^");
        assertContains(client.call("usages", "class", "License", "member", "isValid"), "com.example.Main", "main(String[])", "run()");
        assertContains(client.call("usages", "class", "License"), "com.example.Main");
        assertContains(client.call("usages", "class", "Main", "member", "total"), "## total(II)I", "## total(Ljava/util/List;)I");
        assertContains(client.call("call_graph", "class", "Secrets", "member", "reveal"), "com.example.License.isValid", "com.example.Main.run", "com.example.Main.main");
        assertContains(client.call("call_graph", "class", "Main", "member", "main", "to", "com.example.Secrets.reveal(String)"), "com.example.License.isValid");
        assertContains(client.call("call_graph", "class", "Main", "member", "main", "direction", "callees", "depth", 1), "com.example.Main.greet");
    }

    @Test
    void editingJava() throws Exception {
        String problem = client.fail("edit_method", "class", "License", "member", "isValid", "source", "public boolean isValid() {\n    return tru;\n}");
        assertContains(problem, "nothing was changed", "line 2", "return tru;", "^");
        assertContains(client.call("history"), "Nothing has been changed");
        assertContains(client.call("edit_method", "class", "License", "member", "isValid", "source", "public boolean isValid() { return true; }", "check_only", true), "It compiles");
        assertContains(client.call("history"), "Nothing has been changed");
        assertContains(client.call("edit_method", "class", "License", "member", "isValid", "source", "public boolean isValid() { return true; }"), "Changed isValid in com.example.License");
        assertContains(client.call("edit_method", "class", "License", "source", "public static int answer() { return 42; }"), "Changed answer");
        assertContains(client.call("decompile", "class", "License", "member", "answer"), "42");
        assertContains(client.call("compare"), "~ com.example.License", "+ answer()I", "~ isValid()Z");
        assertContains(client.call("compare", "class", "License"), "@@", "return true;", "-");
        assertContains(client.call("history"), "1. Edit com.example.License.isValid()  (agent", "2. Add to com.example.License");

        Path saved = folder.resolve("out/changed.jar");
        assertContains(client.call("save", "path", saved.toString()), "Saved");
        assertEquals("Hello world!\nlicensed: true\n", run(saved));
        assertContains(client.fail("save", "path", saved.toString()), "already exists", "overwrite=true");
        client.call("save", "path", saved.toString(), "overwrite", true);

        assertContains(client.call("history", "action", "undo", "steps", 5), "Undone: Add to com.example.License; Edit com.example.License.isValid()");
        assertContains(client.call("compare"), "No differences");
        assertContains(client.call("history", "action", "redo"), "Applied again: Edit com.example.License.isValid()");
        assertContains(client.fail("close_workspace", "workspace", handle), "unsaved changes", "discard_changes=true");
        client.call("close_workspace", "workspace", handle, "discard_changes", true);
        assertContains(client.fail("overview"), "Nothing is open");
    }

    @Test
    void compilingWholeClasses() throws Exception {
        String source = client.call("decompile", "class", "Main");
        assertContains(client.call("compile_class", "source", source.replace("Hello ", "Bye ")), "Changed greet in com.example.Main");
        assertContains(client.call("compile_class", "source", "package com.example;\npublic class Extra { public static String text() { return Main.greet(\"x\") + new License(\"k\").key(); } }"),
                "Added com.example.Extra");
        assertContains(client.fail("compile_class", "source", "package com.example;\npublic class Broken { int x = \"no\"; }"), "line 2", "nothing was added");
        client.call("edit_method", "class", "License", "member", "key()", "source", "public String key() { return Extra.class.getName(); }");
        Path saved = folder.resolve("extra.jar");
        client.call("save", "path", saved.toString());
        assertEquals("Bye you!\nlicensed: false\n", run(saved, "you"));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {saved.toUri().toURL()}, null)) {
            assertEquals("Bye x!com.example.Extra", loader.loadClass("com.example.Extra").getMethod("text").invoke(null));
        }
    }

    @Test
    void assembling() throws Exception {
        String listing = client.call("disassemble", "class", "License");
        assertContains(client.call("assemble", "text", listing), "Nothing changed");
        assertContains(client.fail("assemble", "class", "License", "text", "public boolean isValid() {\n    push true\n    areturn\n}"), "nothing was changed", "line 3", "areturn");
        assertContains(client.call("assemble", "class", "License", "text", "public boolean isValid() {\n    push true\n    ireturn\n}"), "Changed isValid()Z in com.example.License");
        assertContains(client.call("assemble", "text", ".version 52\npublic class com.example.Tiny {\n    public static int one() {\n        push 1\n        ireturn\n    }\n}"),
                "Added com.example.Tiny");
        assertContains(client.fail("assemble", "class", "License", "text", "public class com.example.Other {\n}"), "Use rename");
        assertContains(client.fail("assemble", "text", "public int x"), "no class");
        Path saved = folder.resolve("asm.jar");
        client.call("save", "path", saved.toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {saved.toUri().toURL()}, null)) {
            assertEquals(1, loader.loadClass("com.example.Tiny").getMethod("one").invoke(null));
            Object license = loader.loadClass("com.example.License").getConstructor(String.class).newInstance("x");
            assertEquals(true, license.getClass().getMethod("isValid").invoke(license));
        }
    }

    @Test
    void renaming() throws Exception {
        assertContains(client.call("rename", "class", "Secrets", "to", "Cipher"), "Renamed 1 class");
        assertContains(client.call("rename", "renames", JsonParser.parseString("""
                [{"class": "com.example.Cipher", "member": "reveal", "to": "decode"},
                 {"class": "License", "member": "key : String", "to": "code"},
                 {"class": "Main", "to": "app.Start"}]""")), "Renamed 1 class, 1 field and 1 method");
        assertContains(client.fail("rename", "class", "License", "member", "isValid", "to", "is valid"), "not a valid Java name");
        assertContains(client.fail("rename", "class", "License", "member", "<init>", "to", "x"), "rename the class instead");
        assertContains(client.call("rename", "package", "com.example", "to", "org.sample"), "Renamed 2 classes");
        assertContains(client.call("read_file", "path", "META-INF/MANIFEST.MF"), "Main-Class: app.Start");
        assertContains(client.call("decompile", "class", "org.sample.License"), "Cipher.decode(", "code");

        Path mappings = folder.resolve("names.tiny");
        assertContains(client.call("save", "path", mappings.toString(), "what", "mappings"), "Saved");
        Path saved = folder.resolve("renamed.jar");
        client.call("save", "path", saved.toString());
        assertEquals("Hello world!\nlicensed: false\n", run(saved));

        // The same names again, on a fresh copy.
        String fresh = client.call("open_file", "path", Files.copy(jar, folder.resolve("copy.jar")).toString());
        String copy = fresh.substring(0, fresh.indexOf(':'));
        assertContains(client.call("import_mappings", "path", mappings.toString(), "workspace", copy), "Tiny", "Renamed 3 classes");
        assertContains(client.call("list_classes"), "app.Start", "org.sample.Cipher");
        assertContains(client.fail("match_versions", "old", "nowhere.jar"), "neither");
        assertContains(client.call("match_versions", "old", saved.toString(), "new", copy, "preview", true), "Recognized 3 of 3 classes");
    }

    @Test
    void runningMethods() {
        assertContains(client.call("run_method", "class", "Secrets", "member", "reveal", "arguments", List.of("khoor")), "It returned \"hello\"");
        assertContains(client.call("run_method", "class", "Secrets", "member", "reveal", "argument_sets", List.of(List.of("khoor"), List.of("\"zruog\""))),
                "khoor  ->  \"hello\"", "->  \"world\"");
        assertContains(client.call("run_method", "class", "License", "member", "isValid", "constructor_arguments", List.of("hello")), "It returned true");
        assertContains(client.call("run_method", "class", "License", "member", "key"), "It returned null", "without running a constructor");
        assertContains(client.call("run_method", "class", "Main", "member", "total(int, int)", "arguments", List.of("2", "0x10"), "trace", 10), "It returned 18", "Trace:", "iadd");
        assertContains(client.fail("run_method", "class", "Main", "member", "total(int, int)", "arguments", List.of("2")), "takes 2 arguments (int, int), but got 1");
        assertContains(client.fail("run_method", "class", "Main", "member", "total(int, int)", "arguments", List.of("2", "two")), "'two' is not a value of type int");
        assertContains(client.call("run_method", "class", "Main", "member", "main", "arguments", List.of("{}")), "Printed:\nHello world!\nlicensed: false");
    }

    @Test
    void cleaningUp() {
        assertContains(client.call("deobfuscate", "preview", true), "decrypt-strings", "Nothing was changed yet");
        assertContains(client.call("history"), "Nothing has been changed");
        assertContains(client.call("deobfuscate"), "change", "com.example.License");
        assertContains(client.call("decompile", "class", "License", "member", "isValid"), "\"hello\"");
        assertContains(client.fail("deobfuscate", "passes", List.of("decrypt-string")), "did you mean decrypt-strings?");
        assertContains(client.call("suggest_names"), "All names look fine");
    }

    @Test
    void filesAndNotes() {
        assertContains(client.call("write_file", "path", "config/app.properties", "text", "server=localhost\n"), "Replaced config/app.properties");
        assertContains(client.call("write_file", "path", "new.bin", "base64", "AQID"), "Added new.bin, 3 bytes");
        assertContains(client.fail("write_file", "path", "x"), "either as text or as base64");
        assertContains(client.call("delete", "path", "icon.bin"), "Deleted icon.bin");
        assertContains(client.call("delete", "class", "Main", "member", "total(int, int)"), "Deleted com.example.Main.total(int, int)");
        assertContains(client.call("delete", "class", "Secrets"), "Deleted com.example.Secrets");
        assertContains(client.call("compare"), "- com.example.Secrets", "- total(II)I", "+ new.bin", "- icon.bin", "~ config/app.properties");
        assertContains(client.call("note", "class", "License", "member", "isValid", "text", "The only check"), "Noted on com.example.License.isValid()");
        assertContains(client.call("decompile", "class", "License", "member", "isValid"), "// Your note: The only check");
        assertContains(client.call("note"), "com.example.License.isValid()Z", "The only check");
        assertContains(client.call("note", "class", "License", "member", "isValid", "text", ""), "Deleted the note");
        assertContains(client.call("note"), "There are no notes");
    }

    @Test
    void savingOtherForms() throws Exception {
        client.call("rename", "class", "License", "to", "Permit");
        client.call("note", "class", "Permit", "text", "renamed");
        Path project = folder.resolve("work.bean");
        assertContains(client.call("save", "path", project.toString()), "Saved the project");
        assertContains(client.call("open_file", "path", project.toString()), "3 classes");
        assertContains(client.call("note"), "com.example.Permit", "renamed");
        Path sources = folder.resolve("sources");
        assertContains(client.call("save", "path", sources.toString(), "what", "sources"), "Wrote 3 source files");
        assertContains(Files.readString(sources.resolve("com/example/Main.java")), "class Main");
        assertContains(client.fail("save", "path", sources.toString(), "what", "sources"), "not empty");
        assertContains(client.call("open_file", "path", jar.toString()), "open already");
    }

    @Test
    void scriptsAndPlugins() throws Exception {
        assertContains(client.call("run_script", "source", "ctx.print(ctx.workspace().classes(false).size() + \" \" + ctx.arguments());", "arguments", List.of("a")), "3 [a]");
        assertContains(client.fail("run_script", "source", "int x = 1;\nnope();"), "does not compile", "line 2", "nope();");
        assertContains(client.fail("run_script", "source", "throw new IllegalStateException(\"boom\");"), "boom");
        assertContains(client.call("plugin_list"), "No plugins are installed");
        String project = folder.resolve("largest").toString();
        assertContains(client.call("plugin_create", "folder", project, "id", "largest-classes"), "deadbean-plugin.json");
        assertContains(client.call("plugin_build", "folder", project), "Largest classes 1.0.0 is installed and running");
        assertTrue(client.toolNames().contains("largest_classes"));
        assertContains(client.call("largest_classes", "limit", 1), "com.example.Main");
        assertContains(client.call("plugin_list"), "largest-classes 1.0.0", "running");
        assertContains(client.fail("plugin_install", "source", "whatever.jar"), "Plugins can do everything", "confirmed=true");
        Files.writeString(Path.of(project, "src/main/java/plugin/largestclasses/Broken.java"), "class Broken { int x = y; }");
        assertContains(client.fail("plugin_build", "folder", project), "was not built");
        assertContains(client.call("plugin_remove", "id", "largest-classes"), "Removed");
        assertFalse(client.toolNames().contains("largest_classes"));
    }

    @Test
    void helpCoversEveryTopic() {
        for (String topic : Guides.topics()) {
            assertTrue(client.call("help", "topic", topic).startsWith("# "), topic);
        }
    }

    @Test
    void slipsInArgumentsAreExplained() {
        assertContains(client.fail("decompile", "clas", "Main"), "Unknown argument 'clas'; did you mean class?");
        assertContains(client.fail("decompile"), "The argument 'class' is missing");
        assertContains(client.fail("search", "text", "x", "in", "everywhere"), "use strings, names, references, files, numbers");
        assertContains(client.fail("list_classes", "limit", "many"), "must be of type integer");
        assertContains(client.fail("overview", "workspace", "w999"), "There is no workspace w999");
        assertContains(client.fail("open_file", "path", folder.resolve("nothing.jar").toString()), "There is no file");
    }
}
