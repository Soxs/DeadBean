package dev.deadbean.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The Streamable HTTP transport at {@code /mcp}. Listens on this computer only, refuses requests that web pages
 * send behind the user's back, and asks for a token.
 */
public final class HttpTransport implements AutoCloseable {
    private static final int LARGEST_REQUEST = 32 << 20;
    private static final int KEEP_ALIVE_SECONDS = 15;
    private static final long FORGET_NANOS = TimeUnit.HOURS.toNanos(2);

    private final McpServer server;
    private final String token;
    private final HttpServer http;
    /** Sessions exist only for clients that start with a handshake. */
    private final Map<String, Connection> sessions = new ConcurrentHashMap<>();
    private final CountDownLatch closed = new CountDownLatch(1);

    /**
     * @param port  0 to pick a free one
     * @param token what clients must send as a bearer token, or null to let every local program in
     */
    public HttpTransport(McpServer server, int port, String token) throws IOException {
        this.server = server;
        this.token = token;
        this.http = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/", this::handle);
        http.start();
    }

    public int port() {
        return http.getAddress().getPort();
    }

    public String url() {
        return "http://127.0.0.1:" + port() + "/mcp";
    }

    @Override
    public void close() {
        closed.countDown();
        sessions.values().forEach(server::disconnected);
        http.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals("/mcp")) {
                answer(exchange, 404, null);
            } else if (!isLocal(exchange.getRequestHeaders())) {
                answer(exchange, 403, McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "Requests from other sites are not allowed")));
            } else if (!isAuthorized(exchange.getRequestHeaders())) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"DeadBean\"");
                answer(exchange, 401, McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "The access token is missing or wrong. DeadBean shows it under Connect an agent")));
            } else {
                switch (exchange.getRequestMethod()) {
                    case "POST" -> post(exchange);
                    case "GET" -> announce(exchange);
                    case "DELETE" -> endSession(exchange);
                    default -> notAllowed(exchange);
                }
            }
        } catch (RuntimeException e) {
            answer(exchange, 500, McpServer.error(null, new RpcException(RpcException.INTERNAL_ERROR, "Internal error")));
        }
    }

    private static void notAllowed(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Allow", "GET, POST, DELETE");
        answer(exchange, 405, null);
    }

    /** A web page could point a host name of its own at this computer. Neither header would then say localhost. */
    private static boolean isLocal(Headers headers) {
        String host = headers.getFirst("Host");
        if (host == null || !isLocalHost(host.replaceFirst(":\\d+$", ""))) {
            return false;
        }
        String origin = headers.getFirst("Origin");
        if (origin == null) {
            return true;
        }
        try {
            String originHost = URI.create(origin).getHost();
            return originHost != null && isLocalHost(originHost);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isLocalHost(String host) {
        return host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1") || host.equals("[::1]") || host.equals("::1");
    }

    private boolean isAuthorized(Headers headers) {
        if (token == null) {
            return true;
        }
        String header = headers.getFirst("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        return MessageDigest.isEqual(header.substring(7).strip().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    // ---- requests

    private void post(HttpExchange exchange) throws IOException {
        byte[] body;
        try (InputStream in = exchange.getRequestBody()) {
            body = in.readNBytes(LARGEST_REQUEST + 1);
        }
        if (body.length > LARGEST_REQUEST) {
            answer(exchange, 413, null);
            return;
        }
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase().startsWith("application/json")) {
            answer(exchange, 415, McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "Content-Type must be application/json")));
            return;
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
        } catch (JsonParseException e) {
            answer(exchange, 400, McpServer.error(null, new RpcException(RpcException.PARSE_ERROR, "The message is not valid JSON")));
            return;
        }
        if (parsed instanceof JsonArray batch) {
            batch(exchange, batch);
        } else if (parsed instanceof JsonObject message) {
            String version = exchange.getRequestHeaders().getFirst("MCP-Protocol-Version");
            boolean modern = McpServer.isModern(message) || version != null && !McpServer.LEGACY.contains(version);
            if (modern) {
                modern(exchange, message);
            } else {
                legacy(exchange, message);
            }
        } else {
            answer(exchange, 400, McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "The message must be a JSON object")));
        }
    }

    private void modern(HttpExchange exchange, JsonObject message) throws IOException {
        JsonElement id = message.get("id");
        try {
            checkHeaders(exchange.getRequestHeaders(), message);
        } catch (RpcException e) {
            answer(exchange, 400, McpServer.error(id, e));
            return;
        }
        if (id == null) {
            answer(exchange, 202, null);
            return;
        }
        respond(exchange, message, new Connection(null, Access.FULL), true);
    }

    /** The headers repeat parts of the body for proxies. They must agree, or a proxy could be fooled. */
    private static void checkHeaders(Headers headers, JsonObject message) {
        String version = headers.getFirst("MCP-Protocol-Version");
        String declared = McpServer.versionOf(message);
        if (version == null) {
            throw new RpcException(RpcException.HEADER_MISMATCH, "The header MCP-Protocol-Version is missing");
        }
        if (declared != null && !version.equals(declared)) {
            throw new RpcException(RpcException.HEADER_MISMATCH, "Header mismatch: MCP-Protocol-Version is '" + version + "' but the body says '" + declared + "'");
        }
        if (!version.equals(McpServer.MODERN)) {
            throw McpServer.unsupportedVersion(version);
        }
        if (message.get("id") == null) {
            return;
        }
        String method = Json.textAt(message, "method");
        requireHeader(headers, "Mcp-Method", method);
        JsonObject params = Json.objectAt(message, "params");
        if ("tools/call".equals(method) || "prompts/get".equals(method)) {
            requireHeader(headers, "Mcp-Name", Json.textAt(params, "name"));
        } else if ("resources/read".equals(method)) {
            requireHeader(headers, "Mcp-Name", Json.textAt(params, "uri"));
        }
    }

    private static void requireHeader(Headers headers, String name, String expected) {
        String value = headers.getFirst(name);
        if (value == null) {
            throw new RpcException(RpcException.HEADER_MISMATCH, "The header " + name + " is missing");
        }
        String actual = value.strip();
        if (actual.startsWith("=?base64?") && actual.endsWith("?=")) {
            try {
                actual = new String(Base64.getDecoder().decode(actual.substring(9, actual.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new RpcException(RpcException.HEADER_MISMATCH, "The header " + name + " is not valid Base64");
            }
        }
        if (!actual.equals(expected)) {
            throw new RpcException(RpcException.HEADER_MISMATCH, "Header mismatch: " + name + " header value '" + actual + "' does not match body value '" + expected + "'");
        }
    }

    private void legacy(HttpExchange exchange, JsonObject message) throws IOException {
        String method = Json.textAt(message, "method");
        Connection connection;
        if ("initialize".equals(method)) {
            // Many clients never end their session. They are told to start over should they come back.
            sessions.values().removeIf(old -> {
                boolean forgotten = old.isForgotten(FORGET_NANOS);
                if (forgotten) {
                    server.disconnected(old);
                }
                return forgotten;
            });
            connection = new Connection(null, Access.FULL);
            String session = UUID.randomUUID().toString();
            sessions.put(session, connection);
            server.connected(connection);
            exchange.getResponseHeaders().set("Mcp-Session-Id", session);
        } else {
            connection = session(exchange);
            if (connection == null) {
                return;
            }
        }
        if (!message.has("id") || method == null) {
            server.handle(message, connection, ignored -> { });
            answer(exchange, 202, null);
            return;
        }
        respond(exchange, message, connection, false);
    }

    /** The session a request belongs to. Answers the request itself, and returns null, when there is none. */
    private Connection session(HttpExchange exchange) throws IOException {
        String id = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
        Connection connection = id == null ? null : sessions.get(id);
        if (connection == null) {
            answer(exchange, id == null ? 400 : 404, McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST,
                    id == null ? "The header Mcp-Session-Id is missing; send initialize first" : "This session has ended; send initialize again")));
        }
        return connection;
    }

    private void batch(HttpExchange exchange, JsonArray batch) throws IOException {
        Connection connection = session(exchange);
        if (connection == null) {
            return;
        }
        JsonArray responses = new JsonArray();
        for (JsonElement item : batch) {
            JsonObject response = item instanceof JsonObject message ? server.handle(message, connection, ignored -> { })
                    : McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "A message must be a JSON object"));
            if (response != null) {
                responses.add(response);
            }
        }
        answer(exchange, responses.isEmpty() ? 202 : 200, responses.isEmpty() ? null : responses);
    }

    /** Answers with plain JSON, or with an event stream when there may be something to say before the result. */
    private void respond(HttpExchange exchange, JsonObject message, Connection connection, boolean modern) throws IOException {
        JsonObject meta = Json.objectAt(Json.objectAt(message, "params"), "_meta");
        boolean listens = "subscriptions/listen".equals(Json.textAt(message, "method"));
        String accept = String.join(",", exchange.getRequestHeaders().getOrDefault("Accept", List.of("*/*")));
        boolean streams = (listens || meta != null && meta.has("progressToken")) && (accept.contains("text/event-stream") || accept.contains("*/*"));
        if (!streams) {
            JsonObject response = server.handle(message, connection, ignored -> { });
            int status = 200;
            if (modern && response != null && response.get("error") instanceof JsonObject error) {
                int code = error.get("code").getAsInt();
                status = code == RpcException.METHOD_NOT_FOUND ? 404 : code == RpcException.INTERNAL_ERROR ? 500 : 400;
            }
            answer(exchange, response == null ? 202 : status, response);
            return;
        }
        EventStream stream = new EventStream(exchange);
        // A stream is only known to be broken when something is written to it, so write something now and then.
        Thread watch = Thread.startVirtualThread(() -> {
            try {
                while (!closed.await(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)) {
                    stream.keepAlive();
                }
            } catch (IOException e) {
                connection.cancel(message.get("id"));
            } catch (InterruptedException e) {
                // The answer has been sent.
            }
        });
        try {
            JsonObject response = server.handle(message, connection, stream::send);
            if (response != null) {
                stream.send(response);
            }
        } catch (IOException e) {
            // The client closed the stream.
        } finally {
            watch.interrupt();
        }
    }

    /** Older protocol versions open a stream for messages that do not belong to a request. */
    private void announce(HttpExchange exchange) throws IOException {
        String accept = String.join(",", exchange.getRequestHeaders().getOrDefault("Accept", List.of()));
        if (!accept.contains("text/event-stream") || exchange.getRequestHeaders().getFirst("Mcp-Session-Id") == null) {
            notAllowed(exchange);
            return;
        }
        Connection connection = session(exchange);
        if (connection == null) {
            return;
        }
        EventStream stream = new EventStream(exchange);
        connection.announcements = stream::send;
        try {
            stream.keepAlive();
            while (!closed.await(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)) {
                stream.keepAlive();
            }
        } catch (IOException e) {
            // The client stopped listening.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            connection.used();
            connection.announcements = null;
        }
    }

    private void endSession(HttpExchange exchange) throws IOException {
        String id = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
        if (id == null) {
            notAllowed(exchange);
            return;
        }
        Connection connection = sessions.remove(id);
        if (connection == null) {
            answer(exchange, 404, null);
            return;
        }
        server.disconnected(connection);
        answer(exchange, 200, null);
    }

    private static void answer(HttpExchange exchange, int status, JsonElement content) throws IOException {
        if (content == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] bytes = Json.COMPACT.toJson(content).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** Server-sent events. */
    private static final class EventStream {
        private final OutputStream out;

        EventStream(HttpExchange exchange) throws IOException {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
            exchange.sendResponseHeaders(200, 0);
            out = exchange.getResponseBody();
        }

        private synchronized void write(String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        void send(JsonObject message) throws IOException {
            write("event: message\ndata: " + Json.COMPACT.toJson(message) + "\n\n");
        }

        void keepAlive() throws IOException {
            write(":\n\n");
        }
    }
}
