package dev.deadbean.agent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.InetAddress;
import java.net.Socket;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs inside a JVM that DeadBean attached to. Connects back to DeadBean on the same machine and answers its
 * questions until the connection ends. Written for Java 8, because the other JVM may be that old.
 */
public final class Agent {
    private static final int CLOSE = 0;
    private static final int LIST = 1;
    private static final int READ = 2;
    private static final int REDEFINE = 3;

    private Agent() {
    }

    /** @param arguments port and token, separated by a colon */
    public static void agentmain(String arguments, final Instrumentation instrumentation) {
        final int port = Integer.parseInt(arguments.substring(0, arguments.indexOf(':')));
        final String token = arguments.substring(arguments.indexOf(':') + 1);
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                serve(port, token, instrumentation);
            }
        }, "deadbean-agent");
        thread.setDaemon(true);
        thread.start();
    }

    private static void serve(int port, String token, Instrumentation instrumentation) {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {
            out.writeUTF(token);
            out.flush();
            while (true) {
                switch (in.readByte()) {
                    case LIST:
                        list(instrumentation, out);
                        break;
                    case READ:
                        read(instrumentation, in.readUTF(), out);
                        break;
                    case REDEFINE:
                        redefine(instrumentation, in, out);
                        break;
                    case CLOSE:
                    default:
                        return;
                }
                out.flush();
            }
        } catch (IOException e) {
            // DeadBean went away, which ends the job.
        }
    }

    private static void list(Instrumentation instrumentation, DataOutputStream out) throws IOException {
        List<String> names = new ArrayList<>();
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (!type.isArray() && !type.isPrimitive() && type.getName().indexOf('/') < 0 && instrumentation.isModifiableClass(type)) {
                names.add(type.getName());
            }
        }
        out.writeInt(names.size());
        for (String name : names) {
            out.writeUTF(name);
        }
    }

    private static Class<?> find(Instrumentation instrumentation, String name) {
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (type.getName().equals(name)) {
                return type;
            }
        }
        return null;
    }

    private static void read(Instrumentation instrumentation, String name, DataOutputStream out) throws IOException {
        final Class<?> wanted = find(instrumentation, name);
        final byte[][] found = new byte[1][];
        if (wanted != null) {
            ClassFileTransformer recorder = new ClassFileTransformer() {
                @Override
                public byte[] transform(ClassLoader loader, String className, Class<?> type, ProtectionDomain domain, byte[] bytes) {
                    if (type == wanted) {
                        found[0] = bytes;
                    }
                    return null;
                }
            };
            instrumentation.addTransformer(recorder, true);
            try {
                instrumentation.retransformClasses(wanted);
            } catch (Throwable e) {
                // Reported as missing below.
            } finally {
                instrumentation.removeTransformer(recorder);
            }
        }
        if (found[0] == null) {
            out.writeInt(-1);
        } else {
            out.writeInt(found[0].length);
            out.write(found[0]);
        }
    }

    /** Answers with an empty text on success, or with the reason it failed. */
    private static void redefine(Instrumentation instrumentation, DataInputStream in, DataOutputStream out) throws IOException {
        String name = in.readUTF();
        byte[] bytes = new byte[in.readInt()];
        in.readFully(bytes);
        Class<?> type = find(instrumentation, name);
        String problem = "";
        if (type == null) {
            problem = "The class is not loaded";
        } else {
            try {
                instrumentation.redefineClasses(new ClassDefinition(type, bytes));
            } catch (Throwable e) {
                problem = String.valueOf(e.getMessage() == null ? e : e.getMessage());
            }
        }
        out.writeUTF(problem);
    }
}
