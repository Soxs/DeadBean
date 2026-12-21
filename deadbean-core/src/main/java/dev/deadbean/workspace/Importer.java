package dev.deadbean.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import dev.deadbean.util.Work;

/** Teaches DeadBean to open another file format. Plugins register these. */
public interface Importer {
    /** @param notes anything unusual the user should know */
    record Imported(List<Entry> entries, List<String> notes) {
    }

    /** Shown to people, such as {@code Android package}. */
    String name();

    /** File extensions without the dot, for file dialogs. */
    List<String> extensions();

    /** @param data the whole file */
    boolean accepts(Path file, byte[] data);

    Imported load(Path file, byte[] data, Work work) throws IOException;
}
