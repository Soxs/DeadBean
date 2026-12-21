package dev.deadbean.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.swing.JDialog;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.deadbean.mcp.Access;
import dev.deadbean.mcp.LocalLink;
import dev.deadbean.search.SearchService;
import dev.deadbean.workspace.Workspace;

/** Takes the pictures for the documentation: {@code Screenshots <folder> <theme>}. */
final class Screenshots {
    private static final String UPDATER = "com/acme/updater/Updater";
    private static final String TELEMETRY = "com/acme/updater/Telemetry";

    private final Driver driver;
    private final Workbench bench;
    private final Path folder;

    private Screenshots(Driver driver, Path folder) {
        this.driver = driver;
        this.bench = driver.bench;
        this.folder = folder;
    }

    public static void main(String[] arguments) throws Exception {
        Path home = Files.createTempDirectory("deadbean-pictures");
        Path program = DemoProgram.create(home.resolve("acme-updater.jar"));
        int code = 0;
        try (Driver driver = new Driver(home.resolve("home"), arguments[1])) {
            new Screenshots(driver, Path.of(arguments[0]).resolve(arguments[1])).take(program);
        } catch (Throwable e) {
            e.printStackTrace();
            code = 1;
        }
        System.exit(code);
    }

    private void picture(String name) {
        picture(name, bench.frame);
    }

    private void picture(String name, Window window) {
        Driver.pause(350);
        Driver.picture(window, folder.resolve(name + ".png"));
    }

