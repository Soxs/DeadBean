package dev.deadbean.mcp;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import dev.deadbean.DeadBean;

/**
 * Connects AI applications to DeadBean by adding it to their settings.
 *
 * <p>Settings files are changed only when they can be read completely, and a copy of the previous version is kept.
 */
public final class ClientSetup {
    /** The name under which DeadBean appears in other applications. */
    static final String NAME = "deadbean";

    public enum State {
        /** The application does not seem to be on this computer. */
        MISSING,
        /** The application is there, but does not know DeadBean. */
        AVAILABLE,
        CONNECTED
    }

    enum Format {
        /** An object called mcpServers, which most applications use. */
        SERVERS("mcpServers"),
        /** The same, with a type and the tools that may be used. */
        COPILOT("mcpServers"),
        ZED("context_servers"),
        TOML("mcp_servers"),
        /** Added through the application's own command. */
        CLAUDE_CODE("mcpServers");

        final String key;

        Format(String key) {
            this.key = key;
        }
    }

    /**
     * An AI application.
     *
     * @param id   what people type
     * @param file its settings
     */
    public record Client(String id, String name, Path file, String afterwards, Format format) {
    }

    /** How to start DeadBean's MCP server on this computer. */
    public record Launch(String command, List<String> arguments) {
        /** The way this process was started. */
        public static Launch current() {
            String java = Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString();
            String installed = System.getProperty("jpackage.app-path");
            if (installed != null) {
                // On Windows, the program with the window cannot use the terminal, so there is a second one.
                Path console = Path.of(installed).resolveSibling("deadbean-cli.exe");
                return new Launch(Files.exists(console) ? console.toString() : installed, List.of("mcp"));
            }
            try {
                Path source = Path.of(DeadBean.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                if (Files.isRegularFile(source) && System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)).length == 1) {
                    return new Launch(java, List.of("-jar", source.toString(), "mcp"));
                }
            } catch (URISyntaxException | IllegalArgumentException e) {
                // Falls through to the class path.
            }
            return new Launch(java, List.of("-cp", System.getProperty("java.class.path"), "dev.deadbean.app.Main", "mcp"));
        }

        public Launch withAccess(Access access) {
            if (access == Access.FULL) {
                return this;
            }
            List<String> more = new ArrayList<>(arguments);
            more.addAll(List.of("--access", access.name().toLowerCase(Locale.ROOT)));
            return new Launch(command, more);
        }

        /** One line for a terminal. */
        public String line() {
            List<String> words = new ArrayList<>();
            words.add(quote(command));
            arguments.forEach(argument -> words.add(quote(argument)));
            return String.join(" ", words);
        }

