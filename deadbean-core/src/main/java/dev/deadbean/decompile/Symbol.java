package dev.deadbean.decompile;

/**
 * A name in decompiled source and what it refers to. This is what makes jumping, renaming and
 * finding usages work from Java code.
 *
 * @param declaration true where the thing is declared, false where it is used
 * @param owner       internal class name; for {@link Kind#CLASS}, the class itself
 * @param name        member or variable name, or null for classes
 * @param desc        descriptor, or null for classes and variables
 */
public record Symbol(int start, int end, Kind kind, boolean declaration, String owner, String name, String desc) {
    public enum Kind { CLASS, FIELD, METHOD, VARIABLE }

    /** Whether both refer to the same class or member, wherever they appear. */
    public boolean sameTarget(Symbol other) {
        return kind == other.kind && owner.equals(other.owner) && java.util.Objects.equals(name, other.name)
                && java.util.Objects.equals(desc, other.desc);
    }
}