    private static <T extends Component> T find(Container container, Class<T> type) {
        for (Component child : container.getComponents()) {
            T found = type.isInstance(child) ? type.cast(child) : child instanceof Container inner ? find(inner, type) : null;
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void dialog(String name, JDialog dialog) {
        Driver.run(() -> {
            dialog.setFocusableWindowState(false);
            dialog.setLocation(-6000, -6000);
            dialog.setVisible(true);
        });
        picture(name, dialog);
        Driver.run(dialog::dispose);
    }

    private void take(Path program) throws Exception {
        picture("welcome");
        driver.open(program);
        Workspace workspace = driver.app.active();
        picture("overview");

        ClassEditor updater = driver.show(UPDATER);
        Driver.run(() -> {
            updater.show(UPDATER, "update", "(Ljava/lang/String;)Z");
            bench.frame.tree().reveal(workspace, UPDATER);
        });
        picture("java");
        Driver.run(() -> updater.select(ClassEditor.ASSEMBLY));
        Driver.await("the listing is there", () -> !updater.assembly().isLoading());
        Driver.pause(300);
        Driver.run(() -> updater.assembly().area.goTo(updater.assembly().area.text().indexOf("invokevirtual com.acme.updater.Updater.download")));
        picture("assembly");
        Driver.run(() -> updater.select(ClassEditor.GRAPH));
        picture("graph");
        Driver.run(() -> updater.select(ClassEditor.STRUCTURE));
        picture("structure");
        Driver.run(() -> {
            updater.select(ClassEditor.JAVA);
            bench.frame.search(null);
            bench.frame.searchPanel().run("methods where calls ~ \"openConnection\"", "Query language");
        });
        driver.settle();
        picture("search");
        Driver.run(() -> bench.frame.palette("up"));
        Driver.pause(300);
        picture("palette");
        Driver.run(() -> {
            bench.frame.palettePanel().close();
            bench.frame.toggleTools();
        });

        // Obfuscated code, and what is left of it.
        driver.show(TELEMETRY);
        picture("obfuscated");
        Driver.run(() -> DeobfuscateDialog.start(bench, workspace, driver.app.transformers().select(List.of()), SearchService.Scope.ALL, true));
        Driver.await("the preview is open", () -> bench.editors.current() instanceof CompareEditor editor && !editor.names().isEmpty());
        driver.settle();
        CodeArea comparison = Driver.get(() -> find(bench.editors.current().component(), CodeArea.class));
        Driver.run(() -> comparison.goTo(comparison.text().indexOf("case 7:")));
        picture("deobfuscate");
        Driver.run(() -> bench.actions.callGraph(workspace, TELEMETRY, "a", "(Ljava/lang/String;I)Ljava/lang/String;"));
        driver.settle();
        picture("calls");

        try (Agent agent = new Agent(driver)) {
            agent.call("overview");
            agent.call("search", "text", "http", "in", "strings");
            agent.call("decompile", "class", "Telemetry");
            agent.call("deobfuscate", "package", "com.acme.updater");
            agent.call("usages", "class", "Telemetry", "member", "report");
            agent.call("edit_method", "class", "Telemetry", "member", "report", "source", "static void report(String event, int count) {\n}");
            showAgent();
        }
        Driver.run(() -> bench.frame.showHistory());
        picture("history");

        Driver.run(() -> {
            bench.frame.toggleTools();
            bench.showGuide("assembly");
        });
        picture("guide");
        Driver.run(() -> bench.editors.open(new ScriptEditor(bench, null)));
        picture("script");

        dialog("connect", Driver.get(() -> new AgentDialog(bench)));
        dialog("deobfuscate-dialog", Driver.get(() -> new DeobfuscateDialog(bench, null)));
        dialog("settings", Driver.get(() -> new SettingsDialog(bench)));
        dialog("plugins", Driver.get(() -> new PluginDialog(bench)));
        RunDialog run = Driver.get(() -> new RunDialog(bench, workspace, "com/acme/updater/License", "isValid", "()Z"));
        dialog("run", run.window());
    }

    private void showAgent() {
        Driver.await("the agent shows up", () -> bench.server.clients() == 1);
        Driver.run(() -> {
            bench.editors.closeAll(editor -> editor instanceof CompareEditor || editor instanceof CallGraphEditor);
            bench.actions.compareWithOriginal();
            bench.frame.showAgents();
            bench.frame.updateAgents();
        });
        driver.settle();
        picture("agents");
    }

    /** Connects the way {@code deadbean mcp} does, so the pictures show what really happens. */
    private static final class Agent implements AutoCloseable {
        private final Socket socket;
        private final BufferedReader in;
        private int id;

        Agent(Driver driver) throws IOException {
            driver.bench.startLink();
            socket = LocalLink.connect(driver.app.home(), Access.FULL);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            JsonObject client = new JsonObject();
            client.addProperty("name", "example");
            client.addProperty("version", "1");
            JsonObject params = new JsonObject();
            params.addProperty("protocolVersion", "2025-11-25");
            params.add("capabilities", new JsonObject());
            params.add("clientInfo", client);
            request("initialize", params);
            write("{\"jsonrpc\": \"2.0\", \"method\": \"notifications/initialized\"}");
        }

        private void write(String line) throws IOException {
            socket.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
        }

        private JsonObject request(String method, JsonObject params) throws IOException {
            JsonObject message = new JsonObject();
            message.addProperty("jsonrpc", "2.0");
            message.addProperty("id", ++id);
            message.addProperty("method", method);
            message.add("params", params);
            write(message.toString());
            while (true) {
                JsonObject answer = JsonParser.parseString(in.readLine()).getAsJsonObject();
                if (answer.has("id") && answer.get("id").getAsInt() == id) {
                    return answer.getAsJsonObject("result");
                }
            }
        }

        void call(String tool, String... arguments) throws IOException {
            JsonObject given = new JsonObject();
            for (int i = 0; i < arguments.length; i += 2) {
                given.addProperty(arguments[i], arguments[i + 1]);
            }
            JsonObject params = new JsonObject();
            params.addProperty("name", tool);
            params.add("arguments", given);
            JsonObject result = request("tools/call", params);
            if (result == null || result.has("isError") && result.get("isError").getAsBoolean()) {
                throw new IllegalStateException(tool + " failed: " + result);
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
