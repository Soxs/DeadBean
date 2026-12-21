package dev.deadbean.emulate;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.deadbean.util.Names;
import org.objectweb.asm.Type;

/** Converts emulator values to and from what people write. */
public final class Values {
    private Values() {
    }

    /** A wrapper object as the primitive the bytecode expects. Leaves everything else alone. */
    static Object unbox(Object value, Type wanted) {
        return switch (wanted.getSort()) {
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> value instanceof Boolean flag ? (flag ? 1 : 0)
                    : value instanceof Character c ? (Object) (int) c : value instanceof Number number ? (Object) number.intValue() : value;
            case Type.LONG -> value instanceof Number number ? (Object) number.longValue() : value;
            case Type.FLOAT -> value instanceof Number number ? (Object) number.floatValue() : value;
            case Type.DOUBLE -> value instanceof Number number ? (Object) number.doubleValue() : value;
            default -> value;
        };
    }

    /** A primitive as the wrapper object that generic code expects. */
    static Object box(Object value, Type type) {
        if (!(value instanceof Integer number)) {
            return value;
        }
        return switch (type.getSort()) {
            case Type.BOOLEAN -> number != 0;
            case Type.CHAR -> (char) number.intValue();
            case Type.BYTE -> number.byteValue();
            case Type.SHORT -> number.shortValue();
            default -> value;
        };
    }

    /** A return value as its real type, so that a boolean reads as true and not as 1. */
    public static Object present(Object value, String desc) {
        return box(value, Type.getReturnType(desc));
    }

    /** A value as readable text, cut off after a number of characters. */
    public static String describe(Object value, int limit) {
        String text = describe(value, limit, 2);
        return text.length() > limit ? text.substring(0, limit) + "…" : text;
    }

    /** @param depth how many levels of objects within objects to show */
    private static String describe(Object value, int limit, int depth) {
        return switch (value) {
            case null -> "null";
            case String string -> '"' + string.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + '"';
            case Character c -> "'" + c + "'";
            case Long number -> number + "L";
            case Float number -> number + "f";
            case EmuObject.Array array -> array(array.values(), limit, depth);
            case EmuObject.Instance instance -> instance(instance, limit, depth);
            case Object other when other.getClass().isArray() -> array(other, limit, depth);
            default -> {
                try {
                    yield String.valueOf(value);
                } catch (RuntimeException e) {
                    yield value.getClass().getName();
                }
            }
        };
    }

    /** {@code com.example.Point{x=1, y=2}} */
    private static String instance(EmuObject.Instance instance, int limit, int depth) {
        StringBuilder text = new StringBuilder(Names.dotted(instance.type()));
        if (instance.message() != null) {
            text.append(": ").append(instance.message());
        }
        if (instance.fields().isEmpty() || depth == 0) {
            return text.append(instance.fields().isEmpty() ? "" : "{…}").toString();
        }
        text.append('{');
        String separator = "";
        for (Map.Entry<String, Object> field : new TreeMap<>(instance.fields()).entrySet()) {
            if (text.length() > limit) {
                return text.append(" …}").toString();
            }
            String key = field.getKey();
            String name = key.substring(key.lastIndexOf('.') + 1).replaceFirst(" .*", "");
            text.append(separator).append(name).append('=').append(describe(field.getValue(), limit, depth - 1));
            separator = ", ";
        }
        return text.append('}').toString();
    }

    private static String array(Object array, int limit, int depth) {
        StringBuilder text = new StringBuilder("{");
        int length = Array.getLength(array);
        for (int i = 0; i < length; i++) {
            if (text.length() > limit) {
                return text.append(" … ").append(length).append(" elements}").toString();
            }
            text.append(i == 0 ? "" : ", ").append(describe(Array.get(array, i), limit, depth));
        }
        return text.append('}').toString();
    }

