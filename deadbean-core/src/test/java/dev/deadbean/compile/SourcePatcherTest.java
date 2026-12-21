package dev.deadbean.compile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.samples.Counter;
import dev.deadbean.support.TestClasses;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.tree.ClassNode;

class SourcePatcherTest {
    private static final String COUNTER = "dev/deadbean/samples/Counter";

    private final Workspace workspace = open();
    private final DecompileService decompiler = new DecompileService();
    private final CompileService compiler = new CompileService();
    private final SourcePatcher patcher = new SourcePatcher(compiler);

    private static Workspace open() {
        try {
            return TestClasses.of(Counter.class, Class.forName("dev.deadbean.samples.Counter$Step"),
                    Class.forName("dev.deadbean.samples.Counter$1"), Class.forName("dev.deadbean.samples.Counter$2"));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private Decompilation source(String engine) {
        return decompiler.decompile(workspace, COUNTER, engine, Work.NONE);
    }

    private static String replace(String text, String from, String to) {
        assertTrue(text.contains(from), "Expected '" + from + "' in:\n" + text);
        return text.replace(from, to);
    }

    private SourcePatcher.Result edit(String engine, String from, String to) {
        Decompilation source = source(engine);
        return patcher.patch(workspace, source, replace(source.text(), from, to), Work.NONE);
    }

    private void applied(SourcePatcher.Result result) {
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertFalse(result.whole(), "Should not need to compile the whole class");
        result.apply(workspace, "edit");
    }

    private Object run(String method, Object... arguments) throws Exception {
        return WorkspaceLoaderForTests.run(workspace, COUNTER, method, arguments);
    }

    private void restStillWorks(String... except) throws Exception {
        Map<String, Object> expected = new TreeMap<>(Map.of("plain", 11, "viaLambda", 12, "viaAnonymous", 41, "viaNested", 2));
        expected.keySet().removeAll(List.of(except));
        for (Map.Entry<String, Object> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), run(entry.getKey()), entry.getKey());
        }
        assertEquals(1, run("viaSwitch", 3));
        assertEquals(-1, run("viaSwitch", -3));
        assertEquals(-5, run("viaCatch", "x"));
    }

    private Map<String, String> methods() {
        ClassNode node = workspace.find(COUNTER).entry().node();
        Map<String, String> text = new TreeMap<>();
        node.methods.forEach(m -> text.put(m.name + m.desc, Disassembler.disassemble(node, m, Disassembler.Options.DEFAULT, null).text()));
        return text;
    }

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void changingOneBodyLeavesTheOthersUntouched(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        Map<String, String> before = methods();
        applied(edit("vineflower", "return this.start + 10;", "return this.start + 100;"));
        assertEquals(101, run("plain"));
        restStillWorks("plain");
        Map<String, String> after = methods();
        before.remove("plain()I");
        after.remove("plain()I");
        assertEquals(before, after);
    }

    @ParameterizedTest
    @ValueSource(strings = {"vineflower", "cfr", "procyon"})
    void mistakesElsewhereDoNotMatter(String engine) throws Exception {
        Decompilation source = source(engine);
        String broken = source.text().replaceFirst("Integer\\.parseInt\\(\\w+\\)", "Integer.nonsense(???)");
        assertFalse(broken.equals(source.text()));
        Decompilation damaged = new Decompilation(engine, COUNTER, broken, source.symbols(), List.of(), 0);
        String edited = broken.replaceFirst("this\\.start \\+ 10;", "this.start + 200;");
        assertFalse(edited.equals(broken), broken);
        applied(patcher.patch(workspace, damaged, edited, Work.NONE));
        assertEquals(201, run("plain"));
        restStillWorks("plain");
    }

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void lambdasDoNotCollideWithExistingOnes(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        applied(edit("vineflower", "return this.start + 10;",
                "java.util.function.IntUnaryOperator f = v -> v * 7; java.util.function.IntUnaryOperator g = v -> v + this.start; return f.andThen(g).applyAsInt(3);"));
        assertEquals(22, run("plain"));
        restStillWorks("plain");
    }

