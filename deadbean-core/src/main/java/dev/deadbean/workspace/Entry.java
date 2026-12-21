package dev.deadbean.workspace;

/**
 * One file in a container. Entries never change; an edit replaces one with another, which is what makes
 * undo cheap and lets several threads read a workspace while it is being edited.
 */
public sealed interface Entry permits ClassEntry, FileEntry {
    /** Position in the archive, such as {@code com/example/Main.class}. */
    String path();

    /** The stored content. Treat it as read-only. */
    byte[] bytes();

    Meta meta();

    /** The same content somewhere else. */
    Entry withPath(String path);

    /**
     * How the file was stored, so exports stay close to the original.
     *
     * @param stored  kept uncompressed, which nested jars in Spring Boot archives rely on
     * @param dosTime packed DOS date and time, or 0 when unknown
     */
    record Meta(boolean stored, int dosTime) {
        public static final Meta DEFAULT = new Meta(false, 0);
    }
}
