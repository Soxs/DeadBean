package dev.deadbean.emulate;

import java.util.HashMap;
import java.util.Map;

import dev.deadbean.util.Names;

/** Things that exist only inside the emulator. Values of trusted platform classes are ordinary Java objects. */
public sealed interface EmuObject {
    /** Internal name of the class this pretends to be an instance of. */
    String type();

    /** An instance of a class from the workspace. */
    final class Instance implements EmuObject {
        private final String type;
        final Map<String, Object> fields = new HashMap<>();
        /** For workspace classes that extend an exception from the platform. */
        String message;
        Object cause;
        StackTraceElement[] trace = new StackTraceElement[0];

        Instance(String type) {
            this.type = type;
        }

        @Override
        public String type() {
            return type;
        }

        /** Current field values by {@code owner.name}. */
        public Map<String, Object> fields() {
            return fields;
        }

        /** The message of an exception, or null. */
        public String message() {
            return message;
        }

        @Override
        public String toString() {
            return Names.dotted(type) + "@" + Integer.toHexString(System.identityHashCode(this)) + (message == null ? "" : ": " + message);
        }
    }

    /** An array whose elements are workspace classes. */
    record Array(String elementDesc, Object[] values) implements EmuObject {
        @Override
        public String type() {
            return "[" + elementDesc;
        }
    }

    /** The class object of a workspace class. */
    record ClassValue(String name) implements EmuObject {
        @Override
        public String type() {
            return "java/lang/Class";
        }

        @Override
        public String toString() {
            return "class " + Names.dotted(name);
        }
    }

    /** A lambda, method reference or method handle. {@code kind} is an ASM handle tag. */
    record Function(String type, String method, int kind, String owner, String name, String desc, Object[] captured) implements EmuObject {
    }

    record MethodTypeValue(String desc) implements EmuObject {
        @Override
        public String type() {
            return "java/lang/invoke/MethodType";
        }
    }

    record Lookup(String caller) implements EmuObject {
        @Override
        public String type() {
            return "java/lang/invoke/MethodHandles$Lookup";
        }
    }

    /** The result of a bootstrap method. */
    final class CallSite implements EmuObject {
        Function target;

        CallSite(Function target) {
            this.target = target;
        }

        @Override
        public String type() {
            return "java/lang/invoke/CallSite";
        }
    }

    /** Stands in for the current thread. */
    enum ThreadValue implements EmuObject {
        CURRENT;

        @Override
        public String type() {
            return "java/lang/Thread";
        }
    }
}
