package dev.deadbean.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.compile.CompileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliTest {
    private static final Map<String, String> PROGRAM = Map.of(
            "shop/Cart", """
                    package shop;

                    public class Cart {
                        public int items;

                        public int price(int each) {
                            return each * items;
                        }

                        public static String title() {
                            return Hidden.reveal("dtj");
                        }
                    }
                    """,
            "shop/Hidden", """
                    package shop;

                    public class Hidden {
                        public static String reveal(String text) {
                            StringBuilder result = new StringBuilder();
                            for (char c : text.toCharArray()) {
                                result.append((char) (c - 1));
                            }
                            return result.toString();
                        }
                    }
                    """);

    @TempDir
    Path folder;
    private Path jar;
    private String out;
    private String err;
    private final List<Path> opened = new ArrayList<>();

    @BeforeEach
    void compile() throws IOException {
        jar = folder.resolve("shop.jar");
        write(jar, PROGRAM);
    }

    private static void write(Path target, Map<String, String> sources) throws IOException {
        CompileService.Output output = new CompileService().compileForHost(sources, List.of());
        assertTrue(output.ok(), () -> output.diagnostics().toString());
        try (OutputStream file = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(file)) {
            for (Map.Entry<String, byte[]> type : output.classes().entrySet()) {
                zip.putNextEntry(new ZipEntry(type.getKey() + ".class"));
                zip.write(type.getValue());
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("notes.txt"));
            zip.write("remember the milk\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private int run(Object... arguments) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int code = Cli.run(Arrays.stream(arguments).map(String::valueOf).toArray(String[]::new), new DeadBean(folder.resolve("home")),
                new PrintStream(stdout, true, StandardCharsets.UTF_8), new PrintStream(stderr, true, StandardCharsets.UTF_8), opened::addAll);
        out = stdout.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        err = stderr.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        return code;
    }

    private String ok(Object... arguments) {
        int code = run(arguments);
        assertEquals(0, code, () -> List.of(arguments) + "\n" + out + err);
        return out;
    }

    private String fails(Object... arguments) {
        int code = run(arguments);
        assertTrue(code != 0, () -> List.of(arguments) + " should have failed\n" + out + err);
        return err;
    }

    private static void assertContains(String text, String... parts) {
        for (String part : parts) {
            assertTrue(text.contains(part), () -> "'" + part + "' is missing in:\n" + text);
        }
    }

    private static Object call(Path jar, String type, String method, Object... arguments) throws Exception {
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            for (var candidate : loader.loadClass(type).getMethods()) {
                if (candidate.getName().equals(method)) {
                    return candidate.invoke(Modifier.isStatic(candidate.getModifiers()) ? null : loader.loadClass(type).getConstructor().newInstance(), arguments);
                }
            }
        }
        throw new NoSuchMethodException(method);
    }

    @Test
    void helpAndMistakes() {
        assertContains(ok("--help"), "Commands:", "decompile", "connect");
        assertContains(ok("--version"), "DeadBean ");
        assertContains(ok("help", "patch"), "deadbean patch app.jar Main.java");
        assertContains(fails("nothing.jar"), "There is no command or file called nothing.jar");
        assertContains(fails("decompil", jar), "Did you mean", "decompile");
        assertContains(fails("info", folder.resolve("nothing.jar")), "There is no file");
        assertContains(fails("decompile"), "Missing required parameter: '<file>'");
        assertContains(fails("decompile", jar, "Cart", "-e", "magic"), "magic");
        assertFalse(err.contains("\tat "), err);
        assertContains(fails("--debug", "decompile", jar, "Nope"), "\tat ");
        String guide = Guides.text("command-line");
        for (String command : List.of("open", "info", "list", "outline", "disassemble", "search", "query", "usages", "calls", "compare", "assemble", "deobfuscate", "rename", "match",
                "export", "run", "script", "jvm", "mcp", "plugin", "docs")) {
            assertContains(ok(command, "--help"), "Usage: deadbean " + command);
            assertTrue(guide.contains("| `" + command), "the guide says nothing about " + command);
        }
    }

    @Test
    void filesOpenTheWorkbench() {
        ok("open", jar);
        assertEquals(List.of(jar), opened);
        assertFalse(Cli.isCommand(new String[0]));
        assertFalse(Cli.isCommand(new String[] {jar.toString()}));
        assertTrue(Cli.isCommand(new String[] {"info", jar.toString()}));
        assertTrue(Cli.isCommand(new String[] {"--help"}));
        assertTrue(Cli.isCommand(new String[] {folder.resolve("missing.jar").toString()}));
    }

    @Test
    void looking() {
        assertContains(ok("info", jar), "# shop.jar", "2 classes");
        assertEquals("public class shop.Cart\npublic class shop.Hidden\n", ok("list", jar));
        assertContains(ok("list", jar, "--files"), "notes.txt  18 bytes");
        assertContains(ok("list", jar, "--packages"), "shop  2 classes");
        assertContains(ok("outline", jar, "Cart"), "public int price(int)", "Object");
        assertContains(ok("decompile", jar, "Cart.price"), "return each * this.items;");
        assertContains(ok("disassemble", jar, "Cart.price"), "imul", "getfield shop.Cart.items : int");
        assertContains(ok("search", jar, "milk"), "notes.txt", "remember the milk");
        assertEquals(1, run("search", jar, "nowhere"));
        assertContains(ok("search", jar, "1", "--in", "numbers"), "shop.Hidden");
        assertContains(ok("query", jar, "methods where calls ~ 'reveal'"), "title()");
        assertContains(fails("query", jar, "methods wher x"), "^");
        assertContains(ok("usages", jar, "Hidden.reveal"), "shop.Cart", "title()");
        assertContains(ok("calls", jar, "Hidden.reveal"), "shop.Cart.title()");
        assertContains(ok("calls", jar, "Cart.title", "--to", "Hidden.reveal(String)"), "->");
        assertContains(fails("calls", jar, "Hidden.reveal", "--to", "Cart.title"), "No chain of calls");
        assertContains(ok("docs"), "assembly", "query-language");
        assertContains(ok("docs", "assembly"), "# The assembly language");
    }

    @Test
    void writingSources() throws Exception {
        Path sources = folder.resolve("src");
        ok("decompile", jar, "-o", sources);
        assertContains(err, "Wrote 2 source files");
        assertContains(Files.readString(sources.resolve("shop/Cart.java")), "class Cart");
        assertEquals("remember the milk\n", Files.readString(sources.resolve("notes.txt")));
        assertContains(fails("decompile", jar, "-o", sources), "not empty", "--force");
        ok("decompile", jar, "-o", sources, "--force");
        ok("disassemble", jar, "-o", folder.resolve("asm"));
        assertContains(Files.readString(folder.resolve("asm/shop/Cart.jasm")), "class shop.Cart");
    }

    @Test
    void patching() throws Exception {
        Path source = folder.resolve("Cart.java");
        ok("decompile", jar, "Cart", "-o", source);
        Files.writeString(source, Files.readString(source).replace("each * this.items", "each * this.items + 7"));
        Path assembly = folder.resolve("Hidden.jasm");
        ok("disassemble", jar, "Hidden", "-o", assembly);
        Path added = folder.resolve("Added.java");
        Files.writeString(added, "package shop;\npublic class Added { public static int one() { return 1; } }\n");
        Path patched = folder.resolve("patched.jar");
        ok("patch", jar, source, assembly, added, "-o", patched);
        assertContains(err, "Cart.java: changed price in shop.Cart", "Hidden.jasm: no changes", "Added.java: added shop.Added", "Saved");
        assertEquals(7, call(patched, "shop.Cart", "price", 100));
        assertEquals(1, call(patched, "shop.Added", "one"));
        assertEquals(0, call(jar, "shop.Cart", "price", 100), "the original stays as it was");

        assertEquals(1, run("compare", jar, patched, "--exit-code"));
        assertContains(out, "+ shop.Added", "~ shop.Cart", "~ price(I)I");
        assertContains(ok("compare", jar, patched, "shop.Cart"), "+", "+ 7");
        assertContains(ok("compare", jar, jar), "No differences");

        Files.writeString(source, Files.readString(source).replace("+ 7", "+ x"));
        assertContains(fails("patch", jar, source, "-o", folder.resolve("broken.jar")), "nothing was written", "+ x;", "^");
        assertFalse(Files.exists(folder.resolve("broken.jar")));
        assertContains(fails("patch", jar, folder.resolve("home"), "-o", folder.resolve("none.jar")), "no");
    }

    @Test
    void assembling() throws Exception {
        Path source = folder.resolve("Two.jasm");
        Files.writeString(source, "public class math.Two {\n    public static int two() {\n        push 2\n        ireturn\n    }\n}\n");
        ok("assemble", source, "-o", folder.resolve("classes"));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {folder.resolve("classes").toUri().toURL()}, null)) {
            assertEquals(2, loader.loadClass("math.Two").getMethod("two").invoke(null));
        }
        Files.writeString(source, "public class math.Two {\n    public static int two() {\n        pusk 2\n        ireturn\n    }\n}\n");
        assertContains(fails("assemble", source, "-o", folder.resolve("classes")), "line 3", "did you mean push?");
    }

    @Test
    void deobfuscatingAndRenaming() throws Exception {
        assertContains(ok("deobfuscate", jar, "--preview"), "");
        assertContains(err, "decrypt-strings");
        Path clean = folder.resolve("clean.jar");
        ok("deobfuscate", jar, "-o", clean);
        assertContains(ok("decompile", clean, "Cart.title"), "\"csi\"");
        ok("deobfuscate", jar, "--skip", "decrypt-strings", "-o", clean, "--force");
        assertContains(ok("decompile", clean, "Cart.title"), "Hidden.reveal(");
        assertContains(fails("deobfuscate", jar, "--only", "nothing", "-o", clean, "--force"), "Unknown transformer");

        Path names = folder.resolve("names.txt");
        Files.writeString(names, "class shop.Cart app.Basket\nclass shop.Hidden app.Secret\nmethod shop.Hidden.reveal (Ljava/lang/String;)Ljava/lang/String; decode\n");
        Path renamed = folder.resolve("renamed.jar");
        Path saved = folder.resolve("saved.srg");
        ok("rename", jar, "-m", names, "-o", renamed, "--save-mappings", saved, "--save-format", "srg");
        assertContains(err, "Renamed 2 classes, 0 fields and 1 method", "Saved 3 names as SRG");
        assertEquals("csi", call(renamed, "app.Basket", "title"));
        ok("rename", renamed, "-m", saved, "--reverse", "-o", folder.resolve("back.jar"));
        assertEquals("csi", call(folder.resolve("back.jar"), "shop.Cart", "title"));
        assertContains(fails("rename", jar), "either --mappings", "--suggest");

        ok("match", renamed, jar, "-o", folder.resolve("matched.jar"));
        assertContains(err, "Recognized 2 of 2 classes");
        assertEquals("csi", call(folder.resolve("matched.jar"), "app.Basket", "title"));
    }

    @Test
    void runningAndScripting() throws Exception {
        assertContains(ok("run", jar, "Hidden.reveal", "ifmmp"), "It returned \"hello\"");
        assertContains(ok("run", jar, "Cart.price", "5"), "It returned 0");
        assertContains(fails("run", jar, "Cart.price"), "takes 1 argument (int), but got 0");
        Path script = folder.resolve("rename.java");
        Files.writeString(script, "MappingApplier.apply(ctx.workspace(), new Mappings().renameClass(\"shop.Cart\", \"shop.\" + ctx.arguments().get(0)), \"r\", MappingApplier.Options.DEFAULT, ctx.work());\n"
                + "ctx.print(\"renamed\");\n");
        Path saved = folder.resolve("scripted.jar");
        assertEquals("renamed\n", ok("script", script, "Basket", "-f", jar, "-o", saved));
        assertEquals("csi", call(saved, "shop.Basket", "title"));
        Files.writeString(script, "ctx.print(\"before\");\nthrow new IllegalStateException(\"boom\");\n");
        assertContains(fails("script", script), "boom");
        assertEquals("before\n", out);
        Files.writeString(script, "int x = ;");
        assertContains(fails("script", script), "does not compile", "line 1");
    }

    @Test
    void projectsCanBeExported() throws Exception {
        Path project = folder.resolve("shop.bean");
        ok("export", jar, "-o", project);
        assertEquals("public class shop.Cart\npublic class shop.Hidden\n", ok("list", project));
        ok("export", project, "-o", folder.resolve("again.jar"));
        assertEquals("csi", call(folder.resolve("again.jar"), "shop.Cart", "title"));
    }

    @Test
    void plugins() throws Exception {
        ok("plugin", "list");
        assertContains(err, "No plugins are installed");
        Path project = folder.resolve("big-classes");
        ok("plugin", "new", project);
        assertContains(err, "deadbean-plugin.json", "--install");
        ok("plugin", "build", project, "--install");
        assertContains(err, "Installed Big classes 1.0.0");
        assertContains(ok("--help"), "big-classes", "from a plugin");
        assertContains(ok("big-classes", "--file", jar), "shop.Cart");
        assertContains(ok("plugin", "list"), "big-classes", "running");
        ok("plugin", "disable", "big-classes");
        assertContains(fails("big-classes"), "no command or file");
        assertContains(ok("plugin", "list"), "disabled");
        ok("plugin", "enable", "big-classes");
        ok("plugin", "remove", "big-classes");
        assertContains(fails("plugin", "remove", "big-classes"), "big-classes");
        assertContains(fails("plugin", "install", project.resolve("build/libs/big-classes-1.0.0.jar")), "--yes");
        ok("plugin", "install", project.resolve("build/libs/big-classes-1.0.0.jar"), "--yes");
    }

    @Test
    void agentsCanBeConnectedByHand() {
        assertContains(ok("connect", "--print"), "\"mcpServers\"", "\"mcp\"");
        assertContains(ok("connect", "cursor", "--print", "--access", "read"), "mcp.json", "\"--access\"", "\"read\"");
        assertContains(fails("connect", "abacus", "--print"), "Unknown application", "claude-code");
    }
}
