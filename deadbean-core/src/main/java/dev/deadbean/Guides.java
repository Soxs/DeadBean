package dev.deadbean;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The documentation that comes with the program, one Markdown text per topic. */
public final class Guides {
    private static final List<String> TOPICS = List.of("workbench", "command-line", "agents", "assembly", "query-language", "deobfuscation", "scripts", "plugins");

    private Guides() {
    }

    /** All topics, in reading order. */
    public static List<String> topics() {
        return TOPICS;
    }

    /** The guide to a topic, or null when there is none. */
    public static String text(String topic) {
        if (!TOPICS.contains(topic)) {
            return null;
        }
        try (InputStream in = Guides.class.getResourceAsStream("guides/" + topic + ".md")) {
            if (in == null) {
                throw new IllegalStateException("The guide to " + topic + " is missing from this build");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The heading of a guide. */
    public static String title(String topic) {
        return text(topic).lines().findFirst().orElse(topic).replaceFirst("^#\\s*", "");
    }
}
