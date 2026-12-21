package dev.deadbean.search;

import dev.deadbean.util.Names;
import dev.deadbean.workspace.Describe;

/**
 * One search result.
 *
 * @param className   internal name of the class, or the path for a hit in a plain file
 * @param member      {@code name(I)V} for methods, a name for fields, or null for the class itself
 * @param instruction position among the method's instructions, or -1
 * @param line        source line, or line in a text file; -1 when unknown
 * @param kind        what was found, such as {@code call} or {@code string}
 * @param text        the match itself, readable on its own
 */
public record Hit(String className, String member, int instruction, int line, String kind, String text) {
    /** {@code com.example.Main.run(int)} */
    public String location() {
        return Names.dotted(className) + (member == null ? "" : "." + Describe.member(member));
    }

    @Override
    public String toString() {
        return location() + (line > 0 ? " (line " + line + ")" : "") + "  " + kind + "  " + text;
    }
}
