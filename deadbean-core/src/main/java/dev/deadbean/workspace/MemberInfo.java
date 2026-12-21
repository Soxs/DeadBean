package dev.deadbean.workspace;

import java.util.List;

import org.objectweb.asm.Opcodes;

/**
 * A field or method as declared.
 *
 * @param signature  generic signature, or null
 * @param codeLength bytecode length in bytes; 0 for fields and methods without a body
 * @param exceptions internal names from the throws clause
 */
public record MemberInfo(boolean method, int access, String name, String desc, String signature, int codeLength,
                         List<String> exceptions) {
    public boolean isStatic() {
        return (access & Opcodes.ACC_STATIC) != 0;
    }

    public boolean isSynthetic() {
        return (access & Opcodes.ACC_SYNTHETIC) != 0;
    }

    /** {@code name(I)V} for methods and {@code name} for fields. */
    public String id() {
        return method ? name + desc : name;
    }
}
