package dev.deadbean.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.deadbean.asm.Assembler;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.search.SearchService;
import dev.deadbean.support.Sources;
import dev.deadbean.support.TestClasses;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

class TransformServiceTest {
    private final TransformService service = new TransformService();

    private TransformService.Result run(Workspace workspace, String... ids) {
        return service.run(workspace, service.select(List.of(ids)), SearchService.Scope.ALL, Work.NONE);
    }

    /** Obfuscated programs come without debug information. */
    private static Workspace stripped(String... sources) {
        Workspace workspace = Sources.compile(sources);
        workspace.edit("strip", edit -> {
            for (ClassEntry entry : workspace.classes(false)) {
                ClassWriter writer = new ClassWriter(0);
                entry.reader().accept(writer, ClassReader.SKIP_DEBUG);
                edit.putClass(writer.toByteArray());
            }
        });
        return workspace;
    }

    private static Workspace assemble(Workspace workspace, String owner, String member) {
        Assembler.Result result = Assembler.assemble(member, workspace.find(owner).entry().node(), workspace.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        workspace.edit("assemble", edit -> edit.putClass(result.bytes()));
        return workspace;
    }

    private static String code(Workspace workspace, String owner, String method) {
        ClassNode node = workspace.find(owner).entry().node();
        return Disassembler.disassemble(node, ClassNodes.method(node, method, null), Disassembler.Options.COMPACT, null).text();
    }

    private static List<String> mnemonics(Workspace workspace, String owner, String method) {
        return code(workspace, owner, method).lines().map(String::strip).filter(line -> !line.isEmpty() && !line.endsWith("{") && !line.equals("}") && !line.endsWith(":")).toList();
    }

    @Test
    void encryptedStringsBecomeReadable() throws Exception {
        Workspace workspace = stripped("""
                package s;
                public class a {
                    static final char[] K = {7, 13, 29};
                    static String a(String s, int n) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= K[(i + n) % 3]; return new String(c); }
                    static String b(String s) { StackTraceElement e = new Throwable().getStackTrace()[1]; int k = (e.getClassName() + e.getMethodName()).hashCode(); StringBuilder r = new StringBuilder(); for (char x : s.toCharArray()) r.append((char) (x ^ k & 0xff)); return r.toString(); }
                    public static String test() { String x = a(a("password", 1), 1); return x + a("\\u0066", 0) + b(b("caller")); }
                }""");
        String before = (String) WorkspaceLoaderForTests.run(workspace, "s/a", "test");
        TransformService.Result result = run(workspace);
        assertEquals("[]", result.warnings().toString());
        result.apply(workspace);
        assertEquals(before, WorkspaceLoaderForTests.run(workspace, "s/a", "test"));
        String code = code(workspace, "s/a", "test");
        assertTrue(code.contains("\"password\"") && code.contains("\"caller\""), code);
        assertFalse(code.contains("s.a.a(") || code.contains("s.a.b("), code);
    }

    @Test
    void ordinaryTextHelpersAreLeftAlone() {
        Workspace workspace = Sources.compile("package s; public class Texts { static final java.util.Map<String, String> M = java.util.Map.of(\"title\", \"Hello\"); static String get(String k) { return M.get(k); } public static String test() { return get(\"title\"); } }");
        assertTrue(run(workspace, "decrypt-strings").changes().isEmpty());
    }

    @Test
    void opaquePredicatesAndDeadCodeDisappear() throws Exception {
        Workspace workspace = assemble(stripped("package o; public class a { public static int test(int x) { return x; } }"), "o/a", """
                public static int test(int x) {
                    push 40
                    push 2
                    iadd
                    push 42
                    if_icmpeq REAL
                    aconst_null
                    athrow
                  REAL:
                    aconst_null
                    ifnonnull NEVER
                    iload x
                    push 5
                    ixor
                    push 3
                    ixor
                    push 6
                    ixor
                    push 7
                    iadd
                    goto OUT
                  NEVER:
                    push 0
                  OUT:
                    ireturn
                }""");
        assertEquals(17, WorkspaceLoaderForTests.run(workspace, "o/a", "test", 10));
        run(workspace).apply(workspace);
        assertEquals(List.of("iload arg0", "bipush 7", "iadd", "ireturn"), mnemonics(workspace, "o/a", "test"));
        assertEquals(17, WorkspaceLoaderForTests.run(workspace, "o/a", "test", 10));
    }

    @Test
    void flattenedCodeIsStraightenedOut() throws Exception {
        Workspace workspace = stripped("""
                package f;
                public class a {
                    public static String test(int n) {
                        StringBuilder s = new StringBuilder();
                        int state = 4;
                        while (true) {
                            switch (state) {
                                case 0: s.append("c"); state = 3; break;
                                case 1: s.append("b"); if (n > 5) { state = 0; } else { state = 3; } break;
                                case 2: return s.append("end").toString();
                                case 3: s.append("d"); state = 2; break;
                                case 4: s.append("a"); state = 1; break;
                                default: return null;
                            }
                        }
                    }
                }""");
        TransformService.Result result = run(workspace);
        assertTrue(result.counts().containsKey("unflatten"), result.counts().toString());
        result.apply(workspace);
        assertEquals("abcdend", WorkspaceLoaderForTests.run(workspace, "f/a", "test", 9));
        assertEquals("abdend", WorkspaceLoaderForTests.run(workspace, "f/a", "test", 1));
        String code = code(workspace, "f/a", "test");
        assertFalse(code.contains("switch"), code);
        assertEquals(List.of("\"a\"", "\"b\"", "\"c\"", "\"d\"", "\"end\""),
                code.lines().filter(line -> line.contains("ldc")).map(line -> line.strip().substring(4)).toList(), "Reading order is restored");
    }

    /** Programs that keep the names of their variables keep all but the one that steered the dispatcher. */
    @Test
    void leftoverStateGoesAwayDespiteItsName() throws Exception {
        Workspace workspace = Sources.compile("""
                package g;
                public class a {
                    public static String test(int n) {
                        StringBuilder s = new StringBuilder();
                        int state = 4;
                        int unused = 12;
                        while (true) {
                            switch (state) {
                                case 0: s.append("c"); state = 3; break;
                                case 1: s.append("b"); state = 0; break;
                                case 2: return s.append("end").toString();
                                case 3: s.append("d"); state = 2; break;
                                case 4: s.append("a"); state = 1; break;
                                default: return null;
                            }
                        }
                    }
                }""");
        run(workspace).apply(workspace);
        assertEquals("abcdend", WorkspaceLoaderForTests.run(workspace, "g/a", "test", 9));
        String code = code(workspace, "g/a", "test");
        assertFalse(code.contains("state") || code.contains("switch"), code);
        assertTrue(code.contains("bipush 12"), code);
    }

    @Test
    void ordinaryLoopsKeepTheirShape() {
        Workspace workspace = stripped("package l; public class a { public static int test(int n) { int s = 0; for (int i = 0; i < 10; i++) { s += i; } boolean found = false; while (!found) { s++; found = s > n; } return s; } }");
        assertEquals(List.of(), run(workspace).changes());
    }

    @Test
    void fakeHandlersAreRemovedAndRealOnesStay() throws Exception {
        Workspace workspace = assemble(stripped("package h; public class a { public static int test(java.lang.String t) { return 0; } }"), "h/a", """
                public static int test(java.lang.String t) {
                    .catch java.lang.RuntimeException A..B -> RETHROW
                    .catch java.lang.NumberFormatException C..D -> REAL
                  A:
                    aload t
                    invokevirtual java.lang.String.length() : int
                    pop
                  B:
                    nop
                  C:
                    aload t
                    invokestatic java.lang.Integer.parseInt(java.lang.String) : int
                    ireturn
                  D:
                  RETHROW:
                    athrow
                  REAL:
                    pop
                    push -1
                    ireturn
                }""");
        run(workspace).apply(workspace);
        String code = code(workspace, "h/a", "test");
        assertFalse(code.contains("RuntimeException") || code.contains("nop"), code);
        assertTrue(code.contains(".catch java.lang.NumberFormatException"), code);
        assertEquals(-1, WorkspaceLoaderForTests.run(workspace, "h/a", "test", "x"));
        assertEquals(12, WorkspaceLoaderForTests.run(workspace, "h/a", "test", "12"));
    }

    @Test
    void constantFieldsAndHiddenCallsAreResolved() throws Exception {
        Workspace workspace = stripped("""
                package d;
                import java.lang.invoke.*;
                public class a {
                    static int a = 1234 ^ 77; static String b = "con" + (char) (a & 0 | 'f') + "ig"; static int c;
                    public static CallSite c(MethodHandles.Lookup l, String n, MethodType t, String owner, String name, String desc) throws Exception {
                        return new ConstantCallSite(l.findVirtual(Class.forName(owner), name, MethodType.fromMethodDescriptorString(desc, null)).asType(t)); }
                    public static void bump() { c++; }
                    public static String test() { bump(); return b + a + c; }
                    public static Object size(Object s) { return null; }
                }""");
        assemble(workspace, "d/a", """
                public static java.lang.Object size(java.lang.Object s) {
                    aload s
                    ldc "-"
                    invokedynamic x(java.lang.Object, java.lang.Object) : java.lang.Object {
                        bootstrap invokestatic d.a.c(java.lang.invoke.MethodHandles$Lookup, java.lang.String, java.lang.invoke.MethodType, java.lang.String, java.lang.String, java.lang.String) : java.lang.invoke.CallSite
                        "java.lang.String"
                        "concat"
                        "(Ljava/lang/String;)Ljava/lang/String;"
                    }
                    areturn
                }""");
        String before = (String) WorkspaceLoaderForTests.run(workspace, "d/a", "test");
        TransformService.Result result = run(workspace);
        assertEquals("[]", result.warnings().toString());
        result.apply(workspace);
        assertEquals(before, WorkspaceLoaderForTests.run(workspace, "d/a", "test"));
        assertEquals("q-", WorkspaceLoaderForTests.run(workspace, "d/a", "size", "q"));
        String code = code(workspace, "d/a", "test") + code(workspace, "d/a", "size");
        assertTrue(code.contains("\"config\""), code);
        assertTrue(code.contains("getstatic d.a.c"), "A field that changes at run time must stay: " + code);
        assertTrue(code.contains("invokevirtual java.lang.String.concat(java.lang.String)"), code);
        assertFalse(code.contains("invokedynamic x"), code);
    }

    @Test
    void junkIsRemovedAndHiddenCodeRevealed() {
        Workspace workspace = Sources.compile("package j; public class a { int f; void m() { } }");
        ClassNode node = workspace.find("j/a").entry().node();
        node.signature = "not a signature";
        node.access |= org.objectweb.asm.Opcodes.ACC_SYNTHETIC;
        node.methods.forEach(m -> m.access |= org.objectweb.asm.Opcodes.ACC_SYNTHETIC);
        node.fields.get(0).signature = "Lbroken";
        workspace.edit("junk", edit -> edit.putClass(ClassNodes.write(node, workspace.hierarchy())));
        run(workspace).apply(workspace);
        assertEquals(null, workspace.find("j/a").entry().info().signature());
        assertTrue(workspace.find("j/a").entry().info().methods().stream().noneMatch(m -> m.isSynthetic()));
        assertEquals(null, workspace.find("j/a").entry().info().field("f", "I").signature());
    }

    /** Clean code must come out working, and mostly untouched. */
    @Test
    void realCodeStillVerifies() {
        Workspace workspace = TestClasses.open(TestClasses.jarOf(com.google.gson.Gson.class));
        TransformService.Result result = run(workspace);
        assertEquals("[]", result.warnings().toString());
        Map<String, Integer> counts = new HashMap<>(result.counts());
        assertFalse(counts.containsKey("decrypt-strings") || counts.containsKey("unflatten") || counts.containsKey("resolve-calls"), counts.toString());
        assertTrue(result.changes().size() < workspace.classes(false).size() / 4, "Too many changes to clean code: " + counts + " in "
                + result.changes().stream().map(TransformService.ClassChange::className).collect(Collectors.joining(", ")));
        result.apply(workspace);
        ClassLoader loader = new WorkspaceLoaderForTests(workspace);
        for (ClassEntry entry : workspace.classes(false)) {
            if (!entry.info().kind().equals("module")) {
                try {
                    assertNotNull(Class.forName(entry.name().replace('/', '.'), false, loader).getDeclaredMethods());
                } catch (ClassNotFoundException | NoClassDefFoundError e) {
                    assertFalse(e.getMessage().replace('.', '/').startsWith("com/google/gson"), e.toString());
                }
            }
        }
    }

    @Test
    void unknownTransformersGetASuggestion() {
        try {
            service.select(List.of("decript-strings"));
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("did you mean decrypt-strings?"), e.getMessage());
            return;
        }
        throw new AssertionError("Should have been refused");
    }
}
