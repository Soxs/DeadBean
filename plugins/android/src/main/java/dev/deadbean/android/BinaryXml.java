package dev.deadbean.android;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns the binary form in which Android packages store XML back into text. */
final class BinaryXml {
    private static final int XML = 0x0003;
    private static final int STRINGS = 0x0001;
    private static final int RESOURCES = 0x0180;
    private static final int START_NAMESPACE = 0x0100;
    private static final int START_ELEMENT = 0x0102;
    private static final int END_ELEMENT = 0x0103;
    private static final int TEXT = 0x0104;
    private static final int UTF_8 = 0x100;
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    /** Names of the attributes that matter most, for files from which the names were removed. */
    private static final Map<Integer, String> KNOWN = Map.ofEntries(Map.entry(0x01010001, "label"), Map.entry(0x01010002, "icon"), Map.entry(0x01010003, "name"), Map.entry(0x01010006, "permission"),
            Map.entry(0x01010009, "protectionLevel"), Map.entry(0x0101000b, "sharedUserId"), Map.entry(0x0101000e, "enabled"), Map.entry(0x0101000f, "debuggable"), Map.entry(0x01010010, "exported"),
            Map.entry(0x01010018, "authorities"), Map.entry(0x01010024, "value"), Map.entry(0x01010025, "resource"), Map.entry(0x01010026, "mimeType"), Map.entry(0x01010027, "scheme"),
            Map.entry(0x01010028, "host"), Map.entry(0x0101002a, "path"), Map.entry(0x0101020c, "minSdkVersion"), Map.entry(0x0101021b, "versionCode"), Map.entry(0x0101021c, "versionName"),
            Map.entry(0x01010270, "targetSdkVersion"), Map.entry(0x01010280, "allowBackup"), Map.entry(0x010104ec, "usesCleartextTraffic"), Map.entry(0x01010527, "networkSecurityConfig"));
    private static final String[] UNITS = {"px", "dp", "sp", "pt", "in", "mm"};

    private final ByteBuffer in;
    private final List<String> strings = new ArrayList<>();
    private int[] resources = {};
    /** Prefix by address. */
    private final Map<String, String> namespaces = new LinkedHashMap<>();
    private final StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
    private int depth;
    private boolean declared;
    /** Whether the last start tag could still become {@code <a/>}. */
    private boolean open;

