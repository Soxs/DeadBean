package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import dev.deadbean.util.Work;

/** Does things in the background, and shows how far they are. */
final class Tasks {
    /** Something that takes time. Runs outside the user interface thread. */
    @FunctionalInterface
    interface Job<T> {
        T run(Work work) throws Exception;
    }

    /** One job on its way. */
    static final class Running implements Work {
        private volatile boolean cancelled;
        private volatile String message;
        private volatile long done;
        private volatile long total;
        private volatile Thread thread;

        private Running(String title) {
            this.message = title;
        }

        @Override
        public void progress(long newDone, long newTotal, String newMessage) {
            done = newDone;
            total = newTotal;
            message = newMessage;
        }

        @Override
        public boolean cancelled() {
            return cancelled;
        }

        void cancel() {
            cancelled = true;
            Thread worker = thread;
            if (worker != null) {
                worker.interrupt();
            }
        }
    }

    private final List<Running> running = new CopyOnWriteArrayList<>();
    private final JPanel panel = new JPanel(new BorderLayout(8, 0));
    private final JLabel label = new JLabel();
    private final JProgressBar bar = new JProgressBar();
    private final Consumer<Failure> failed;

    /** @param title what was being done */
    record Failure(String title, Throwable problem) {
    }

    /** @param failed told about jobs that went wrong, on the user interface thread */
    Tasks(Consumer<Failure> failed) {
        this.failed = failed;
        panel.setOpaque(false);
        bar.setPreferredSize(new Dimension(160, 6));
        JPanel middle = new JPanel(new BorderLayout());
        middle.setOpaque(false);
        middle.setBorder(BorderFactory.createEmptyBorder(8, 0, 8, 0));
        middle.add(bar);
        JButton stop = new JButton(Icons.CLOSE);
        stop.setToolTipText("Stop");
        stop.putClientProperty("JButton.buttonType", "toolBarButton");
        stop.setFocusable(false);
        stop.addActionListener(e -> running.forEach(Running::cancel));
        panel.add(label, BorderLayout.WEST);
        panel.add(middle, BorderLayout.CENTER);
        panel.add(stop, BorderLayout.EAST);
        panel.setVisible(false);
        // Short jobs come and go without flicker.
        Timer refresh = new Timer(120, e -> refresh());
        refresh.start();
    }

    /** Shows progress. Belongs in the status bar. */
    JPanel panel() {
        return panel;
    }

    private long busySince;

    private void refresh() {
        if (running.isEmpty()) {
            busySince = 0;
            panel.setVisible(false);
            return;
        }
        if (busySince == 0) {
            busySince = System.nanoTime();
        }
        if (System.nanoTime() - busySince < 250_000_000) {
            return;
        }
        Running task = running.get(running.size() - 1);
        label.setText(task.message);
        bar.setIndeterminate(task.total <= 0);
        if (task.total > 0) {
            bar.setMaximum(1000);
            bar.setValue((int) (task.done * 1000 / task.total));
        }
        panel.setVisible(true);
    }

    boolean isBusy() {
        return !running.isEmpty();
    }

    /**
     * Runs a job, and shows its progress.
     *
     * @param title what is being done, such as {@code Deobfuscating}
     * @param then  receives the result on the user interface thread
     */
    <T> Running run(String title, Job<T> job, Consumer<T> then) {
        return start(title, job, then, problem -> failed.accept(new Failure(title, problem)), true);
    }

    /** Runs a job without showing it, for things that happen all the time. */
    <T> Running quietly(String title, Job<T> job, Consumer<T> then, Consumer<Throwable> problem) {
        return start(title, job, then, problem, false);
    }

    private <T> Running start(String title, Job<T> job, Consumer<T> then, Consumer<Throwable> problem, boolean visible) {
        Running task = new Running(title);
        if (visible) {
            running.add(task);
        }
        Thread.ofPlatform().daemon().name("task-" + title).start(() -> {
            task.thread = Thread.currentThread();
            try {
                T result = job.run(task);
                task.thread = null;
                if (!task.cancelled) {
                    SwingUtilities.invokeLater(() -> {
                        if (!task.cancelled) {
                            then.accept(result);
                        }
                    });
                }
            } catch (CancellationException e) {
                // The person asked for it.
            } catch (Throwable e) {
                task.thread = null;
                if (!task.cancelled) {
                    SwingUtilities.invokeLater(() -> problem.accept(e));
                }
            } finally {
                running.remove(task);
            }
        });
        return task;
    }
}
