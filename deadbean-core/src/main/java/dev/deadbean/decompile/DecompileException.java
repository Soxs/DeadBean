package dev.deadbean.decompile;

/** A class could not be turned into source. The message is meant for people. */
public class DecompileException extends RuntimeException {
    public DecompileException(String message) {
        super(message);
    }

    public DecompileException(String message, Throwable cause) {
        super(message, cause);
    }
}
