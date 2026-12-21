package dev.deadbean.classfile;

import java.util.ArrayList;
import java.util.List;

/**
 * A structural view of a class file that records where everything is.
 * It accepts files that stricter readers refuse, which is what makes repairing them possible.
 */
public final class RawClass {
    /** @param offset start of the attribute header; the content starts six bytes later */
    public record Attribute(String name, int offset, int length) {
        public int content() {
            return offset + 6;
        }

        public int end() {
            return content() + length;
        }
    }

    public record Member(int access, String name, String desc, int offset, int end, List<Attribute> attributes) {
        public Attribute attribute(String wanted) {
            return find(attributes, wanted);
        }
    }

    /** A labelled byte range, nested, for structure and hex views. */
    public record Region(String label, String detail, int offset, int length, List<Region> children) {
    }

    private final byte[] bytes;
    private final int minor;
    private final int major;
    private final ConstantPool pool;
    private final int access;
    private final String name;
    private final String superName;
    private final List<String> interfaces;
    private final int headerOffset;
    private final int fieldsOffset;
    private final int methodsOffset;
    private final int attributesOffset;
    private final List<Member> fields;
    private final List<Member> methods;
    private final List<Attribute> attributes;
    private final int end;

    private RawClass(byte[] bytes) {
        this.bytes = bytes;
        ByteReader in = new ByteReader(bytes, 0);
        if (bytes.length < 10 || in.i4() != 0xCAFEBABE) {
            throw new ClassFileException("Not a class file: the 0xCAFEBABE header is missing");
        }
        minor = in.u2();
        major = in.u2();
        pool = ConstantPool.read(in);
        headerOffset = in.pos;
        access = in.u2();
        int thisIndex = in.u2();
        name = pool.className(thisIndex);
        if (name == null) {
            throw new ClassFileException("The class has no readable name (this_class points at #" + thisIndex + ")");
        }
        superName = pool.className(in.u2());
        interfaces = new ArrayList<>();
        for (int i = in.u2(); i > 0; i--) {
            String itf = pool.className(in.u2());
            if (itf != null) {
                interfaces.add(itf);
            }
        }
        fieldsOffset = in.pos;
        fields = readMembers(in);
        methodsOffset = in.pos;
        methods = readMembers(in);
        attributesOffset = in.pos;
        attributes = readAttributes(in);
        end = in.pos;
    }

    public static RawClass parse(byte[] bytes) {
        return new RawClass(bytes);
    }

    /** Cheap check on the header only. */
    public static boolean looksLikeClass(byte[] bytes) {
        return bytes.length > 24 && bytes[0] == (byte) 0xCA && bytes[1] == (byte) 0xFE
                && bytes[2] == (byte) 0xBA && bytes[3] == (byte) 0xBE;
    }

    private List<Member> readMembers(ByteReader in) {
        int count = in.u2();
        List<Member> members = new ArrayList<>(Math.min(count, 1024));
        for (int i = 0; i < count; i++) {
            int offset = in.pos;
            int flags = in.u2();
            String memberName = orInvalid(pool.utf8(in.u2()));
            String desc = orInvalid(pool.utf8(in.u2()));
            List<Attribute> memberAttributes = readAttributes(in);
            members.add(new Member(flags, memberName, desc, offset, in.pos, memberAttributes));
        }
        return members;
    }

    private static String orInvalid(String text) {
        return text == null ? "<invalid>" : text;
    }

    private List<Attribute> readAttributes(ByteReader in) {
        return readAttributes(in, pool);
    }

    static List<Attribute> readAttributes(ByteReader in, ConstantPool pool) {
        int count = in.u2();
        List<Attribute> list = new ArrayList<>(Math.min(count, 64));
        for (int i = 0; i < count; i++) {
            int offset = in.pos;
            String attributeName = orInvalid(pool.utf8(in.u2()));
            int length = in.i4();
            if (length < 0 || length > in.remaining()) {
                throw new ClassFileException("Attribute '" + attributeName + "' claims " + (length & 0xFFFFFFFFL)
                        + " bytes but only " + in.remaining() + " remain");
            }
            in.skip(length);
            list.add(new Attribute(attributeName, offset, length));
        }
        return list;
    }

    static Attribute find(List<Attribute> list, String wanted) {
        for (Attribute attribute : list) {
            if (attribute.name().equals(wanted)) {
                return attribute;
            }
        }
        return null;
    }

    public byte[] bytes() {
        return bytes;
    }

