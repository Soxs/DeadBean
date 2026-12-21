package dev.deadbean.decompile;

import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;

/**
 * Turns bytecode into Java source. DeadBean brings several; plugins can add more.
 * Implementations must be usable from several threads at once.
 */
public interface Decompiler {
    /** Where an engine gets classes from. */
    interface ClassSource {
        /** Readable bytes of any class, or null when it cannot be found. */
        byte[] bytes(String internalName);

        ClassEntry entry(String internalName);
    }

    /**
     * @param className the outermost class to decompile
     * @param family    that class and everything nested in it
     * @param options   engine options that differ from the defaults
     */
    record Request(String className, Set<String> family, ClassSource classes, Map<String, String> options, Work work) {
    }

    /**
     * @param symbols empty when the engine cannot provide them; DeadBean then works them out itself
     */
    record Output(String text, List<Symbol> symbols) {
    }

    /** An option people can change. {@code defaultValue} is text, also for switches and numbers. */
    record Option(String key, String description, String defaultValue) {
    }

    /** Short lowercase identifier, such as {@code cfr}. */
    String id();

    String displayName();

    /** One sentence on what this engine is good at. */
    String description();

    default List<Option> options() {
        return List.of();
    }

    /** @throws Exception for any failure; DeadBean reports it and can try another engine */
    Output decompile(Request request) throws Exception;

    /** Number of methods the engine gave up on, judging by its output. */
    default int failures(String text) {
        return 0;
    }
}