        private static String quote(String word) {
            return word.matches("[\\w./:\\\\=-]+") ? word : '"' + word + '"';
        }
    }

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    private final Path home;
    private final Map<String, String> environment;
    private final boolean windows;
    private final boolean mac;

    public ClientSetup() {
        this(Path.of(System.getProperty("user.home")), System.getenv(), System.getProperty("os.name"));
    }

    /** For tests, which must not touch real settings. */
    ClientSetup(Path home, Map<String, String> environment, String os) {
        this.home = home;
        this.environment = environment;
        this.windows = os.startsWith("Windows");
        this.mac = os.startsWith("Mac");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").startsWith("Windows");
    }

    /** Every application DeadBean knows how to connect, whether it is installed or not. */
    public List<Client> clients() {
        Path data = applicationData();
        String restart = "Restart it to load DeadBean.";
        return List.of(
                new Client("claude-code", "Claude Code", home.resolve(".claude.json"), "Start a new session to use it.", Format.CLAUDE_CODE),
                new Client("claude-desktop", "Claude Desktop", claudeDesktop(data), restart, Format.SERVERS),
                new Client("codex", "Codex", home.resolve(".codex/config.toml"), "Start a new session to use it.", Format.TOML),
                new Client("cursor", "Cursor", home.resolve(".cursor/mcp.json"), "Cursor asks once whether DeadBean may be used.", Format.SERVERS),
                new Client("copilot", "GitHub Copilot in VS Code and the terminal", copilot(), restart, Format.COPILOT),
                new Client("gemini", "Gemini CLI", home.resolve(".gemini/settings.json"), "Start a new session to use it.", Format.SERVERS),
                new Client("windsurf", "Windsurf", home.resolve(".codeium/windsurf/mcp_config.json"), restart, Format.SERVERS),
                new Client("zed", "Zed", (windows ? data.resolve("Zed") : home.resolve(".config/zed")).resolve("settings.json"), "Zed picks it up right away.", Format.ZED));
    }

    public Client client(String id) {
        return clients().stream().filter(client -> client.id().equals(id)).findFirst().orElseThrow(() ->
                new IllegalArgumentException("Unknown application '" + id + "'. Known: " + String.join(", ", clients().stream().map(Client::id).toList())));
    }

    private Path applicationData() {
        if (windows) {
            String folder = environment.get("APPDATA");
            return folder == null ? home.resolve("AppData/Roaming") : Path.of(folder);
        }
        return mac ? home.resolve("Library/Application Support") : home.resolve(".config");
    }

    private Path claudeDesktop(Path data) {
        if (windows) {
            String local = environment.get("LOCALAPPDATA");
            Path packages = (local == null ? home.resolve("AppData/Local") : Path.of(local)).resolve("Packages");
            // The version from the Microsoft Store keeps its settings in a folder of its own.
            if (Files.isDirectory(packages)) {
                try (DirectoryStream<Path> found = Files.newDirectoryStream(packages, "Claude_*")) {
                    for (Path folder : found) {
                        Path settings = folder.resolve("LocalCache/Roaming/Claude");
                        if (Files.isDirectory(settings)) {
                            return settings.resolve("claude_desktop_config.json");
                        }
                    }
                } catch (IOException e) {
                    // The usual place, then.
                }
            }
        }
        return data.resolve("Claude/claude_desktop_config.json");
    }

    private Path copilot() {
        String folder = environment.get("COPILOT_HOME");
        return (folder == null || folder.isBlank() ? home.resolve(".copilot") : Path.of(folder)).resolve("mcp-config.json");
    }

    public State state(Client client) {
        if (Files.isRegularFile(client.file())) {
            try {
                String text = Files.readString(client.file());
                boolean known = client.format() == Format.TOML ? tomlSection().matcher(text).find()
                        : JsonParser.parseString(text) instanceof JsonObject root && Json.objectAt(root, client.format().key) != null
                        && Json.objectAt(root, client.format().key).has(NAME);
                return known ? State.CONNECTED : State.AVAILABLE;
            } catch (IOException | JsonParseException e) {
                return State.AVAILABLE;
            }
        }
        boolean installed = client.format() == Format.CLAUDE_CODE ? find("claude") != null
                : Files.isDirectory(client.file().getParent()) || client.id().equals("copilot") && Files.isDirectory(applicationData().resolve("Code"));
        return installed ? State.AVAILABLE : State.MISSING;
    }

    // ---- what to write

    private static JsonObject entry(Client client, Launch launch) {
        JsonObject entry = new JsonObject();
        if (client.format() == Format.COPILOT || client.format() == Format.CLAUDE_CODE) {
            entry.addProperty("type", "stdio");
        }
        entry.addProperty("command", launch.command());
        entry.add("args", Json.array(launch.arguments().toArray()));
        if (client.format() == Format.COPILOT) {
            entry.add("tools", Json.array("*"));
        }
        return entry;
    }

    /** What to do by hand to connect an application. */
    public String instructions(Client client, Launch launch) {
        return switch (client.format()) {
            case CLAUDE_CODE -> "Run this command:\n\nclaude mcp add --transport stdio --scope user " + NAME + " -- " + launch.line();
            case TOML -> "Add this to " + client.file() + ":\n\n" + toml(launch);
            default -> "Add this to " + client.file() + ":\n\n" + PRETTY.toJson(Json.object(client.format().key, Json.object(NAME, entry(client, launch))));
        };
    }

    /** The settings most applications understand, for those DeadBean does not know. */
    public static String generic(Launch launch) {
        return PRETTY.toJson(Json.object("mcpServers", Json.object(NAME, Json.object("command", launch.command(), "args", launch.arguments()))));
    }

    /** The same for a server that is reached over HTTP. */
    public static String generic(String url, String token) {
        return PRETTY.toJson(Json.object("mcpServers", Json.object(NAME, Json.object("type", "http", "url", url,
                "headers", token == null ? null : Json.object("Authorization", "Bearer " + token)))));
    }

    /**
     * Adds DeadBean to an application's settings, or updates it.
     *
     * @return what was done, for people
     * @throws IOException saying what to do by hand when the settings cannot be changed safely
     */
    public String connect(Client client, Launch launch) throws IOException {
        if (client.format() == Format.CLAUDE_CODE) {
            return connectClaudeCode(client, launch);
        }
        String before = Files.exists(client.file()) ? Files.readString(client.file()) : null;
        String after;
        if (client.format() == Format.TOML) {
            String rest = before == null ? "" : tomlSection().matcher(before).replaceAll("").stripTrailing();
            after = (rest.isEmpty() ? "" : rest + "\n\n") + toml(launch);
        } else {
            JsonObject root = settings(client, before, launch);
            JsonObject servers = Json.objectAt(root, client.format().key);
            if (servers == null) {
                servers = new JsonObject();
                root.add(client.format().key, servers);
            }
            servers.add(NAME, entry(client, launch));
            after = PRETTY.toJson(root) + "\n";
        }
        write(client.file(), before, after);
        return "Connected " + client.name() + ". " + client.afterwards() + "\nChanged " + client.file() + (before == null ? "" : ", and kept the previous version next to it.");
    }

    /** Takes DeadBean out of an application's settings again. */
    public String disconnect(Client client) throws IOException {
        if (state(client) != State.CONNECTED) {
            return client.name() + " is not connected.";
        }
        if (client.format() == Format.CLAUDE_CODE) {
            run(List.of(requireClaude(client, null).toString(), "mcp", "remove", NAME, "--scope", "user"));
            return "Disconnected Claude Code.";
        }
        String before = Files.readString(client.file());
        String after;
        if (client.format() == Format.TOML) {
            after = tomlSection().matcher(before).replaceAll("").stripTrailing() + "\n";
        } else {
            JsonObject root = settings(client, before, null);
            Json.objectAt(root, client.format().key).remove(NAME);
            after = PRETTY.toJson(root) + "\n";
        }
        write(client.file(), before, after);
        return "Disconnected " + client.name() + ".";
    }

    /** Refuses files with comments and the like, because writing them back would lose something. */
    private JsonObject settings(Client client, String text, Launch launch) throws IOException {
        if (text == null || text.isBlank()) {
            return new JsonObject();
        }
        JsonReader reader = new JsonReader(new StringReader(text.startsWith("\uFEFF") ? text.substring(1) : text));
        reader.setStrictness(Strictness.STRICT);
        try {
            JsonElement parsed = new Gson().getAdapter(JsonElement.class).read(reader);
            if (parsed instanceof JsonObject root && (!root.has(client.format().key) || root.get(client.format().key).isJsonObject())) {
                return root;
            }
        } catch (IOException | JsonParseException | IllegalStateException e) {
            // Explained below.
        }
        throw new IOException("The settings of " + client.name() + " contain comments or something else that DeadBean would destroy, so nothing was changed."
                + (launch == null ? "" : "\n" + instructions(client, launch)));
    }

    private static Pattern tomlSection() {
        return Pattern.compile("(?ms)^\\[mcp_servers\\.(?:" + NAME + "|\"" + NAME + "\")(?:\\.[^\\]]+)?\\][^\\n]*\\n?.*?(?=^\\[|\\z)");
    }

    /** JSON strings and arrays of strings are valid TOML as well. */
    private static String toml(Launch launch) {
        return "[mcp_servers." + NAME + "]\ncommand = " + Json.COMPACT.toJson(launch.command()) + "\nargs = " + Json.COMPACT.toJson(launch.arguments()) + "\n";
    }

    private static void write(Path file, String before, String after) throws IOException {
        Files.createDirectories(file.getParent());
        if (before != null) {
            Files.writeString(file.resolveSibling(file.getFileName() + ".before-deadbean"), before);
        }
        Path temporary = Files.createTempFile(file.getParent(), ".deadbean", ".tmp");
        try {
            Files.writeString(temporary, after);
            // Settings may be links into a folder that is kept under version control.
            Files.move(temporary, Files.exists(file) ? file.toRealPath() : file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    // ---- Claude Code

    private Path find(String program) {
        for (String folder : environment.getOrDefault("PATH", environment.getOrDefault("Path", "")).split(Pattern.quote(File.pathSeparator))) {
            for (String ending : windows ? List.of(".exe", ".cmd") : List.of("")) {
                try {
                    Path file = Path.of(folder, program + ending);
                    if (!folder.isBlank() && Files.isRegularFile(file)) {
                        return file;
                    }
                } catch (InvalidPathException e) {
                    // Search paths collect odd entries over the years.
                }
            }
        }
        Path own = home.resolve(".local/bin").resolve(program + (windows ? ".exe" : ""));
        return Files.isRegularFile(own) ? own : null;
    }

    private Path requireClaude(Client client, Launch launch) throws IOException {
        Path claude = find("claude");
        if (claude == null) {
            throw new IOException("The claude command was not found." + (launch == null ? " Run this where it is available:\n\nclaude mcp remove " + NAME + " --scope user"
                    : " Where it is available, connect it by hand. " + instructions(client, launch)));
        }
        return claude;
    }

    private String connectClaudeCode(Client client, Launch launch) throws IOException {
        String claude = requireClaude(client, launch).toString();
        if (state(client) == State.CONNECTED) {
            run(List.of(claude, "mcp", "remove", NAME, "--scope", "user"));
        }
        List<String> command = new ArrayList<>(List.of(claude, "mcp", "add", "--transport", "stdio", "--scope", "user", NAME, "--", launch.command()));
        command.addAll(launch.arguments());
        run(command);
        return "Connected Claude Code for all your projects. " + client.afterwards();
    }

    private static void run(List<String> command) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroy();
                throw new IOException(command.get(0) + " did not finish");
            }
        } catch (InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
        if (process.exitValue() != 0) {
            throw new IOException(output.isEmpty() ? command.get(0) + " failed" : output);
        }
    }
}
