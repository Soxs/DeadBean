package dev.deadbean.attach;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import com.sun.tools.attach.AgentInitializationException;
import com.sun.tools.attach.AgentLoadException;
import com.sun.tools.attach.AttachNotSupportedException;
import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;
import dev.deadbean.DeadBean;
import dev.deadbean.classfile.ClassFileException;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;

/** Looks into programs that are running on this computer, and changes their classes on the fly. */
public final class JvmService implements AutoCloseable {
    /** @param name main class or jar, as far as the JVM tells */
    public record Jvm(String pid, String name) {
    }

    /** Classes that belong to the platform and would only be in the way. */
    private static final Predicate<String> PLATFORM = name -> name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
            || name.startsWith("sun.") || name.startsWith("com.sun.") || name.startsWith("dev.deadbean.agent.");

    /** An open line to one JVM. */
    private static final class Connection implements AutoCloseable {
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        }

        synchronized List<String> list() throws IOException {
            out.writeByte(1);
            out.flush();
            int count = in.readInt();
            List<String> names = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                names.add(in.readUTF());
            }
            return names;
        }

        /** Null when the JVM will not give the class away. */
        synchronized byte[] read(String name) throws IOException {
            out.writeByte(2);
            out.writeUTF(name);
            out.flush();
            int length = in.readInt();
            return length < 0 ? null : in.readNBytes(length);
        }

        /** Empty on success, otherwise the reason. */
        synchronized String redefine(String name, byte[] bytes) throws IOException {
            out.writeByte(3);
            out.writeUTF(name);
            out.writeInt(bytes.length);
            out.write(bytes);
            out.flush();
            return in.readUTF();
        }

        @Override
        public void close() {
            try {
                out.writeByte(0);
                out.flush();
                socket.close();
            } catch (IOException e) {
                // It is gone either way.
            }
        }
    }

    private final Path cache;
    private final Map<Workspace, Connection> connections = new ConcurrentHashMap<>();

    /** @param cache folder for the agent jar */
    public JvmService(Path cache) {
        this.cache = cache;
    }

    /** Whether the Java that runs DeadBean can attach to others. Small runtimes leave that part out. */
    public static boolean isAvailable() {
        return ModuleLayer.boot().findModule("jdk.attach").isPresent();
    }

    private static void requireAvailable() throws IOException {
        if (!isAvailable()) {
            throw new IOException("This Java runtime cannot attach to other programs. Start DeadBean with a full JDK");
        }
    }

    /** Running JVMs of the same user, without this one. */
    public List<Jvm> list() throws IOException {
        requireAvailable();
        String own = String.valueOf(ProcessHandle.current().pid());
        List<Jvm> found = new ArrayList<>();
        for (VirtualMachineDescriptor descriptor : VirtualMachine.list()) {
            if (!descriptor.id().equals(own)) {
                String name = descriptor.displayName().strip();
                found.add(new Jvm(descriptor.id(), name.isEmpty() ? "(unnamed)" : name));
            }
        }
        return found;
    }

    /**
     * Attaches to a JVM and opens its loaded classes as a workspace.
     *
     * @param packages only classes matching this package or glob, or null for everything but the platform
     */
    public Workspace open(String pid, String packages, Work work) throws IOException {
        requireAvailable();
        Connection connection = connect(pid);
        try {
            Predicate<String> filter = packages == null || packages.isBlank() ? PLATFORM.negate()
                    : name -> SearchService.nameFilter(packages).test(Names.internal(name));
            List<String> names = connection.list().stream().filter(filter).sorted().toList();
            List<ClassEntry> entries = new ArrayList<>();
            int done = 0;
            int refused = 0;
            for (String name : names) {
                work.check();
                byte[] bytes = connection.read(name);
                try {
                    if (bytes != null) {
                        entries.add(ClassEntry.of(bytes));
                    } else {
                        refused++;
                    }
                } catch (ClassFileException e) {
                    refused++;
                }
                work.progress(++done, names.size(), "Copying classes");
            }
            if (entries.isEmpty()) {
                throw new IOException("No matching classes are loaded in process " + pid);
            }
            String label = list().stream().filter(jvm -> jvm.pid().equals(pid)).map(Jvm::name).findFirst().orElse("JVM");
            String program = label.split(" ")[0];
            Workspace workspace = new Workspace(new Container("jvm-" + pid, program.substring(Math.max(program.lastIndexOf('/'), program.lastIndexOf('\\')) + 1) + " (" + pid + ")",
                    Container.Role.PRIMARY, null, null, entries, refused == 0 ? List.of() : List.of(refused + " classes could not be read")), List.of());
            connections.put(workspace, connection);
            workspace.addListener(event -> {
                if (event.kind() == WorkspaceEvent.Kind.CLOSED) {
                    disconnect(workspace);
                }
            });
            return workspace;
        } catch (IOException | RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    public boolean isConnected(Workspace workspace) {
        return connections.containsKey(workspace);
    }

    /**
     * Sends every edited class back to the running program.
     *
     * @return problems by class name; empty when everything worked. JVMs accept new method bodies, but no new or
     *         removed members
     */
    public Map<String, String> push(Workspace workspace) throws IOException {
        Connection connection = connections.get(workspace);
        if (connection == null) {
            throw new IOException(workspace.name() + " is not connected to a running program");
        }
        Map<String, String> problems = new TreeMap<>();
        Map<String, Entry> edited = workspace.originals().getOrDefault(workspace.primary(), Map.of());
        for (String path : edited.keySet()) {
            if (workspace.primary().entry(path) instanceof ClassEntry entry) {
                String problem = connection.redefine(Names.dotted(entry.name()), entry.bytes());
                if (!problem.isEmpty()) {
                    problems.put(entry.name(), problem);
                }
            }
        }
        return problems;
    }

    public void disconnect(Workspace workspace) {
        Connection connection = connections.remove(workspace);
        if (connection != null) {
            connection.close();
        }
    }

    private Connection connect(String pid) throws IOException {
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        String token = HexFormat.of().formatHex(secret);
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(15_000);
            VirtualMachine vm = VirtualMachine.attach(pid);
            try {
                vm.loadAgent(agentJar().toString(), server.getLocalPort() + ":" + token);
            } finally {
                vm.detach();
            }
            while (true) {
                Connection connection = new Connection(server.accept());
                // Any program on this machine could connect; only the agent knows the token.
                if (connection.in.readUTF().equals(token)) {
                    return connection;
                }
                connection.close();
            }
        } catch (SocketTimeoutException e) {
            throw new IOException("Process " + pid + " did not answer", e);
        } catch (AttachNotSupportedException | AgentLoadException | AgentInitializationException e) {
            throw new IOException("Process " + pid + " does not allow attaching: " + e.getMessage(), e);
        }
    }

    private Path agentJar() throws IOException {
        Files.createDirectories(cache);
        Path file = cache.resolve("agent-" + DeadBean.version() + ".jar");
        try (InputStream in = JvmService.class.getResourceAsStream("agent.jar")) {
            if (in == null) {
                throw new IOException("The agent is missing from this build");
            }
            if (!Files.exists(file)) {
                Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return file.toAbsolutePath();
    }

    @Override
    public void close() {
        List.copyOf(connections.keySet()).forEach(this::disconnect);
    }
}
