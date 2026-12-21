package dev.deadbean.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonObject;
import dev.deadbean.DeadBean;
import dev.deadbean.fixtures.SampleProgram;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Work;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The command an agent starts, talking to a workbench that is open already. */
class LocalLinkTest {
    @TempDir
    Path folder;
    private Path home;
    private DeadBean workbench;
    private McpServer server;
    private LocalLink link;
    private Client agent;
    private Socket agentSocket;
    private final List<Path> opened = new CopyOnWriteArrayList<>();
    /** Input and output of the command. */
    private Socket command;

    @BeforeEach
    void start() throws Exception {
        home = folder.resolve("home");
        workbench = new DeadBean(home);
        workbench.open(SampleProgram.create(folder), Work.NONE);
        server = new McpServer(workbench, Access.FULL);
        link = LocalLink.listen(workbench, server, opened::addAll);
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket agentSide = new Socket(listener.getInetAddress(), listener.getLocalPort());
            command = listener.accept();
            agent = new Client(agentSide.getInputStream(), agentSide.getOutputStream(), true);
            agentSocket = agentSide;
        }
    }

    @AfterEach
    void stop() throws Exception {
        agent.close();
        command.close();
        link.close();
        server.close();
        workbench.close();
    }

    @Test
    void agentAndPersonShareTheProgram() throws Exception {
        Socket connection = LocalLink.connect(home, Access.FULL);
        assertNotNull(connection);
        LineQueue input = new LineQueue(command.getInputStream());
        CompletableFuture<Boolean> relay = CompletableFuture.supplyAsync(() -> relay(connection, input));
        agent.call("rename", "class", "License", "to", "Permit");
        assertNotNull(workbench.active().find("com/example/Permit"), "the workbench sees what the agent did");
        assertEquals("agent", workbench.active().history().get(0).actor());
        agent.close();
        assertTrue(relay.get(10, TimeUnit.SECONDS), "the agent has gone, so the command ends");
    }

    private boolean relay(Socket connection, LineQueue input) {
        try {
            return LocalLink.relay(connection, input, command.getOutputStream());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void answersArriveAfterTheInputHasEnded() throws Exception {
        LineQueue input = new LineQueue(command.getInputStream());
        Socket connection = LocalLink.connect(home, Access.FULL);
        int pending = agent.start("tools/call", Json.object("name", "overview", "arguments", new JsonObject()));
        agentSocket.shutdownOutput();
        CompletableFuture<Boolean> relay = CompletableFuture.supplyAsync(() -> relay(connection, input));
        assertTrue(agent.await(pending).has("result"));
        assertTrue(relay.get(5, TimeUnit.SECONDS));
    }

    @Test
    void theAgentCarriesOnWhenTheWorkbenchCloses() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        workbench.plugins().tools().add(Tool.named("wait", "Waits").readOnly().run(call -> {
            started.countDown();
            Thread.sleep(60_000);
            return "";
        }));
        LineQueue input = new LineQueue(command.getInputStream());
        Socket connection = LocalLink.connect(home, Access.FULL);
        CompletableFuture<Boolean> relay = CompletableFuture.supplyAsync(() -> relay(connection, input));
        int pending = agent.start("tools/call", Json.object("name", "wait"));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        link.close();
        assertFalse(relay.get(10, TimeUnit.SECONDS));
        JsonObject answer = agent.await(pending);
        assertTrue(answer.getAsJsonObject("error").get("message").getAsString().contains("workbench was closed"), answer::toString);

        try (DeadBean alone = new DeadBean(folder.resolve("other")); McpServer own = new McpServer(alone, Access.FULL)) {
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    new LineTransport(own, input, command.getOutputStream(), Access.FULL).run();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertTrue(agent.call("list_workspaces").contains("Nothing is open yet"));
        }
    }

    @Test
    void theCommandCannotGetMoreThanItAskedFor() throws Exception {
        Socket connection = LocalLink.connect(home, Access.READ);
        Client reader = new Client(connection.getInputStream(), connection.getOutputStream(), true);
        assertFalse(reader.toolNames().contains("rename"));
        reader.close();
    }

    @Test
    void filesGoToTheWindowThatIsOpen() throws Exception {
        List<Path> files = List.of(folder.resolve("a b.jar"), folder.resolve("ü.jar"));
        assertTrue(LocalLink.forward(home, files));
        assertEquals(files, List.copyOf(opened));
        assertFalse(LocalLink.forward(folder.resolve("elsewhere"), files));
    }

    @Test
    void onlyThoseWhoKnowTheTokenGetIn() throws Exception {
        Path file = home.resolve("workbench.json");
        Files.writeString(file, Files.readString(file).replaceFirst("\"token\":\"....", "\"token\":\"0000"));
        assertNull(LocalLink.connect(home, Access.FULL));
        link.close();
        assertFalse(Files.exists(file));
        assertNull(LocalLink.connect(home, Access.FULL));
        // Left behind by a workbench that crashed.
        Files.writeString(file, "{\"port\": 1, \"token\": \"x\"}");
        assertNull(LocalLink.connect(home, Access.FULL));
        Files.writeString(file, "garbage");
        assertNull(LocalLink.connect(home, Access.FULL));
    }
}
