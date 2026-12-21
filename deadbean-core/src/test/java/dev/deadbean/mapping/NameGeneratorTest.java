package dev.deadbean.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.deadbean.support.Sources;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;

class NameGeneratorTest {
    private final Workspace workspace = Sources.compile(
            "package x; public class a { private int a; private String b; public a(int i, String s) { a = i; b = s; } public String a() { return b; }"
                    + " public String toString() { return \"Account{id=\" + a + \", owner=\" + b + \"}\"; } }",
            "package x; public enum b { A, B; public static final b C = A; }",
            "package x; public class c extends RuntimeException { }",
            "package x; public interface d { int a(int v); }",
            "package x; public class e implements d { public int a(int v) { return v + 1; } }",
            "package x; public class Readable { int count; public static String test() { d d = new e(); return d.a(4) + new a(3, \"me\").toString() + new a(1, \"z\").a(); } }");

    @Test
    void realNamesAreRecoveredAndTheRestIsDescriptive() throws Exception {
        String before = (String) WorkspaceLoaderForTests.run(workspace, "x/Readable", "test");
        NameGenerator.Proposal proposal = NameGenerator.propose(workspace, NameGenerator.Options.DEFAULT, Work.NONE);
        Mappings names = proposal.mappings();
        assertEquals("x/Account", names.mapClass("x/a"));
        assertEquals("id", names.field("x/a", "a", "I"));
        assertEquals("owner", names.field("x/a", "b", "Ljava/lang/String;"));
        assertEquals("getOwner", names.method("x/a", "a", "()Ljava/lang/String;"));
        assertEquals("x/Enum1", names.mapClass("x/b"));
        assertEquals("x/Exception1", names.mapClass("x/c"));
        assertEquals("x/Interface1", names.mapClass("x/d"));
        assertEquals("x/Readable", names.mapClass("x/Readable"), "Readable names stay");
        assertEquals(names.method("x/d", "a", "(I)I"), names.method("x/e", "a", "(I)I"), "Overrides share a name");
        assertTrue(proposal.recovered().stream().anyMatch(s -> s.to().equals("owner") && s.reason().equals("toString text")), proposal.recovered().toString());

        MappingApplier.Result result = MappingApplier.apply(workspace, names, "Auto rename", MappingApplier.Options.DEFAULT, Work.NONE);
        assertEquals("[]", result.warnings().toString());
        assertEquals(before, WorkspaceLoaderForTests.run(workspace, "x/Readable", "test"));
        assertNotNull(workspace.find("x/Account"));
        assertTrue(NameGenerator.propose(workspace, NameGenerator.Options.DEFAULT, Work.NONE).mappings().isEmpty(), "A second run has nothing left to do");
    }

    @Test
    void enumConstantsGetTheirNamesBack() {
        Workspace renamed = Sources.compile("package x; public enum Color { RED, GREEN }");
        MappingApplier.apply(renamed, new Mappings().mapField("x/Color", "RED", "Lx/Color;", "a").mapField("x/Color", "GREEN", "Lx/Color;", "b"),
                "obfuscate", MappingApplier.Options.DEFAULT, Work.NONE);
        Mappings names = NameGenerator.propose(renamed, NameGenerator.Options.DEFAULT, Work.NONE).mappings();
        assertEquals("RED", names.field("x/Color", "a", "Lx/Color;"));
        assertEquals("GREEN", names.field("x/Color", "b", "Lx/Color;"));
    }

    @Test
    void obfuscatedNamesAreRecognized() {
        for (String bad : new String[] {"a", "Ab", "IlIIlIl", "O0O0O", "do", "ａｂｃ", "aaaaaa"}) {
            assertTrue(NameGenerator.isObfuscated(bad), bad);
        }
        for (String good : new String[] {"Main", "get", "User", "count", "toString"}) {
            assertFalse(NameGenerator.isObfuscated(good), good);
        }
    }
}
