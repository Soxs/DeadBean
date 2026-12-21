package dev.deadbean.ui;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import javax.imageio.ImageIO;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;

import dev.deadbean.DeadBean;

/** Operates a real workbench whose window is outside the screen, where it bothers nobody. */
final class Driver implements AutoCloseable {
    final DeadBean app;
    final Workbench bench;
    /** What would have been shown in message boxes. */
    final List<String> messages = new CopyOnWriteArrayList<>();

    Driver(Path home, String theme) {
        app = new DeadBean(home);
        app.settings().set("ui.theme", theme);
        AtomicReference<Workbench> made = new AtomicReference<>();
        run(() -> {
            AssemblyTokens.register();
            Themes.install(app.settings());
            made.set(new Workbench(app));
            made.get().dialogs.messages = (title, text) -> {
                messages.add(title + ": " + text);
                System.err.println("[message] " + title + ": " + text);
            };
            MainFrame frame = made.get().frame;
            frame.setType(Window.Type.UTILITY);
            frame.setFocusableWindowState(false);
            frame.setSize(1440, 900);
            frame.setLocation(-6000, -6000);
            frame.setVisible(true);
        });
        bench = made.get();
        app.startPlugins(List.of());
    }

    /** Does something on the user interface thread and waits for it. */
    static void run(Runnable action) {
        get(() -> {
            action.run();
            return null;
        });
    }

    static <T> T get(Callable<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> problem = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    result.set(action.call());
                } catch (Exception e) {
                    problem.set(e);
                }
            });
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        }
        if (problem.get() != null) {
            throw new IllegalStateException(problem.get());
        }
        return result.get();
    }

    /** Waits until something is the case, looking on the user interface thread. */
    static void await(String what, BooleanSupplier condition) {
        long end = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < end) {
            if (get(condition::getAsBoolean)) {
                return;
            }
            pause(20);
        }
        throw new AssertionError("Waited in vain until " + what);
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    void open(Path file) {
        int before = app.workspaces().size();
        run(() -> bench.open(List.of(file)));
        await("the program is open", () -> app.workspaces().size() > before);
        settle();
    }

    /** Waits until nothing is going on any more. */
    void settle() {
        long end = System.nanoTime() + 20_000_000_000L;
        for (int quiet = 0; quiet < 4;) {
            if (System.nanoTime() > end) {
                throw new AssertionError("Still busy: " + get(() -> bench.tasks.isBusy() + ", " + (bench.editors.current() == null ? "no editor" : bench.editors.current().title())));
            }
            pause(60);
            quiet = get(() -> !bench.tasks.isBusy() && (!(bench.editors.current() instanceof ClassEditor editor) || !editor.java().isLoading() || !editor.view().equals(ClassEditor.JAVA))) ? quiet + 1 : 0;
        }
    }

    /** Opens a class and waits for its source. */
    ClassEditor show(String className) {
        ClassEditor editor = get(() -> bench.openClass(app.active(), className, null, null));
        await("the class has been decompiled", () -> !editor.view().equals(ClassEditor.JAVA) || !editor.java().isLoading());
        settle();
        return editor;
    }

    /** Paints a window into a file, twice as large as on screen. */
    static void picture(Window window, Path target) {
        run(() -> {
            window.validate();
            var content = window instanceof JDialog dialog ? dialog.getRootPane() : ((MainFrame) window).getRootPane();
            BufferedImage image = new BufferedImage(content.getWidth() * 2, content.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.scale(2, 2);
            content.paint(g);
            g.dispose();
            try {
                Files.createDirectories(target.getParent());
                ImageIO.write(image, "png", target.toFile());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Override
    public void close() {
        run(() -> {
            for (Window window : Window.getWindows()) {
                window.dispose();
            }
        });
        bench.shutDown();
    }
}
