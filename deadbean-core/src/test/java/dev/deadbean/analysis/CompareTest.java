package dev.deadbean.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.support.Sources;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;

class CompareTest {
    @Test
    void differencesRebuildBothTexts() {
        Random random = new Random(7);
        for (int round = 0; round < 400; round++) {
            String a = text(random, random.nextInt(30));
            String b = random.nextBoolean() ? text(random, random.nextInt(30)) : mutate(random, a);
            var lines = Compare.lines(a, b);
            assertEquals(a, lines.stream().filter(l -> l.kind() != '+').map(Compare.Line::text).collect(Collectors.joining("\n")));
            assertEquals(b, lines.stream().filter(l -> l.kind() != '-').map(Compare.Line::text).collect(Collectors.joining("\n")));
        }
    }

    private static String text(Random random, int length) {
        return random.ints(length, 0, 6).mapToObj(i -> "line " + i).collect(Collectors.joining("\n"));
    }

    private static String mutate(Random random, String text) {
        var lines = new ArrayList<>(List.of(text.split("\n", -1)));
        lines.add(random.nextInt(lines.size() + 1), "new");
        lines.remove(random.nextInt(lines.size()));
        return String.join("\n", lines);
    }

    @Test
    void unifiedFormShowsOnlyWhatMatters() {
        String before = "a\nb\nc\nd\ne\nf\ng\nh\n";
        assertEquals("--- x\n+++ y\n@@ -2,3 +2,3 @@\n b\n-c\n+C\n d\n", Compare.unified(before, before.replace("c", "C"), "x", "y", 1));
        assertEquals("", Compare.unified(before, before, "x", "y", 3));
    }

    @Test
    void classDifferencesNameTheMembers() {
        Workspace a = Sources.compile("package p; public class A { int x; int f() { return 1; } void gone() { } }", "package p; class Old { }");
        Workspace b = Sources.compile("package p; public class A { int x;\n\n int f() { return 2; } void fresh() { } }", "package p; class New { }");
        Compare.Difference difference = Compare.containers(a.primary(), b.primary());
        assertEquals("{f()I=CHANGED, fresh()V=ADDED, gone()V=REMOVED}", difference.classes().stream().filter(c -> c.name().equals("p/A")).findFirst().orElseThrow().members().toString());
        assertEquals(3, difference.classes().size());
    }

    /** Hide every name in a real library, then see how many the matcher finds again. */
    @Test
    void namesSurviveObfuscation() {
        var jar = TestClasses.jarOf(com.google.gson.Gson.class);
        Workspace original = TestClasses.open(jar);
        Workspace hidden = TestClasses.open(jar);
        Mappings obfuscate = new Mappings();
        int number = 0;
        for (ClassEntry entry : hidden.classes(false)) {
            if (entry.info().kind().equals("module")) {
                continue;
            }
            obfuscate.mapClass(entry.name(), "o/C" + number++);
            for (MemberInfo field : entry.info().fields()) {
                obfuscate.mapField(entry.name(), field.name(), field.desc(), "f" + number++);
            }
            for (MemberInfo method : entry.info().methods()) {
                if (!method.name().startsWith("<")) {
                    obfuscate.mapMethod(entry.name(), method.name(), method.desc(), "m" + number++);
                }
            }
        }
        Mappings truth = MappingApplier.apply(hidden, obfuscate, "hide", new MappingApplier.Options(false, false), Work.NONE).applied().reversed();
        VersionMatcher.Result result = VersionMatcher.match(original, hidden, Work.NONE);
        long right = result.mappings().classes().entrySet().stream().filter(e -> e.getValue().equals(truth.classes().get(e.getKey()))).count();
        assertTrue(right * 100 >= truth.classes().size() * 95L, right + " of " + truth.classes().size() + " classes recognized");
        assertTrue(right * 100 >= result.mappings().classes().size() * 98L, "Too many wrong guesses: " + right + " of " + result.mappings().classes().size());
        long methods = result.mappings().methods().entrySet().stream().filter(e -> e.getValue().equals(truth.methods().get(e.getKey()))).count();
        assertTrue(methods * 100 >= truth.methods().size() * 85L, methods + " of " + truth.methods().size() + " methods recognized");
        long fields = result.mappings().fields().entrySet().stream().filter(e -> e.getValue().equals(truth.fields().get(e.getKey()))).count();
        assertTrue(fields * 100 >= truth.fields().size() * 80L, fields + " of " + truth.fields().size() + " fields recognized");
    }

    @Test
    void triageDescribesAProgram() {
        Workspace workspace = Sources.compile(61, Map.of("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nMain-Class: m.Main\n", "conf.yml", "host: http://evil.example/x\n"), """
                package m;
                public class Main {
                    public static void main(String[] a) throws Exception {
                        Runtime.getRuntime().exec("cmd.exe /c calc");
                        new java.net.URL("https://discord.com/api/webhooks/123/abc").openStream();
                    }
                }""", "package m; class a { }", "package m; class b { }");
        Triage.Report report = Triage.of(workspace, Work.NONE);
        String text = report.toMarkdown();
        assertTrue(report.entryPoints().get(0).contains("m.Main"), text);
        assertEquals(1, report.entryPoints().size(), text);
        assertTrue(report.capabilities().stream().anyMatch(f -> f.title().equals("Starts other programs") && f.evidence().get(0).member().startsWith("main(")), text);
        assertTrue(report.capabilities().stream().anyMatch(f -> f.title().equals("Uses the network")), text);
        assertTrue(report.indicators().get("Webhooks and bot tokens").contains("https://discord.com/api/webhooks/123/abc"), text);
        assertTrue(report.indicators().get("Web addresses").contains("http://evil.example/x"), text);
        assertTrue(report.protection().stream().anyMatch(f -> f.title().equals("Renamed classes")), text);
    }
}
