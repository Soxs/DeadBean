package dev.deadbean.support;

import dev.deadbean.workspace.Workspace;

/** Runs classes straight from a workspace, with the JVM's verifier switched on. */
public final class WorkspaceLoaderForTests extends ClassLoader {
    private final Workspace workspace;

    public WorkspaceLoaderForTests(Workspace workspace) {
        super(ClassLoader.getPlatformClassLoader());
        this.workspace = workspace;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        Workspace.Location location = workspace.find(name.replace('.', '/'));
        if (location == null) {
            throw new ClassNotFoundException(name);
        }
        byte[] bytes = location.entry().bytes();
        return defineClass(name, bytes, 0, bytes.length);
    }

    /** Calls a static method by name, or an instance method on a fresh instance. */
    public static Object run(Workspace workspace, String className, String method, Object... arguments) throws Exception {
        Class<?> type = Class.forName(className.replace('/', '.'), true, new WorkspaceLoaderForTests(workspace));
        for (var candidate : type.getDeclaredMethods()) {
            if (candidate.getName().equals(method) && candidate.getParameterCount() == arguments.length && !candidate.isSynthetic()) {
                candidate.setAccessible(true);
                boolean isStatic = java.lang.reflect.Modifier.isStatic(candidate.getModifiers());
                return candidate.invoke(isStatic ? null : type.getDeclaredConstructor().newInstance(), arguments);
            }
        }
        throw new NoSuchMethodException(method);
    }
}
