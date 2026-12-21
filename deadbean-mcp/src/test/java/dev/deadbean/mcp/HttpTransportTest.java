package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.deadbean.DeadBean;
import dev.deadbean.fixtures.SampleProgram;
import dev.deadbean.util.Work;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HttpTransportTest {
    private static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

    @TempDir
    Path folder;
    private DeadBean app;
    private McpServer server;
    private HttpTransport transport;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        app = new DeadBean(folder.resolve("home"));
        app.open(SampleProgram.create(folder), Work.NONE);
        server = new McpServer(app, Access.FULL);
        transport = new HttpTransport(server, 0, "secret");
    }

    @AfterEach
    void stop() {
        transport.close();
        server.close();
        app.close();
    }

    private HttpRequest.Builder request() {
        return HttpRequest.newBuilder(URI.create(transport.url())).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("Authorization", "Bearer secret");
    }

    private HttpResponse<String> post(HttpRequest.Builder request, String body) throws Exception {
        return http.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static int errorCode(HttpResponse<String> response) {
        return json(response).getAsJsonObject("error").get("code").getAsInt();
    }

    @Test
    void sessionsOfOlderVersions() throws Exception {
        HttpResponse<String> hello = post(request(), "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}}");
        assertEquals(200, hello.statusCode());
        assertEquals("2025-06-18", json(hello).getAsJsonObject("result").get("protocolVersion").getAsString());
        String session = hello.headers().firstValue("Mcp-Session-Id").orElseThrow();
        assertEquals(202, post(request().header("Mcp-Session-Id", session), "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").statusCode());
        HttpResponse<String> tools = post(request().header("Mcp-Session-Id", session).header("MCP-Protocol-Version", "2025-06-18"), "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        assertTrue(tools.body().contains("\"open_file\""));
        assertEquals(400, post(request(), "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}").statusCode());
        assertEquals(404, post(request().header("Mcp-Session-Id", "unknown"), "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}").statusCode());

        // Messages that belong to no request arrive on a stream of their own.
        HttpResponse<InputStream> events = http.send(request().header("Mcp-Session-Id", session).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        assertEquals("text/event-stream", events.headers().firstValue("Content-Type").orElse(""));
        BufferedReader lines = new BufferedReader(new InputStreamReader(events.body(), StandardCharsets.UTF_8));
        assertEquals(":", lines.readLine());
        server.setAccess(Access.READ);
        String line = lines.readLine();
        while (!line.startsWith("data:")) {
            line = lines.readLine();
        }
        assertTrue(line.contains("notifications/tools/list_changed"), line);
        events.body().close();

        assertEquals(200, http.send(request().header("Mcp-Session-Id", session).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, post(request().header("Mcp-Session-Id", session), "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\"}").statusCode());
        assertEquals(0, server.clients());
    }

    private HttpRequest.Builder modern(String method) {
        return request().header("MCP-Protocol-Version", "2026-07-28").header("Mcp-Method", method);
    }

    @Test
    void theCurrentVersionNeedsNoSession() throws Exception {
        String list = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}}";
        HttpResponse<String> tools = post(modern("tools/list"), list);
        assertEquals(200, tools.statusCode());
        assertTrue(tools.body().contains("\"open_file\""));
        assertTrue(tools.headers().firstValue("Mcp-Session-Id").isEmpty());
        assertEquals(-32020, errorCode(post(request().header("MCP-Protocol-Version", "2026-07-28"), list)));
        assertEquals(-32020, errorCode(post(modern("tools/call"), list)));
        assertEquals(400, post(modern("tools/call"), list).statusCode());
        assertEquals(-32022, errorCode(post(request().header("MCP-Protocol-Version", "2099-01-01").header("Mcp-Method", "tools/list"), list.replace("2026-07-28", "2099-01-01"))));
        HttpResponse<String> unknown = post(modern("no/such"), list.replace("tools/list", "no/such"));
        assertEquals(404, unknown.statusCode());
        assertEquals(-32601, errorCode(unknown));
        assertEquals(202, post(modern("notifications/cancelled"), "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1," + META + "}}").statusCode());

        String call = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"list_classes\"," + META + "}}";
        assertTrue(post(modern("tools/call").header("Mcp-Name", "list_classes"), call).body().contains("com.example.Main"));
        String encoded = "=?base64?" + Base64.getEncoder().encodeToString("list_classes".getBytes(StandardCharsets.UTF_8)) + "?=";
        assertEquals(200, post(modern("tools/call").header("Mcp-Name", encoded), call).statusCode());
        assertEquals(-32020, errorCode(post(modern("tools/call").header("Mcp-Name", "overview"), call)));

        HttpResponse<String> streamed = post(modern("tools/call").header("Mcp-Name", "list_classes"), call.replace("\"_meta\":{", "\"_meta\":{\"progressToken\":7,"));
        assertEquals("text/event-stream", streamed.headers().firstValue("Content-Type").orElse(""));
        assertTrue(streamed.body().contains("data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\""), streamed.body());
    }

    @Test
    void strangersAreTurnedAway() throws Exception {
        String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
        HttpRequest.Builder noToken = HttpRequest.newBuilder(URI.create(transport.url())).header("Content-Type", "application/json");
        assertEquals(401, post(noToken, ping).statusCode());
        assertEquals(401, post(noToken.copy().header("Authorization", "Bearer wrong"), ping).statusCode());
        assertEquals(403, post(request().header("Origin", "https://evil.example.com"), ping).statusCode());
        assertEquals(403, post(request().header("Origin", "null"), ping).statusCode());
        assertEquals(400, post(request().header("Origin", "http://localhost:3000"), ping).statusCode(), "allowed, but there is no session");
        assertEquals(415, post(HttpRequest.newBuilder(URI.create(transport.url())).header("Content-Type", "text/plain").header("Authorization", "Bearer secret"), ping).statusCode());
        assertEquals(405, http.send(request().PUT(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(405, http.send(request().GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(transport.url().replace("/mcp", "/other"))).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(400, post(request(), "{oops").statusCode());
        assertEquals("HTTP/1.1 403 Forbidden", rawStatus("rebound.example.com"));
        assertEquals("HTTP/1.1 400 Bad Request", rawStatus("127.0.0.1:" + transport.port()));
    }

    /** The JDK's client does not let anyone choose the Host header, but a hostile web page can. */
    private String rawStatus(String host) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), transport.port())) {
            socket.setSoTimeout(5_000);
            String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
            socket.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: Bearer secret\r\nContent-Type: application/json\r\nContent-Length: " + body.length()
                    + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }
}
