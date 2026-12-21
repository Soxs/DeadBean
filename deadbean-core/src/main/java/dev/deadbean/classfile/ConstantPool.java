package dev.deadbean.classfile;

import java.util.ArrayList;
import java.util.List;

/**
 * The constant pool exactly as stored in the file, with offsets.
 * Broken entries are kept and described rather than rejected.
 */
public final class ConstantPool {
    public enum Tag {
        UTF8(1, "Utf8"), INTEGER(3, "Integer"), FLOAT(4, "Float"), LONG(5, "Long"), DOUBLE(6, "Double"),
        CLASS(7, "Class"), STRING(8, "String"), FIELD(9, "Fieldref"), METHOD(10, "Methodref"),
        INTERFACE_METHOD(11, "InterfaceMethodref"), NAME_AND_TYPE(12, "NameAndType"), METHOD_HANDLE(15, "MethodHandle"),
        METHOD_TYPE(16, "MethodType"), DYNAMIC(17, "Dynamic"), INVOKE_DYNAMIC(18, "InvokeDynamic"),
        MODULE(19, "Module"), PACKAGE(20, "Package");

        final int code;
        public final String label;

        Tag(int code, String label) {
            this.code = code;
            this.label = label;
        }

        static Tag of(int code) {
            for (Tag tag : values()) {
                if (tag.code == code) {
                    return tag;
                }
            }
            return null;
        }
    }

    /**
     * One constant. {@code value} holds text and numbers; {@code first} and {@code second} hold the
     * referenced indices (or reference kind) of composite constants.
     */
    public record Item(int index, Tag tag, int offset, int length, Object value, int first, int second) {
    }

    private final Item[] items;
    private final int end;

    private ConstantPool(Item[] items, int end) {
        this.items = items;
        this.end = end;
    }

    static ConstantPool read(ByteReader in) {
        int count = in.u2();
        Item[] items = new Item[Math.max(1, count)];
        for (int i = 1; i < count; i++) {
            int offset = in.pos;
            int code = in.u1();
            Tag tag = Tag.of(code);
            if (tag == null) {
                throw new ClassFileException("Unknown constant tag " + code + " at index " + i);
            }
            Object value = null;
            int first = 0;
            int second = 0;
            switch (tag) {
                case UTF8 -> {
                    int length = in.u2();
                    int start = in.pos;
                    in.skip(length);
                    value = decode(in.data, start, length);
                }
                case INTEGER -> value = in.i4();
                case FLOAT -> value = Float.intBitsToFloat(in.i4());
                case LONG -> value = in.i8();
                case DOUBLE -> value = Double.longBitsToDouble(in.i8());
                case CLASS, STRING, METHOD_TYPE, MODULE, PACKAGE -> first = in.u2();
                case METHOD_HANDLE -> {
                    first = in.u1();
                    second = in.u2();
                }
                case FIELD, METHOD, INTERFACE_METHOD, NAME_AND_TYPE, DYNAMIC, INVOKE_DYNAMIC -> {
                    first = in.u2();
                    second = in.u2();
                }
            }
            items[i] = new Item(i, tag, offset, in.pos - offset, value, first, second);
            if (tag == Tag.LONG || tag == Tag.DOUBLE) {
                i++;
            }
        }
        return new ConstantPool(items, in.pos);
    }

    /** Decodes modified UTF-8. Bad sequences become U+FFFD instead of failing the whole class. */
    static String decode(byte[] data, int start, int length) {
        StringBuilder text = new StringBuilder(length);
        int i = start;
        int end = start + length;
        while (i < end) {
            int b = data[i++] & 0xFF;
            if (b < 0x80) {
                text.append((char) b);
            } else if (b >> 5 == 0b110 && i < end) {
                text.append((char) ((b & 0x1F) << 6 | data[i++] & 0x3F));
            } else if (b >> 4 == 0b1110 && i + 1 < end) {
                text.append((char) ((b & 0x0F) << 12 | (data[i] & 0x3F) << 6 | data[i + 1] & 0x3F));
                i += 2;
            } else {
                text.append('\uFFFD');
            }
        }
        return text.toString();
    }

    /** One more than the highest index, as stored in the file. */
    public int size() {
        return items.length;
    }

    /** Offset just past the pool. */
    int end() {
        return end;
    }

    public Item get(int index) {
        return index > 0 && index < items.length ? items[index] : null;
    }

    public List<Item> items() {
        List<Item> present = new ArrayList<>(items.length);
        for (Item item : items) {
            if (item != null) {
                present.add(item);
            }
        }
        return present;
    }

    public boolean is(int index, Tag tag) {
        Item item = get(index);
        return item != null && item.tag() == tag;
    }

    /** Text of a Utf8 constant, or null when the index does not point at one. */
    public String utf8(int index) {
        Item item = get(index);
        return item != null && item.tag() == Tag.UTF8 ? (String) item.value() : null;
    }

    /** Internal name of a Class constant, or null. */
    public String className(int index) {
        Item item = get(index);
        return item != null && item.tag() == Tag.CLASS ? utf8(item.first()) : null;
    }

    /** A readable rendering, such as {@code java/io/PrintStream.println:(I)V}. */
    public String describe(int index) {
        return describe(index, 0);
    }

    private String describe(int index, int depth) {
        Item item = get(index);
        if (item == null) {
            return "<invalid #" + index + ">";
        }
        if (depth > 6) {
            return "<cyclic #" + index + ">";
        }
        return switch (item.tag()) {
            case UTF8 -> (String) item.value();
            case INTEGER -> String.valueOf(item.value());
            case LONG -> item.value() + "L";
            case FLOAT -> item.value() + "f";
            case DOUBLE -> item.value() + "d";
            case CLASS, STRING, METHOD_TYPE, MODULE, PACKAGE -> describe(item.first(), depth + 1);
            case NAME_AND_TYPE -> describe(item.first(), depth + 1) + ":" + describe(item.second(), depth + 1);
            case FIELD, METHOD, INTERFACE_METHOD -> describe(item.first(), depth + 1) + "." + describe(item.second(), depth + 1);
            case METHOD_HANDLE -> handleKind(item.first()) + " " + describe(item.second(), depth + 1);
            case DYNAMIC, INVOKE_DYNAMIC -> "#" + item.first() + ":" + describe(item.second(), depth + 1);
        };
    }

    private static String handleKind(int kind) {
        return switch (kind) {
            case 1 -> "getfield";
            case 2 -> "getstatic";
            case 3 -> "putfield";
            case 4 -> "putstatic";
            case 5 -> "invokevirtual";
            case 6 -> "invokestatic";
            case 7 -> "invokespecial";
            case 8 -> "newinvokespecial";
            case 9 -> "invokeinterface";
            default -> "kind" + kind;
        };
    }
}
