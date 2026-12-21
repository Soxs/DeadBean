package dev.deadbean.classfile;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

/**
 * Makes class files readable that were built to crash analysis tools.
 *
 * <p>The JVM ignores many malformed optional attributes, so obfuscators plant broken ones that a strict
 * reader trips over. This drops only what is broken, in three increasingly blunt steps, and stops as soon as
 * the class can be read. The original bytes are never changed; callers keep both.
 */
public final class ClassSanitizer {
    /** The newest class file version the bytecode library can read. */
    private static final int NEWEST = Opcodes.V28;

    /**
     * @param bytes    readable bytes; the same array when nothing had to change
     * @param repairs  what was dropped, for people
     * @param readable false when even the last step could not make the class readable
     */
    public record Result(byte[] bytes, List<String> repairs, boolean readable) {
        public boolean repaired() {
            return !repairs.isEmpty();
        }
    }

    /** What the class cannot work without. Everything else may go in the last step. */
    private static final Set<String> ESSENTIAL = Set.of("Code", "ConstantValue", "Exceptions", "BootstrapMethods",
            "StackMapTable", "NestHost", "NestMembers", "PermittedSubclasses", "Record", "Module", "InnerClasses");

    private static final Set<String> KNOWN = Set.of("Code", "ConstantValue", "Exceptions", "BootstrapMethods",
            "StackMapTable", "NestHost", "NestMembers", "PermittedSubclasses", "Record", "Module", "InnerClasses",
            "EnclosingMethod", "Synthetic", "Signature", "SourceFile", "SourceDebugExtension", "LineNumberTable",
            "LocalVariableTable", "LocalVariableTypeTable", "Deprecated", "RuntimeVisibleAnnotations",
            "RuntimeInvisibleAnnotations", "RuntimeVisibleParameterAnnotations", "RuntimeInvisibleParameterAnnotations",
            "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations", "AnnotationDefault", "MethodParameters",
            "ModulePackages", "ModuleMainClass");

    private ClassSanitizer() {
    }

    public static Result sanitize(byte[] original) {
        if (canRead(original)) {
            return new Result(original, List.of(), true);
        }
        RawClass raw;
        try {
            raw = RawClass.parse(original);
        } catch (ClassFileException e) {
            return new Result(original, List.of(), false);
        }
        byte[] last = original;
        List<String> repairs = List.of();
        for (Level level : Level.values()) {
            Rewriter rewriter = new Rewriter(raw, level);
            last = rewriter.rewrite();
            repairs = rewriter.dropped;
            if (canRead(last)) {
                return new Result(last, repairs, true);
            }
        }
        return new Result(last, repairs, false);
    }

    private static boolean canRead(byte[] bytes) {
        try {
            ClassNode node = new ClassNode(Opcodes.ASM9);
            new ClassReader(supportedVersion(bytes)).accept(node, 0);
            node.accept(new ClassWriter(0));
            return node.name != null;
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
            return false;
        }
    }

    /**
     * Class files newer than the bytecode library knows are read as its newest version. Preview and
     * brand-new releases rarely change anything that matters for analysis.
     */
    public static byte[] supportedVersion(byte[] bytes) {
        if (bytes.length < 8) {
            throw new ClassFileException("Too short to be a class file");
        }
        int major = (bytes[6] & 0xFF) << 8 | bytes[7] & 0xFF;
        if (major <= NEWEST) {
            return bytes;
        }
        byte[] copy = bytes.clone();
        copy[6] = 0;
        copy[7] = (byte) NEWEST;
        return copy;
    }

    private enum Level { BROKEN_ONLY, UNKNOWN_TOO, ESSENTIAL_ONLY }

    /** Copies a class, leaving out attributes that fail validation. */
    private static final class Rewriter {
        private final RawClass raw;
        private final ConstantPool pool;
        private final byte[] bytes;
        private final Level level;
        final List<String> dropped = new ArrayList<>();

        Rewriter(RawClass raw, Level level) {
            this.raw = raw;
            this.pool = raw.pool();
            this.bytes = raw.bytes();
            this.level = level;
        }

