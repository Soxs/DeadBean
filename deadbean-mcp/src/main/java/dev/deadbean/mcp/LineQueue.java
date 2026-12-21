package dev.deadbean.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

/**
 * Lines from a client, read ahead on a thread of their own. Reading standard input cannot be interrupted, so this
 * is what makes it possible to notice other things while waiting, and to hand the rest of the input to someone else.
 */
public final class LineQueue {
    /** Marks the end of the input. Compared by identity. */
    private static final String END = new String("end");

    private final BlockingDeque<String> lines = new LinkedBlockingDeque<>(10_000);

    public LineQueue(InputStream in) {
        Thread.ofPlatform().daemon().name("client-input").start(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.put(line);
                }
            } catch (IOException e) {
                // Same as the end of the input.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lines.addLast(END);
            }
        });
    }

    /** The next line, or null when the input has ended. */
    String take() throws InterruptedException {
        String line = lines.take();
        if (line == END) {
            lines.addFirst(END);
            return null;
        }
        return line;
    }

    /** Waits for a line for a moment. The line stays in the queue. */
    boolean isReady(long millis) throws InterruptedException {
        String line = lines.pollFirst(millis, TimeUnit.MILLISECONDS);
        if (line == null) {
            return false;
        }
        lines.addFirst(line);
        return true;
    }
}
