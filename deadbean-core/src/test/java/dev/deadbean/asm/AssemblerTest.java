package dev.deadbean.asm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.module.ModuleDescriptor;
import java.util.List;
import java.util.Set;

import dev.deadbean.samples.Counter;
import dev.deadbean.support.Sources;
import dev.deadbean.support.TestClasses;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.objectweb.asm.tree.ClassNode;

/** What people write, as opposed to what the disassembler prints. */
class AssemblerTest {
    private static final Workspace EMPTY = TestClasses.of(Counter.class);

    private static Object run(String source, String method, Object... arguments) throws Exception {
        Assembler.Result result = Assembler.assemble(source, null, EMPTY.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        ClassEntry entry = ClassEntry.of(result.bytes());
        Workspace workspace = new Workspace(new Container("t", "t", Container.Role.PRIMARY, null, null, List.of(entry), List.of()), List.of());
        return WorkspaceLoaderForTests.run(workspace, entry.name(), method, arguments);
    }

    private static String error(String body) {
        Assembler.Result result = Assembler.assemble("public class t.A {\n public static int f(int n) {\n" + body + "\n }\n}", null, EMPTY.hierarchy(), false);
        assertFalse(result.ok(), "Should have been refused");
        return result.errors().get(0).toString();
    }

    @Test
    void variablesNeedNoDeclaration() throws Exception {
        assertEquals(55, run("""
                public class t.Sum {
                    public static int sum(int n) {
                        push 0
                        istore total
                      next:
                        iload n
                        ifle done
                        iload total
                        iload n
                        iadd
                        istore total
                        iinc n -1
                        goto next
                      done:
                        iload total
                        ireturn
                    }
                }""", "sum", 10));
    }

    @Test
    void jvmNotationIsUnderstoodToo() throws Exception {
        assertEquals("HI5", run("""
                public class t/J {
                    public static up(Ljava/lang/String;I)Ljava/lang/String; {
                        new java/lang/StringBuilder
                        dup
                        invokespecial java/lang/StringBuilder.<init> ()V
                        aload_0
                        invokevirtual java/lang/String.toUpperCase ()Ljava/lang/String;
                        invokevirtual java/lang/StringBuilder.append (Ljava/lang/String;)Ljava/lang/StringBuilder;
                        iload_1
                        invokevirtual java/lang/StringBuilder.append(I)Ljava/lang/StringBuilder;
                        invokevirtual java/lang/StringBuilder.toString ()Ljava/lang/String;
                        areturn
                    }
                }""", "up", "hi", 5));
    }

    @Test
    void handlersSwitchesArraysAndLambdas() throws Exception {
        String source = """
                public class t.M {
                    public static java.lang.String go(int n) {
                        .catch java.lang.ArithmeticException A..B -> H
                        .catch any A..B -> ANY
                      A:
                        push 10
                        iload n
                        idiv
                        tableswitch {
                            case 5 -> FIVE
                            case 10 -> TEN
                            default -> OTHER
                        }
                      B:
                      FIVE:
                        ldc "five"
                        areturn
                      TEN:
                        invokedynamic get() : java.util.function.Supplier {
                            bootstrap LambdaMetafactory.metafactory
                            methodtype () : java.lang.Object
                            handle invokestatic t.M.ten() : java.lang.String
                            methodtype () : java.lang.String
                        }
                        invokeinterface java.util.function.Supplier.get() : java.lang.Object
                        checkcast java.lang.String
                        areturn
                      OTHER:
                        push 3
                        newarray long
                        arraylength
                        invokestatic java.lang.String.valueOf(int) : java.lang.String
                        areturn
                      H:
                        invokevirtual java.lang.ArithmeticException.getMessage() : java.lang.String
                        areturn
                      ANY:
                        athrow
                    }

                    private static java.lang.String ten() {
                        ldc "ten"
                        areturn
                    }
                }""";
        assertEquals("five", run(source, "go", 2));
        assertEquals("ten", run(source, "go", 1));
        assertEquals("3", run(source, "go", 3));
        assertEquals("/ by zero", run(source, "go", 0));
    }

    @Test
    void impossibleNamesCanBeWritten() {
        String source = "public class `a b`.`1`.`if` {\n public static int `x-\\u200B y`;\n public static void `do`() {\n  return\n }\n}";
        Assembler.Result result = Assembler.assemble(source, null, EMPTY.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertEquals("a b/1/if", result.node().name);
        assertEquals("x-\u200B y", result.node().fields.get(0).name);
        String text = Disassembler.disassemble(result.node(), Disassembler.Options.DEFAULT, null).text();
        assertTrue(text.contains("`a b`.`1`.`if`") && text.contains("`x-\\u200B y`"), text);
        assertArrayEquals(result.bytes(), Assembler.assemble(text, null, EMPTY.hierarchy(), false).bytes());
    }

    @Test
    void membersCanBeReplacedOneByOne() {
        ClassNode original = TestClasses.entry(Counter.class).node();
        Assembler.Result result = Assembler.assemble("public int plain() {\n push 3\n ireturn\n}\npublic static int added;", original, EMPTY.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertEquals(List.of("added", "plain()I"), result.changed());
        assertEquals(original.methods.size(), result.node().methods.size());
        assertEquals(original.fields.size() + 1, result.node().fields.size());
    }

    @Test
    void anUnchangedClassKeepsItsMethods() {
        ClassNode original = TestClasses.entry(Counter.class).node();
        String text = Disassembler.disassemble(original, Disassembler.Options.DEFAULT, null).text();
        assertEquals(List.of(), Assembler.assemble(text, original, EMPTY.hierarchy(), false).changed());
    }

    /** Compilers leave out the parameters they added themselves, which shifts all annotations. */
    @Test
    void parameterAnnotationsStayWhereTheyAre() {
        Workspace workspace = Sources.compile("""
                package p;
                import java.lang.annotation.*;
                public class Outer {
                    @Retention(RetentionPolicy.RUNTIME) @interface Seen { }
                    @interface Unseen { }
                    enum Level { LOW(1, "l"); Level(int value, @Seen @Unseen String name) { } }
                    class Inner { Inner(@Seen int value, @Unseen String name) { } }
                    void plain(int a, @Seen int b) { }
                }""");
        for (String name : List.of("p/Outer$Level", "p/Outer$Inner", "p/Outer")) {
            assertNull(RoundTrip.check(workspace.find(name).entry(), workspace.hierarchy()));
        }
        String text = "class p.A {\n    void f(@p.Seen int a, int b) {\n        .annotable visible 1\n        return\n    }\n}";
        Assembler.Result refused = Assembler.assemble(text, null, workspace.hierarchy(), false);
        assertTrue(refused.errors().get(0).toString().contains("leaves room only for the last 1"), refused.errors()::toString);
    }

    @Test
    void modulesCanBeWrittenAndChanged() throws Exception {
        Hierarchy hierarchy = TestClasses.of(Counter.class).hierarchy();
        String text = """
                .version 65
                open module com.example.app {
                    requires mandated java.base "21"
                    requires static transitive java.sql;
                    exports com.example.app to a.b, c.d
                    uses com.example.app.Plugin
                    provides com.example.app.Plugin with com.example.app.First, com.example.app.Second
                }
                """;
        Assembler.Result written = Assembler.assemble(text, null, hierarchy, false);
        assertTrue(written.ok(), () -> written.diagnostics().toString());
        ModuleDescriptor module = ModuleDescriptor.read(new ByteArrayInputStream(written.bytes()));
        assertEquals("com.example.app", module.name());
        assertTrue(module.isOpen());
        assertEquals(Set.of(ModuleDescriptor.Requires.Modifier.STATIC, ModuleDescriptor.Requires.Modifier.TRANSITIVE),
                module.requires().stream().filter(require -> require.name().equals("java.sql")).findFirst().orElseThrow().modifiers());
        assertEquals(Set.of("a.b", "c.d"), module.exports().iterator().next().targets());
        assertEquals(List.of("com.example.app.First", "com.example.app.Second"), module.provides().iterator().next().providers());

        Assembler.Result same = Assembler.assemble(Disassembler.disassemble(written.node(), Disassembler.Options.DEFAULT, null).text(), written.node(), hierarchy, false);
        assertEquals(List.of(), same.changed());
        Assembler.Result changed = Assembler.assemble(text.replace("to a.b, c.d", ""), written.node(), hierarchy, false);
        assertEquals(List.of("(class)"), changed.changed());
        assertFalse(ModuleDescriptor.read(new ByteArrayInputStream(changed.bytes())).exports().iterator().next().isQualified());
        assertTrue(Assembler.assemble("module m {\n    provides a.B\n}", null, hierarchy, false).errors().get(0).toString().contains("Expected 'with'"));
    }

    /** Kotlin uses such names all the time. */
    @Test
    void namesWithHyphensNeedNoQuotes() {
        String text = "public class p.K {\n    public static int get-0d7_KjU(int a) {\n        iload a\n        invokestatic p.K.lambda-0(int) : int\n        ireturn\n    }\n\n"
                + "    static int lambda-0(int a) {\n        iinc a -1\n        iload a\n        ireturn\n    }\n}";
        Assembler.Result result = Assembler.assemble(text, null, TestClasses.of(Counter.class).hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertTrue(Disassembler.disassemble(result.node(), Disassembler.Options.DEFAULT, null).text().contains("invokestatic p.K.lambda-0(int) : int"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
            "invokevirtal a.B.c() : void               | Unknown instruction 'invokevirtal' (did you mean invokevirtual?)",
            "goto nowhere                              | line 3:6: Label nowhere is not defined",
            "bipush 300                                | 300 does not fit in a byte (use push",
            "getstatic java.lang.System.out            | field's type is missing",
            "invokestatic a.B.c(int)                   | return type is missing",
            "invokestatic c(int) : void                | Expected owner.name",
            "ldc null                                  | use aconst_null",
            "newarray java.lang.String                 | use anewarray",
            "iload lost                                | Variable lost is read but never set",
            "checkcast java.util.List<String>          | Bytecode types have no generics",
            "iload n                                   | run past its last instruction",
            "iadd                                      | needs more values on the stack",
            "ldc \"text\"                              | expected I but found",
            ".lien 5                                   | did you mean .line?",
            "iload 'x'                                 | Expected a variable name or slot number",
            "push 99999999999                          | does not fit in an int (add L for a long)",
    })
    void mistakesAreExplained(String line, String expected) {
        boolean needsReturn = line.startsWith("iadd") || line.startsWith("ldc \"");
        String message = error(needsReturn ? line + "\nireturn" : line);
        assertTrue(message.contains(expected), message);
    }

    @Test
    void severalMistakesAreReportedTogether() {
        Assembler.Result result = Assembler.assemble("class A {\n void f() {\n foo\n bar\n return\n }\n int g( {\n }\n}", null, EMPTY.hierarchy(), false);
        assertTrue(result.errors().size() >= 3, result.errors().toString());
        assertEquals(3, result.errors().get(0).line());
        assertEquals(4, result.errors().get(1).line());
    }

    @Test
    void leavingOutDebugInformationIsNotAnEdit() {
        ClassNode original = EMPTY.find("dev/deadbean/samples/Counter").entry().node();
        String compact = Disassembler.disassemble(original, Disassembler.Options.COMPACT, null).text();
        assertFalse(compact.contains(".line"));
        assertFalse(compact.contains("`this`"), "this is an ordinary variable");
        assertEquals(List.of(), Assembler.assemble(compact, original, EMPTY.hierarchy(), false).changed());
        Assembler.Result renamed = Assembler.assemble(compact.replaceFirst("class ", "final class "), original, EMPTY.hierarchy(), false);
        assertEquals(List.of("(class)"), renamed.changed(), () -> renamed.diagnostics().toString());
        assertEquals("dev/deadbean/samples/Counter", Assembler.declaredClass(compact));
        assertEquals(null, Assembler.declaredClass("public int x"));
        assertEquals(null, Assembler.declaredClass("\"unfinished"));
    }

    @Test
    void membersLeftOutOfAWholeClassAreRemoved() {
        Assembler.Result before = Assembler.assemble("public class t.R {\n int a\n int b\n static void c() {\n return\n }\n}", null, EMPTY.hierarchy(), false);
        Assembler.Result after = Assembler.assemble("public class t.R {\n int a\n}", before.node(), EMPTY.hierarchy(), false);
        assertEquals(List.of("b", "c()V"), after.changed());
        assertEquals(1, after.node().fields.size());
        Assembler.Result added = Assembler.assemble("int d", before.node(), EMPTY.hierarchy(), false);
        assertEquals(List.of("d"), added.changed());
        assertEquals(3, added.node().fields.size());
    }
}
