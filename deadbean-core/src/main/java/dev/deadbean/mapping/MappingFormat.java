package dev.deadbean.mapping;

/** A file format for {@link Mappings}. Plugins can add more. */
public interface MappingFormat {
    /** Short lowercase identifier, such as {@code tiny2}. */
    String id();

    String displayName();

    /** Whether the text looks like this format. Used to recognize files without asking. */
    boolean recognizes(String text);

    /** @throws IllegalArgumentException naming the line that makes no sense */
    Mappings read(String text);

    String write(Mappings mappings);
}
