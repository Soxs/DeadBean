package dev.deadbean.attach;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import com.sun.tools.attach.AgentInitializationException;
import com.sun.tools.attach.AgentLoadException;
import com.sun.tools.attach.AttachNotSupportedException;
import com.sun.tools.attach.VirtualMachine;

/**
 * Everything that needs the JDK's attach module. Runtimes that are not a full JDK leave it out, so nothing but
 * {@link JvmService} may refer to this class, and only after checking.
 */
final class Attacher {
    private Attacher() {
    }

    static List<JvmService.Jvm> list() {
        return VirtualMachine.list().stream().map(found -> new JvmService.Jvm(found.id(), found.displayName().strip())).toList();
    }

    static void loadAgent(String pid, Path jar, String argument) throws IOException {
        try {
            VirtualMachine vm = VirtualMachine.attach(pid);
            try {
                vm.loadAgent(jar.toString(), argument);
            } finally {
                vm.detach();
            }
        } catch (AttachNotSupportedException | AgentLoadException | AgentInitializationException e) {
            throw new IOException("Process " + pid + " does not allow attaching: " + e.getMessage(), e);
        }
    }
}