    public int minor() {
        return minor;
    }

    public int major() {
        return major;
    }

    public ConstantPool pool() {
        return pool;
    }

    public int access() {
        return access;
    }

    public String name() {
        return name;
    }

    /** Null for {@code java/lang/Object} and for modules. */
    public String superName() {
        return superName;
    }

    public List<String> interfaces() {
        return interfaces;
    }

    public List<Member> fields() {
        return fields;
    }

    public List<Member> methods() {
        return methods;
    }

    public List<Attribute> attributes() {
        return attributes;
    }

    public Attribute attribute(String wanted) {
        return find(attributes, wanted);
    }

    /** Offset of the access flags, just past the constant pool. */
    int headerOffset() {
        return headerOffset;
    }

    int fieldsOffset() {
        return fieldsOffset;
    }

    /** Bytes left over after the last attribute. The JVM rejects such files; some tools are confused by them. */
    public int trailingBytes() {
        return bytes.length - end;
    }

    int u2(int offset) {
        return new ByteReader(bytes, offset).u2();
    }

    int i4(int offset) {
        return new ByteReader(bytes, offset).i4();
    }

    /** Text the attribute points at, for the common attributes that are a single index. */
    public String attributeText(Attribute attribute) {
        return attribute != null && attribute.length() == 2 ? pool.describe(u2(attribute.content())) : null;
    }

    /** Length of a method's bytecode, or 0 when it has none. */
    public int codeLength(Member method) {
        Attribute code = method.attribute("Code");
        return code == null || code.length() < 8 ? 0 : i4(code.content() + 4);
    }

    /** The whole file as a tree of labelled ranges. */
    public Region layout() {
        List<Region> top = new ArrayList<>();
        top.add(leaf("magic", "0xCAFEBABE", 0, 4));
        top.add(leaf("version", major + "." + minor + " (Java " + javaVersion(major) + ")", 4, 4));
        List<Region> constants = new ArrayList<>();
        for (ConstantPool.Item item : pool.items()) {
            constants.add(leaf("#" + item.index() + " " + item.tag().label, pool.describe(item.index()), item.offset(), item.length()));
        }
        top.add(new Region("constant pool", count(constants.size(), "constants"), 8, headerOffset - 8, constants));
        List<Region> header = new ArrayList<>();
        header.add(leaf("access flags", String.format("0x%04X", access), headerOffset, 2));
        header.add(leaf("this class", name, headerOffset + 2, 2));
        header.add(leaf("super class", String.valueOf(superName), headerOffset + 4, 2));
        header.add(leaf("interfaces", String.join(", ", interfaces), headerOffset + 6, fieldsOffset - headerOffset - 6));
        top.add(new Region("header", name, headerOffset, fieldsOffset - headerOffset, header));
        top.add(members("fields", fields, fieldsOffset, methodsOffset));
        top.add(members("methods", methods, methodsOffset, attributesOffset));
        top.add(new Region("attributes", count(attributes.size(), "attributes"), attributesOffset, end - attributesOffset, describe(attributes)));
        if (trailingBytes() > 0) {
            top.add(leaf("trailing data", trailingBytes() + " bytes after the class", end, trailingBytes()));
        }
        return new Region("class file", name, 0, bytes.length, top);
    }

    /** @param things a regular plural */
    private static String count(int number, String things) {
        return number + " " + (number == 1 ? things.substring(0, things.length() - 1) : things);
    }

    private Region members(String label, List<Member> members, int from, int to) {
        List<Region> children = new ArrayList<>();
        for (Member member : members) {
            children.add(new Region(member.name(), member.desc(), member.offset(), member.end() - member.offset(), describe(member.attributes())));
        }
        return new Region(label, count(members.size(), label), from, to - from, children);
    }

    private List<Region> describe(List<Attribute> list) {
        List<Region> children = new ArrayList<>();
        for (Attribute attribute : list) {
            String text = attributeText(attribute);
            children.add(leaf(attribute.name(), text == null ? attribute.length() + " bytes" : text, attribute.offset(), attribute.length() + 6));
        }
        return children;
    }

    private static Region leaf(String label, String detail, int offset, int length) {
        return new Region(label, detail, offset, length, List.of());
    }

    /** {@code 65} to {@code "21"}, {@code 48} to {@code "1.4"}. */
    public static String javaVersion(int major) {
        if (major < 45) {
            return "?";
        }
        return major <= 48 ? "1." + (major - 44) : String.valueOf(major - 44);
    }
}
