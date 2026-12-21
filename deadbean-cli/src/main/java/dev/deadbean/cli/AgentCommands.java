package dev.deadbean.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

import dev.deadbean.mcp.Access;
import dev.deadbean.mcp.AgentSettings;
import dev.deadbean.mcp.ClientSetup;
import dev.deadbean.mcp.HttpTransport;
import dev.deadbean.mcp.LineQueue;
import dev.deadbean.mcp.LineTransport;
import dev.deadbean.mcp.LocalLink;
import dev.deadbean.mcp.McpServer;
import dev.deadbean.util.Work;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Everything about AI agents. */
final class AgentCommands {
    private static final String ACCESS = "What agents may do. read: only look. edit: also change the open program and save files. full: also run scripts, attach to programs and install plugins";

    private AgentCommands() {
    }

    @Command(name = "mcp", mixinStandardHelpOptions = true, description = "Runs the MCP server for AI agents",
            footer = {"", "AI applications start this command themselves; deadbean connect sets that up. While the workbench", "is open, agents work in it together with you. Otherwise they get a DeadBean of their own."})
    static final class Mcp implements Callable<Integer> {
        private final Session session;

        @Parameters(paramLabel = "<file>", arity = "0..*", description = "Programs to open right away")
        List<Path> files = List.of();

        @Option(names = "--access", paramLabel = "<level>", description = ACCESS + ". The default is full")
        Access access;

        @Option(names = "--standalone", description = "Do not use the workbench, even if it is open")
        boolean standalone;

        @Option(names = "--http", description = "Serve over HTTP instead of standard input and output")
        boolean http;

        @Option(names = "--port", paramLabel = "<port>", description = "Port for HTTP; " + AgentSettings.DEFAULT_PORT + " by default")
        Integer port;

        @Option(names = "--token", paramLabel = "<token>", description = "Token that clients must send. By default a random one that stays the same")
        String token;

        @Option(names = "--no-token", description = "Let every program on this computer connect. They may only look, unless --access says otherwise")
        boolean noToken;

        Mcp(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            AgentSettings settings = new AgentSettings(session.app.settings());
            // A server that anyone can reach must not run scripts for them by accident.
            Access level = access != null ? access : http && noToken ? Access.READ : settings.access();
            return http ? serveHttp(settings, level) : serveLines(level);
        }

        private int serveLines(Access level) throws Exception {
            // Standard output belongs to the protocol. Anything else that is printed must not end up there.
            OutputStream out = new FileOutputStream(FileDescriptor.out);
            System.setOut(System.err);
            LineQueue in = new LineQueue(System.in);
            if (!standalone && files.isEmpty()) {
                Socket workbench = LocalLink.connect(session.app.home(), level);
                if (workbench != null && LocalLink.relay(workbench, in, out)) {
                    return 0;
                }
            }
            openFiles();
            try (McpServer server = new McpServer(session.app, level)) {
                new LineTransport(server, in, out, Access.FULL).run();
            }
            return 0;
        }

        private void openFiles() throws IOException {
            for (Path file : files) {
                Session.requireExisting(file);
                session.app.open(file, Work.NONE);
            }
        }

        private int serveHttp(AgentSettings settings, Access level) throws Exception {
            openFiles();
            String secret = noToken ? null : token != null ? token : settings.token();
            int wanted = port != null ? port : settings.port();
            try (McpServer server = new McpServer(session.app, level); HttpTransport transport = new HttpTransport(server, wanted, secret)) {
                session.say("DeadBean's MCP server is running at " + transport.url() + "\n\nSettings for your AI application:\n" + ClientSetup.generic(transport.url(), secret)
                        + "\n\nPress Ctrl+C to stop it.");
                CountDownLatch stop = new CountDownLatch(1);
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
                stop.await();
            } catch (BindException e) {
                throw new IOException("Port " + wanted + " is in use. Choose another one with --port", e);
            }
            return 0;
        }
    }

    @Command(name = "connect", mixinStandardHelpOptions = true, description = "Connects an AI application to DeadBean",
            footer = {"", "Examples:", "  deadbean connect               shows which applications are on this computer", "  deadbean connect claude-code   connects one of them"})
    static final class Connect implements Callable<Integer> {
        private final Session session;

        @Parameters(paramLabel = "<application>", arity = "0..*", description = "claude-code, claude-desktop, codex, cursor, copilot, gemini, windsurf or zed")
        List<String> names = List.of();

        @Option(names = "--access", paramLabel = "<level>", defaultValue = "FULL", description = ACCESS + ". The default is full")
        Access access;

        @Option(names = "--print", description = "Only show what would be added to the settings")
        boolean print;

        @Option(names = "--remove", description = "Disconnect the application again")
        boolean remove;

        Connect(Session session) {
            this.session = session;
        }

        @Override
        public Integer call() throws Exception {
            ClientSetup setup = new ClientSetup();
            ClientSetup.Launch launch = ClientSetup.Launch.current().withAccess(access);
            if (names.isEmpty()) {
                if (print) {
                    session.print(ClientSetup.generic(launch));
                    return 0;
                }
                StringBuilder text = new StringBuilder();
                for (ClientSetup.Client client : setup.clients()) {
                    String state = switch (setup.state(client)) {
                        case CONNECTED -> "connected";
                        case AVAILABLE -> "not connected yet";
                        case MISSING -> "not found";
                    };
                    text.append(String.format("%-16s %-18s %s%n", client.id(), state, client.name()));
                }
                session.print(text + "\nConnect one with deadbean connect <name>. For any other application, deadbean connect --print shows the settings.");
                return 0;
            }
            for (String name : names) {
                ClientSetup.Client client = setup.client(name);
                session.print(print ? setup.instructions(client, launch) : remove ? setup.disconnect(client) : setup.connect(client, launch));
            }
            return 0;
        }
    }
}
