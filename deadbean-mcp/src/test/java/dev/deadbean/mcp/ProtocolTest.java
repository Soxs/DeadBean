package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.fixtures.SampleProgram;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Work;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the protocol promises, apart from the tools themselves. */
class ProtocolTest {
    private static final String META = "io.modelcontextprotocol/";

    @TempDir
    Path folder;
    private DeadBean app;
    private McpServer server;
    private final List<Client> clients = new ArrayList<>();
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);

    @BeforeEach
    void start() throws Exception {
        app = new DeadBean(folder.resolve("home"));
        app.open(SampleProgram.create(folder), Work.NONE);
        app.plugins().tools().add(Tool.named("wait", "Waits until it is cancelled").readOnly().run(call -> {
            started.countDown();
            try {
                while (true) {
                    call.work().check();
                    Thread.sleep(5);
                }
            } finally {
                stopped.countDown();
            }
        }));
        app.plugins().tools().add(Tool.named("count", "Reports progress").readOnly().run(call -> {
            for (int phase = 0; phase < 2; phase++) {
                for (int i = 0; i <= 3; i++) {
                    call.work().progress(i, 3, "Phase " + phase);
                    Thread.sleep(120);
                }
            }
            return "done";
        }));
        server = new McpServer(app, Access.FULL);
    }

    @AfterEach
    void stop() {
        clients.forEach(Client::close);
        server.close();
        app.close();
    }

    private Client connect(boolean modern) {
        Client client = Client.connect(server, Access.FULL, modern);
        clients.add(client);
        return client;
    }

    private static List<String> names(JsonArray items, String key) {
        return items.asList().stream().map(item -> item.getAsJsonObject().get(key).getAsString()).toList();
    }

    // ---- older versions

    @Test
    void handshakeAgreesOnAVersion() {
        Client client = connect(false);
        JsonObject result = client.request("initialize", "protocolVersion", "2024-11-05", "capabilities", new JsonObject());
        assertEquals("2024-11-05", result.get("protocolVersion").getAsString());
        assertEquals("deadbean", result.getAsJsonObject("serverInfo").get("name").getAsString());
        assertTrue(result.get("instructions").getAsString().contains("open_file"));
        assertTrue(result.getAsJsonObject("capabilities").getAsJsonObject("resources").get("subscribe").getAsBoolean());
        // An unknown version gets the newest one this server shares with such clients.
        assertEquals("2025-11-25", client.request("initialize", "protocolVersion", "1999-01-01", "capabilities", new JsonObject()).get("protocolVersion").getAsString());
        assertEquals(new JsonObject(), client.request("ping"));
        assertEquals(-32601, client.refused("nonsense/method").get("code").getAsInt());
    }

    @Test
    void malformedMessagesGetErrors() throws Exception {
        Client client = connect(false);
        client.sendLine("{not json");
        assertEquals(-32700, client.queue(-1).poll(10, TimeUnit.SECONDS).getAsJsonObject("error").get("code").getAsInt());
        client.sendLine("42");
        assertEquals(-32600, client.queue(-1).poll(10, TimeUnit.SECONDS).getAsJsonObject("error").get("code").getAsInt());
        client.sendLine("{\"jsonrpc\":\"2.0\",\"id\":900}");
        assertEquals(-32600, client.await(900).getAsJsonObject("error").get("code").getAsInt());
        client.sendLine("[{\"jsonrpc\":\"2.0\",\"id\":901,\"method\":\"ping\"},{\"jsonrpc\":\"2.0\",\"id\":902,\"method\":\"ping\"}]");
        assertTrue(client.await(901).has("result"));
        assertTrue(client.await(902).has("result"));
        client.sendLine("");
        assertEquals(new JsonObject(), client.request("ping"));
    }

    @Test
    void toolsAreDescribed() {
        JsonArray tools = connect(false).request("tools/list").getAsJsonArray("tools");
        for (var item : tools) {
            JsonObject tool = item.getAsJsonObject();
            String name = tool.get("name").getAsString();
            assertTrue(name.matches("[a-z_]{3,40}"), name);
            assertEquals("object", tool.getAsJsonObject("inputSchema").get("type").getAsString(), name);
            assertNotNull(tool.getAsJsonObject("annotations").get("readOnlyHint"), name);
            String description = tool.get("description").getAsString();
            assertTrue(description.length() > 10 && description.length() < 700, name + " " + description.length());
            tool.getAsJsonObject("inputSchema").getAsJsonObject("properties").entrySet()
                    .forEach(property -> assertTrue(property.getValue().getAsJsonObject().has("description"), name + "." + property.getKey()));
        }
        // Everything the instructions and prompts send agents to has to exist.
        List<String> known = names(tools, "name");
        for (String mentioned : List.of("open_file", "overview", "search", "query", "usages", "decompile", "disassemble", "edit_method", "assemble", "history", "save", "deobfuscate",
                "suggest_names", "rename", "run_method", "help", "call_graph", "compare", "match_versions", "plugin_create", "plugin_build")) {
            assertTrue(known.contains(mentioned), mentioned);
        }
    }

    @Test
    void theGuideNamesEveryToolAndPrompt() {
        Client client = connect(false);
        String guide = Guides.text("agents");
        for (var tool : client.request("tools/list").getAsJsonArray("tools")) {
            String name = tool.getAsJsonObject().get("name").getAsString();
            assertTrue(guide.contains("`" + name + "`") || List.of("wait", "count").contains(name), name);
        }
        names(client.request("prompts/list").getAsJsonArray("prompts"), "title").forEach(title -> assertTrue(guide.contains(title), title));
        for (ClientSetup.Client application : new ClientSetup().clients()) {
            assertTrue(guide.contains("| `" + application.id() + "` | " + application.name() + " |"), application.id());
        }
        assertTrue(guide.contains("127.0.0.1:" + AgentSettings.DEFAULT_PORT));
    }

    @Test
    void unknownToolsAreProtocolErrors() {
        JsonObject error = connect(false).refused("tools/call", "name", "no_such_tool");
        assertEquals(-32602, error.get("code").getAsInt());
        assertTrue(error.get("message").getAsString().contains("no_such_tool"));
    }

    @Test
    void resourcesCanBeReadAndWatched() throws Exception {
        Client client = connect(false);
        String id = app.active().id();
        List<String> uris = names(client.request("resources/list").getAsJsonArray("resources"), "uri");
        assertTrue(uris.contains("deadbean://workspaces") && uris.contains("deadbean://guide/assembly"), uris::toString);
        assertEquals(3, client.request("resources/templates/list").getAsJsonArray("resourceTemplates").size());
        String uri = "deadbean://workspace/" + id + "/java/com.example.License";
        JsonObject content = client.request("resources/read", "uri", uri).getAsJsonArray("contents").get(0).getAsJsonObject();
        assertTrue(content.get("text").getAsString().contains("class License"));
        assertEquals("AQIDAP8=", client.request("resources/read", "uri", "deadbean://workspace/" + id + "/file/icon.bin")
                .getAsJsonArray("contents").get(0).getAsJsonObject().get("blob").getAsString());
        JsonObject missing = client.refused("resources/read", "uri", "deadbean://workspace/" + id + "/java/no.Such");
        assertEquals(-32002, missing.get("code").getAsInt());

        client.request("resources/subscribe", "uri", uri);
        client.call("edit_method", "class", "License", "member", "isValid", "source", "public boolean isValid() { return true; }");
        assertEquals(uri, client.heard("notifications/resources/updated").getAsJsonObject("params").get("uri").getAsString());
        client.request("resources/unsubscribe", "uri", uri);
    }

    @Test
    void promptsAreFilledIn() {
        Client client = connect(false);
        assertTrue(names(client.request("prompts/list").getAsJsonArray("prompts"), "name").containsAll(List.of("analyze", "deobfuscate", "explain", "change")));
        JsonObject prompt = client.request("prompts/get", "name", "analyze", "arguments", Json.object("file", "a.jar"));
        assertTrue(prompt.getAsJsonArray("messages").get(0).getAsJsonObject().getAsJsonObject("content").get("text").getAsString().contains("a.jar"));
        assertEquals(-32602, client.refused("prompts/get", "name", "analyze").get("code").getAsInt());
        assertEquals(-32602, client.refused("prompts/get", "name", "nothing").get("code").getAsInt());
        JsonObject completion = client.request("completion/complete", "ref", Json.object("type", "ref/prompt", "name", "explain"), "argument", Json.object("name", "class", "value", "lic"))
                .getAsJsonObject("completion");
        assertEquals("[\"com.example.License\"]", completion.get("values").toString());
        assertEquals("[\"isValid\"]", client.request("completion/complete", "ref", Json.object("type", "ref/prompt", "name", "explain"),
                "argument", Json.object("name", "member", "value", "isV"), "context", Json.object("arguments", Json.object("class", "com.example.License")))
                .getAsJsonObject("completion").get("values").toString());
    }

    @Test
    void requestsCanBeCancelled() throws Exception {
        Client client = connect(false);
        int id = client.start("tools/call", Json.object("name", "wait"));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        client.send(Json.object("jsonrpc", "2.0", "method", "notifications/cancelled", "params", Json.object("requestId", id)));
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        // The connection stays usable, and the cancelled request gets no answer.
        client.request("ping");
        assertNull(client.queue(id).poll(200, TimeUnit.MILLISECONDS));
    }

    /** Serves a fixed input, as when requests are piped into the command. */
    private List<JsonObject> pipe(Duration grace, JsonObject... requests) {
        String input = Stream.of(requests).map(request -> request + "\n").collect(Collectors.joining());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        LineTransport transport = new LineTransport(server, new LineQueue(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8))), output, Access.FULL);
        transport.grace = grace;
        transport.run();
        return output.toString(StandardCharsets.UTF_8).lines().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
    }

    private static JsonObject message(int id, String method, JsonObject params) {
        return Json.object("jsonrpc", "2.0", "id", id, "method", method, "params", params);
    }

    @Test
    void requestsAreAnsweredAfterTheInputHasEnded() {
        List<JsonObject> answers = pipe(LineTransport.GRACE,
                message(1, "initialize", Json.object("protocolVersion", "2025-11-25", "capabilities", new JsonObject(), "clientInfo", Json.object("name", "test", "version", "1"))),
                Json.object("jsonrpc", "2.0", "method", "notifications/initialized"),
                message(2, "tools/call", Json.object("name", "count", "arguments", new JsonObject())),
                message(3, "tools/call", Json.object("name", "list_workspaces", "arguments", new JsonObject())));
        assertEquals(Set.of(1, 2, 3), answers.stream().filter(answer -> answer.has("result")).map(answer -> answer.get("id").getAsInt()).collect(Collectors.toSet()), answers::toString);
    }

    @Test
    void leavingStopsWhatNeverEnds() throws Exception {
        JsonObject meta = Json.object(META + "protocolVersion", McpServer.MODERN, META + "clientCapabilities", new JsonObject());
        long before = System.nanoTime();
        pipe(LineTransport.GRACE, message(1, "subscriptions/listen", Json.object("_meta", meta, "notifications", Json.object("toolsListChanged", true))));
        assertTrue(System.nanoTime() - before < LineTransport.GRACE.toNanos() / 2, "a subscription does not hold up the end");

        pipe(Duration.ofMillis(300), message(1, "tools/call", Json.object("_meta", meta, "name", "wait", "arguments", new JsonObject())));
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
    }

    @Test
    void progressOnlyGrows() {
        Client client = connect(false);
        assertEquals("done", Client.textOf(client.request("tools/call", "name", "count", "_meta", Json.object("progressToken", "p1"))));
        List<Double> values = client.notifications.stream().filter(message -> "notifications/progress".equals(Json.textAt(message, "method")))
                .map(message -> message.getAsJsonObject("params")).peek(params -> assertEquals("p1", params.get("progressToken").getAsString()))
                .map(params -> params.get("progress").getAsDouble()).toList();
        assertTrue(values.size() >= 4, values::toString);
        for (int i = 1; i < values.size(); i++) {
            assertTrue(values.get(i) > values.get(i - 1), values::toString);
        }
        client.notifications.clear();
        client.request("tools/call", "name", "count");
        assertTrue(client.notifications.isEmpty(), "progress was not asked for");
    }

    // ---- the current version

    @Test
    void everyResultSaysWhoAnswered() {
        Client client = connect(true);
        JsonObject discovered = client.request("server/discover");
        assertEquals("[\"2026-07-28\",\"2025-11-25\",\"2025-06-18\",\"2025-03-26\",\"2024-11-05\"]", discovered.get("supportedVersions").toString());
        for (JsonObject result : List.of(discovered, client.request("tools/list"), client.request("resources/list"), client.callRaw("overview"))) {
            assertEquals("complete", result.get("resultType").getAsString());
            assertEquals("deadbean", result.getAsJsonObject("_meta").getAsJsonObject(META + "serverInfo").get("name").getAsString());
        }
        assertTrue(client.request("tools/list").has("ttlMs"));
        assertEquals(-32601, client.refused("ping").get("code").getAsInt(), "ping no longer exists");
        assertEquals(-32602, client.refused("resources/read", "uri", "deadbean://nothing").get("code").getAsInt());
    }

    @Test
    void requestsHaveToDescribeThemselves() {
        Client client = connect(true);
        client.sendLine("{\"jsonrpc\":\"2.0\",\"id\":700,\"method\":\"server/discover\"}");
        assertEquals(-32602, client.await(700).getAsJsonObject("error").get("code").getAsInt());
        client.sendLine("{\"jsonrpc\":\"2.0\",\"id\":701,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"" + META + "protocolVersion\":\"2099-01-01\"}}}");
        JsonObject error = client.await(701).getAsJsonObject("error");
        assertEquals(-32022, error.get("code").getAsInt());
        assertEquals("2099-01-01", error.getAsJsonObject("data").get("requested").getAsString());
        client.sendLine("{\"jsonrpc\":\"2.0\",\"id\":702,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"" + META + "protocolVersion\":\"2026-07-28\"}}}");
        assertEquals(-32602, client.await(702).getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    void subscriptionsDeliverWhatWasAskedFor() throws Exception {
        Client client = connect(true);
        String id = app.active().id();
        String uri = "deadbean://workspace/" + id + "/assembly/com.example.License";
        int request = client.start("subscriptions/listen", Json.object("notifications", Json.object("toolsListChanged", true, "resourceSubscriptions", Json.array(uri))));
        JsonObject acknowledged = client.heard("notifications/subscriptions/acknowledged").getAsJsonObject("params");
        assertEquals(request, acknowledged.getAsJsonObject("_meta").get(META + "subscriptionId").getAsInt());
        assertFalse(acknowledged.getAsJsonObject("notifications").has("resourcesListChanged"));
        client.call("edit_method", "class", "License", "member", "isValid", "source", "public boolean isValid() { return true; }");
        assertEquals(uri, client.heard("notifications/resources/updated").getAsJsonObject("params").get("uri").getAsString());
        server.setAccess(Access.READ);
        client.heard("notifications/tools/list_changed");
        assertFalse(client.toolNames().contains("edit_method"));
        assertTrue(client.notifications.stream().noneMatch(message -> "notifications/resources/list_changed".equals(Json.textAt(message, "method"))));
        client.send(Json.object("jsonrpc", "2.0", "method", "notifications/cancelled", "params", Json.object("requestId", request)));
        for (int i = 0; server.clients() > 0 && i < 200; i++) {
            Thread.sleep(10);
        }
        assertEquals(0, server.clients());
    }

    @Test
    void theUserIsAskedWhenTheClientCanDoThat() {
        Client client = connect(true);
        client.capabilities = JsonParser.parseString("{\"elicitation\": {\"form\": {}}}").getAsJsonObject();
        client.call("write_file", "path", "a.txt", "text", "x");
        String id = app.active().id();
        JsonObject arguments = Json.object("workspace", id);
        JsonObject asked = client.request("tools/call", "name", "close_workspace", "arguments", arguments);
        assertEquals("input_required", asked.get("resultType").getAsString());
        JsonObject question = asked.getAsJsonObject("inputRequests").getAsJsonObject("discard_changes");
        assertEquals("elicitation/create", question.get("method").getAsString());
        assertTrue(question.getAsJsonObject("params").get("message").getAsString().contains("unsaved changes"));

        JsonObject refusal = client.request("tools/call", "name", "close_workspace", "arguments", arguments,
                "inputResponses", Json.object("discard_changes", Json.object("action", "decline")));
        assertTrue(refusal.get("isError").getAsBoolean());
        assertEquals(1, app.workspaces().size());
        JsonObject agreed = client.request("tools/call", "name", "close_workspace", "arguments", arguments,
                "inputResponses", Json.object("discard_changes", Json.object("action", "accept", "content", Json.object("discard_changes", true))));
        assertFalse(agreed.get("isError").getAsBoolean());
        assertEquals(0, app.workspaces().size());
    }

    // ---- access

    @Test
    void accessLevelsLimitWhatIsOffered() {
        Client reader = Client.connect(server, Access.READ, true);
        Client editor = Client.connect(server, Access.EDIT, true);
        clients.addAll(List.of(reader, editor));
        assertFalse(reader.toolNames().contains("rename"));
        assertTrue(reader.toolNames().contains("decompile"));
        assertTrue(editor.toolNames().contains("rename"));
        assertFalse(editor.toolNames().contains("run_script"));
        assertTrue(connect(true).toolNames().contains("run_script"));
        JsonObject error = reader.refused("tools/call", "name", "rename", "arguments", new JsonObject());
        assertTrue(error.get("message").getAsString().contains("access level"), error::toString);
    }
}
