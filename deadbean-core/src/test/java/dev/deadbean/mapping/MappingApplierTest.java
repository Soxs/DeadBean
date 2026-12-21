package dev.deadbean.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import dev.deadbean.support.Sources;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;

class MappingApplierTest {
    private static final String[] PROGRAM = {
            "package p; public interface a { int a(int x); default int b() { return a(1); } }",
            "package p; public abstract class b implements Runnable { protected int f = 3; public int a(int x) { return x + f; } public void run() { f++; } }",
            // Inherits a(int) from both b and the interface, without declaring it.
            "package p; public class c extends b implements a { }",
            "package p; @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) public @interface d { String v(); Class<?> t(); }",
            "package p; public record e(int x, String y) { }",
            "package p; public enum g { ONE, TWO }",
            """
            package p;
            @d(v = "p.c", t = c.class)
            public class h {
                static class i { int k = 5; }
                public static String test() throws Exception {
                    c c = new c();
                    a lambda = x -> x * 10;
                    a reference = c::a;
                    c.run();
                    Object made = Class.forName("p.c").getDeclaredConstructor().newInstance();
                    e e = new e(7, "why");
                    d d = h.class.getAnnotation(d.class);
                    return c.a(1) + "," + lambda.b() + "," + reference.a(2) + "," + (made instanceof b) + "," + e.x() + e.y()
                            + "," + g.valueOf("TWO") + "," + d.t().getSimpleName().length() + "," + new i().k + "," + c.f;
                }
            }
            """};

    private final Workspace workspace = Sources.compile(61, Map.of(
            "META-INF/services/p.a", "# providers\np.c\n",
            "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: p.h\r\n\r\n",
            "plugin.yml", "main: p.h\nother: p.hello\npath: p/c.class\n"), PROGRAM);

    private MappingApplier.Result rename(Mappings mappings) {
        return MappingApplier.apply(workspace, mappings, "Rename", MappingApplier.Options.DEFAULT, Work.NONE);
    }

    private String text(String path) {
        return ((FileEntry) workspace.primary().entry(path)).text();
    }

    @Test
    void theProgramStillWorksAfterRenamingEverything() throws Exception {
        String before = (String) WorkspaceLoaderForTests.run(workspace, "p/h", "test");
        Mappings mappings = new Mappings()
                .renameClass("p.a", "app.Transform").renameClass("p.b", "app.Base").renameClass("p.c", "app.Worker!".replace("!", ""))
                .renameClass("p.d", "app.Info").renameClass("p.e", "app.Point").renameClass("p.g", "app.Number").renameClass("p.h", "app.Main")
                .mapMethod("p/a", "a", "(I)I", "apply").mapMethod("p/a", "b", "()I", "applyToOne").mapField("p/b", "f", "I", "offset")
                .mapMethod("p/d", "v", "()Ljava/lang/String;", "label").mapMethod("p/d", "t", "()Ljava/lang/Class;", "type")
                .mapField("p/e", "x", "I", "width").mapField("p/g", "ONE", "Lp/g;", "FIRST").mapField("p/h$i", "k", "I", "size");
        MappingApplier.Result result = rename(mappings);
        assertEquals("[]", result.warnings().toString());
        // Only the length of the annotated class's simple name differs: "c" became "Worker".
        assertEquals(before.replace(",1,5,", ",6,5,"), WorkspaceLoaderForTests.run(workspace, "app/Main", "test"));
        assertNull(workspace.find("p/a"));
        assertNotNull(workspace.find("app/Main$i"), "Nested classes follow their outer class");
        assertNotNull(workspace.find("app/Base").entry().info().method("apply", "(I)I"), "The implementation is renamed with the interface");
        assertNotNull(workspace.find("app/Point").entry().info().method("width", "()I"), "Record accessors follow their field");
    }

    @Test
    void resourcesFollow() {
        rename(new Mappings().renameClass("p.a", "app.Transform").renameClass("p.c", "app.Worker").renameClass("p.h", "app.Main"));
        assertEquals("# providers\napp.Worker\n", text("META-INF/services/app.Transform"));
        assertNull(workspace.primary().entry("META-INF/services/p.a"));
        assertEquals("main: app.Main\nother: p.hello\npath: app/Worker.class\n", text("plugin.yml"));
        assertTrue(text("META-INF/MANIFEST.MF").contains("Main-Class: app.Main"));
    }

