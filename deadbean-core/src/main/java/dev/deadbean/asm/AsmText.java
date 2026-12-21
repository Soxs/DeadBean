package dev.deadbean.asm;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.deadbean.util.Names;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.util.Printer;

/** Vocabulary shared by the disassembler and the assembler: names, types, modifiers, literals. */
final class AsmText {
    /** Words that mean something in declarations and so must be quoted when used as names. */
    static final Set<String> MARKERS = Set.of("synthetic", "bridge", "varargs", "mandated", "deprecated", "nosuper", "any");

    /** Class, field and method flags in the order they are printed. */
    enum Target { CLASS, FIELD, METHOD, PARAMETER }

    record Flag(String word, int bit) {
    }

    private static final Map<Target, List<Flag>> FLAGS = Map.of(
            Target.CLASS, List.of(new Flag("public", Opcodes.ACC_PUBLIC), new Flag("private", Opcodes.ACC_PRIVATE),
                    new Flag("protected", Opcodes.ACC_PROTECTED), new Flag("static", Opcodes.ACC_STATIC),
                    new Flag("abstract", Opcodes.ACC_ABSTRACT), new Flag("final", Opcodes.ACC_FINAL),
                    new Flag("synthetic", Opcodes.ACC_SYNTHETIC), new Flag("mandated", Opcodes.ACC_MANDATED),
                    new Flag("deprecated", Opcodes.ACC_DEPRECATED)),
            Target.FIELD, List.of(new Flag("public", Opcodes.ACC_PUBLIC), new Flag("private", Opcodes.ACC_PRIVATE),
                    new Flag("protected", Opcodes.ACC_PROTECTED), new Flag("static", Opcodes.ACC_STATIC),
                    new Flag("final", Opcodes.ACC_FINAL), new Flag("volatile", Opcodes.ACC_VOLATILE),
                    new Flag("transient", Opcodes.ACC_TRANSIENT), new Flag("synthetic", Opcodes.ACC_SYNTHETIC),
                    new Flag("mandated", Opcodes.ACC_MANDATED), new Flag("enum", Opcodes.ACC_ENUM),
                    new Flag("deprecated", Opcodes.ACC_DEPRECATED)),
            Target.METHOD, List.of(new Flag("public", Opcodes.ACC_PUBLIC), new Flag("private", Opcodes.ACC_PRIVATE),
                    new Flag("protected", Opcodes.ACC_PROTECTED), new Flag("static", Opcodes.ACC_STATIC),
                    new Flag("abstract", Opcodes.ACC_ABSTRACT), new Flag("final", Opcodes.ACC_FINAL),
                    new Flag("synchronized", Opcodes.ACC_SYNCHRONIZED), new Flag("native", Opcodes.ACC_NATIVE),
                    new Flag("strictfp", Opcodes.ACC_STRICT), new Flag("bridge", Opcodes.ACC_BRIDGE),
                    new Flag("varargs", Opcodes.ACC_VARARGS), new Flag("synthetic", Opcodes.ACC_SYNTHETIC),
                    new Flag("mandated", Opcodes.ACC_MANDATED), new Flag("deprecated", Opcodes.ACC_DEPRECATED)),
            Target.PARAMETER, List.of(new Flag("final", Opcodes.ACC_FINAL), new Flag("synthetic", Opcodes.ACC_SYNTHETIC),
                    new Flag("mandated", Opcodes.ACC_MANDATED)));

    static final Map<String, Type> PRIMITIVES = Map.of("void", Type.VOID_TYPE, "boolean", Type.BOOLEAN_TYPE,
            "char", Type.CHAR_TYPE, "byte", Type.BYTE_TYPE, "short", Type.SHORT_TYPE, "int", Type.INT_TYPE,
            "float", Type.FLOAT_TYPE, "long", Type.LONG_TYPE, "double", Type.DOUBLE_TYPE);

    /** Mnemonics by opcode, and the reverse with the short forms people know from javap. */
    static final Map<String, Integer> OPCODES = new HashMap<>();

    /** Bootstrap methods that appear in nearly every modern class, by a readable alias. */
    static final Map<String, Handle> BOOTSTRAPS = new LinkedHashMap<>();

