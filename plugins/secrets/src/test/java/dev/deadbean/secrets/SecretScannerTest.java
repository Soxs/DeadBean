package dev.deadbean.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.deadbean.DeadBean;
import dev.deadbean.compile.CompileService;
import dev.deadbean.plugin.PluginInfo;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretScannerTest {
    /** Made up, and put together here so that no scanner of this repository takes them for real ones. */
    private static final String AWS = "AKIA" + "ABCDEFGHIJKLMNOP";
    private static final String GITHUB = "ghp_" + "a1B2".repeat(9);

    private static Workspace program() {
        String source = "package s; public class Config { static final String KEY = \"" + AWS + "\"; String url() { return \"postgres://admin:hunter2@db.example.com/x\"; }"
                + " String token() { return \"" + GITHUB + "\"; } String harmless() { return \"password\" + \"http://example.com:8080/a@b\" + \"sk-learn\"; } }";
        CompileService.Output output = new CompileService().compileForHost(Map.of("s/Config", source), List.of());
        assertTrue(output.ok(), () -> output.diagnostics().toString());
        List<Entry> entries = new ArrayList<>();
        output.classes().values().forEach(bytes -> entries.add(ClassEntry.of(bytes)));
        entries.add(new FileEntry("app.properties", "db.password=letmein\nmail.password=${MAIL}\nname=x\n".getBytes(StandardCharsets.UTF_8)));
        return new Workspace(new Container("app", "app.jar", Container.Role.PRIMARY, null, null, entries, List.of()), List.of());
    }

    @Test
    void credentialsAreFoundAndOrdinaryTextIsNot() {
        List<SecretScanner.Secret> secrets = SecretScanner.scan(program(), Work.NONE);
        assertEquals(List.of("AWS access key", "GitHub token", "Password in an address", "Password setting"), secrets.stream().map(SecretScanner.Secret::kind).distinct().sorted().toList());
        assertTrue(secrets.stream().anyMatch(secret -> secret.value().equals("db.password=letmein") && secret.place().equals("app.properties, line 1")), secrets::toString);
        assertTrue(secrets.stream().noneMatch(secret -> secret.value().contains("${MAIL}")), "a placeholder is not a password");
    }

    @Test
    void reportsHideWhatTheyFind() {
        List<SecretScanner.Secret> secrets = SecretScanner.scan(program(), Work.NONE);
        String hidden = SecretScanner.report(secrets, false);
        assertFalse(hidden.contains(AWS) || hidden.contains(GITHUB) || hidden.contains("letmein"), hidden);
        assertTrue(hidden.contains("s.Config.token()"), hidden);
        assertTrue(SecretScanner.report(secrets, true).contains(AWS));
        assertEquals("No credentials were found.\n", SecretScanner.report(List.of(), false));
    }

    @Test
    void thePluginAddsItsThreeParts(@TempDir Path home) throws Exception {
        assertEquals("secrets", PluginInfo.parse(new String(SecretsPlugin.class.getResourceAsStream("/deadbean-plugin.json").readAllBytes(), StandardCharsets.UTF_8)).id());
        try (DeadBean app = new DeadBean(home)) {
            Path jar = Path.of(System.getProperty("plugin.jar"));
            assertEquals("RUNNING", app.plugins().install(jar).state().name());
            assertEquals(1, app.plugins().tools().size());
            assertEquals(1, app.plugins().commands().size());
            assertEquals(1, app.plugins().menuActions().size());
        }
    }
}