    @Test
    void textsThatNameAClassFollow() throws Exception {
        Workspace program = Sources.compile(61, Map.of(), "package q; public class a { public static String test() { return \"q.a q/a.class\" + String.join(\" \", list()); }"
                + " static String[] list() { return new String[] {\"q.a\", \"q/a\", \"/q/a.class\", \"a.class\", \"b.class\", \"a\", \"q.a.x\", \"./q/a\"}; } }");
        MappingApplier.apply(program, new Mappings().renameClass("q.a", "q.Main"), "Rename", MappingApplier.Options.DEFAULT, Work.NONE);
        assertEquals("q.a q/a.classq.Main q/Main /q/Main.class Main.class b.class a q.a.x ./q/a", WorkspaceLoaderForTests.run(program, "q/Main", "test"));
    }

    @Test
    void libraryMethodsKeepTheirNames() {
        MappingApplier.Result result = rename(new Mappings().mapMethod("p/b", "run", "()V", "go"));
        assertEquals(0, result.classesChanged());
        assertTrue(result.warnings().get(0).contains("implements java.lang.Runnable.run from a library"), result.warnings().toString());
    }

    @Test
    void collisionsAreRefused() {
        MappingApplier.Result result = rename(new Mappings().renameClass("p.a", "p.b").mapMethod("p/a", "b", "()I", "x y"));
        assertEquals(0, result.classesChanged());
        assertEquals(2, result.warnings().size(), result.warnings().toString());
        assertTrue(result.warnings().get(0).contains("already a class p.b"));
    }

    /** Each of these would load without complaint, and then do something else. */
    @Test
    void newNamesNeverHideOrOverrideAnythingElse() throws Exception {
        Workspace family = Sources.compile(61, Map.of(),
                "package h; public interface Top { default int t() { return 1000; } }",
                "package h; public class A { protected int a = 1; private int p = 3; int b() { return 5 * p; } int m() { return 100; } }",
                "package h; public class B extends A implements Top { protected int c = 2; private int q = 4; int d() { return a * 10 + c + b() + q; }"
                        + " public static int test() { B b = new B(); return b.d() + b.t() + b.m() + b.a; } }");
        Object before = WorkspaceLoaderForTests.run(family, "h/B", "test");
        MappingApplier.Result result = MappingApplier.apply(family, new Mappings()
                .mapField("h/A", "a", "I", "same").mapField("h/B", "c", "I", "same")
                .mapMethod("h/A", "b", "()I", "run").mapMethod("h/B", "d", "()I", "run")
                .mapMethod("h/A", "m", "()I", "t")
                .mapField("h/A", "p", "I", "own").mapField("h/B", "q", "I", "own"), "Rename", MappingApplier.Options.DEFAULT, Work.NONE);
        assertEquals(before, WorkspaceLoaderForTests.run(family, "h/B", "test"));
        assertEquals(3, result.warnings().size(), result.warnings()::toString);
        assertTrue(result.warnings().contains("h.B.c keeps its name, because as same it would hide h.A.a"), result.warnings()::toString);
        assertTrue(result.warnings().contains("h.B.d keeps its name, because as run it would override h.A.b"), result.warnings()::toString);
        assertNotNull(family.find("h/B").entry().info().field("own", "I"), "private fields are nobody else's business");
    }

    @Test
    void whatTheJvmLooksForKeepsItsName() throws Exception {
        MappingApplier.Result result = rename(new Mappings().mapMethod("p/g", "values", "()[Lp/g;", "all"));
        assertTrue(result.warnings().get(0).contains("The JVM looks for p.g.values"), result.warnings()::toString);
        assertEquals(1, rename(new Mappings().mapMethod("p/a", "b", "()I", "hashCode")).warnings().size(), "it would override Object.hashCode");
    }

    @Test
    void namesCanBeSwapped() throws Exception {
        rename(new Mappings().renameClass("p.b", "p.g").renameClass("p.g", "p.b"));
        assertEquals("enum", workspace.find("p/b").entry().info().kind());
        assertNotNull(WorkspaceLoaderForTests.run(workspace, "p/h", "test"));
    }

    @Test
    void oneUndoTakesEverythingBack() throws Exception {
        Object before = WorkspaceLoaderForTests.run(workspace, "p/h", "test");
        workspace.notes().put("p/b.a(I)I", "adds the offset");
        rename(new Mappings().renameClass("p.b", "app.Base").mapMethod("p/b", "a", "(I)I", "apply"));
        assertEquals("adds the offset", workspace.notes().get("app/Base.apply(I)I"));
        workspace.undo();
        assertEquals(before, WorkspaceLoaderForTests.run(workspace, "p/h", "test"));
        assertFalse(workspace.isModified());
    }

    @Test
    void untouchedClassesKeepTheirExactBytes() {
        byte[] before = workspace.find("p/g").entry().bytes();
        rename(new Mappings().renameClass("p.e", "app.Point"));
        assertTrue(before == workspace.find("p/g").entry().bytes());
    }
}