    static {
        for (int opcode = 0; opcode < Printer.OPCODES.length; opcode++) {
            String name = Printer.OPCODES[opcode];
            // Compact encodings such as aload_0 are chosen when the class is written; they are not instructions here.
            boolean encoding = opcode == 19 || opcode == 20 || opcode >= 26 && opcode <= 45 || opcode >= 59 && opcode <= 78
                    || opcode == 196 || opcode >= 200;
            if (!name.isEmpty() && !encoding) {
                OPCODES.put(name.toLowerCase(), opcode);
            }
        }
        OPCODES.put("ldc_w", Opcodes.LDC);
        OPCODES.put("ldc2_w", Opcodes.LDC);
        OPCODES.put("goto_w", Opcodes.GOTO);
        OPCODES.put("jsr_w", Opcodes.JSR);

        String lookup = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;";
        String site = ")Ljava/lang/invoke/CallSite;";
        bootstrap("LambdaMetafactory", "metafactory", lookup
                + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;" + site);
        bootstrap("LambdaMetafactory", "altMetafactory", lookup + "[Ljava/lang/Object;" + site);
        bootstrap("StringConcatFactory", "makeConcatWithConstants", lookup + "Ljava/lang/String;[Ljava/lang/Object;" + site);
        bootstrap("StringConcatFactory", "makeConcat", lookup + site);
        BOOTSTRAPS.put("ObjectMethods.bootstrap", new Handle(Opcodes.H_INVOKESTATIC, "java/lang/runtime/ObjectMethods", "bootstrap",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/TypeDescriptor;Ljava/lang/Class;"
                        + "Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;", false));
        for (String name : List.of("typeSwitch", "enumSwitch")) {
            BOOTSTRAPS.put("SwitchBootstraps." + name, new Handle(Opcodes.H_INVOKESTATIC, "java/lang/runtime/SwitchBootstraps", name,
                    lookup + "[Ljava/lang/Object;" + site, false));
        }
    }

    private AsmText() {
    }

    private static void bootstrap(String owner, String name, String desc) {
        BOOTSTRAPS.put(owner + "." + name, new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/" + owner, name, desc, false));
    }

    static List<Flag> flags(Target target) {
        return FLAGS.get(target);
    }

    static String modifiers(int access, Target target) {
        StringBuilder text = new StringBuilder();
        for (Flag flag : flags(target)) {
            if ((access & flag.bit()) != 0) {
                text.append(flag.word()).append(' ');
            }
        }
        return text.toString();
    }

    /** Flags of the statements in a module declaration. */
    static final Map<String, Integer> MODULE_FLAGS = new LinkedHashMap<>();

    static {
        MODULE_FLAGS.put("synthetic", Opcodes.ACC_SYNTHETIC);
        MODULE_FLAGS.put("mandated", Opcodes.ACC_MANDATED);
        MODULE_FLAGS.put("static", Opcodes.ACC_STATIC_PHASE);
        MODULE_FLAGS.put("transitive", Opcodes.ACC_TRANSITIVE);
    }

    static String mnemonic(int opcode) {
        return Printer.OPCODES[opcode].toLowerCase();
    }

    /** A name as it must be written: plain when unambiguous, otherwise in backticks. */
    static String name(String name) {
        if (name.equals("<init>") || name.equals("<clinit>")) {
            return name;
        }
        return isPlain(name) ? name : '`' + escape(name, '`') + '`';
    }

    /** Like {@link #name} for variables, among which {@code this} is an ordinary name. */
    static String local(String name) {
        return name.equals("this") ? name : name(name);
    }

    private static boolean isPlain(String name) {
        if (name.isEmpty() || Names.isKeyword(name) || MARKERS.contains(name)
                || !Character.isJavaIdentifierStart(name.codePointAt(0)) || name.charAt(name.length() - 1) == '-') {
            return false;
        }
        for (int i = 0; i < name.length(); ) {
            int c = name.codePointAt(i);
            boolean hyphen = c == '-' && Character.isJavaIdentifierPart(name.charAt(i + 1));
            if (!hyphen && !(Character.isJavaIdentifierPart(c) && isVisible(c))) {
                return false;
            }
            i += Character.charCount(c);
        }
        return true;
    }

    /** False for characters that render as nothing, or change how their neighbours look. */
    private static boolean isVisible(int c) {
        return switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE,
                 Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
            case Character.SPACE_SEPARATOR -> c == ' ';
            default -> true;
        };
    }

    static String className(String internalName) {
        if (internalName.startsWith("[")) {
            return type(Type.getType(internalName));
        }
        if (internalName.indexOf('/') < 0) {
            return name(internalName);
        }
        StringBuilder text = new StringBuilder(internalName.length());
        int from = 0;
        while (true) {
            int slash = internalName.indexOf('/', from);
            text.append(name(slash < 0 ? internalName.substring(from) : internalName.substring(from, slash)));
            if (slash < 0) {
                return text.toString();
            }
            text.append('.');
            from = slash + 1;
        }
    }

    static String type(Type type) {
        return switch (type.getSort()) {
            case Type.ARRAY -> type(type.getElementType()) + "[]".repeat(type.getDimensions());
            case Type.OBJECT -> className(type.getInternalName());
            default -> type.getClassName();
        };
    }

    /** Whether a descriptor is valid enough to be shown in Java notation and read back unchanged. */
    static boolean isMethodDescriptor(String desc) {
        try {
            Type type = Type.getMethodType(desc);
            StringBuilder rebuilt = new StringBuilder("(");
            for (Type argument : type.getArgumentTypes()) {
                if (argument.getSort() == Type.VOID) {
                    return false;
                }
                rebuilt.append(argument.getDescriptor());
            }
            return rebuilt.append(')').append(type.getReturnType().getDescriptor()).toString().equals(desc);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** {@code (int, java.lang.String) : void} */
    static String signature(String methodDesc) {
        StringBuilder text = new StringBuilder("(");
        Type[] arguments = Type.getArgumentTypes(methodDesc);
        for (int i = 0; i < arguments.length; i++) {
            text.append(i == 0 ? "" : ", ").append(type(arguments[i]));
        }
        return text.append(") : ").append(type(Type.getReturnType(methodDesc))).toString();
    }

    static String member(String owner, String name) {
        return className(owner) + '.' + name(name);
    }

    static String string(String value) {
        return '"' + escape(value, '"') + '"';
    }

    static String character(char value) {
        return '\'' + escape(String.valueOf(value), '\'') + '\'';
    }

    private static String escape(String value, char quote) {
        StringBuilder text = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); ) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            switch (c) {
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                case '\b' -> text.append("\\b");
                case '\f' -> text.append("\\f");
                case '\\' -> text.append("\\\\");
                default -> {
                    if (c == quote) {
                        text.append('\\').append(quote);
                    } else if (isVisible(c)) {
                        text.appendCodePoint(c);
                    } else {
                        for (char unit : Character.toChars(c)) {
                            text.append(String.format("\\u%04X", (int) unit));
                        }
                    }
                }
            }
        }
        return text.toString();
    }