    private BinaryXml(byte[] data) {
        in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    static boolean isBinaryXml(byte[] data) {
        return data.length > 16 && (data[0] & 0xFF) == XML && data[1] == 0 && data[2] == 8 && data[3] == 0;
    }

    /** The document as text, or null when it is damaged beyond reading. */
    static String decode(byte[] data) {
        if (!isBinaryXml(data)) {
            return null;
        }
        BinaryXml xml = new BinaryXml(data);
        try {
            xml.read();
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            // Files are cut off on purpose sometimes. What was read so far is worth showing.
            if (xml.depth == 0 && !xml.open) {
                return null;
            }
            xml.closeTag();
            xml.out.append("<!-- The rest of this file is damaged -->\n");
        }
        return xml.out.length() < 50 ? null : xml.out.toString();
    }

    private void read() {
        int at = 8;
        while (at + 8 <= in.limit()) {
            int type = in.getShort(at) & 0xFFFF;
            int header = in.getShort(at + 2) & 0xFFFF;
            int size = in.getInt(at + 4);
            if (size < 8 || size > in.limit() - at) {
                throw new IllegalArgumentException();
            }
            switch (type) {
                case STRINGS -> readStrings(at);
                case RESOURCES -> {
                    resources = new int[(size - header) / 4];
                    for (int i = 0; i < resources.length; i++) {
                        resources[i] = in.getInt(at + header + i * 4);
                    }
                }
                case START_NAMESPACE -> namespaces.put(string(in.getInt(at + header + 4)), string(in.getInt(at + header)));
                case START_ELEMENT -> startElement(at + header);
                case END_ELEMENT -> endElement(string(in.getInt(at + header + 4)));
                case TEXT -> {
                    closeTag();
                    out.append("    ".repeat(depth)).append(escape(String.valueOf(string(in.getInt(at + header))).strip())).append('\n');
                }
                default -> {
                    // Unknown parts are skipped by Android, too.
                }
            }
            at += size;
        }
    }

    // ---- strings

    private void readStrings(int at) {
        if (!strings.isEmpty()) {
            return;
        }
        int count = in.getInt(at + 8);
        boolean utf8 = (in.getInt(at + 16) & UTF_8) != 0;
        int start = at + in.getInt(at + 20);
        if (count < 0 || count > in.limit() / 4) {
            throw new IllegalArgumentException();
        }
        int header = in.getShort(at + 2) & 0xFFFF;
        for (int i = 0; i < count; i++) {
            String text;
            try {
                int position = start + in.getInt(at + header + i * 4);
                text = utf8 ? utf8(position) : utf16(position);
            } catch (IndexOutOfBoundsException e) {
                text = "";
            }
            strings.add(text);
        }
    }

    private String utf8(int position) {
        int at = position + ((in.get(position) & 0x80) != 0 ? 2 : 1);
        int length = in.get(at) & 0xFF;
        at++;
        if ((length & 0x80) != 0) {
            length = (length & 0x7F) << 8 | in.get(at) & 0xFF;
            at++;
        }
        return new String(in.array(), at, length, StandardCharsets.UTF_8);
    }

    private String utf16(int position) {
        int length = in.getShort(position) & 0xFFFF;
        int at = position + 2;
        if ((length & 0x8000) != 0) {
            length = (length & 0x7FFF) << 16 | in.getShort(at) & 0xFFFF;
            at += 2;
        }
        return new String(in.array(), at, length * 2, StandardCharsets.UTF_16LE);
    }

    private String string(int index) {
        return index < 0 || index >= strings.size() ? null : strings.get(index);
    }

    // ---- elements

    private void closeTag() {
        if (open) {
            out.append(">\n");
            open = false;
        }
    }

    private void startElement(int at) {
        closeTag();
        out.append("    ".repeat(depth)).append('<').append(string(in.getInt(at + 4)));
        if (!declared) {
            declared = true;
            namespaces.forEach((address, prefix) -> out.append(" xmlns:").append(prefix).append("=\"").append(escape(String.valueOf(address))).append('"'));
        }
        int first = at + (in.getShort(at + 8) & 0xFFFF);
        int size = Math.max(20, in.getShort(at + 10) & 0xFFFF);
        int count = in.getShort(at + 12) & 0xFFFF;
        for (int i = 0; i < count; i++) {
            attribute(first + i * size, count > 2);
        }
        depth++;
        open = true;
    }

    private void attribute(int at, boolean ownLine) {
        int nameIndex = in.getInt(at + 4);
        String name = string(nameIndex);
        String address = string(in.getInt(at));
        int resource = nameIndex >= 0 && nameIndex < resources.length ? resources[nameIndex] : 0;
        if (resource != 0 && (name == null || name.isBlank())) {
            name = KNOWN.getOrDefault(resource, String.format("attr_0x%08x", resource));
            address = address == null || address.isBlank() ? ANDROID : address;
        }
        String prefix = address == null ? null : namespaces.getOrDefault(address, address.equals(ANDROID) ? "android" : null);
        String raw = string(in.getInt(at + 8));
        out.append(ownLine ? "\n" + "    ".repeat(depth + 1) : " ").append(prefix == null ? "" : prefix + ":").append(name).append("=\"")
                .append(escape(raw != null ? raw : value(in.get(at + 15) & 0xFF, in.getInt(at + 16)))).append('"');
    }

    private String value(int type, int data) {
        return switch (type) {
            case 0x00 -> data == 1 ? "@empty" : "@null";
            case 0x01, 0x07 -> data == 0 ? "@null" : String.format("@0x%08x", data);
            case 0x02, 0x08 -> String.format("?0x%08x", data);
            case 0x03 -> String.valueOf(string(data));
            case 0x04 -> String.valueOf(Float.intBitsToFloat(data));
            case 0x05 -> fraction(data) + UNITS[Math.min(data & 0xF, UNITS.length - 1)];
            case 0x06 -> fraction(data) * 100 + ((data & 0xF) == 0 ? "%" : "%p");
            case 0x10 -> String.valueOf(data);
            case 0x12 -> data == 0 ? "false" : "true";
            case 0x1C, 0x1D, 0x1E, 0x1F -> String.format("#%08x", data);
            default -> String.format("0x%x", data);
        };
    }

    private static float fraction(int data) {
        float[] scale = {1f / (1 << 8), 1f / (1 << 15), 1f / (1 << 23), 1f / (1L << 31)};
        return (data & 0xFFFFFF00) * scale[data >> 4 & 3];
    }

    private void endElement(String name) {
        depth = Math.max(0, depth - 1);
        if (open) {
            out.append(" />\n");
            open = false;
        } else {
            out.append("    ".repeat(depth)).append("</").append(name).append(">\n");
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\n", "&#10;");
    }
}
