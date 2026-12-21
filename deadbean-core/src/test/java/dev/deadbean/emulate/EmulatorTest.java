package dev.deadbean.emulate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import dev.deadbean.support.Sources;
import dev.deadbean.support.WorkspaceLoaderForTests;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.objectweb.asm.Type;

class EmulatorTest {
    /** Each static method without parameters must give the same answer here and on the real JVM. */
    private static final String PROGRAM = """
            package t;
            import java.util.*;
            import java.util.function.*;
            import java.util.stream.*;
            public class Program {
                static int counter = 40;
                static final Map<String, Integer> CACHE = new HashMap<>();
                static { counter += 2; }
                enum Color { RED("r"), GREEN("g") { String code() { return "G!"; } }; final String c; Color(String c) { this.c = c; } String code() { return c; } }
                record Point(int x, String label, double d) { }
                interface Shape { double area(); default String text() { return "area " + area(); } }
                static class Circle implements Shape { final double r; Circle(double r) { this.r = r; } public double area() { return r * r * 3; } }
                static class Oops extends IllegalStateException { final int code; Oops(String m, int code) { super(m); this.code = code; } }
                static int depth(int n) { return n == 0 ? 0 : 1 + depth(n - 1); }

                static String arithmetic() { int a = 7, b = -3; long c = 1L << 40; double d = 10 / 4.0; float f = 1.5f;
                    return a / b + "," + a % b + "," + (a >>> 1) + "," + (b >>> 28) + "," + (b >> 1) + "," + (c ^ 5) + "," + c % 7 + "," + d + "," + f * 2 + "," + (int) 3.99 + "," + (byte) 200 + "," + (char) 98 + "," + (short) 70000 + "," + (long) 1e30 + "," + (a & b) + "," + (a | b) + "," + ~a; }
                static String compare() { return (1.0 < Double.NaN) + "," + (Double.NaN > 1) + "," + (0.0 == -0.0) + "," + Long.compare(5, 3) + "," + (5L > 3L) + "," + (1f <= 2f); }
                static int statics() { return counter; }
                static String strings() { String s = "Hello"; s += '!'; s += 5; s += true; s += null; s += 2.5f; return s.toUpperCase().replace('L', '_') + s.length() + s.charAt(1) + s.substring(1, 3) + String.join("-", "a", "b"); }
                static int arrays() { int[][] grid = new int[3][4]; grid[1][2] = 5; long[] l = {1, 2, 3}; l[1] += 10; byte[] b = {1, -1}; b[0] += 127; boolean[] z = new boolean[2]; z[1] = true; char[] c = "xyz".toCharArray(); int[] copy = grid[1].clone(); copy[2]++; return grid[1][2] + (int) l[1] + b[0] + (z[1] ? 100 : 0) + c[2] + copy[2] + grid.length; }
                static String xor() { char[] key = {'k', 'e', 'y'}; String s = "secret"; StringBuilder out = new StringBuilder(); for (int i = 0; i < s.length(); i++) out.append((char) (s.charAt(i) ^ key[i % 3])); return out.toString(); }
                static String switches() { StringBuilder s = new StringBuilder(); for (int i = -1; i < 4; i++) { switch (i) { case 0: s.append("zero"); case 1: s.append("one"); break; case 1000: s.append("k"); break; default: s.append('?'); } } for (String w : new String[] {"a", "bb", "zz"}) { s.append(switch (w) { case "a" -> 1; case "bb" -> 2; default -> 3; }); } return s.toString(); }
                static String enums() { return Color.GREEN + Color.valueOf("RED").code() + Color.GREEN.code() + Color.values().length + Color.GREEN.ordinal() + Color.RED.compareTo(Color.GREEN) + switchOn(Color.GREEN); }
                static int switchOn(Color c) { switch (c) { case RED: return 1; case GREEN: return 2; } return 0; }
                static String records() { Point p = new Point(1, "a", 2.5); return p + "," + p.equals(new Point(1, "a", 2.5)) + "," + p.equals(new Point(2, "a", 2.5)) + "," + p.x() + p.label(); }
                static String polymorphism() { Shape s = new Circle(2); Object o = s; return s.text() + (o instanceof Circle) + (o instanceof Runnable) + ((Circle) o).r; }
                static String exceptions() { StringBuilder s = new StringBuilder(); try { throw new Oops("bad", 7); } catch (Oops e) { s.append(e.getMessage()).append(e.code); } finally { s.append("F"); }
                    try { Object o = "x"; Integer i = (Integer) o; } catch (ClassCastException e) { s.append("cce"); } try { int[] a = new int[2]; a[2] = 1; } catch (ArrayIndexOutOfBoundsException e) { s.append(e.getMessage()); }
                    try { s.append(1 / (s.length() - s.length())); } catch (ArithmeticException e) { s.append(e.getMessage()); } try { Integer.parseInt("zz"); } catch (NumberFormatException e) { s.append(e.getMessage()); } try { ((String) null).length(); } catch (NullPointerException e) { s.append("npe"); } return s.toString(); }
                static String lambdas() { int base = 10; Function<Integer, Integer> add = x -> x + base; Supplier<List<String>> make = ArrayList::new; List<String> l = make.get(); l.add("q"); IntBinaryOperator max = Math::max; Function<String, Integer> len = String::length; BiFunction<String, String, Boolean> eq = String::equals; Predicate<String> empty = String::isEmpty;
                    return add.andThen(x -> x * 2).apply(5) + "," + l + "," + max.applyAsInt(3, 9) + "," + len.apply("four") + "," + eq.apply("a", "a") + "," + empty.negate().test("") + "," + ((Supplier<String>) () -> "s" + base).get(); }
                static String collections() { Map<String, Integer> m = new TreeMap<>(); for (String w : "b a c a".split(" ")) m.merge(w, 1, Integer::sum); List<Integer> l = new ArrayList<>(List.of(3, 1, 2)); l.sort((a, b) -> b - a); l.sort(Comparator.reverseOrder()); int sum = 0; for (int i : l) sum += i; CACHE.computeIfAbsent("k", k -> k.length() + 5); return m + "," + l + "," + sum + "," + CACHE; }
                static String streams() { return Stream.of("x", "yy", "zzz").filter(s -> s.length() > 1).map(s -> s + s.length()).collect(Collectors.joining("|")) + IntStream.range(0, 5).map(i -> i * i).sum(); }
                static String longs() { long a = 5; long[] box = new long[1]; box[0] = a++; long b = a--; Long boxed = a; Object o = boxed; double d = 1.5; d *= a; return a + "," + b + "," + box[0] + "," + o + "," + d + "," + (box[0] += 3); }
                static int recursion() { return depth(100); }
                static String base64() { return new String(Base64.getDecoder().decode("aGVsbG8="), java.nio.charset.StandardCharsets.UTF_8); }
                static String crypto() throws Exception { javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding"); javax.crypto.spec.SecretKeySpec k = new javax.crypto.spec.SecretKeySpec("0123456789abcdef".getBytes("UTF-8"), "AES"); c.init(1, k); byte[] e = c.doFinal("hidden".getBytes("UTF-8")); c.init(2, k); return new String(c.doFinal(e), "UTF-8") + e.length; }
                static String digest() throws Exception { byte[] d = java.security.MessageDigest.getInstance("MD5").digest("x".getBytes()); StringBuilder s = new StringBuilder(); for (byte b : d) s.append(Integer.toHexString(b & 0xff | 0x100).substring(1)); return s.toString(); }
                static String stack() { return caller(); }
                static String caller() { StackTraceElement[] t = new Throwable().getStackTrace(); return t[0].getMethodName() + t[1].getMethodName() + t[0].getClassName(); }
                static String threadStack() { StackTraceElement[] t = Thread.currentThread().getStackTrace(); return t[1].getMethodName() + t.getClass().getSimpleName().length(); }
                static String reflectionNames() { return Program.class.getName() + new Circle(1).getClass().getSimpleName() + Color.RED.getDeclaringClass().getName(); }
                static String objects() { Object a = new Object(); Circle c = new Circle(1); return a.equals(a) + "," + c.equals(new Circle(1)) + "," + Objects.equals(c, c) + "," + (c.hashCode() == c.hashCode()) + "," + Objects.requireNonNull(c).r; }
                static String ternaryAndLoops() { int n = 27, steps = 0; while (n != 1) { n = (n & 1) == 0 ? n / 2 : 3 * n + 1; steps++; if (steps > 1000) break; } do { steps--; } while (steps > 100); outer: for (int i = 0; ; i++) { for (int j = 0; j < 3; j++) { if (i * j == 4) break outer; steps += j; } } return "" + steps; }
            }
            """;

