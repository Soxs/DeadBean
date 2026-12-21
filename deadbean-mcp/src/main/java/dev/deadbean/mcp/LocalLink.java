package dev.deadbean.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.deadbean.DeadBean;

/**
 * Lets {@code deadbean mcp} talk to a workbench that is already running, so that a person and an agent work on the
 * same open files. The workbench waits on a local port and writes down where; the command connects and passes
 * messages through.
 */
public final class LocalLink implements AutoCloseable {
    private static final String FILE = "workbench.json";

    private static final String OPEN = "OPEN";

    private final Path file;
    private final ServerSocket socket;
    private final Consumer<List<Path>> opener;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();

    private LocalLink(Path file, ServerSocket socket, Consumer<List<Path>> opener) {
        this.file = file;
        this.socket = socket;
        this.opener = opener;
    }

    /**
     * Starts waiting for connections. Called by the workbench.
     *
     * @param opener receives files that somebody wants to open while the workbench is running
     */
    public static LocalLink listen(DeadBean app, McpServer server, Consumer<List<Path>> opener) throws IOException {
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        String token = HexFormat.of().formatHex(secret);
        ServerSocket socket = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
        Path file = app.home().resolve(FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.object("port", socket.getLocalPort(), "token", token, "pid", ProcessHandle.current().pid(), "version", DeadBean.version()).toString());
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
        LocalLink link = new LocalLink(file, socket, opener);
        Thread.ofPlatform().daemon().name("agent-link").start(() -> link.accept(server, token));
        return link;
    }

    private void accept(McpServer server, String token) {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                Thread.startVirtualThread(() -> serve(server, token, client));
            } catch (IOException e) {
                // Closed, or a connection that failed before it began.
            }
        }
    }

    private void serve(McpServer server, String token, Socket client) {
        clients.add(client);
        try (client) {
            client.setTcpNoDelay(true);
            client.setSoTimeout(5_000);
            InputStream in = client.getInputStream();
            // The first line proves that the other side may read this user's files.
            StringBuilder first = new StringBuilder();
            for (int c = in.read(); c != '\n' && c >= 0 && first.length() < 200; c = in.read()) {
                first.append((char) c);
            }
            String[] hello = first.toString().split(" ");
            if (hello.length != 2 || !MessageDigest.isEqual(hello[0].getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
                return;
            }
            client.getOutputStream().write("ok\n".getBytes(StandardCharsets.UTF_8));
            if (hello[1].equals(OPEN)) {
                opener.accept(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).map(Path::of).toList());
                return;
            }
            client.setSoTimeout(0);
            new LineTransport(server, new LineQueue(in), client.getOutputStream(), Access.parse(hello[1])).run();
        } catch (IOException | IllegalArgumentException e) {
            // The other side went away.
        } finally {
            clients.remove(client);
        }
    }

    /**
     * Connects to a running workbench.
     *
     * @param limit the most the client may do there
     * @return null when no workbench is running
     */
    public static Socket connect(Path home, Access limit) {
        return connect(home, limit.name());
    }

    /**
     * Hands files to a workbench that is running already, and brings it to the front.
     *
     * @return false when there is none
     */
    public static boolean forward(Path home, List<Path> files) {
        try (Socket workbench = connect(home, OPEN)) {
            if (workbench == null) {
                return false;
            }
            workbench.getOutputStream().write(String.join("\n", files.stream().map(Path::toString).toList()).getBytes(StandardCharsets.UTF_8));
            workbench.shutdownOutput();
            // Wait until the other side has read everything.
            workbench.getInputStream().read();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static Socket connect(Path home, String purpose) {
        Path file = home.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        Socket client = new Socket();
        try {
            JsonObject link = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), link.get("port").getAsInt()), 1_000);
            client.setTcpNoDelay(true);
            client.setSoTimeout(3_000);
            client.getOutputStream().write((link.get("token").getAsString() + " " + purpose + "\n").getBytes(StandardCharsets.UTF_8));
            StringBuilder answer = new StringBuilder();
            for (int c = client.getInputStream().read(); c != '\n' && c >= 0 && answer.length() < 10; c = client.getInputStream().read()) {
                answer.append((char) c);
            }
            if (answer.toString().equals("ok")) {
                client.setSoTimeout(0);
                return client;
            }
        } catch (IOException | JsonParseException | IllegalStateException | NullPointerException e) {
            // A leftover file from a workbench that is no longer there.
        }
        try {
            client.close();
        } catch (IOException e) {
            // Nothing was open.
        }
        return null;
    }

    /**
     * Passes messages between a client and the workbench until either side ends.
     *
     * @return true when the client is done, false when the workbench went away and the client is still there
     */
    public static boolean relay(Socket workbench, LineQueue fromClient, OutputStream toClient) throws InterruptedException {
        Set<JsonElement> unanswered = ConcurrentHashMap.newKeySet();
        Thread answers = Thread.ofPlatform().daemon().name("from-workbench").start(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(workbench.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    JsonObject message = parse(line);
                    if (message != null && (message.has("result") || message.has("error"))) {
                        unanswered.remove(message.get("id"));
                    }
                    write(toClient, line);
                }
            } catch (IOException e) {
                // Ends the relay below.
            }
        });
        try (workbench) {
            OutputStream out = workbench.getOutputStream();
            while (answers.isAlive()) {
                // Lines stay in the queue until the workbench is known to be there to take them.
                if (!fromClient.isReady(200)) {
                    continue;
                }
                if (!answers.isAlive()) {
                    break;
                }
                String line = fromClient.take();
                if (line == null) {
                    // The workbench closes the connection once it has answered everything.
                    workbench.shutdownOutput();
                    answers.join(LineTransport.GRACE.plusSeconds(1));
                    return true;
                }
                JsonObject message = parse(line);
                if (message != null && message.has("id") && message.has("method")) {
                    unanswered.add(message.get("id"));
                }
                write(out, line);
            }
        } catch (IOException e) {
            // The workbench closed while a line was on its way.
        }
        for (JsonElement id : unanswered) {
            try {
                write(toClient, Json.COMPACT.toJson(McpServer.error(id, new RpcException(RpcException.INTERNAL_ERROR,
                        "The DeadBean workbench was closed. DeadBean continues without it; open the file again"))));
            } catch (IOException e) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject parse(String line) {
        try {
            return JsonParser.parseString(line) instanceof JsonObject object ? object : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static void write(OutputStream out, String line) throws IOException {
        synchronized (out) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
        for (Socket client : clients) {
            client.close();
        }
        Files.deleteIfExists(file);
    }
}
