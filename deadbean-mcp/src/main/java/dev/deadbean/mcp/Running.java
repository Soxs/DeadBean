package dev.deadbean.mcp;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.deadbean.util.Work;

/** A request being worked on. Turns progress into notifications, if the client asked for them. */
final class Running implements Work {
    private static final long QUIET_NANOS = 100_000_000;

    private final JsonElement progressToken;
    private final Connection.Channel channel;
    private final CountDownLatch cancelled = new CountDownLatch(1);
    private volatile Thread thread;
    private volatile boolean endless;
    private String phase;
    private int phases = -1;
    private double sent = -1;
    private long lastSent;

    Running(JsonElement progressToken, Connection.Channel channel) {
        this.progressToken = progressToken;
        this.channel = channel;
        this.thread = Thread.currentThread();
    }

    void cancel() {
        cancelled.countDown();
        Thread worker = thread;
        if (worker != null) {
            worker.interrupt();
        }
    }

    /** Called when the answer is ready, so that a late cancellation does not hit unrelated work. */
    void done() {
        thread = null;
        Thread.interrupted();
    }

    /** @param connection its end ends the request, too */
    void awaitCancellation(Connection connection) throws InterruptedException {
        endless = true;
        if (!connection.isLeaving()) {
            cancelled.await();
        }
    }

    boolean isEndless() {
        return endless;
    }

    @Override
    public boolean cancelled() {
        return cancelled.getCount() == 0;
    }

    /**
     * Operations consist of phases that each count from zero, but the protocol wants one number that only grows.
     * So every phase counts as one, and its progress as a fraction of that.
     */
    @Override
    public synchronized void progress(long done, long total, String message) {
        if (progressToken == null || cancelled()) {
            return;
        }
        if (!message.equals(phase)) {
            phase = message;
            phases++;
        }
        double value = phases + (total > 0 ? Math.min(0.99, (double) done / total) : 0);
        long now = System.nanoTime();
        if (value <= sent || sent >= 0 && now - lastSent < QUIET_NANOS) {
            return;
        }
        sent = value;
        lastSent = now;
        String text = total > 0 ? message + " (" + done + " of " + total + ")" : message;
        JsonObject notification = Json.object("jsonrpc", "2.0", "method", "notifications/progress",
                "params", Json.object("progressToken", progressToken, "progress", Math.round(value * 100) / 100.0, "message", text));
        try {
            channel.send(notification);
        } catch (IOException e) {
            // The client is gone, so nobody is waiting for the result either.
            cancel();
        }
    }
}
