package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Works on made-up home folders only. */
class ClientSetupTest {
    private static final ClientSetup.Launch LAUNCH = new ClientSetup.Launch("C:\\Program Files\\Java\\bin\\java.exe", List.of("-jar", "C:\\tools\\deadbean.jar", "mcp"));

    @TempDir
    Path home;
    private ClientSetup setup;

    @BeforeEach
    void prepare() {
        setup = new ClientSetup(home, Map.of("PATH", ""), "Linux");
    }

    private static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    @Test
    void settingsKeepEverythingElse() throws Exception {
        ClientSetup.Client cursor = setup.client("cursor");
        assertEquals(ClientSetup.State.MISSING, setup.state(cursor));
        Files.createDirectories(cursor.file().getParent());
        assertEquals(ClientSetup.State.AVAILABLE, setup.state(cursor));
        String before = "{\"theme\": \"dark <b>\", \"limit\": 1.50, \"nothing\": null, \"mcpServers\": {\"other\": {\"command\": \"x\"}}}";
        Files.writeString(cursor.file(), before);
        assertTrue(setup.connect(cursor, LAUNCH).startsWith("Connected Cursor"));
        assertEquals(ClientSetup.State.CONNECTED, setup.state(cursor));
        JsonObject root = read(cursor.file());
        assertEquals(LAUNCH.command(), root.getAsJsonObject("mcpServers").getAsJsonObject("deadbean").get("command").getAsString());
        assertEquals(3, root.getAsJsonObject("mcpServers").getAsJsonObject("deadbean").getAsJsonArray("args").size());
        assertEquals(before, Files.readString(cursor.file().resolveSibling("mcp.json.before-deadbean")));

        setup.connect(cursor, LAUNCH.withAccess(Access.READ));
        assertEquals("read", read(cursor.file()).getAsJsonObject("mcpServers").getAsJsonObject("deadbean").getAsJsonArray("args").get(4).getAsString());
        setup.disconnect(cursor);
        assertEquals(JsonParser.parseString(before), read(cursor.file()));
        assertEquals("1.50", read(cursor.file()).get("limit").getAsString(), "numbers keep their spelling");
        assertEquals("Cursor is not connected.", setup.disconnect(cursor));
        try (var files = Files.list(cursor.file().getParent())) {
            assertEquals(2, files.count(), "no temporary files stay behind");
        }
    }

    @Test
    void filesWithCommentsAreLeftAlone() throws Exception {
        ClientSetup.Client zed = setup.client("zed");
        Files.createDirectories(zed.file().getParent());
        String before = "// my settings\n{\"vim_mode\": true,}";
        Files.writeString(zed.file(), before);
        IOException refusal = assertThrows(IOException.class, () -> setup.connect(zed, LAUNCH));
        assertTrue(refusal.getMessage().contains("nothing was changed"));
        assertTrue(refusal.getMessage().contains("context_servers"), "says what to do by hand");
        assertEquals(before, Files.readString(zed.file()));
    }

    @Test
    void codexUsesToml() throws Exception {
        ClientSetup.Client codex = setup.client("codex");
        Files.createDirectories(codex.file().getParent());
        String before = "model = \"x\"\n\n[mcp_servers.other]\ncommand = \"a\"\n\n[profiles.fast]\nmodel = \"y\"\n";
        Files.writeString(codex.file(), before);
        setup.connect(codex, LAUNCH);
        setup.connect(codex, LAUNCH.withAccess(Access.EDIT));
        String after = Files.readString(codex.file());
        assertTrue(after.startsWith(before.stripTrailing()), after);
        assertTrue(after.endsWith("[mcp_servers.deadbean]\ncommand = \"C:\\\\Program Files\\\\Java\\\\bin\\\\java.exe\"\nargs = [\"-jar\",\"C:\\\\tools\\\\deadbean.jar\",\"mcp\",\"--access\",\"edit\"]\n"), after);
        assertEquals(1, after.split("mcp_servers.deadbean", -1).length - 1);
        assertEquals(ClientSetup.State.CONNECTED, setup.state(codex));
        setup.disconnect(codex);
        assertEquals(before, Files.readString(codex.file()));

        String nested = "[mcp_servers.deadbean]\ncommand = \"old\"\n[mcp_servers.deadbean.env]\nA = \"b\"\n[mcp_servers.zeta]\ncommand = \"z\"\n";
        Files.writeString(codex.file(), nested);
        setup.disconnect(codex);
        assertEquals("[mcp_servers.zeta]\ncommand = \"z\"\n", Files.readString(codex.file()));
        Files.writeString(codex.file(), "# [mcp_servers.deadbean]\n");
        assertEquals(ClientSetup.State.AVAILABLE, setup.state(codex));
    }

    @Test
    void newFilesAreCreatedWhereTheApplicationLooks() throws Exception {
        for (String id : List.of("claude-desktop", "copilot", "gemini", "windsurf")) {
            ClientSetup.Client client = setup.client(id);
            setup.connect(client, LAUNCH);
            assertEquals(ClientSetup.State.CONNECTED, setup.state(client), id);
        }
        assertTrue(Files.exists(home.resolve(".config/Claude/claude_desktop_config.json")));
        JsonObject copilot = read(home.resolve(".copilot/mcp-config.json")).getAsJsonObject("mcpServers").getAsJsonObject("deadbean");
        assertEquals("stdio", copilot.get("type").getAsString());
        assertEquals("[\"*\"]", copilot.get("tools").toString());
        assertThrows(IllegalArgumentException.class, () -> setup.client("notepad"));
    }

