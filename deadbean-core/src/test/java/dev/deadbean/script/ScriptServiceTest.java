package dev.deadbean.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import dev.deadbean.DeadBean;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.support.Sources;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScriptServiceTest {
    @TempDir
    Path folder;
    private DeadBean app;
    private final Workspace workspace = Sources.compile("package p; public class One { }", "package p; public class Two { }");

    @BeforeEach
    void start() {
        app = new DeadBean(folder);
    }

    @AfterEach
    void stop() {
        app.close();
    }

    private ScriptService.Result run(String source, String... arguments) {
        return app.scripts().run(source, workspace, List.of(arguments), Work.NONE);
    }

    private static String place(ScriptService.Result result) {
        assertFalse(result.ok());
        Diagnostic problem = result.diagnostics().stream().filter(Diagnostic::isError).findFirst().orElseThrow();
        return problem.line() + ":" + problem.column();
    }

    @Test
    void statementsRunWithTheirArguments() {
        ScriptService.Result result = run("import java.math.BigInteger;\nfor (ClassEntry entry : ctx.workspace().classes(false)) {\n    ctx.print(entry.name() + new BigInteger(ctx.arguments().get(0)));\n}", "7");
        assertEquals(List.of("p/One7", "p/Two7"), result.output(), result::describe);
    }

    /** With the same imports as plain statements, whether there is a package or not. */
    @Test
    void wholeClassesRun() {
        String type = "public class Lister {\n    public static void run(ScriptContext ctx) {\n        ctx.print(names(ctx));\n    }\n\n"
                + "    private static List<String> names(ScriptContext ctx) {\n        return ctx.workspace().classes(false).stream().map(ClassEntry::name).toList();\n    }\n}\n";
        assertEquals(List.of("[p/One, p/Two]"), run(type).output(), () -> run(type).describe());
        assertEquals(List.of("[p/One, p/Two]"), run("// a comment\npackage tools;\n\nimport java.util.List;\n\n" + type).output());
    }

    @Test
    void mistakesAreReportedWhereTheyAre() {
        assertEquals("1:1", place(run("oops();")));
        assertEquals("3:5", place(run("\nimport java.util.List;\n    oops();")));
        String type = "public class Some { static void run(ScriptContext ctx) { oops(); } }";
        assertEquals("1:" + (type.indexOf("oops") + 1), place(run(type)));
        assertEquals("2:" + (type.indexOf("oops") + 1), place(run("package a;\n" + type)));
        ScriptService.Result failed = run("ctx.print(1);\nthrow new IllegalStateException(\"no\");");
        assertTrue(failed.describe().contains("The script failed: java.lang.IllegalStateException: no\n    at line 2"), failed::describe);
    }
}
