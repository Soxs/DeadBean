package dev.deadbean.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.google.gson.JsonObject;
import dev.deadbean.Guides;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.fixtures.SampleProgram;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.plugin.PluginProject;
import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Actor;
import dev.deadbean.workspace.Workspace;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;

/** Uses the real window, which needs a display but is never seen. */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("display")
class WorkbenchTest {
    private static final String LICENSE = "com/example/License";
    private static final String MAIN = "com/example/Main";

    @TempDir
    Path folder;
    private Driver driver;
    private Workbench bench;
    private Workspace workspace;

    @BeforeEach
    void open() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "There is no display");
        driver = new Driver(folder.resolve("home"), "dark");
        bench = driver.bench;
        driver.open(SampleProgram.create(folder));
        workspace = driver.app.active();
    }

    @AfterEach
    void close() {
        if (driver != null) {
            driver.close();
        }
    }

    private static RSyntaxTextArea area(CodeView view) {
        return view.area.editor();
    }

    private static void replace(CodeView view, String before, String after) {
        Driver.run(() -> {
            String text = view.area.text();
            int at = text.indexOf(before);
            assertTrue(at >= 0, () -> "'" + before + "' is not in\n" + text);
            area(view).replaceRange(after, at, at + before.length());
        });
    }

    private static void caretOn(CodeView view, String text) {
        Driver.run(() -> area(view).setCaretPosition(view.area.text().indexOf(text) + 1));
    }

    @Test
    void openingShowsTheProgram() {
        Driver.await("the tree is filled", () -> bench.frame.tree().rows().contains("License"));
        List<String> rows = Driver.get(() -> bench.frame.tree().rows());
        assertTrue(rows.containsAll(List.of("sample.jar", "com.example", "License", "Main", "Secrets", "Files")), rows::toString);
        Driver.await("the overview is there", () -> bench.editors.current() instanceof TextEditor);
        assertEquals("Overview: sample.jar", Driver.get(() -> bench.editors.current().title()));
        assertEquals("sample.jar - DeadBean", bench.frame.getTitle());
        assertEquals(1, bench.recentFiles().size());
    }

    @Test
    void namesLeadToTheirDeclaration() {
        ClassEditor main = driver.show(MAIN);
        caretOn(main.java(), "isValid()");
        assertEquals("isValid", Driver.get(() -> main.symbolAtCaret()[1]));
        Driver.run(() -> area(main.java()).getActionMap().get("declaration").actionPerformed(null));
        Driver.await("License is open", () -> bench.editors.current() instanceof ClassEditor editor && editor.outermost().equals(LICENSE) && !editor.java().isLoading());
        driver.settle();
        ClassEditor license = (ClassEditor) Driver.get(() -> bench.editors.current());
        Driver.await("the caret is at the method", () -> license.currentMember() != null && "isValid".equals(license.currentMember()[1]));
        assertTrue(Driver.get(() -> bench.navigator.canGoBack()));
        Driver.run(() -> bench.navigator.back());
        Driver.await("Main is back", () -> bench.editors.current() == main);
        Driver.run(() -> bench.navigator.forward());
        Driver.await("License is back", () -> bench.editors.current() == license);
        // A class of the platform opens as well, but only to read.
        Driver.run(() -> bench.openDeclaration(workspace, "java/lang/String", "isEmpty", "()Z"));
        Driver.await("String is open", () -> bench.editors.current().title().equals("String (library)"));
    }

    @Test
    void editedJavaIsCompiledIntoTheProgram() throws Exception {
        ClassEditor license = driver.show(LICENSE);
        JavaView view = license.java();
        String condition = view.area.text().lines().filter(line -> line.contains("Secrets.reveal")).findFirst().orElseThrow().strip();
        replace(view, condition, "return tru;");
        assertTrue(license.isDirty());
        Driver.run(license::save);
        driver.settle();
        assertTrue(license.isDirty(), "an error must not lose the text");
        assertTrue(workspace.history().isEmpty());
        Driver.await("the problem is marked", () -> !area(view).getParserNotices().isEmpty());

        replace(view, "return tru;", "return true;");
        Driver.run(license::save);
        Driver.await("the change is in the program", () -> !workspace.history().isEmpty() && !license.isDirty());
        driver.settle();
        assertEquals("Edit com.example.License.isValid", workspace.history().get(0).label());
        assertEquals("you", workspace.history().get(0).actor());
        Driver.await("the text is up to date", () -> !view.isLoading() && view.area.text().contains("return true;"));
        assertEquals(1, Driver.get(() -> bench.frame.history().steps()));

        Driver.run(() -> bench.actions.undo());
        Driver.await("the old text is back", () -> !view.isLoading() && view.area.text().contains("Secrets.reveal"));
        Driver.run(() -> bench.actions.redo());
        Driver.await("the new text is back", () -> !view.isLoading() && view.area.text().contains("return true;"));
    }

    @Test
    void editedAssemblyIsCheckedAndSaved() {
        ClassEditor license = driver.show(LICENSE);
        Driver.run(() -> license.select(ClassEditor.ASSEMBLY));
        AssemblyView view = license.assembly();
        Driver.await("the listing is there", () -> !view.isLoading());
        assertTrue(view.area.text().contains("aload this\n"), "this needs no quotes");
        String body = view.area.text();
        String method = body.substring(body.indexOf("public boolean isValid()"), body.indexOf("}", body.indexOf("public boolean isValid()")) + 1);
        replace(view, method, "public boolean isValid() {\n        push true\n        areturn\n    }");
        Driver.await("the wrong return is found while typing", () -> !area(view).getParserNotices().isEmpty());
        replace(view, "push true\n        areturn", "push true\n        ireturn");
        Driver.await("everything is fine again", () -> area(view).getParserNotices().isEmpty());
        Driver.run(license::save);
        Driver.await("the change is in the program", () -> !workspace.history().isEmpty() && !license.isDirty());
        Driver.run(() -> license.select(ClassEditor.JAVA));
        Driver.await("the source shows it", () -> !license.java().isLoading() && license.java().area.text().contains("return true;"));
    }

    @Test
    void tabsFollowRenames() {
        ClassEditor license = driver.show(LICENSE);
        ClassEditor main = driver.show(MAIN);
        Driver.run(() -> bench.frame.tree().reveal(workspace, LICENSE));
        Driver.await("the class is selected", () -> bench.frame.tree().selected() != null && bench.frame.tree().selected().name().equals(LICENSE));
        Driver.run(() -> bench.actions.apply(workspace, new Mappings().renameClass(LICENSE, "app.Permit"), "Rename"));
        Driver.await("the tab has the new name", () -> license.title().equals("Permit"));
        Driver.await("the other tab uses the new name", () -> !main.java().isLoading() && main.java().area.text().contains("Permit"));
        Driver.await("the tree has the new name", () -> bench.frame.tree().rows().contains("Permit") && bench.frame.tree().selected().name().equals("app/Permit"));
        Driver.run(() -> bench.actions.undo());
        Driver.await("the old name is back", () -> license.title().equals("License"));
    }

    @Test
    void unsavedTextSurvivesWhatAnAgentDoes() throws Exception {
        ClassEditor license = driver.show(LICENSE);
        JavaView view = license.java();
        replace(view, "class License", "class License /* mine */");
        assertTrue(license.isDirty());
        Decompilation original = driver.app.decompilers().decompile(workspace, LICENSE, "auto", Work.NONE);
        SourcePatcher.Result result = driver.app.patcher().patchMember(workspace, original, LICENSE, "key", "()Ljava/lang/String;", "public String key() { return \"agent\"; }", Work.NONE);
        Actor.call(Actor.AGENT, () -> {
            result.apply(workspace, "Agent edit");
            return null;
        });
        driver.settle();
        assertTrue(view.area.text().contains("/* mine */"), "the person's text must stay");
        assertTrue(license.isDirty());
        Driver.run(view::discard);
        Driver.await("the agent's version is shown", () -> !view.isLoading() && view.area.text().contains("\"agent\""));
        assertEquals("agent", workspace.history().get(0).actor());
    }

    @Test
    void searchResultsLeadToTheExactPlace() {
        Driver.run(() -> {
            bench.frame.search(null);
            bench.frame.searchPanel().run("licensed", "Everywhere");
        });
        Driver.await("there are results", () -> bench.frame.searchPanel().results() != null && bench.frame.searchPanel().results().rows() >= 2);
        SearchService.Results usages = SearchService.usagesOfMember(workspace, LICENSE, "isValid", "()Z", SearchService.Scope.ALL, 10, Work.NONE);
        Hit inRun = usages.hits().stream().filter(hit -> hit.member().startsWith("run")).findFirst().orElseThrow();
        Driver.run(() -> ResultsPanel.open(bench, workspace, inRun, false));
        Driver.await("Main is open", () -> bench.editors.current() instanceof ClassEditor editor && editor.outermost().equals(MAIN) && !editor.java().isLoading());
        ClassEditor main = (ClassEditor) Driver.get(() -> bench.editors.current());
        Driver.await("the caret is on the call", () -> main.symbolAtCaret() != null && "isValid".equals(main.symbolAtCaret()[1]) && main.currentMember() != null && "run".equals(main.currentMember()[1]));
        Driver.run(() -> bench.frame.searchPanel().run("methods whre x", "Query language"));
        Driver.run(() -> bench.frame.searchPanel().run("methods where calls ~ \"reveal\"", "Query language"));
        Driver.await("the query has a result", () -> bench.frame.searchPanel().results().rows() == 2);
    }

    @Test
    void everythingCanBeFoundByName() {
        assertTrue(Palette.score("StringConcatBuilder", "scb") > 0);
        assertTrue(Palette.score("License", "lic") > Palette.score("MyLicense", "lic"));
        assertEquals(0, Palette.score("Main", "xyz"));
        Driver.run(() -> bench.frame.palette("lice"));
        Driver.await("the class is first", () -> !bench.frame.palettePanel().titles().isEmpty() && bench.frame.palettePanel().titles().get(0).equals("License"));
        Driver.run(() -> bench.frame.palettePanel().open(bench.frame.getLayeredPane(), ">deobf"));
        Driver.await("commands are found too", () -> bench.frame.palettePanel().titles().contains("Deobfuscate"));
        Driver.run(() -> bench.frame.palettePanel().open(bench.frame.getLayeredPane(), "app.prop"));
        Driver.await("and files", () -> bench.frame.palettePanel().titles().contains("app.properties"));
        Driver.run(() -> bench.frame.palettePanel().close());
    }

    @Test
    void graphAndStructureShowTheClass() {
        ClassEditor main = driver.show(MAIN);
        Driver.run(() -> {
            main.show(MAIN, "run", "()V");
            main.select(ClassEditor.GRAPH);
            main.select(ClassEditor.STRUCTURE);
        });
        assertEquals(List.of("magic", "version", "constant pool", "header", "fields", "methods", "attributes"), Driver.get(() -> main.structure().sections()));
        Driver.run(() -> bench.actions.callGraph(workspace, "com/example/Secrets", "reveal", "(Ljava/lang/String;)Ljava/lang/String;"));
        driver.settle();
        assertEquals("Calls: reveal", Driver.get(() -> bench.editors.current().title()));
        Driver.run(() -> bench.actions.hierarchy(workspace, MAIN));
    }

    @Test
    void otherFilesCanBeEdited() {
        Driver.run(() -> bench.openFile(workspace, workspace.primary(), "META-INF/MANIFEST.MF"));
        FileEditor manifest = (FileEditor) Driver.get(() -> bench.editors.current());
        Driver.run(() -> manifest.area().editor().append("Extra: yes\n"));
        assertTrue(manifest.isDirty());
        Driver.run(manifest::save);
        String saved = new String(workspace.primary().entry("META-INF/MANIFEST.MF").bytes(), StandardCharsets.UTF_8);
        assertTrue(saved.contains("Main-Class: com.example.Main\r\n") && saved.endsWith("Extra: yes\r\n"), saved);
        assertFalse(manifest.isDirty());
        Driver.run(() -> bench.openFile(workspace, workspace.primary(), "icon.bin"));
        assertEquals("icon.bin", Driver.get(() -> bench.editors.current().title()));
    }

    @Test
    void deobfuscationCanBeLookedAtFirst() {
        var passes = driver.app.transformers().select(List.of());
        Driver.run(() -> DeobfuscateDialog.start(bench, workspace, passes, SearchService.Scope.ALL, true));
        Driver.await("the preview is open", () -> bench.editors.current() instanceof CompareEditor editor && !editor.names().isEmpty());
        driver.settle();
        assertTrue(workspace.history().isEmpty(), "a preview changes nothing");
        assertTrue(Driver.get(() -> ((CompareEditor) bench.editors.current()).names()).contains(LICENSE));
        Driver.run(() -> DeobfuscateDialog.start(bench, workspace, passes, SearchService.Scope.ALL, false));
        Driver.await("the program was changed", () -> !workspace.history().isEmpty());
        ClassEditor license = driver.show(LICENSE);
        assertTrue(license.java().area.text().contains("\"hello\""), license.java().area.text());
        Driver.run(() -> bench.actions.compareWithOriginal());
        Driver.await("the changes are listed", () -> bench.editors.current() instanceof CompareEditor editor && editor.names().contains(LICENSE));
    }

    @Test
    void methodsAndScriptsRun() {
        RunDialog dialog = Driver.get(() -> new RunDialog(bench, workspace, "com/example/Secrets", "reveal", "(Ljava/lang/String;)Ljava/lang/String;"));
        Driver.run(() -> dialog.runWith("khoor"));
        Driver.await("the result is shown", () -> dialog.output().contains("\"hello\""));
        ScriptEditor script = Driver.get(() -> {
            ScriptEditor editor = new ScriptEditor(bench, null);
            bench.editors.open(editor);
            editor.runText("ctx.print(ctx.workspace().classes(false).size() * 100);");
            return editor;
        });
        Driver.await("the script has run", () -> script.output().equals("300"));
        Driver.run(() -> script.runText("nope();"));
        Driver.await("the error is explained", () -> script.output().contains("nope"));
    }

    @Test
    void pluginsAppearEverywhere() throws Exception {
        Path project = folder.resolve("big-classes");
        PluginProject.create(project, "big-classes", "Big classes", null);
        driver.app.plugins().install(PluginProject.build(driver.app, project));
        List<Actions.Command> commands = Driver.get(() -> bench.frame.commands());
        Actions.Command action = commands.stream().filter(command -> command.title().equals("Largest classes")).findFirst().orElseThrow();
        Driver.run(action.run());
        Driver.await("the plugin's text is shown", () -> bench.editors.current().title().equals("Largest classes"));
        assertTrue(commands.stream().anyMatch(command -> command.group().equals("Plugin command big-classes")));
        assertTrue(bench.server.tools().stream().anyMatch(tool -> tool.name().equals("big_classes")));
    }

    @Test
    void agentsAreVisible() {
        int before = Driver.get(() -> bench.agentPanel.count());
        bench.agentPanel.finished("decompile", new JsonObject(), 12, null);
        bench.agentPanel.finished("rename", new JsonObject(), 3, "no such class");
        Driver.await("both calls are listed", () -> bench.agentPanel.count() == before + 2);
        Driver.run(() -> bench.serveHttp(true));
        assertTrue(bench.httpUrl().startsWith("http://127.0.0.1:"));
        Driver.run(() -> bench.serveHttp(false));
        assertFalse(bench.isServingHttp());
    }

    @Test
    void closingCleansUp() throws Exception {
        driver.show(LICENSE);
        Path second = Files.copy(folder.resolve("sample.jar"), folder.resolve("second.jar"));
        driver.open(second);
        Workspace other = driver.app.active();
        ClassEditor there = driver.show(MAIN);
        assertSame(other, there.workspace());
        Driver.run(() -> bench.closeProgram(other));
        Driver.await("its tabs are gone", () -> bench.editors.all().stream().noneMatch(editor -> editor.workspace() == other));
        assertNotNull(Driver.get(() -> bench.editors.find(ClassEditor.class, editor -> editor.workspace == workspace)));
        Driver.run(() -> bench.closeProgram(workspace));
        Driver.await("only the welcome page is left", () -> bench.editors.all().isEmpty() && !bench.frame.tree().isVisible());
    }

    @Test
    void theThemeCanBeSwitched() {
        ClassEditor license = driver.show(LICENSE);
        var dark = Driver.get(() -> license.java().area.editor().getBackground());
        Driver.run(() -> bench.switchTheme());
        driver.settle();
        assertFalse(dark.equals(Driver.get(() -> license.java().area.editor().getBackground())));
        assertEquals("light", driver.app.settings().get("ui.theme", ""));
        Driver.run(() -> bench.switchTheme());
    }

    /** Without the plugin there would be nothing but resources to see, and no hint why. */
    @Test
    void androidAppsLeadToTheirPlugin() throws Exception {
        Path app = folder.resolve("app.apk");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(app))) {
            zip.putNextEntry(new ZipEntry("classes.dex"));
            zip.write("dex\n035\0".getBytes(StandardCharsets.ISO_8859_1));
        }
        driver.open(app);
        Driver.await("the plugin is offered", () -> driver.messages.stream().anyMatch(message -> message.startsWith("android: This is an Android app")));
        assertTrue(driver.app.active().primary().notes().toString().contains("deadbean plugin install android"));
        assertTrue(assertThrows(IOException.class, () -> driver.app.open(Files.write(folder.resolve("a.dex"), "dex\n035\0 and more".getBytes(StandardCharsets.ISO_8859_1)), Work.NONE))
                .getMessage().contains("deadbean plugin install android"));
    }

    @Test
    void dialogsCanBeBuilt() {
        Driver.run(() -> {
            new AgentDialog(bench).dispose();
            new PluginDialog(bench).dispose();
            new SettingsDialog(bench).dispose();
            new DeobfuscateDialog(bench, "com.example").dispose();
        });
        for (String topic : Guides.topics()) {
            Driver.run(() -> bench.showGuide(topic));
        }
        assertTrue(Driver.get(() -> bench.editors.all().size()) >= Guides.topics().size());
    }
}
