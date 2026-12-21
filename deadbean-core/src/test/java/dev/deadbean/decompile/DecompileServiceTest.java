package dev.deadbean.decompile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import dev.deadbean.samples.Shop;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DecompileServiceTest {
    private static final String SHOP = "dev/deadbean/samples/Shop";
    private static final Workspace SAMPLES = TestClasses.of(Shop.class, Shop.Item.class, Shop.Size.class, Shop.Visitor.class);

    private final DecompileService service = new DecompileService();

    @ParameterizedTest
    @ValueSource(strings = {"vineflower", "cfr", "procyon"})
    void everyEngineReadsModernJava(String engine) {
        Decompilation result = service.decompile(SAMPLES, SHOP, engine, Work.NONE);
        assertEquals(0, result.failures(), result.text());
        assertTrue(result.text().contains("class Shop"), result.text());
        assertTrue(result.text().contains("Integer.parseInt(text.trim())"), result.text());
        assertFalse(result.text().contains("Decompiled with") || result.text().contains("Decompiled by"), "Banner should be gone");
        assertFalse(result.text().contains("\r"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"vineflower", "cfr", "procyon"})
    void symbolsPointAtTheRightNames(String engine) {
        Decompilation result = service.decompile(SAMPLES, SHOP, engine, Work.NONE);
        for (String[] member : new String[][] {{"add", "(Ldev/deadbean/samples/Shop$Item;)Z"}, {"total", "()I"}, {"parse", "(Ljava/lang/String;)I"}}) {
            Symbol declaration = result.declaration(SHOP, member[0], member[1]);
            assertNotNull(declaration, engine + " has no declaration of " + member[0]);
            assertEquals(member[0], result.text().substring(declaration.start(), declaration.end()));
        }
        Symbol field = result.declaration(SHOP, "items", null);
        assertNotNull(field, engine + " has no declaration of the items field");
        int use = result.text().indexOf("items.size()");
        Symbol atUse = result.symbolAt(use + 2);
        assertNotNull(atUse, engine + " does not link the use of items");
        assertTrue(atUse.sameTarget(field), engine + ": " + atUse);
        assertEquals(Symbol.Kind.METHOD, result.symbolAt(result.text().indexOf("size()", use) + 1).kind());
        assertEquals("java/util/List", result.symbolAt(result.text().indexOf("size()", use) + 1).owner());
    }

    @ParameterizedTest
    @ValueSource(strings = {"vineflower", "cfr", "procyon"})
    void oneMethodCanBeCutOut(String engine) {
        String source = service.decompile(SAMPLES, SHOP, engine, Work.NONE).member(SHOP, "add", "(Ldev/deadbean/samples/Shop$Item;)Z");
        assertNotNull(source);
        assertTrue(source.startsWith("public boolean add("), source);
        assertTrue(source.endsWith("}"), source);
        assertFalse(source.contains("parseInt"), source);
    }

    /** On real code, nearly every link must sit exactly on the name it refers to. */
    @ParameterizedTest
    @ValueSource(strings = {"vineflower", "cfr", "procyon"})
    void linksAreAccurateOnRealCode(String engine) {
        Workspace gson = TestClasses.open(TestClasses.jarOf(com.google.gson.Gson.class));
        List<String> names = gson.classes(false).stream().filter(c -> c.info().outer() == null && !c.name().endsWith("-info"))
                .map(ClassEntry::name).limit(60).toList();
        AtomicInteger total = new AtomicInteger();
        AtomicInteger wrong = new AtomicInteger();
        List<String> failed = Parallel.map(names, Work.NONE, "", name -> {
            Decompilation result = service.decompile(gson, name, engine, Work.NONE);
            for (Symbol symbol : result.symbols()) {
                String shown = result.text().substring(symbol.start(), symbol.end());
                String owner = Names.simple(symbol.owner());
                String expected = symbol.kind() == Symbol.Kind.CLASS || "<init>".equals(symbol.name()) ? owner : symbol.name();
                total.incrementAndGet();
                if (!shown.equals(expected) && !expected.endsWith("$" + shown) && !shown.equals("this") && !shown.equals("super")) {
                    wrong.incrementAndGet();
                }
            }
            return result.symbols().isEmpty() ? name : null;
        });
        assertEquals(List.of(), failed, "These classes got no links");
        assertTrue(total.get() > 5000, "Only " + total + " links");
        assertTrue(wrong.get() * 200 < total.get(), wrong + " of " + total + " links are misplaced");
    }

    @Test
    void nestedClassesOpenTheirSourceFile() {
        assertEquals(SHOP, service.decompile(SAMPLES, SHOP + "$Item", DecompileService.AUTO, Work.NONE).className());
    }

    @Test
    void resultsAreRememberedUntilTheClassChanges() {
        Workspace workspace = TestClasses.of(Shop.class);
        Decompilation first = service.decompile(workspace, SHOP, "cfr", Work.NONE);
        assertSame(first, service.decompile(workspace, SHOP, "cfr", Work.NONE));
        workspace.edit("touch", edit -> edit.putClass(workspace.find(SHOP).entry().bytes().clone()));
        assertFalse(first == service.decompile(workspace, SHOP, "cfr", Work.NONE));
    }

    @Test
    void aStuckEngineIsStopped() {
        service.setTimeoutSeconds(1);
        service.register(new Decompiler() {
            @Override
            public String id() {
                return "stuck";
            }

            @Override
            public String displayName() {
                return "Stuck";
            }

            @Override
            public String description() {
                return "";
            }

            @Override
            public Output decompile(Request request) throws InterruptedException {
                Thread.sleep(60_000);
                return null;
            }
        });
        DecompileException e = assertThrows(DecompileException.class, () -> service.decompile(SAMPLES, SHOP, "stuck", Work.NONE));
        assertTrue(e.getMessage().contains("did not finish"), e.getMessage());
    }

    @Test
    void missingClassesAreReportedPlainly() {
        DecompileException e = assertThrows(DecompileException.class, () -> service.decompile(SAMPLES, "no/such/Thing", "cfr", Work.NONE));
        assertTrue(e.getMessage().contains("no/such/Thing"));
    }
}
