package dev.deadbean.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import dev.deadbean.util.Names;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Declarations as short, readable text. */
public final class Describe {
    private Describe() {
    }

    /** @param full whole class names instead of just the last part, except for {@code java.lang} */
    public static String type(Type type, boolean full) {
        String name = type.getClassName();
        String simple = name.substring(name.lastIndexOf('.') + 1);
        return !full || name.equals("java.lang." + simple) ? simple : name;
    }

    /** A member as people write it: {@code run(I)V} becomes {@code run(int)}, and field names stay as they are. */
    public static String member(String id) {
        int open = id.indexOf('(');
        if (open < 0) {
            return id;
        }
        return id.substring(0, open) + "(" + String.join(", ", Stream.of(Type.getArgumentTypes(id.substring(open))).map(type -> type(type, true)).toList()) + ")";
    }

    private static void flag(List<String> words, int access, int bit, String word) {
        if ((access & bit) != 0) {
            words.add(word);
        }
    }

    private static List<String> visibility(int access) {
        List<String> words = new ArrayList<>();
        flag(words, access, Opcodes.ACC_PUBLIC, "public");
        flag(words, access, Opcodes.ACC_PROTECTED, "protected");
        flag(words, access, Opcodes.ACC_PRIVATE, "private");
        flag(words, access, Opcodes.ACC_STATIC, "static");
        return words;
    }

    /** {@code public final class com.example.Main extends Base implements Runnable} */
    public static String declaration(ClassInfo info, boolean full) {
        List<String> words = visibility(info.access());
        if (!info.isInterface()) {
            flag(words, info.access(), Opcodes.ACC_ABSTRACT, "abstract");
            if (!info.isEnum() && !info.isRecord()) {
                flag(words, info.access(), Opcodes.ACC_FINAL, "final");
            }
        }
        words.add(info.isAnnotation() ? "@interface" : info.kind());
        words.add(full ? Names.dotted(info.name()) : Names.simple(info.name()));
        boolean plainSuper = info.superName() == null || info.isInterface() || List.of(Hierarchy.OBJECT, "java/lang/Enum", "java/lang/Record").contains(info.superName());
        if (!plainSuper) {
            words.add("extends " + type(Type.getObjectType(info.superName()), full));
        }
        List<String> interfaces = info.interfaces().stream().filter(name -> !info.isAnnotation()).map(name -> type(Type.getObjectType(name), full)).toList();
        if (!interfaces.isEmpty()) {
            words.add((info.isInterface() ? "extends " : "implements ") + String.join(", ", interfaces));
        }
        return String.join(" ", words);
    }

    /** {@code private static int parse(String, int)} or {@code public final String name} */
    public static String declaration(ClassInfo owner, MemberInfo member, boolean full) {
        List<String> words = visibility(member.access());
        flag(words, member.access(), Opcodes.ACC_FINAL, "final");
        if (member.method()) {
            flag(words, member.access(), Opcodes.ACC_ABSTRACT, "abstract");
            flag(words, member.access(), Opcodes.ACC_SYNCHRONIZED, "synchronized");
            flag(words, member.access(), Opcodes.ACC_NATIVE, "native");
        } else {
            flag(words, member.access(), Opcodes.ACC_VOLATILE, "volatile");
            flag(words, member.access(), Opcodes.ACC_TRANSIENT, "transient");
        }
        if (member.isSynthetic()) {
            words.add("/* synthetic */");
        }
        words.add(signature(owner, member, full));
        return String.join(" ", words);
    }

    /** {@code int parse(String, int)}, without modifiers. Constructors go by the name of their class. */
    public static String signature(ClassInfo owner, MemberInfo member, boolean full) {
        if (!member.method()) {
            return type(Type.getType(member.desc()), full) + " " + member.name();
        }
        if (member.name().equals("<clinit>")) {
            return "static { }";
        }
        List<String> parameters = new ArrayList<>();
        for (Type parameter : Type.getArgumentTypes(member.desc())) {
            parameters.add(type(parameter, full));
        }
        String list = "(" + String.join(", ", parameters) + ")";
        if (member.name().equals("<init>")) {
            String simple = Names.simple(owner.name());
            return simple.substring(simple.lastIndexOf('$') + 1) + list;
        }
        return type(Type.getReturnType(member.desc()), full) + " " + member.name() + list;
    }
}
