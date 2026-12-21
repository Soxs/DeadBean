package dev.deadbean.asm;

/**
 * A problem in assembly or Java source, at a position an editor can underline.
 *
 * @param line   1-based
 * @param column 1-based
 * @param length number of characters affected, at least 1
 * @param hint   how to fix it, or null
 */
public record Diagnostic(Severity severity, int line, int column, int length, String message, String hint) {
    public enum Severity { ERROR, WARNING }

    public boolean isError() {
        return severity == Severity.ERROR;
    }

    @Override
    public String toString() {
        return "line " + line + ":" + column + ": " + (isError() ? "" : "warning: ") + message + (hint == null ? "" : " (" + hint + ")");
    }
}