    /**
     * Reads an argument for a parameter of the given type.
     *
     * <p>Text may be quoted or not. Arrays are written {@code {1, 2, 3}}; byte arrays also as {@code hex:cafe} or
     * {@code base64:yv4=}. Any object type accepts {@code null}.
     */
    public static Object parse(String text, Type type) {
        String value = text.strip();
        try {
            switch (type.getSort()) {
                case Type.BOOLEAN:
                    if (value.equals("true") || value.equals("false")) {
                        return value.equals("true") ? 1 : 0;
                    }
                    return Integer.decode(value);
                case Type.CHAR:
                    if (value.length() == 3 && value.startsWith("'") && value.endsWith("'")) {
                        return (int) value.charAt(1);
                    }
                    return value.length() == 1 && !Character.isDigit(value.charAt(0)) ? (int) value.charAt(0) : Integer.decode(value);
                case Type.BYTE, Type.SHORT, Type.INT:
                    // Accepts 0xFFFFFFFF as well as -1.
                    return Long.decode(value).intValue();
                case Type.LONG:
                    return Long.decode(value.replaceFirst("[lL]$", ""));
                case Type.FLOAT:
                    return Float.valueOf(value);
                case Type.DOUBLE:
                    return Double.valueOf(value);
                default:
                    return parseObject(value, type);
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + text + "' is not a value of type " + type.getClassName());
        }
    }

    private static Object parseObject(String value, Type type) {
        if (value.equals("null")) {
            return null;
        }
        if (type.getSort() == Type.ARRAY) {
            if (type.getDescriptor().equals("[B") && value.startsWith("hex:")) {
                return HexFormat.of().parseHex(value.substring(4).strip());
            }
            if (type.getDescriptor().equals("[B") && value.startsWith("base64:")) {
                return Base64.getDecoder().decode(value.substring(7).strip());
            }
            if (type.getDescriptor().equals("[C") && value.startsWith("\"")) {
                return unquote(value).toCharArray();
            }
            return parseArray(value, Type.getType(type.getDescriptor().substring(1)));
        }
        return switch (type.getInternalName()) {
            case "java/lang/String", "java/lang/CharSequence", "java/lang/Object" -> unquote(value);
            case "java/lang/Integer" -> Integer.decode(value);
            case "java/lang/Long" -> Long.decode(value);
            case "java/lang/Boolean" -> Boolean.valueOf(value);
            case "java/lang/Character" -> value.charAt(value.startsWith("'") ? 1 : 0);
            case "java/lang/Double" -> Double.valueOf(value);
            case "java/lang/Float" -> Float.valueOf(value);
            default -> throw new IllegalArgumentException("Values of type " + type.getClassName() + " cannot be written as text; use null");
        };
    }

    private static Object parseArray(String value, Type element) {
        boolean braces = value.startsWith("{") && value.endsWith("}") || value.startsWith("[") && value.endsWith("]");
        if (!braces) {
            throw new IllegalArgumentException("Write arrays as {1, 2, 3}, or byte arrays as hex:cafe");
        }
        List<String> items = split(value.substring(1, value.length() - 1));
        Object array = Platform.newArray(element.getDescriptor(), items.size());
        for (int i = 0; i < items.size(); i++) {
            Object item = parse(items.get(i), element);
            if (array instanceof EmuObject.Array emulated) {
                emulated.values()[i] = item;
            } else {
                Array.set(array, i, box(item, element));
            }
        }
        return array;
    }

    /** Splits at commas that are not inside quotes or nested braces. */
    static List<String> split(String text) {
        List<String> items = new ArrayList<>();
        int depth = 0;
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && quoted) {
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (!quoted && (c == '{' || c == '[')) {
                depth++;
            } else if (!quoted && (c == '}' || c == ']')) {
                depth--;
            } else if (!quoted && depth == 0 && c == ',') {
                items.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        String last = text.substring(start).strip();
        if (!last.isEmpty() || !items.isEmpty()) {
            items.add(last);
        }
        return items;
    }

    private static String unquote(String value) {
        if (value.length() < 2 || !value.startsWith("\"") || !value.endsWith("\"")) {
            return value;
        }
        return value.substring(1, value.length() - 1).translateEscapes();
    }
}
