package dev.deadbean.classfile;

/** The bytes are not a class file, or are damaged beyond what the lenient parser accepts. */
public class ClassFileException extends RuntimeException {
    public ClassFileException(String message) {
        super(message);
    }

    public ClassFileException(String message, Throwable cause) {
        super(message, cause);
    }
}
