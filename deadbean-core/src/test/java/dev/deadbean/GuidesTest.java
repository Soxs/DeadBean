package dev.deadbean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import dev.deadbean.asm.Assembler;
import dev.deadbean.compile.CompileService;
import dev.deadbean.plugin.PluginInfo;
import dev.deadbean.query.BeanQuery;
import dev.deadbean.samples.Counter;
import dev.deadbean.script.ScriptService;
import dev.deadbean.search.SearchService;
import dev.deadbean.support.TestClasses;
import dev.deadbean.transform.Transformer;
import dev.deadbean.util.Work;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/** Every example in the documentation has to work. */
class GuidesTest {
    private static final Pattern BLOCK = Pattern.compile("(?ms)^```(\\w+)\\n(.*?)^```$");
    private static final Path DOCS = Path.of("..", "docs");

    @TempDir
    Path home;

    private static List<String> blocks(String topic, String language) {
        List<String> blocks = new ArrayList<>();
        Matcher matcher = BLOCK.matcher(Guides.text(topic));
        while (matcher.find()) {
            if (matcher.group(1).equals(language)) {
                blocks.add(matcher.group(2));
            }
        }
        assertTrue(!blocks.isEmpty(), "no examples in " + topic);
        return blocks;
    }

    @Test
    void everyGuideIsListed() throws Exception {
        try (Stream<Path> files = Files.list(DOCS)) {
            assertEquals(files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".md")).map(name -> name.replace(".md", ""))
                    .collect(Collectors.toCollection(TreeSet::new)), new TreeSet<>(Guides.topics()));
        }
    }

    @TestFactory
    Stream<DynamicTest> assemblyAssembles() {
        return blocks("assembly", "asm").stream().map(text -> DynamicTest.dynamicTest(text.lines().findFirst().orElse(""), () -> {
            var original = Assembler.assemble("public class t.A {\n}", null, TestClasses.of(Counter.class).hierarchy(), false).node();
            boolean whole = Assembler.declaredClass(text) != null;
            var result = Assembler.assemble(text, whole ? null : original, TestClasses.of(Counter.class).hierarchy(), false);
            assertTrue(result.ok(), () -> result.diagnostics().toString());
        }));
    }

    @TestFactory
    Stream<DynamicTest> queriesRun() {
        return blocks("query-language", "beanql").stream().flatMap(String::lines).map(query -> DynamicTest.dynamicTest(query, () ->
                assertNotNull(BeanQuery.parse(query).run(TestClasses.of(Counter.class), SearchService.Scope.ALL, 10, Work.NONE))));
    }

    @TestFactory
    Stream<DynamicTest> scriptsRun() {
        return blocks("scripts", "java").stream().map(source -> DynamicTest.dynamicTest(source.lines().findFirst().orElse(""), () -> {
            try (DeadBean app = new DeadBean(home)) {
                ScriptService.Result result = app.scripts().run(source, TestClasses.of(Counter.class), List.of(), Work.NONE);
                assertTrue(result.ok(), result::describe);
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> pluginExamplesCompile() {
        String imports = "import dev.deadbean.plugin.*; import dev.deadbean.transform.*; import org.objectweb.asm.*; import org.objectweb.asm.tree.*; ";
        return blocks("plugins", "java").stream().map(source -> DynamicTest.dynamicTest(source.lines().findFirst().orElse(""), () -> {
            Matcher type = Pattern.compile("public final class (\\w+)").matcher(source);
            String name = type.find() ? type.group(1) : "Snippet";
            String text = name.equals("Snippet") ? imports + "class Snippet { Object value = " + source + "; }" : source.startsWith("import") ? source : imports + source;
            CompileService.Output output = new CompileService().compileForHost(Map.of(name, text), List.of());
            assertTrue(output.ok(), () -> output.diagnostics().toString());
        }));
    }

    @Test
    void theDescriptorInThePluginGuideIsValid() {
        PluginInfo info = PluginInfo.parse(blocks("plugins", "json").get(0));
        assertEquals("TodoPlugin", info.main());
    }

    @Test
    void thePassesAreAllDescribed() {
        try (DeadBean app = new DeadBean(home)) {
            String text = Guides.text("deobfuscation");
            assertEquals(List.of(), app.transformers().all().stream().map(Transformer::id).filter(id -> !text.contains("| `" + id + "` |")).toList());
        }
    }
}