    @Test
    void windowsHasPlacesOfItsOwn() throws Exception {
        Path roaming = home.resolve("Roaming");
        Path local = home.resolve("Local");
        Map<String, String> environment = Map.of("APPDATA", roaming.toString(), "LOCALAPPDATA", local.toString());
        assertEquals(roaming.resolve("Claude/claude_desktop_config.json"), new ClientSetup(home, environment, "Windows 11").client("claude-desktop").file());
        Path store = Files.createDirectories(local.resolve("Packages/Claude_abc123/LocalCache/Roaming/Claude"));
        assertEquals(store.resolve("claude_desktop_config.json"), new ClientSetup(home, environment, "Windows 11").client("claude-desktop").file());
        Path current = Files.createDirectories(local.resolve("Claude-Data/claude_abc123"));
        assertEquals(current.resolve("claude_desktop_config.json"), new ClientSetup(home, environment, "Windows 11").client("claude-desktop").file(), "newer versions have moved");
        assertEquals(home.resolve("Library/Application Support/Claude/claude_desktop_config.json"), new ClientSetup(home, Map.of(), "Mac OS X").client("claude-desktop").file());
    }

    @Test
    void claudeCodeIsConnectedThroughItsOwnCommand() {
        ClientSetup.Client client = setup.client("claude-code");
        IOException refusal = assertThrows(IOException.class, () -> setup.connect(client, LAUNCH));
        assertTrue(refusal.getMessage().contains("claude mcp add --transport stdio --scope user deadbean -- \"C:\\Program Files\\Java\\bin\\java.exe\" -jar C:\\tools\\deadbean.jar mcp"),
                refusal.getMessage());
    }

    private static Path program(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "a program");
    }

    /** The desktop app does not tell anybody about the command it brings along. */
    @Test
    void claudeCodeInsideTheDesktopAppIsFound() throws Exception {
        Path local = home.resolve("Local");
        ClientSetup windows = new ClientSetup(home, Map.of("APPDATA", home.resolve("Roaming").toString(), "LOCALAPPDATA", local.toString()), "Windows 11");
        assertNull(windows.claude());
        assertEquals(ClientSetup.State.MISSING, windows.state(windows.client("claude-code")));
        Path old = program(home.resolve("Roaming/Claude/claude-code/2.0.5/claude.exe"));
        assertEquals(old, windows.claude());
        Path data = local.resolve("Claude-Data/claude_abc123");
        program(data.resolve("claude-code/2.1.99/0a1b/claude.exe"));
        Path newest = program(data.resolve("claude-code/2.1.353/2c3d/claude.exe"));
        Files.createDirectories(data.resolve("claude-code/2.1.400/still-empty"));
        program(data.resolve("claude-code-vm/9.0.0/claude.exe"));
        assertEquals(newest, windows.claude(), "the newest version that is really there");
        assertEquals(ClientSetup.State.AVAILABLE, windows.state(windows.client("claude-code")));

        Path mac = program(home.resolve("Library/Application Support/Claude/claude-code/2.1.78/claude.app/Contents/MacOS/claude"));
        assertEquals(mac, new ClientSetup(home, Map.of(), "Mac OS X").claude());
        Path linux = program(home.resolve(".config/Claude-3p/claude-code/2.1.78/claude"));
        assertEquals(linux, new ClientSetup(home, Map.of(), "Linux").claude());
        Path installed = program(home.resolve(".local/bin/claude"));
        assertEquals(installed, new ClientSetup(home, Map.of(), "Linux").claude(), "a command people installed themselves comes first");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void theCommandInsideTheDesktopAppIsUsed() throws Exception {
        Path said = home.resolve("said.txt");
        Path claude = program(home.resolve(".config/Claude/claude-code/2.1.353/abc/claude"));
        Files.writeString(claude, "#!/bin/sh\necho \"$@\" >> '" + said + "'\n");
        assertTrue(claude.toFile().setExecutable(true));
        ClientSetup.Client client = setup.client("claude-code");
        assertTrue(setup.connect(client, new ClientSetup.Launch("/usr/bin/java", List.of("-jar", "/opt/deadbean.jar", "mcp"))).startsWith("Connected Claude Code"));
        assertEquals("mcp add --transport stdio --scope user deadbean -- /usr/bin/java -jar /opt/deadbean.jar mcp\n", Files.readString(said));
    }

    @Test
    void thisProcessKnowsHowItWasStarted() {
        ClientSetup.Launch launch = ClientSetup.Launch.current();
        assertTrue(Files.isExecutable(Path.of(launch.command())), launch.command());
        assertEquals("mcp", launch.arguments().get(launch.arguments().size() - 1));
        assertTrue(ClientSetup.generic(launch).contains("\"mcpServers\""));
        assertTrue(ClientSetup.generic("http://127.0.0.1:1/mcp", "t").contains("Bearer t"));
        assertFalse(ClientSetup.generic("http://127.0.0.1:1/mcp", null).contains("headers"));
    }
}
