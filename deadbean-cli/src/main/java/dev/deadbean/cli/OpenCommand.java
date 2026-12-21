package dev.deadbean.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "open", mixinStandardHelpOptions = true, description = "Opens the workbench")
final class OpenCommand implements Callable<Integer> {
    private final Session session;

    @Parameters(paramLabel = "<file>", arity = "0..*", description = "Files to open in it")
    List<Path> files = List.of();

    OpenCommand(Session session) {
        this.session = session;
    }

    @Override
    public Integer call() throws Exception {
        files.forEach(Session::requireExisting);
        session.workbench.open(files);
        return 0;
    }
}
