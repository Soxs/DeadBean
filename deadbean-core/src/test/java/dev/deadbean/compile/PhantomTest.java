package dev.deadbean.compile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Code must stay editable when the libraries it was written against are gone. */
class PhantomTest {
    private static final String LIBRARY = """
            package lib;
            public abstract class Plugin<T> {
                public static int count;
                protected T value;
                public Plugin(String name) {}
                public void start() throws lib.Trouble {}
                public Level level() { return Level.HIGH; }
                public interface Hook { void fire(int code); }
                public enum Level { LOW, HIGH }
                public void hook(Hook hook) {}
            }
            """;
    private static final String TROUBLE = "package lib; public class Trouble extends Exception { public Trouble(String s) { super(s); } }";
    private static final String MARK = "package lib; @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) public @interface Mark { String name(); int[] codes(); }";
    private static final String USER = """
            package app;
            import lib.*;
            @Mark(name = "x", codes = {1, 2})
            public class Main extends Plugin<String> {
                public Main() { super("main"); }
                @Override public void start() throws Trouble {
                    hook(code -> System.out.println(code + count));
                    if (value == null) throw new Trouble("no value");
                }
                public int rank() {
                    switch (level()) { case LOW: return 1; default: return 2; }
                }
                public String safe() {
                    try { start(); return "ok"; } catch (Trouble e) { return e.getMessage(); }
                }
            }
            """;

    @ParameterizedTest
    @EnumSource(value = CompileService.Engine.class, names = {"JAVAC", "ECJ"})
    void editsCompileWithoutTheLibrary(CompileService.Engine engine) {
        CompileService compiler = new CompileService();
        compiler.setEngine(engine);
        CompileService.Output full = compiler.compile(Map.of("lib/Plugin", LIBRARY, "lib/Trouble", TROUBLE, "lib/Mark", MARK, "app/Main", USER),
                TestClasses.of(PhantomTest.class), 52, Work.NONE);
        assertTrue(full.ok(), () -> full.diagnostics().toString());

        // Keep only the application's own classes, as if the library had not been shipped.
        Workspace workspace = new Workspace(new Container("app", "app.jar", Container.Role.PRIMARY, null, null,
                full.classes().entrySet().stream().filter(e -> e.getKey().startsWith("app/")).map(e -> ClassEntry.of(e.getValue())).toList(),
                java.util.List.of()), java.util.List.of());
        Decompilation source = new DecompileService().decompile(workspace, "app/Main", "vineflower", Work.NONE);
        String edited = source.text().replace("return 1;", "return 100;").replace("\"no value\"", "\"missing\"");
        assertFalse(edited.equals(source.text()));

        SourcePatcher.Result result = new SourcePatcher(compiler).patch(workspace, source, edited, Work.NONE);
        assertTrue(result.ok(), () -> result.diagnostics() + "\n" + edited);
        assertTrue(result.classes().containsKey("app/Main"));
        assertEquals(52, ClassEntry.of(result.classes().get("app/Main")).info().major());
        assertTrue(result.classes().keySet().stream().noneMatch(name -> name.startsWith("lib/")), "Stand-ins must not leak into the result");
    }
}
