package dev.deadbean.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonObject;
import dev.deadbean.DeadBean;
import dev.deadbean.samples.Shop;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginManagerTest {
    @TempDir
    Path folder;
    private DeadBean app;

    @BeforeEach
    void start() {
        app = new DeadBean(folder.resolve("home"));
        app.startPlugins(List.of());
    }

    @AfterEach
    void stop() {
        app.close();
    }

    private Path build(String id, String... replacements) throws IOException {
        Path project = folder.resolve("project-" + id + System.nanoTime());
        PluginProject.create(project, id, "Test " + id, null);
        try (var files = Files.walk(project)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(file);
                for (int i = 0; i < replacements.length; i += 2) {
                    text = text.replace(replacements[i], replacements[i + 1]);
                }
                Files.writeString(file, text);
            }
        }
        return PluginProject.build(app, project);
    }

    private static Object call(DeadBean app, Tool tool, Workspace workspace) throws Exception {
        return tool.action().run(new Tool.Call() {
            @Override
            public DeadBean app() {
                return app;
            }

            @Override
            public JsonObject arguments() {
                return new JsonObject();
            }

            @Override
            public Work work() {
                return Work.NONE;
            }

            @Override
            public Workspace workspace() {
                return workspace;
            }
        });
    }

    @Test
    void aNewPluginBuildsInstallsRunsAndLeavesCleanly() throws Exception {
        List<String> events = new ArrayList<>();
        app.plugins().addListener(() -> events.add("changed"));
        PluginManager.Loaded loaded = app.plugins().install(build("big-classes"));
        assertEquals(PluginManager.State.RUNNING, loaded.state(), loaded.problem());
        assertEquals("big_classes", app.plugins().tools().get(0).name());
        assertEquals("big-classes", app.plugins().commands().get(0).name());
        assertEquals(1, app.plugins().menuActions().size());
        String text = (String) call(app, app.plugins().tools().get(0), TestClasses.of(Shop.class, Shop.Item.class));
        assertTrue(text.contains("dev.deadbean.samples.Shop"), text);

        app.plugins().setEnabled("big-classes", false);
        assertTrue(app.plugins().tools().isEmpty() && app.plugins().commands().isEmpty() && app.plugins().menuActions().isEmpty());
        app.plugins().setEnabled("big-classes", true);
        assertEquals(1, app.plugins().tools().size());

        app.plugins().uninstall("big-classes");
        assertTrue(app.plugins().plugins().isEmpty());
        assertFalse(Files.exists(app.plugins().folder().resolve("big-classes.jar")), "The jar must not be locked");
        assertEquals(4, events.size());
    }

    @Test
    void updatesReplaceTheRunningVersion() throws Exception {
        app.plugins().install(build("demo"));
        PluginManager.Loaded updated = app.plugins().install(build("demo", "\"1.0.0\"", "\"1.1.0\"", "Largest classes", "Biggest classes"));
        assertEquals("1.1.0", updated.info().version());
        assertEquals(1, app.plugins().plugins().size());
        assertEquals("Biggest classes", app.plugins().menuActions().get(0).title());
    }

    @Test
    void installedPluginsStartNextTime() throws Exception {
        app.plugins().install(build("one"));
        app.plugins().install(build("two", "\"license\": \"MIT\"", "\"requires\": [\"one\"]"));
        app.plugins().setEnabled("one", false);
        app.close();
        app = new DeadBean(folder.resolve("home")).startPlugins(List.of());
        assertEquals(List.of(PluginManager.State.DISABLED, PluginManager.State.FAILED), app.plugins().plugins().stream().map(PluginManager.Loaded::state).toList());
        assertEquals("it needs the plugin one", app.plugins().plugins().get(1).problem());
        app.plugins().setEnabled("one", true);
        app.plugins().setEnabled("two", true);
        assertTrue(app.plugins().plugins().stream().allMatch(p -> p.state() == PluginManager.State.RUNNING));
        app.plugins().uninstall("one");
        assertEquals(0, app.plugins().tools().size(), "Plugins that need a removed one stop as well");
    }

    @Test
    void brokenPluginsAreReportedAndDoNoHarm() throws Exception {
        PluginManager.Loaded broken = app.plugins().install(build("broken", "        // Plugins menu",
                "        if (true) throw new IllegalStateException(\"out of beans\");\n        // Plugins menu"));
        assertEquals(PluginManager.State.FAILED, broken.state());
        assertEquals("out of beans", broken.problem());
        assertTrue(app.plugins().commands().isEmpty(), "What was added before the failure is taken back");
        PluginManager.Loaded future = app.plugins().install(build("future", "\"api\": 1", "\"api\": 99"));
        assertEquals("it needs a newer DeadBean", future.problem());
    }

    @Test
    void compileErrorsNameTheLine() {
        IOException e = assertThrows(IOException.class, () -> build("wrong", "largestClasses(call.app()", "nonsense(call.app()"));
        assertTrue(e.getMessage().contains("line 17") && e.getMessage().contains("nonsense"), e.getMessage());
    }

    @Test
    void descriptorsAreChecked() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> PluginInfo.parse("{\"id\":\"x y\",\"version\":\"1\",\"main\":\"a\"}")).getMessage().contains("lowercase"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> PluginInfo.parse("{\"id\":\"ok\"}")).getMessage().contains("version"));
        assertTrue(PluginInfo.compareVersions("1.10.0", "1.9") > 0);
        assertEquals(0, PluginInfo.compareVersions("v2.0", "2.0.0"));
    }
}
