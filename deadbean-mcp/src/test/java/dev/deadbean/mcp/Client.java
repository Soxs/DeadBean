package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** A small MCP client that talks to a server over a pair of streams. */
final class Client implements AutoCloseable {
    private final OutputStream out;
    private final AtomicInteger ids = new AtomicInteger();
    private final Map<Integer, BlockingQueue<JsonObject>> answers = new ConcurrentHashMap<>();
    final List<JsonObject> notifications = new CopyOnWriteArrayList<>();
    final Thread reader;
    final boolean modern;
    JsonObject capabilities = new JsonObject();

    Client(InputStream in, OutputStream out, boolean modern) {
        this.out = out;
        this.modern = modern;
        this.reader = Thread.ofPlatform().daemon().start(() -> read(in));
    }

    /** Connects to a server in the same process, through its line transport. */
    static Client connect(McpServer server, Access limit, boolean modern) {
        // Not Java's pipes: those break as soon as the thread that wrote last has ended.
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket clientSide = new Socket(listener.getInetAddress(), listener.getLocalPort());
            Socket serverSide = listener.accept();
            Thread.ofPlatform().daemon().start(() -> {
                try (serverSide) {
                    new LineTransport(server, new LineQueue(serverSide.getInputStream()), serverSide.getOutputStream(), limit).run();
                } catch (IOException e) {
                    // The client went away.
                }
            });
            Client client = new Client(clientSide.getInputStream(), clientSide.getOutputStream(), modern);
            if (!modern) {
                client.handshake();
            }
            return client;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    JsonObject handshake() {
        JsonObject result = request("initialize", "protocolVersion", "2025-11-25", "capabilities", new JsonObject(), "clientInfo", Json.object("name", "test", "version", "1"));
        send(Json.object("jsonrpc", "2.0", "method", "notifications/initialized"));
        return result;
    }

    private void read(InputStream in) {
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) {
                JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                if (message.has("method")) {
                    notifications.add(message);
                } else {
                    queue(message.get("id").isJsonPrimitive() ? message.get("id").getAsInt() : -1).add(message);
                }
            }
        } catch (IOException e) {
            // Disconnected.
        }
    }

    BlockingQueue<JsonObject> queue(int id) {
        return answers.computeIfAbsent(id, key -> new LinkedBlockingQueue<>());
    }

    void send(JsonObject message) {
        sendLine(Json.COMPACT.toJson(message));
    }

    synchronized void sendLine(String line) {
        try {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sends a request and returns its id. */
    int start(String method, JsonObject params) {
        int id = ids.incrementAndGet();
        JsonObject content = params.deepCopy();
        if (modern) {
            JsonObject meta = Json.objectAt(content, "_meta") == null ? new JsonObject() : Json.objectAt(content, "_meta");
            meta.addProperty("io.modelcontextprotocol/protocolVersion", McpServer.MODERN);
            meta.add("io.modelcontextprotocol/clientCapabilities", capabilities);
            content.add("_meta", meta);
        }
        send(Json.object("jsonrpc", "2.0", "id", id, "method", method, "params", content));
        return id;
    }

    JsonObject await(int id) {
        try {
            JsonObject answer = queue(id).poll(20, TimeUnit.SECONDS);
            assertNotNull(answer, "no answer");
            return answer;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sends a request that must succeed. Parameters are pairs of name and value. */
    JsonObject request(String method, Object... params) {
        JsonObject answer = await(start(method, Json.object(params)));
        assertTrue(answer.has("result"), answer::toString);
        return answer.getAsJsonObject("result");
    }

    /** Sends a request that must be refused, and returns the error. */
    JsonObject refused(String method, Object... params) {
        JsonObject answer = await(start(method, Json.object(params)));
        assertTrue(answer.has("error"), answer::toString);
        return answer.getAsJsonObject("error");
    }

    JsonObject callRaw(String tool, Object... arguments) {
        return request("tools/call", "name", tool, "arguments", Json.object(arguments));
    }

    static String textOf(JsonObject result) {
        JsonArray content = result.getAsJsonArray("content");
        return content.get(0).getAsJsonObject().get("text").getAsString();
    }

    /** Calls a tool that must succeed. */
    String call(String tool, Object... arguments) {
        JsonObject result = callRaw(tool, arguments);
        assertFalse(result.get("isError").getAsBoolean(), () -> tool + ": " + textOf(result));
        return textOf(result);
    }

    /** Calls a tool that must fail, and returns what it says. */
    String fail(String tool, Object... arguments) {
        JsonObject result = callRaw(tool, arguments);
        assertTrue(result.get("isError").getAsBoolean(), () -> tool + " should have failed: " + textOf(result));
        return textOf(result);
    }

    List<String> toolNames() {
        return request("tools/list").getAsJsonArray("tools").asList().stream().map(JsonElement::getAsJsonObject).map(tool -> tool.get("name").getAsString()).toList();
    }

    /** Waits until a notification of this kind has arrived. */
    JsonObject heard(String method) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            for (JsonObject message : notifications) {
                if (method.equals(Json.textAt(message, "method"))) {
                    return message;
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("no " + method + " among " + notifications);
    }

    @Override
    public void close() {
        try {
            out.close();
        } catch (IOException e) {
            // Already closed.
        }
    }
}
