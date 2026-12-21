package dev.deadbean.android;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import dev.deadbean.DeadBean;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AndroidPluginTest {
    @TempDir
    Path folder;

    private static void assertContains(String text, String... parts) {
        for (String part : parts) {
            assertTrue(text.contains(part), () -> "'" + part + "' is missing in:\n" + text);
        }
    }

    /** With the finished jar, because relocated and left-out classes only matter there. */
    @Test
    void appsOpenLikeOtherPrograms() throws Exception {
        try (DeadBean app = new DeadBean(folder.resolve("home"))) {
            PluginManager.Loaded plugin = app.plugins().install(Path.of(System.getProperty("plugin.jar")));
            assertEquals(PluginManager.State.RUNNING, plugin.state(), plugin.problem());
            Workspace workspace = app.open(SampleApp.apk(folder.resolve("notes.apk")), Work.NONE);
            assertEquals(List.of("com/example/notes/MainActivity", "com/example/notes/MainActivity$Helper"), workspace.classes(false).stream().map(entry -> entry.name()).sorted().toList());
            String source = app.decompilers().decompile(workspace, "com/example/notes/MainActivity", "auto", Work.NONE).text();
            assertContains(source, "class MainActivity", "\"Hello \"", "NullPointerException", "class Helper");
            Emulator emulator = new Emulator(workspace, Emulator.Limits.DEFAULT);
            assertEquals(26, emulator.call("com/example/notes/MainActivity", "sum", "([I)I", null, List.of(new int[] {3, 20})).value());
            assertEquals("hi", ((FileEntry) workspace.primary().entry("res/raw/note.txt")).text());
            assertContains(((FileEntry) workspace.primary().entry("AndroidManifest.xml")).text(), "<manifest", "android:versionCode=\"7\"");
            assertNull(workspace.primary().entry("classes.dex"));

            Workspace alone = app.open(Files.write(folder.resolve("code.dex"), SampleApp.dex()), Work.NONE);
            assertEquals(2, alone.classes(false).size());
        }
    }

    @Test
    void manifestsBecomeReadable() {
        for (boolean utf8 : new boolean[] {true, false}) {
            String xml = BinaryXml.decode(SampleApp.manifest(utf8));
            assertContains(xml, "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"", "android:versionName=\"1.2 &lt;beta&gt; &quot;ü&quot;\"", "android:debuggable=\"true\"",
                    "<uses-permission android:name=\"android.permission.INTERNET\" />", "    </application>\n</manifest>\n");
            String overview = Manifest.parse(xml).toMarkdown();
            assertContains(overview, "# com.example.notes", "- **Version:** 1.2 <beta> \"ü\" (7)", "needs API level 21, made for 34", "`com.example.notes.MainActivity`",
                    "`android.permission.READ_SMS`: **read text messages**", "It can be debugged", "- activity `com.example.notes.MainActivity`");
            assertTrue(!overview.contains("Sync"), "a service that is not exported is out of reach");
        }
    }

    @Test
    void damagedFilesDoNoHarm() {
        byte[] good = SampleApp.manifest(true);
        assertNull(BinaryXml.decode("<manifest/>".getBytes()));
        assertContains(BinaryXml.decode(Arrays.copyOf(good, good.length - 60)), "<manifest", "damaged");
        Random random = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            byte[] bad = good.clone();
            for (int j = 0; j <= random.nextInt(4); j++) {
                bad[8 + random.nextInt(bad.length - 8)] = (byte) random.nextInt();
            }
            BinaryXml.decode(bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Manifest.parse("<other/>"));
        assertThrows(IllegalArgumentException.class, () -> Manifest.parse("<!DOCTYPE manifest [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><manifest>&x;</manifest>"));
    }
}
