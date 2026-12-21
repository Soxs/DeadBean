package dev.deadbean.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Lines from a client, read ahead on a thread of their own. Reading standard input cannot be interrupted, so this
 * is what makes it possible to notice other things while waiting, and to hand the rest of the input to someone else.
 */
public final class LineQueue {
    /** Marks the end of the input. Compared by identity. */
    private static final String END = new String("end");

    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>(10_000);
    /** Taken from the queue, but not handed out yet. */
    private String next;

    /** @param in is read to its end, but not closed: for a socket, that would cut off the answers */
    public LineQueue(InputStream in) {
        Thread.ofPlatform().daemon().name("client-input").start(() -> {
            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                try {
                    for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                        lines.put(line);
                    }
                } catch (IOException e) {
                    // Same as the end of the input.
                }
                lines.put(END);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** The next line, or null when the input has ended. */
    synchronized String take() throws InterruptedException {
        if (next == null) {
            next = lines.take();
        }
        if (next == END) {
            return null;
        }
        String line = next;
        next = null;
        return line;
    }

    /** Waits for a line for a moment. The line stays in the queue. */
    synchronized boolean isReady(long millis) throws InterruptedException {
        if (next == null) {
            next = lines.poll(millis, TimeUnit.MILLISECONDS);
        }
        return next != null;
    }
}
