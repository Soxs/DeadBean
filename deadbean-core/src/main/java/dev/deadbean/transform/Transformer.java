package dev.deadbean.transform;

import org.objectweb.asm.tree.ClassNode;

/**
 * One deobfuscation step. DeadBean brings a set of them; plugins can add more.
 *
 * <p>Transformers work on one class at a time and must be usable from several threads at once.
 */
public interface Transformer {
    enum Category {
        /** Removes things that only confuse tools. */
        CLEANUP,
        /** Works out values ahead of time. */
        CONSTANTS,
        /** Straightens control flow. */
        FLOW,
        /** Recovers hidden strings and calls. */
        SECRETS
    }

    /** Short lowercase identifier with dashes, such as {@code fold-constants}. */
    String id();

    String displayName();

    /** One sentence for people deciding whether to use it. */
    String description();

    Category category();

    /** Whether it is safe and useful enough to be part of the standard set. */
    default boolean recommended() {
        return true;
    }

    /**
     * Changes a class in place. Call {@link TransformContext#changed} for every method whose code changed, so that
     * its frames are computed again.
     *
     * @return the number of changes made; 0 when there was nothing to do
     */
    int transform(ClassNode node, TransformContext context);
}
