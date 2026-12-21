package dev.deadbean.plugin;

/**
 * The main class of a plugin. It needs a public constructor without parameters and an entry in
 * {@code deadbean-plugin.json}.
 *
 * <pre>{@code
 * public final class HelloPlugin implements Plugin {
 *     public void start(PluginContext context) {
 *         context.add(new Command("hello", "Says hello", call -> call.print("Hello!")));
 *     }
 * }
 * }</pre>
 */
public interface Plugin {
    /**
     * Version of this interface. It only grows when something is added, so a plugin works with every DeadBean whose
     * number is at least the one the plugin was made for.
     */
    int API_VERSION = 1;

    /** Registers everything the plugin adds. Whatever goes through the context is removed again automatically. */
    void start(PluginContext context) throws Exception;

    /** Releases anything the plugin started on its own, such as threads. */
    default void stop() throws Exception {
    }
}
