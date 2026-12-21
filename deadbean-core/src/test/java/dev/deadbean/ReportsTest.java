package dev.deadbean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.SourceExporter;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.query.BeanQuery;
import dev.deadbean.query.QueryException;
import dev.deadbean.search.SearchService;
import dev.deadbean.support.Sources;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportsTest {
    private static final Workspace WORKSPACE = Sources.compile("""
            package a;
            public abstract class Shape implements Comparable<Shape> {
                protected static final int SIDES = 4;
                public abstract double area();
                public int compareTo(Shape other) { return Double.compare(area(), other.area()); }
                static String version() { return System.getProperty("java.version") + System.getProperty("nothing"); }
                static void fail() { inner(); }
                static void inner() { throw new IllegalStateException("too bad"); }
            }
            """, "package a; public final class Square extends Shape { public double area() { return 2; } }");

    @Test
    void outlineShowsWhatCanBeUsed() {
        String text = Reports.outline(WORKSPACE.find("a/Shape").entry());
        for (String line : List.of("public abstract class a.Shape implements Comparable", "Java 17, from Shape.java", "protected static final int SIDES", "public abstract double area()", "public int compareTo(a.Shape)  // ")) {
            assertTrue(text.contains(line), text);
        }
    }

    @Test
    void hierarchyGoesBothWays() {
        String text = Reports.hierarchy(WORKSPACE, WORKSPACE.find("a/Shape").entry());
        assertTrue(text.startsWith("java.lang.Object\n  a.Shape   <-- this one\n    a.Square\n"), text);
        assertTrue(text.contains("Implements: java.lang.Comparable"), text);
        String overrides = Reports.overrides(WORKSPACE, WORKSPACE.find("a/Shape").entry(), WORKSPACE.find("a/Shape").entry().info().method("area", null));
        assertEquals("Overrides nothing\nOverridden in a.Square\n", overrides);
    }

    @Test
    void hitsAreGroupedByClass() {
        var results = SearchService.references(WORKSPACE, text -> text.endsWith("Shape.area"), SearchService.Scope.ALL, 10, Work.NONE);
        assertEquals("2 matches\na.Shape\n  compareTo(a.Shape)  line 5  call  a.Shape.area() : double\n  compareTo(a.Shape)  line 5  call  a.Shape.area() : double\n", Reports.hits(results));
        assertEquals("1 match\na.Square\n  method  area() : double\n", Reports.hits(BeanQuery.parse("methods where class = 'a.Square' and name = area").run(WORKSPACE, SearchService.Scope.ALL, 9, Work.NONE)));
        assertEquals("1 match\na.Shape  class\n", Reports.hits(BeanQuery.parse("classes where is abstract").run(WORKSPACE, SearchService.Scope.ALL, 9, Work.NONE)));
        assertEquals("Nothing found.\n", Reports.hits(new SearchService.Results(List.of(), 0)));
    }

    @Test
    void problemsPointAtTheirPlace() {
        String text = Reports.diagnostics(List.of(new Diagnostic(Diagnostic.Severity.WARNING, 1, 1, 1, "odd", null), new Diagnostic(Diagnostic.Severity.ERROR, 2, 6, 1, "wrong", "fix it")), "one\n\tab = c;\n");
        assertEquals("line 2:6: wrong (fix it)\n    \tab = c;\n    \t    ^\nline 1:1: warning: odd\n    one\n    ^\n", text);
        QueryException problem = assertThrows(QueryException.class, () -> BeanQuery.parse("classes whre x"));
        assertTrue(Reports.queryError("classes whre x", problem).endsWith("\n    classes whre x\n            ^\n"), Reports.queryError("classes whre x", problem));
    }

    @Test
    void emulatedCallsAreExplained() {
        Emulator emulator = new Emulator(WORKSPACE, Emulator.Limits.DEFAULT);
        assertTrue(Reports.outcome(emulator.call("a/Shape", "version", "()Ljava/lang/String;", null, List.of()), "()Ljava/lang/String;", 100).startsWith("It returned \"21.0.1null\"\n"));
        assertTrue(Reports.outcome(emulator.call("a/Shape", "fail", "()V", null, List.of()), "()V", 100).startsWith("It threw java.lang.IllegalStateException: too bad (in a.Shape.inner, line 8)\n"));
        // Results that are written into programs must not depend on a computer that does not exist.
        emulator.setImaginaryComputer(false);
        assertEquals("nullnull", emulator.call("a/Shape", "version", "()Ljava/lang/String;", null, List.of()).value());
    }

    @Test
    void numbersCanBeWrittenInSeveralWays() {
        for (String text : List.of("255", "0xFF", "255.0", "2_5_5", "200..300", "-1..0x100")) {
            assertTrue(SearchService.numberFilter(text).test(255), text);
        }
        assertTrue(SearchService.numberFilter("0xFFFFFFFF").test(-1));
        assertTrue(SearchService.numberFilter("0xCAFEBABEL").test(0xCAFEBABEL));
        assertTrue(SearchService.numberFilter("1.5f").test(1.5));
        Predicate<Number> range = SearchService.numberFilter("1..2");
        assertFalse(range.test(3));
        assertThrows(IllegalArgumentException.class, () -> SearchService.numberFilter("many"));
    }

    @Test
    void sourcesStayInTheirFolder(@TempDir Path folder) throws Exception {
        Workspace workspace = Sources.compile(61, Map.of("res/a.txt", "x", "../../escaped.txt", "bad"), "package s; public class One { class Two { } }");
        Path target = folder.resolve("deep/target");
        SourceExporter.Result result = SourceExporter.export(new DecompileService(), workspace, target, DecompileService.AUTO, Work.NONE);
        assertEquals(1, result.files());
        assertTrue(Files.readString(target.resolve("s/One.java")).contains("class Two"));
        assertEquals("x", Files.readString(target.resolve("res/a.txt")));
        assertFalse(Files.exists(folder.resolve("escaped.txt")));
        assertTrue(result.problems().get(0).contains("escaped.txt"), result.problems()::toString);
        assertTrue(SourceExporter.export(new DecompileService(), workspace, folder.resolve("all.zip"), "cfr", Work.NONE).problems().isEmpty());
        assertTrue(Files.size(folder.resolve("all.zip")) > 100);
    }
}