    @Test
    void replacedLambdasAreCleanedUp() throws Exception {
        long before = methods().keySet().stream().filter(name -> name.startsWith("lambda$")).count();
        assertEquals(2, before);
        applied(edit("vineflower", "return add.andThen(twice).applyAsInt(5);", "return add.andThen(twice).applyAsInt(6);"));
        assertEquals(14, run("viaLambda"));
        assertEquals(2, methods().keySet().stream().filter(name -> name.startsWith("lambda$")).count(), methods().keySet().toString());
        restStillWorks("viaLambda");
    }

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void anonymousClassesDoNotOverwriteEachOther(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        applied(edit("vineflower", "return this.start + 10;",
                "return new java.util.function.IntSupplier() { public int getAsInt() { return Counter.this.start + 900; } }.getAsInt();"));
        assertEquals(901, run("plain"));
        restStillWorks("plain");
    }

    @Test
    void editedAnonymousClassKeepsItsName() throws Exception {
        SourcePatcher.Result result = edit("vineflower", "+ 40;", "+ 50;");
        applied(result);
        assertEquals(51, run("viaAnonymous"));
        restStillWorks("viaAnonymous");
        assertEquals(4, workspace.classes(false).size(), workspace.classes(false).toString());
        // Going back must work as well, and must not pile up classes.
        applied(edit("vineflower", "+ 50;", "+ 40;"));
        restStillWorks();
        assertEquals(4, workspace.classes(false).size(), workspace.classes(false).toString());
    }

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void fieldsMethodsAndInitializersCanBeAdded(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        Decompilation source = source("vineflower");
        String edited = replace(source.text(), "return this.start + 10;", "return this.bonus + extra() + SHARED.length();");
        edited = replace(edited, "public int plain() {", "private int bonus = 1000;\n    static String SHARED = \"four\";\n    private static int extra() { return 7; }\n\n    public int plain() {");
        applied(patcher.patch(workspace, source, edited, Work.NONE));
        assertEquals(1011, run("plain"));
        restStillWorks("plain");
    }

    @Test
    void nestedClassesCanBeEdited() throws Exception {
        applied(edit("vineflower", "return 2;", "return 3;"));
        assertEquals(3, run("viaNested"));
        restStillWorks("viaNested");
    }

    @Test
    void aMethodCanBeRemoved() {
        Decompilation source = source("vineflower");
        String method = source.member(COUNTER, "viaCatch", null);
        String text = source.text();
        int start = text.indexOf("public int viaCatch");
        int end = text.indexOf("\n    }", start) + 6;
        assertNotNull(method);
        applied(patcher.patch(workspace, source, text.substring(0, start) + text.substring(end), Work.NONE));
        assertNull(workspace.find(COUNTER).entry().info().method("viaCatch", null));
    }

    @Test
    void oneMethodCanBeReplacedOnItsOwn() throws Exception {
        applied(patcher.patchMember(workspace, source("cfr"), COUNTER, "plain", "()I", "public int plain() { return 77; }", Work.NONE));
        assertEquals(77, run("plain"));
        applied(patcher.patchMember(workspace, source("cfr"), COUNTER, null, null, "public int added() { return plain() + 1; }", Work.NONE));
        assertEquals(78, run("added"));
        restStillWorks("plain");
    }

    @Test
    void errorsPointAtTheEditedLine() {
        Decompilation source = source("vineflower");
        String edited = replace(source.text(), "return this.start + 10;", "return missing;");
        SourcePatcher.Result result = patcher.patch(workspace, source, edited, Work.NONE);
        assertFalse(result.ok());
        List<Diagnostic> errors = result.diagnostics().stream().filter(Diagnostic::isError).toList();
        int expected = (int) edited.substring(0, edited.indexOf("return missing;")).lines().count();
        assertEquals(expected, errors.get(0).line(), errors.toString());
        assertTrue(errors.get(0).message().contains("missing"), errors.toString());
        assertTrue(result.isEmpty());
    }

    @Test
    void reformattingIsNotAChange() {
        Decompilation source = source("vineflower");
        SourcePatcher.Result result = patcher.patch(workspace, source, source.text().replace("    ", "\t") + "\n// a comment\n", Work.NONE);
        assertTrue(result.ok() && result.isEmpty());
    }

    @Test
    void editsCanBeUndone() throws Exception {
        ClassEntry before = workspace.find(COUNTER).entry();
        applied(edit("vineflower", "return this.start + 10;", "return 0;"));
        assertEquals(0, run("plain"));
        workspace.undo();
        assertEquals(before, workspace.find(COUNTER).entry());
        restStillWorks();
    }
}
