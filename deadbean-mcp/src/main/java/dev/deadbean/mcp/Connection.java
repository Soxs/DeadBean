package dev.deadbean.mcp;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * One client. For the current protocol this only tracks which requests are running; older protocol versions also
 * keep what the client agreed to when it connected.
 */
final class Connection {
    /** Delivers messages to the client. */
    @FunctionalInterface
    interface Channel {
        void send(JsonObject message) throws IOException;
    }

    /** The most this client may do, whatever the server allows. */
    final Access limit;
    /** Where unasked-for messages go for older protocol versions. Null while the client is not listening. */
    volatile Channel announcements;
    /** Set by an {@code initialize} request, which only older protocol versions have. */
    volatile String legacyVersion;
    /** Resources an older client wants to hear about. */
    final Set<String> watched = ConcurrentHashMap.newKeySet();
    private final Map<JsonElement, Running> running = new ConcurrentHashMap<>();
    private volatile long lastUsed = System.nanoTime();
    private volatile boolean leaving;

    Connection(Channel announcements, Access limit) {
        this.announcements = announcements;
        this.limit = limit;
    }

    void used() {
        lastUsed = System.nanoTime();
    }

    /** Whether the client has probably gone away without saying so. */
    boolean isForgotten(long nanos) {
        return running.isEmpty() && announcements == null && System.nanoTime() - lastUsed > nanos;
    }

    void started(JsonElement id, Running request) {
        used();
        running.put(id, request);
    }

    void finished(JsonElement id) {
        running.remove(id);
    }

    void cancel(JsonElement id) {
        Running request = id == null ? null : running.get(id);
        if (request != null) {
            request.cancel();
        }
    }

    void cancelAll() {
        running.values().forEach(Running::cancel);
    }

    /** The client sends nothing more. Ends requests that would go on until it does. */
    void leaving() {
        leaving = true;
        running.values().stream().filter(Running::isEndless).forEach(Running::cancel);
    }

    boolean isLeaving() {
        return leaving;
    }

    /** Sends an unasked-for message, ignoring clients that went away. */
    void announce(JsonObject message) {
        Channel channel = announcements;
        if (channel != null) {
            try {
                channel.send(message);
            } catch (IOException e) {
                announcements = null;
            }
        }
    }
}
