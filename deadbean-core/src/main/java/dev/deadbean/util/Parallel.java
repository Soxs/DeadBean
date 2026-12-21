package dev.deadbean.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** Order-preserving parallel map with progress and cancellation. */
public final class Parallel {
    /** Leaves some of the machine free, so the interface stays responsive during big scans. */
    private static final ForkJoinPool POOL =
            new ForkJoinPool(Math.max(1, Runtime.getRuntime().availableProcessors() * 3 / 4));

    private Parallel() {
    }

    /** Applies {@code function} to every item. Null results are dropped; order is kept. */
    public static <T, R> List<R> map(Collection<T> items, Work work, String message, Function<T, R> function) {
        if (items.isEmpty()) {
            return new ArrayList<>();
        }
        int total = items.size();
        int step = Math.max(1, total / 100);
        AtomicLong done = new AtomicLong();
        AtomicLong reported = new AtomicLong();
        Function<T, R> tracked = item -> {
            if (work.cancelled()) {
                throw new CancellationException("Cancelled");
            }
            R result = function.apply(item);
            long finished = done.incrementAndGet();
            if (finished % step == 0 || finished == total) {
                synchronized (reported) {
                    if (finished > reported.get()) {
                        reported.set(finished);
                        work.progress(finished, total, message);
                    }
                }
            }
            return result;
        };
        // Nested calls run on the pool already; submitting again could starve it.
        if (Thread.currentThread() instanceof ForkJoinWorkerThread worker && worker.getPool() == POOL) {
            return collect(items.parallelStream().map(tracked).toList());
        }
        try {
            return collect(POOL.submit(() -> items.parallelStream().map(tracked).toList()).get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof RuntimeException && cause.getCause() != null && cause.getClass() == cause.getCause().getClass()) {
                cause = cause.getCause();
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(cause);
        }
    }

    private static <R> List<R> collect(List<R> results) {
        List<R> kept = new ArrayList<>(results.size());
        for (R result : results) {
            if (Objects.nonNull(result)) {
                kept.add(result);
            }
        }
        return kept;
    }
}
