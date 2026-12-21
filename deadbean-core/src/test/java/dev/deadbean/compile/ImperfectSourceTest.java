package dev.deadbean.compile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.support.Sources;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Editing one method must not depend on how well the rest of the class was decompiled. */
class ImperfectSourceTest {
    private static final String SHOP = "shop/Shop";

    private final Workspace workspace = Sources.compile(61, Map.of(), """
            package shop.parts;
            public class Part {
                public static int price(int amount) { return amount * 3; }
                protected static class Label { protected Label(String text, int size) { } }
            }""", """
            package shop.parts;
            public class $Odd$Name {
                public static int one() { return 1; }
                public static class Inner { public static int two() { return 2; } }
            }""", """
            package shop;
            import java.util.function.IntSupplier;
            import shop.parts.$Odd$Name;
            import shop.parts.Part;
            public class Shop extends Part {
                static final int LIMIT = Integer.parseInt("40");
                static final IntSupplier SUPPLIER = new IntSupplier() { public int getAsInt() { return 7; } };
                private final int[] stock = {1, 2, 3};
                private final long started = System.nanoTime();
                public int total() { return Part.price(5) + LIMIT; }
                public int odd() { return $Odd$Name.one() + $Odd$Name.Inner.two(); }
                public int rest() { return SUPPLIER.getAsInt() + stock[2] + (started == 0 ? 100 : 0); }
                static class Tag extends Label { Tag(String text) { super(text, 3); } }
            }""", """
            package shop;
            public interface Defaults {
                java.util.List<String> NAMES = java.util.List.of("a", "b");
                static String test() { return String.join("+", NAMES); }
            }""");
    private final CompileService compiler = new CompileService();
    private final SourcePatcher patcher = new SourcePatcher(compiler);

    private Decompilation source(String className) {
        return new DecompileService().decompile(workspace, className, "vineflower", Work.NONE);
    }

    private static String replace(String text, String from, String to) {
        assertTrue(text.contains(from), "Expected '" + from + "' in:\n" + text);
        return text.replace(from, to);
    }

    private Object run(String method) throws Exception {
        return WorkspaceLoaderForTests.run(workspace, SHOP, method);
    }

    private void applied(SourcePatcher.Result result) {
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertFalse(result.whole());
        result.apply(workspace, "edit");
    }

    /** A program with several packages, among them one whose module does not export anything. */
    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void otherPackagesAreFound(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        workspace.edit("add a module", edit -> edit.putClass(dev.deadbean.asm.Assembler.assemble("module shop {\n    requires java.base\n}", null, workspace.hierarchy(), false).bytes()));
        Decompilation source = source(SHOP);
        applied(patcher.patch(workspace, source, replace(source.text(), "Part.price(5)", "Part.price(6)"), Work.NONE));
        assertEquals(58, run("total"), "The limit is read from its field and not copied from the emptied source");
        assertEquals(10, run("rest"));
    }

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void mistakesOutsideMethodsDoNotMatterEither(CompileService.Engine engine) throws Exception {
        compiler.setEngine(engine);
        Decompilation good = source(SHOP);
        String broken = replace(good.text(), "return 7;", "return \"7\";");
        broken = replace(broken, "{1, 2, 3}", "{1, \"2\", 3}");
        broken = replace(broken, "super(text, 3);", "super(this, text, 3);");
        broken = replace(broken, "import shop.parts.Part;", "import shop.parts.Part;\nimport shop.parts.Part.Label;\nimport no.such.Thing;\nimport shop..parts.Other;");
        Decompilation source = new Decompilation("vineflower", SHOP, broken, List.of(), List.of(), 0);
        applied(patcher.patch(workspace, source, replace(broken, "Part.price(5)", "Part.price(7)"), Work.NONE));
        assertEquals(61, run("total"));
        assertEquals(10, run("rest"));

        SourcePatcher.Result wrong = patcher.patch(workspace, source, replace(broken, "Part.price(5)", "Part.cost(7)"), Work.NONE);
        List<Diagnostic> errors = wrong.diagnostics().stream().filter(Diagnostic::isError).toList();
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(errors.get(0).message().contains("cost"), "Only the mistake in the edited part is of interest");
    }

    @Test
    void whatTheEditNeedsHasToCompile() {
        Decompilation good = source(SHOP);
        String broken = replace(good.text(), "return 7;", "return \"7\";");
        Decompilation source = new Decompilation("vineflower", SHOP, broken, List.of(), List.of(), 0);
        // All static fields are set by the same piece of code.
        assertFalse(patcher.patch(workspace, source, replace(broken, "Integer.parseInt(\"40\")", "Integer.parseInt(\"41\")"), Work.NONE).ok());
        // An import the user wrote is not left out silently.
        assertFalse(patcher.patch(workspace, good, replace(replace(good.text(), "Part.price(5)", "Part.price(8)"), "import shop.parts.Part;", "import shop.parts.Part;\nimport no.such.Thing;"), Work.NONE).ok());
    }

    @Test
    void constantsOfInterfacesCanBeEdited() throws Exception {
        Decompilation source = source("shop/Defaults");
        applied(patcher.patch(workspace, source, replace(source.text(), "\"b\"", "\"c\""), Work.NONE));
        assertEquals("a+c", WorkspaceLoaderForTests.run(workspace, "shop/Defaults", "test"));
    }

    @Test
    void namesWithDollarSignsStayWhole() throws Exception {
        Decompilation source = source(SHOP);
        String text = source.text();
        assertTrue(text.contains("import shop.parts.$Odd$Name;") && text.contains("$Odd$Name.one()"), text);
        for (Symbol symbol : source.symbols()) {
            if (symbol.kind() == Symbol.Kind.CLASS && symbol.owner().equals("shop/parts/$Odd$Name")) {
                assertTrue(text.substring(symbol.start(), symbol.end()).endsWith("$Odd$Name"), text.substring(symbol.start(), symbol.end()));
            }
            if (symbol.kind() == Symbol.Kind.METHOD && symbol.name().equals("one")) {
                assertEquals("one", text.substring(symbol.start(), symbol.end()), "Everything behind a corrected name has moved");
            }
        }
        applied(patcher.patch(workspace, source, replace(text, "$Odd$Name.one()", "$Odd$Name.one() * 10"), Work.NONE));
        assertEquals(12, run("odd"));
    }
}
