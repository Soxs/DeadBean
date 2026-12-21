package dev.deadbean.mcp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/** One JSON message per line, over standard input and output or any other pair of streams. */
public final class LineTransport {
    /** How long requests may still run after the client has stopped sending. */
    static final Duration GRACE = Duration.ofSeconds(10);

    private final McpServer server;
    private final LineQueue in;
    private final OutputStream out;
    private final Access limit;
    Duration grace = GRACE;

    /** @param limit the most this client may do, whatever the server allows */
    public LineTransport(McpServer server, LineQueue in, OutputStream out, Access limit) {
        this.server = server;
        this.in = in;
        this.out = out;
        this.limit = limit;
    }

    private void write(JsonObject message) throws IOException {
        byte[] line = (Json.COMPACT.toJson(message) + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(line);
            out.flush();
        }
    }

    /** Serves requests until the input ends. */
    public void run() {
        Connection connection = new Connection(this::write, limit);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            String line;
            while ((line = in.take()) != null) {
                if (!line.isBlank()) {
                    receive(line, connection, workers);
                }
            }
            // Requests may come from a file or a script that has nothing more to say, but still wants the answers.
            connection.leaving();
            workers.shutdown();
            workers.awaitTermination(grace.toMillis(), TimeUnit.MILLISECONDS);
            server.disconnected(connection);
            workers.shutdownNow();
            workers.awaitTermination(2, TimeUnit.SECONDS);
        } catch (IOException e) {
            server.disconnected(connection);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void receive(String line, Connection connection, ExecutorService workers) throws IOException {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(line);
        } catch (JsonParseException e) {
            write(McpServer.error(null, new RpcException(RpcException.PARSE_ERROR, "The message is not valid JSON")));
            return;
        }
        // Protocol version 2025-03-26 allows several messages at once.
        for (JsonElement message : parsed.isJsonArray() ? parsed.getAsJsonArray().asList() : List.of(parsed)) {
            if (!(message instanceof JsonObject object)) {
                write(McpServer.error(null, new RpcException(RpcException.INVALID_REQUEST, "A message must be a JSON object")));
                continue;
            }
            if (!object.has("id") || "initialize".equals(Json.textAt(object, "method"))) {
                // Order matters for these, so they are not handed to a worker.
                answer(object, connection);
            } else {
                workers.submit(() -> answer(object, connection));
            }
        }
    }

    private void answer(JsonObject message, Connection connection) {
        JsonObject response = server.handle(message, connection, this::write);
        if (response != null) {
            try {
                write(response);
            } catch (IOException e) {
                connection.cancelAll();
            }
        }
    }
}
