package dev.deadbean.emulate;

/** The emulator stopped because the code did something it will not do, or used up its budget. */
public class EmulationException extends RuntimeException {
    public EmulationException(String message) {
        super(message, null, false, false);
    }

    /** An exception thrown by the emulated code itself, travelling up the emulated call stack. */
    static final class Thrown extends RuntimeException {
        final transient Object value;

        Thrown(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }
}