    static String number(Object value) {
        if (value instanceof Long) {
            return value + "L";
        }
        if (value instanceof Float number) {
            return Float.isNaN(number) ? "NaNf" : Float.isInfinite(number) ? (number > 0 ? "Infinityf" : "-Infinityf") : number + "f";
        }
        if (value instanceof Double number) {
            return Double.isNaN(number) ? "NaN" : Double.isInfinite(number) ? (number > 0 ? "Infinity" : "-Infinity") : number.toString();
        }
        return String.valueOf(value);
    }

    static String handleKind(int tag) {
        return switch (tag) {
            case Opcodes.H_GETFIELD -> "getfield";
            case Opcodes.H_GETSTATIC -> "getstatic";
            case Opcodes.H_PUTFIELD -> "putfield";
            case Opcodes.H_PUTSTATIC -> "putstatic";
            case Opcodes.H_INVOKEVIRTUAL -> "invokevirtual";
            case Opcodes.H_INVOKESTATIC -> "invokestatic";
            case Opcodes.H_INVOKESPECIAL -> "invokespecial";
            case Opcodes.H_NEWINVOKESPECIAL -> "newinvokespecial";
            case Opcodes.H_INVOKEINTERFACE -> "invokeinterface";
            default -> throw new IllegalArgumentException("Unknown method handle kind " + tag);
        };
    }

    static int handleTag(String kind) {
        for (int tag = Opcodes.H_GETFIELD; tag <= Opcodes.H_INVOKEINTERFACE; tag++) {
            if (handleKind(tag).equals(kind)) {
                return tag;
            }
        }
        return -1;
    }
}