    private static final Workspace WORKSPACE = Sources.compile(PROGRAM);

    private static Emulator.Outcome emulate(Workspace workspace, String owner, String name, Object... arguments) {
        var method = workspace.find(owner).entry().info().method(name, null);
        return new Emulator(workspace, Emulator.Limits.DEFAULT).call(owner, name, method.desc(), null, List.of(arguments));
    }

    @TestFactory
    Stream<DynamicTest> agreesWithTheRealJvm() {
        return WORKSPACE.find("t/Program").entry().info().methods().stream()
                .filter(m -> m.isStatic() && m.desc().startsWith("()") && !m.isSynthetic() && !m.name().startsWith("<") && !m.name().equals("caller"))
                .map(m -> DynamicTest.dynamicTest(m.name(), () -> {
                    Object real = WorkspaceLoaderForTests.run(WORKSPACE, "t/Program", m.name());
                    Emulator.Outcome outcome = emulate(WORKSPACE, "t/Program", m.name());
                    assertTrue(outcome.returned(), () -> "problem: " + outcome.problem() + ", exception: " + outcome.exception());
                    assertEquals(real, Values.present(outcome.value(), m.desc()));
                }));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "java.nio.file.Files.delete(java.nio.file.Path.of(\"x\"))              | java.nio.file.Path.of",
            "new java.io.File(\"x\").delete()                                      | java.io.File",
            "Runtime.getRuntime().exec(\"calc\")                                   | java.lang.Runtime.getRuntime",
            "new ProcessBuilder(\"calc\").start()                                  | java.lang.ProcessBuilder",
            "System.exit(3)                                                        | end the program with exit code 3",
            "new Thread(() -> { }).start()                                         | java.lang.Thread",
            "new java.net.URL(\"http://x\").openStream()                           | java.net.URL",
            "Class.forName(\"java.lang.Runtime\")                                  | ClassNotFoundException",
            "String.class.getMethod(\"length\").invoke(\"x\")                      | getMethod",
            "System.load(\"x\")                                                    | java.lang.System.load",
            "ClassLoader.getSystemClassLoader().loadClass(\"x\")                   | java.lang.ClassLoader",
            "java.util.stream.IntStream.range(0, 9).parallel().sum()               | parallel",
            "new java.io.FileOutputStream(\"x\").write(1)                          | java.io.FileOutputStream",
            "new java.io.PrintStream(\"x\").println()                              | java.io.PrintStream",
            "sun.misc.Unsafe.getUnsafe().allocateMemory(1)                         | sun.misc.Unsafe",
            "java.lang.invoke.MethodHandles.lookup().findStatic(System.class, \"gc\", java.lang.invoke.MethodType.methodType(void.class)).invoke() | returned",
    })
    void nothingReachesTheOutsideWorld(String statement, String expected) {
        Workspace workspace;
        try {
            workspace = Sources.compile("package e; public class Evil { public static void run() throws Throwable { " + statement + "; } }");
        } catch (IllegalStateException e) {
            // Unsafe is not visible to a strict compile; nothing to test then.
            assertTrue(statement.contains("Unsafe"), e.getMessage());
            return;
        }
        Emulator.Outcome outcome = emulate(workspace, "e/Evil", "run");
        String result = outcome.returned() ? "returned" : outcome.problem() != null ? outcome.problem() : String.valueOf(outcome.exception());
        assertTrue(result.contains(expected), result);
    }

    @Test
    void runawayCodeIsStopped() {
        Workspace workspace = Sources.compile("package r; public class Run { public static void loop() { while (true) { } } public static int deep(int n) { return deep(n + 1); }"
                + " public static Object memory() { java.util.List<int[]> l = new java.util.ArrayList<>(); while (true) l.add(new int[1000000]); } }");
        Emulator emulator = new Emulator(workspace, new Emulator.Limits(2_000_000, 200, 10_000_000, 5_000));
        assertTrue(emulator.call("r/Run", "loop", "()V", null, List.of()).problem().startsWith("Stopped after 2000000 instructions"));
        assertTrue(emulator.call("r/Run", "deep", "(I)I", null, List.of(0)).exception() instanceof StackOverflowError);
        assertTrue(emulator.call("r/Run", "memory", "()Ljava/lang/Object;", null, List.of()).problem().contains("arrays with more than"));
    }

    @Test
    void customBootstrapMethodsAreResolved() {
        // Assembled by hand, because Java source cannot express it.
        Workspace workspace = Sources.compile("""
                package b;
                import java.lang.invoke.*;
                public class Boot {
                    public static CallSite link(MethodHandles.Lookup lookup, String name, MethodType type, String owner, int key) throws Exception {
                        char[] c = name.toCharArray();
                        for (int i = 0; i < c.length; i++) c[i] ^= key;
                        return new ConstantCallSite(lookup.findStatic(Class.forName(owner), new String(c), type).asType(type));
                    }
                    public static String target(int n) { return "reached " + n; }
                    public static String call(int n) { return "replaced below"; }
                }
                """);
        var entry = workspace.find("b/Boot").entry();
        StringBuilder hidden = new StringBuilder();
        for (char c : "target".toCharArray()) {
            hidden.append((char) (c ^ 3));
        }
        var result = dev.deadbean.asm.Assembler.assemble("public static java.lang.String call(int n) {\n iload n\n invokedynamic `" + hidden + "`(int) : java.lang.String {\n"
                + " bootstrap invokestatic b.Boot.link(java.lang.invoke.MethodHandles$Lookup, java.lang.String, java.lang.invoke.MethodType, java.lang.String, int) : java.lang.invoke.CallSite\n"
                + " \"b.Boot\"\n 3\n }\n areturn\n}", entry.node(), workspace.hierarchy(), false);
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        workspace.edit("indy", edit -> edit.putClass(result.bytes()));
        assertEquals("reached 5", emulate(workspace, "b/Boot", "call", 5).value());
    }

    @Test
    void resourcesOutputAndTraces() {
        Workspace workspace = Sources.compile(61, Map.of("p/key.txt", "K"), "package p; public class R { public static String read() throws Exception { System.out.println(\"hi\"); return new String(R.class.getResourceAsStream(\"key.txt\").readAllBytes()); } }");
        Emulator emulator = new Emulator(workspace, Emulator.Limits.DEFAULT);
        emulator.setTraceLimit(5);
        Emulator.Outcome outcome = emulator.call("p/R", "read", "()Ljava/lang/String;", null, List.of());
        assertEquals("K", outcome.value(), () -> outcome.problem() + outcome.exception());
        assertEquals("hi\n", outcome.output().replace("\r", ""));
        assertEquals(5, outcome.trace().size());
        assertTrue(outcome.trace().get(0).startsWith("R.read  getstatic java.lang.System.out"), outcome.trace().get(0));
    }

    @Test
    void uncaughtExceptionsCarryTheEmulatedStack() {
        Workspace workspace = Sources.compile("package x; public class X { public static void a() { b(); } static void b() { throw new IllegalStateException(\"no\"); } }");
        Emulator.Outcome outcome = emulate(workspace, "x/X", "a");
        assertFalse(outcome.returned());
        Throwable thrown = (Throwable) outcome.exception();
        assertEquals("no", thrown.getMessage());
        assertEquals("b", thrown.getStackTrace()[0].getMethodName());
        assertEquals("a", thrown.getStackTrace()[1].getMethodName());
        assertEquals(1, thrown.getStackTrace()[0].getLineNumber());
    }

    @Test
    void argumentsCanBeWrittenAsText() {
        assertEquals(-1, Values.parse("0xFFFFFFFF", Type.INT_TYPE));
        assertEquals(1, Values.parse("true", Type.BOOLEAN_TYPE));
        assertEquals((int) 'x', Values.parse("'x'", Type.CHAR_TYPE));
        assertEquals("a\nb", Values.parse("\"a\\nb\"", Type.getType(String.class)));
        assertEquals("plain", Values.parse("plain", Type.getType(String.class)));
        assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE}, (byte[]) Values.parse("hex:cafe", Type.getType(byte[].class)));
        assertArrayEquals(new int[] {1, 2}, (int[]) Values.parse("{1, 2}", Type.getType(int[].class)));
        assertArrayEquals(new String[] {"a,b", "c"}, (String[]) Values.parse("[\"a,b\", c]", Type.getType(String[].class)));
        assertNotNull(Values.describe(new int[] {1, 2, 3}, 100));
        assertEquals("{1, 2, 3}", Values.describe(new int[] {1, 2, 3}, 100));
    }
}
