package dev.deadbean.workspace;

import java.util.List;

import dev.deadbean.classfile.ClassFileException;
import dev.deadbean.classfile.ClassSanitizer;
import dev.deadbean.classfile.RawClass;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

/** A class file. The original bytes are kept even when a repaired copy is needed for analysis. */
public final class ClassEntry implements Entry {
    private final String path;
    private final byte[] bytes;
    private final Meta meta;
    private final ClassInfo info;
    private volatile ClassSanitizer.Result sanitized;

    private ClassEntry(String path, byte[] bytes, Meta meta, ClassInfo info, ClassSanitizer.Result sanitized) {
        this.path = path;
        this.bytes = bytes;
        this.meta = meta;
        this.info = info;
        this.sanitized = sanitized;
    }

    /** @throws ClassFileException when the bytes are not a class file at all */
    public static ClassEntry of(String path, byte[] bytes, Meta meta) {
        return new ClassEntry(path, bytes, meta, ClassInfo.of(RawClass.parse(bytes)), null);
    }

    /** A class at the path its name implies. */
    public static ClassEntry of(byte[] bytes) {
        ClassInfo info = ClassInfo.of(RawClass.parse(bytes));
        return new ClassEntry(info.name() + ".class", bytes, Meta.DEFAULT, info, null);
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public byte[] bytes() {
        return bytes;
    }

    @Override
    public Meta meta() {
        return meta;
    }

    @Override
    public ClassEntry withPath(String newPath) {
        return new ClassEntry(newPath, bytes, meta, info, sanitized);
    }

    /** Internal name, such as {@code com/example/Main}. */
    public String name() {
        return info.name();
    }

    public ClassInfo info() {
        return info;
    }

    public RawClass raw() {
        return RawClass.parse(bytes);
    }

    private ClassSanitizer.Result sanitized() {
        ClassSanitizer.Result result = sanitized;
        if (result == null) {
            result = ClassSanitizer.sanitize(bytes);
            sanitized = result;
        }
        return result;
    }

    /** What had to be dropped to make the class readable. Empty for ordinary classes. */
    public List<String> repairs() {
        return sanitized().repairs();
    }

    /** False when no amount of repair makes the class readable. */
    public boolean isReadable() {
        return sanitized().readable();
    }

    /** Bytes that bytecode tools can read: the originals, or a repaired copy. */
    public byte[] readable() {
        return sanitized().bytes();
    }

    public ClassReader reader() {
        if (!isReadable()) {
            throw new ClassFileException(name() + " is damaged and cannot be read as bytecode");
        }
        return new ClassReader(ClassSanitizer.supportedVersion(readable()));
    }

    /** A fresh, editable tree. Frames are expanded, so instructions can be moved around safely. */
    public ClassNode node() {
        return node(ClassReader.EXPAND_FRAMES);
    }

    /** @param flags {@link ClassReader} parsing options */
    public ClassNode node(int flags) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        reader().accept(node, flags);
        return node;
    }

    /** Folder in front of the package, such as {@code BOOT-INF/classes/}; usually empty. */
    public String prefix() {
        String expected = name() + ".class";
        return path.endsWith(expected) ? path.substring(0, path.length() - expected.length()) : "";
    }

    /** The Java version this copy is meant for in a multi-release archive, or 0. */
    public int release() {
        String prefix = prefix();
        if (prefix.startsWith("META-INF/versions/")) {
            try {
                return Integer.parseInt(prefix.substring(18, prefix.length() - 1));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    @Override
    public String toString() {
        return name();
    }
}