        byte[] rewrite() {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(bytes.length);
            try (DataOutputStream out = new DataOutputStream(buffer)) {
                out.write(bytes, 0, raw.fieldsOffset());
                writeMembers(out, raw.fields(), "field");
                writeMembers(out, raw.methods(), "method");
                writeAttributes(out, raw.attributes(), "class", 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (raw.trailingBytes() > 0) {
                dropped.add("trailing data after the class (" + raw.trailingBytes() + " bytes)");
            }
            return buffer.toByteArray();
        }

        private void writeMembers(DataOutputStream out, List<RawClass.Member> members, String kind) throws IOException {
            out.writeShort(members.size());
            for (RawClass.Member member : members) {
                out.write(bytes, member.offset(), 6);
                writeAttributes(out, member.attributes(), kind + " " + member.name(), 0);
            }
        }

        private void writeAttributes(DataOutputStream out, List<RawClass.Attribute> attributes, String where, int codeLength) throws IOException {
            List<byte[]> kept = new ArrayList<>();
            for (RawClass.Attribute attribute : attributes) {
                byte[] content = keep(attribute, codeLength, where);
                if (content == null) {
                    dropped.add(attribute.name() + " on " + where);
                    continue;
                }
                ByteArrayOutputStream single = new ByteArrayOutputStream(content.length + 6);
                try (DataOutputStream item = new DataOutputStream(single)) {
                    item.write(bytes, attribute.offset(), 2);
                    item.writeInt(content.length);
                    item.write(content);
                }
                kept.add(single.toByteArray());
            }
            out.writeShort(kept.size());
            for (byte[] item : kept) {
                out.write(item);
            }
        }

        /** The attribute's content, possibly cleaned inside, or null to drop it. */
        private byte[] keep(RawClass.Attribute attribute, int codeLength, String where) throws IOException {
            String name = attribute.name();
            if (level != Level.BROKEN_ONLY && !KNOWN.contains(name)) {
                return null;
            }
            if (level == Level.ESSENTIAL_ONLY && !ESSENTIAL.contains(name)) {
                return null;
            }
            if (name.equals("Code")) {
                byte[] code = cleanCode(attribute, where);
                if (code != null) {
                    return code;
                }
            } else {
                try {
                    if (!valid(attribute, codeLength)) {
                        return null;
                    }
                } catch (ClassFileException e) {
                    return null;
                }
            }
            byte[] content = new byte[attribute.length()];
            System.arraycopy(bytes, attribute.content(), content, 0, content.length);
            return content;
        }

        /** Keeps the bytecode and handlers, and filters the attributes nested in the Code attribute. */
        private byte[] cleanCode(RawClass.Attribute attribute, String where) throws IOException {
            try {
                ByteReader in = new ByteReader(bytes, attribute.content());
                in.skip(4);
                int length = in.i4();
                in.skip(length);
                in.skip(in.u2() * 8);
                int fixed = in.pos - attribute.content();
                List<RawClass.Attribute> nested = RawClass.readAttributes(in, pool);
                ByteArrayOutputStream buffer = new ByteArrayOutputStream(attribute.length());
                try (DataOutputStream out = new DataOutputStream(buffer)) {
                    out.write(bytes, attribute.content(), fixed);
                    writeAttributes(out, nested, where, length);
                }
                return buffer.toByteArray();
            } catch (ClassFileException e) {
                return null;
            }
        }

        private boolean valid(RawClass.Attribute attribute, int codeLength) {
            ByteReader in = new ByteReader(bytes, attribute.content());
            int length = attribute.length();
            switch (attribute.name()) {
                case "Synthetic", "Deprecated":
                    return length == 0;
                case "Signature", "SourceFile":
                    return length == 2 && pool.utf8(in.u2()) != null;
                case "NestHost", "ModuleMainClass":
                    return length == 2 && pool.className(in.u2()) != null;
                case "ConstantValue":
                    return length == 2 && pool.get(in.u2()) != null;
                case "Exceptions", "NestMembers", "PermittedSubclasses": {
                    int count = in.u2();
                    if (length != 2 + count * 2) {
                        return false;
                    }
                    for (int i = 0; i < count; i++) {
                        if (pool.className(in.u2()) == null) {
                            return false;
                        }
                    }
                    return true;
                }
                case "EnclosingMethod": {
                    int owner = in.u2();
                    int method = in.u2();
                    return length == 4 && pool.className(owner) != null
                            && (method == 0 || pool.is(method, ConstantPool.Tag.NAME_AND_TYPE));
                }
                case "InnerClasses": {
                    int count = in.u2();
                    if (length != 2 + count * 8) {
                        return false;
                    }
                    for (int i = 0; i < count; i++) {
                        int inner = in.u2();
                        int outer = in.u2();
                        int simple = in.u2();
                        in.u2();
                        if (pool.className(inner) == null || outer != 0 && pool.className(outer) == null
                                || simple != 0 && pool.utf8(simple) == null) {
                            return false;
                        }
                    }
                    return true;
                }
                case "LineNumberTable": {
                    int count = in.u2();
                    if (length != 2 + count * 4) {
                        return false;
                    }
                    for (int i = 0; i < count; i++) {
                        if (in.u2() >= codeLength) {
                            return false;
                        }
                        in.u2();
                    }
                    return true;
                }
                case "LocalVariableTable", "LocalVariableTypeTable": {
                    int count = in.u2();
                    if (length != 2 + count * 10) {
                        return false;
                    }
                    for (int i = 0; i < count; i++) {
                        int start = in.u2();
                        int span = in.u2();
                        if (start + span > codeLength || pool.utf8(in.u2()) == null || pool.utf8(in.u2()) == null) {
                            return false;
                        }
                        in.u2();
                    }
                    return true;
                }
                case "MethodParameters": {
                    int count = in.u1();
                    if (length != 1 + count * 4) {
                        return false;
                    }
                    for (int i = 0; i < count; i++) {
                        int name = in.u2();
                        in.u2();
                        if (name != 0 && pool.utf8(name) == null) {
                            return false;
                        }
                    }
                    return true;
                }
                case "RuntimeVisibleAnnotations", "RuntimeInvisibleAnnotations":
                    annotations(in);
                    return in.pos == attribute.end();
                case "RuntimeVisibleParameterAnnotations", "RuntimeInvisibleParameterAnnotations":
                    for (int i = in.u1(); i > 0; i--) {
                        annotations(in);
                    }
                    return in.pos == attribute.end();
                case "AnnotationDefault":
                    elementValue(in, 0);
                    return in.pos == attribute.end();
                case "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations":
                    typeAnnotations(in);
                    return in.pos == attribute.end();
                default:
                    return true;
            }
        }

        private void annotations(ByteReader in) {
            for (int i = in.u2(); i > 0; i--) {
                annotation(in, 0);
            }
        }

        private void annotation(ByteReader in, int depth) {
            String type = pool.utf8(in.u2());
            if (type == null || type.length() < 3 || type.charAt(0) != 'L' || !type.endsWith(";")) {
                throw new ClassFileException("Annotation type is not a class");
            }
            for (int i = in.u2(); i > 0; i--) {
                if (pool.utf8(in.u2()) == null) {
                    throw new ClassFileException("Annotation element has no name");
                }
                elementValue(in, depth + 1);
            }
        }

        private void elementValue(ByteReader in, int depth) {
            if (depth > 32) {
                throw new ClassFileException("Annotation is nested too deeply");
            }
            int tag = in.u1();
            switch (tag) {
                case 'B', 'C', 'I', 'S', 'Z' -> require(in.u2(), ConstantPool.Tag.INTEGER);
                case 'D' -> require(in.u2(), ConstantPool.Tag.DOUBLE);
                case 'F' -> require(in.u2(), ConstantPool.Tag.FLOAT);
                case 'J' -> require(in.u2(), ConstantPool.Tag.LONG);
                case 's', 'c' -> require(in.u2(), ConstantPool.Tag.UTF8);
                case 'e' -> {
                    require(in.u2(), ConstantPool.Tag.UTF8);
                    require(in.u2(), ConstantPool.Tag.UTF8);
                }
                case '@' -> annotation(in, depth + 1);
                case '[' -> {
                    for (int i = in.u2(); i > 0; i--) {
                        elementValue(in, depth + 1);
                    }
                }
                default -> throw new ClassFileException("Unknown annotation value tag " + tag);
            }
        }

        private void require(int index, ConstantPool.Tag tag) {
            if (!pool.is(index, tag)) {
                throw new ClassFileException("Constant #" + index + " is not " + tag.label);
            }
        }

        private void typeAnnotations(ByteReader in) {
            for (int i = in.u2(); i > 0; i--) {
                int target = in.u1();
                switch (target) {
                    case 0x00, 0x01, 0x16 -> in.skip(1);
                    case 0x10, 0x11, 0x12, 0x17, 0x42, 0x43, 0x44, 0x45, 0x46 -> in.skip(2);
                    case 0x13, 0x14, 0x15 -> {
                    }
                    case 0x40, 0x41 -> in.skip(in.u2() * 6);
                    case 0x47, 0x48, 0x49, 0x4A, 0x4B -> in.skip(3);
                    default -> throw new ClassFileException("Unknown type annotation target " + target);
                }
                in.skip(in.u1() * 2);
                annotation(in, 0);
            }
        }
    }
}
