package dev.deadbean.decompile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.deadbean.classfile.ClassSanitizer;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;

/** Runs decompilers: picks an engine, enforces a time limit, falls back when one fails, and remembers results. */
public final class DecompileService {
    /** Starts with the preferred engine and switches when another one does better. */
    public static final String AUTO = "auto";

    /** Deeply nested expressions make the engines recurse far more than ordinary code does. */
    private static final long STACK_SIZE = 256L << 20;

    private static final int CACHE_SIZE = 200;

    /** Entries are immutable and compared by identity, so an edited class never matches an old result. */
    private record Key(String engine, Map<String, String> options, String className, List<ClassEntry> family) {
    }

    private final Map<String, Decompiler> engines = new ConcurrentHashMap<>();
    private final List<String> order = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Map<String, String>> options = new ConcurrentHashMap<>();
    private final Map<Key, Decompilation> cache = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Decompilation> eldest) {
            return size() > CACHE_SIZE;
        }
    });
    private volatile int timeoutSeconds = 60;

    public DecompileService() {
        register(new VineflowerDecompiler());
        register(new CfrDecompiler());
        register(new ProcyonDecompiler());
    }

    public void register(Decompiler engine) {
        if (engines.putIfAbsent(engine.id(), engine) != null || engine.id().equals(AUTO)) {
            throw new IllegalArgumentException("There is already a decompiler called " + engine.id());
        }
        order.add(engine.id());
    }

    public void unregister(Decompiler engine) {
        if (engines.remove(engine.id(), engine)) {
            order.remove(engine.id());
            cache.clear();
        }
    }

    /** Engines in the order they were added; the first is preferred. */
    public List<Decompiler> engines() {
        return List.copyOf(order).stream().map(engines::get).filter(Objects::nonNull).toList();
    }

    public Decompiler engine(String id) {
        Decompiler engine = engines.get(id);
        if (engine == null) {
            throw new IllegalArgumentException("Unknown decompiler '" + id + "'. Available: auto, " + String.join(", ", order));
        }
        return engine;
    }

    /** Options that differ from an engine's defaults. */
    public Map<String, String> options(String engine) {
        return options.getOrDefault(engine, Map.of());
    }

    public void setOptions(String engine, Map<String, String> values) {
        options.put(engine, Map.copyOf(values));
    }

    public void setTimeoutSeconds(int seconds) {
        timeoutSeconds = Math.max(1, seconds);
    }

    /** The class that contains the given one in source code. */
    public static String outermost(Workspace workspace, String className) {
        Set<String> seen = new LinkedHashSet<>();
        String current = className;
        while (seen.add(current)) {
            Workspace.Location location = workspace.find(current);
            String outer = location == null ? null : location.entry().info().outer();
            if (outer == null || outer.equals(current) || workspace.find(outer) == null) {
                return current;
            }
            current = outer;
        }
        return className;
    }

    /** A class and everything nested in it, outermost first. */
    public static Set<String> family(Workspace workspace, String outermost) {
        Set<String> family = new LinkedHashSet<>();
        family.add(outermost);
        Workspace.Location location = workspace.find(outermost);
        if (location == null) {
            return family;
        }
        Container container = location.container();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (ClassEntry entry : container.classes().values()) {
                String outer = entry.info().outer();
                boolean nested = outer != null && family.contains(outer) || entry.name().startsWith(outermost + "$");
                if (nested && family.add(entry.name())) {
                    grew = true;
                }
            }
        }
        return family;
    }

    /**
     * Decompiles the source file a class belongs to.
     *
     * @param engineId an engine's identifier, or {@link #AUTO}
     * @throws DecompileException when every engine that was allowed to try has failed
     */
    public Decompilation decompile(Workspace workspace, String className, String engineId, Work work) {
        String outermost = outermost(workspace, className);
        if (workspace.resolve(outermost) == null) {
            throw new DecompileException("There is no class " + className + " in " + workspace.name());
        }
        if (!AUTO.equals(engineId)) {
            return run(workspace, outermost, engine(engineId), work);
        }
        List<String> problems = new ArrayList<>();
        Decompilation best = null;
        for (Decompiler engine : engines()) {
            work.check();
            try {
                Decompilation result = run(workspace, outermost, engine, work);
                if (result.failures() == 0) {
                    return best == null ? result : withWarning(result, "Used " + engine.displayName() + " because "
                            + engine(best.engine()).displayName() + " could not decompile " + count(best.failures()));
                }
                if (best == null || result.failures() < best.failures()) {
                    best = result;
                }
            } catch (DecompileException e) {
                problems.add(e.getMessage());
            }
        }
        if (best == null) {
            throw new DecompileException(String.join("\n", problems));
        }
        return withWarning(best, count(best.failures()) + " could not be decompiled by any engine; the assembly view shows them");
    }

    private static String count(int methods) {
        return methods == 1 ? "1 method" : methods + " methods";
    }

    private static Decompilation withWarning(Decompilation result, String warning) {
        List<String> warnings = new ArrayList<>(result.warnings());
        warnings.add(warning);
        return new Decompilation(result.engine(), result.className(), result.text(), result.symbols(), warnings, result.failures());
    }

    private Decompilation run(Workspace workspace, String outermost, Decompiler engine, Work work) {
        Set<String> family = family(workspace, outermost);
        List<ClassEntry> entries = new ArrayList<>(family.size());
        List<String> warnings = new ArrayList<>();
        for (String name : family) {
            ClassEntry entry = workspace.resolve(name);
            entries.add(entry);
            if (entry != null && !entry.repairs().isEmpty()) {
                warnings.add(name + " contains data meant to break tools; left out: " + Names.preview(entry.repairs(), 4));
            }
        }
        Key key = new Key(engine.id(), options(engine.id()), outermost, entries);
        Decompilation cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Decompiler.ClassSource source = new Decompiler.ClassSource() {
            @Override
            public byte[] bytes(String internalName) {
                ClassEntry entry = workspace.resolve(internalName);
                return entry == null || !entry.isReadable() ? null : ClassSanitizer.supportedVersion(entry.readable());
            }

            @Override
            public ClassEntry entry(String internalName) {
                return workspace.resolve(internalName);
            }
        };
        Decompiler.Output output = withTimeLimit(engine, new Decompiler.Request(outermost, family, source, options(engine.id()), work), work);
        String text = output.text().replace("\r\n", "\n").stripTrailing() + "\n";
        List<Symbol> symbols = !output.symbols().isEmpty() && output.text().startsWith(text.stripTrailing())
                ? Decompilation.sorted(output.symbols()) : SymbolIndexer.index(text, outermost, family, source);
        Decompilation result = new Decompilation(engine.id(), outermost, text, symbols, warnings, engine.failures(text));
        cache.put(key, result);
        return result;
    }

    /** Obfuscated code can send an engine into an endless loop, so each run gets its own thread and a deadline. */
    private Decompiler.Output withTimeLimit(Decompiler engine, Decompiler.Request request, Work work) {
        FutureTask<Decompiler.Output> task = new FutureTask<>(() -> engine.decompile(request));
        Thread thread = new Thread(null, task, "decompile-" + engine.id(), STACK_SIZE);
        thread.setDaemon(true);
        thread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        try {
            while (true) {
                try {
                    return task.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    if (work.cancelled()) {
                        task.cancel(true);
                        throw new CancellationException("Cancelled");
                    }
                    if (System.nanoTime() > deadline) {
                        task.cancel(true);
                        throw new DecompileException(engine.displayName() + " did not finish " + request.className() + " within " + timeoutSeconds + " seconds");
                    }
                }
            }
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof CancellationException cancelled) {
                throw cancelled;
            }
            String reason = cause instanceof StackOverflowError ? "the code is nested too deeply"
                    : cause instanceof OutOfMemoryError ? "it ran out of memory" : String.valueOf(cause.getMessage() == null ? cause : cause.getMessage());
            throw new DecompileException(engine.displayName() + " failed on " + request.className() + ": " + reason, cause);
        }
    }
}
