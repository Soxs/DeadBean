package dev.deadbean.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.deadbean.support.Sources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LookupTest {
    private static final Workspace WORKSPACE = Sources.compile("""
            package a.b;
            import java.util.*;
            public class Main {
                int count;
                String text() { return ""; }
                Main(int n) { }
                static int run(int n, String[] names) { return n; }
                static int run(List<String> names, Map.Entry<String, int[]> entry) { return 0; }
                static class Inner { void go(Inner other) { } interface Deep { } }
                static class Base<T> { T get() { return null; } }
                static class Sub extends Base<String> { @Override String get() { return ""; } }
                int same; int same() { return same; }
            }
            """, "package c; public class Twin { }", "package d; public class Twin { }");

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "a.b.Main                              |                       | a.b.Main",
            "a/b/Main                              |                       | a.b.Main",
            "La/b/Main;                            |                       | a.b.Main",
            "Main                                  |                       | a.b.Main",
            "a.b.Main.Inner                        |                       | a.b.Main$Inner",
            "a.b.Main.Inner.Deep                   |                       | a.b.Main$Inner$Deep",
            "Inner                                 |                       | a.b.Main$Inner",
            "Main                                  | count                 | a.b.Main.count",
            "Main                                  | text                  | a.b.Main.text()",
            "Main                                  | run(int, String[])    | a.b.Main.run(int, String[])",
            "Main                                  | run(int n, String... names) | a.b.Main.run(int, String[])",
            "Main                                  | run(I[Ljava/lang/String;)I  | a.b.Main.run(int, String[])",
            "Main                                  | run(java.util.List<String>, java.util.Map.Entry<String, int[]>) | a.b.Main.run(java.util.List, java.util.Map$Entry)",
            "Main                                  | Main(int)             | a.b.Main.<init>(int)",
            "Main                                  | <init>                | a.b.Main.<init>(int)",
            "Main                                  | same : int            | a.b.Main.same",
            "Main                                  | same()                | a.b.Main.same()",
            "a.b.Main.text()                       |                       | a.b.Main.text()",
            "a.b.Main.text() : java.lang.String    |                       | a.b.Main.text()",
            "a.b.Main.run(I[Ljava/lang/String;)I   |                       | a.b.Main.run(int, String[])",
            "a.b.Main#count                        |                       | a.b.Main.count",
            "Main.count                            |                       | a.b.Main.count",
            "a.b.Main$Inner.go(a.b.Main$Inner)     |                       | a.b.Main$Inner.go(a.b.Main$Inner)",
            "Main$Inner                            | go(Inner)             | a.b.Main$Inner.go(a.b.Main$Inner)",
            "Main$Sub                              | get                   | a.b.Main$Sub.get()",
            "java.lang.String                      | isEmpty               | java.lang.String.isEmpty()",
    })
    void namesAreUnderstoodAsPeopleWriteThem(String type, String member, String expected) {
        assertEquals(expected, Lookup.find(WORKSPACE, type, member).toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Twin          |            | 2 classes are called Twin: c.Twin, d.Twin",
            "a.b.Mian      |            | did you mean a.b.Main?",
            "Mian          |            | did you mean a.b.Main?",
            "Main          | cuont      | did you mean count?",
            "Main          | run        | Several members of a.b.Main match run",
            "Main          | run(long)  | but run(I[Ljava/lang/String;)I, run(Ljava/util/List;Ljava/util/Map$Entry;)I",
            "Main          | same       | same()I, same : int",
            "no.such.Thing |            | There is no class no.such.Thing in app.jar",
    })
    void mistakesAreExplained(String type, String member, String expected) {
        String message = assertThrows(IllegalArgumentException.class, () -> Lookup.find(WORKSPACE, type, member)).getMessage();
        assertTrue(message.contains(expected), message);
    }

    @Test
    void methodsWinWhereOnlyMethodsMakeSense() {
        assertEquals("a.b.Main.same()", Lookup.findMethod(WORKSPACE, "Main", "same").toString());
        assertThrows(IllegalArgumentException.class, () -> Lookup.findMethod(WORKSPACE, "Main", "count"));
        assertThrows(IllegalArgumentException.class, () -> Lookup.findMethod(WORKSPACE, "Main", null));
    }

    @Test
    void platformClassesCannotBeChanged() {
        Lookup.Target string = Lookup.type(WORKSPACE, "java.lang.String");
        assertNull(string.container());
        assertFalse(string.isEditable());
        assertThrows(IllegalArgumentException.class, string::requireEditable);
        assertTrue(Lookup.type(WORKSPACE, "Main").isEditable());
    }

    @Test
    void theOriginalStaysAvailable() {
        Workspace workspace = Sources.compile("package o; public class A { int x; }", "package o; public class B { }");
        ClassEntry before = workspace.find("o/A").entry();
        workspace.edit("change", edit -> {
            edit.remove(workspace.primary(), "o/B.class");
            edit.put(workspace.primary(), new FileEntry("new.txt", new byte[] {1}));
            edit.putClass(dev.deadbean.asm.Assembler.assemble("public int y", before.node(), workspace.hierarchy(), false).bytes());
        });
        Workspace original = workspace.original();
        assertEquals(before, original.find("o/A").entry());
        assertTrue(original.find("o/B") != null);
        assertNull(original.primary().entry("new.txt"));
        assertNull(workspace.find("o/B"));
    }
}
