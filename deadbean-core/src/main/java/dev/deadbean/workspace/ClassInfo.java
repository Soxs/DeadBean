package dev.deadbean.workspace;

import java.util.ArrayList;
import java.util.List;

import dev.deadbean.classfile.ConstantPool;
import dev.deadbean.classfile.RawClass;
import org.objectweb.asm.Opcodes;

/**
 * The declaration of a class: everything except method bodies. Cheap to build and safe to keep around.
 *
 * @param superName  null for {@code java/lang/Object} and modules
 * @param sourceFile name recorded by the compiler, or null
 * @param signature  generic signature, or null
 * @param outer      directly enclosing class from the InnerClasses or EnclosingMethod attribute, or null
 */
public record ClassInfo(String name, String superName, List<String> interfaces, int access, int major, String sourceFile,
                        String signature, String outer, List<MemberInfo> fields, List<MemberInfo> methods) {

    static ClassInfo of(RawClass raw) {
        ConstantPool pool = raw.pool();
        List<MemberInfo> fields = new ArrayList<>(raw.fields().size());
        for (RawClass.Member field : raw.fields()) {
            fields.add(new MemberInfo(false, field.access(), field.name(), field.desc(),
                    raw.attributeText(field.attribute("Signature")), 0, List.of()));
        }
        List<MemberInfo> methods = new ArrayList<>(raw.methods().size());
        for (RawClass.Member method : raw.methods()) {
            methods.add(new MemberInfo(true, method.access(), method.name(), method.desc(),
                    raw.attributeText(method.attribute("Signature")), raw.codeLength(method), exceptions(raw, method)));
        }
        int access = raw.access();
        String outer = null;
        RawClass.Attribute inner = raw.attribute("InnerClasses");
        if (inner != null && inner.length() >= 2) {
            int count = u2(raw, inner.content());
            for (int i = 0; i < count && 2 + (i + 1) * 8 <= inner.length(); i++) {
                int at = inner.content() + 2 + i * 8;
                if (raw.name().equals(pool.className(u2(raw, at)))) {
                    outer = pool.className(u2(raw, at + 2));
                    // Nested classes record their real modifiers here; the class header only has public or package.
                    access = u2(raw, at + 6) | raw.access() & (Opcodes.ACC_SUPER | Opcodes.ACC_MODULE);
                }
            }
        }
        RawClass.Attribute enclosing = raw.attribute("EnclosingMethod");
        if (outer == null && enclosing != null && enclosing.length() == 4) {
            outer = pool.className(u2(raw, enclosing.content()));
        }
        return new ClassInfo(raw.name(), raw.superName(), List.copyOf(raw.interfaces()), access, raw.major(),
                raw.attributeText(raw.attribute("SourceFile")), raw.attributeText(raw.attribute("Signature")), outer,
                List.copyOf(fields), List.copyOf(methods));
    }

    private static List<String> exceptions(RawClass raw, RawClass.Member method) {
        RawClass.Attribute attribute = method.attribute("Exceptions");
        if (attribute == null || attribute.length() < 2) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        int count = u2(raw, attribute.content());
        for (int i = 0; i < count && 2 + (i + 1) * 2 <= attribute.length(); i++) {
            String name = raw.pool().className(u2(raw, attribute.content() + 2 + i * 2));
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    private static int u2(RawClass raw, int offset) {
        byte[] bytes = raw.bytes();
        return (bytes[offset] & 0xFF) << 8 | bytes[offset + 1] & 0xFF;
    }

    public boolean isInterface() {
        return (access & Opcodes.ACC_INTERFACE) != 0;
    }

    public boolean isEnum() {
        return (access & Opcodes.ACC_ENUM) != 0;
    }

    public boolean isAnnotation() {
        return (access & Opcodes.ACC_ANNOTATION) != 0;
    }

    public boolean isRecord() {
        return "java/lang/Record".equals(superName);
    }

    /** {@code class}, {@code interface}, {@code enum}, {@code record}, {@code annotation} or {@code module}. */
    public String kind() {
        if ((access & Opcodes.ACC_MODULE) != 0) {
            return "module";
        }
        return isAnnotation() ? "annotation" : isInterface() ? "interface" : isEnum() ? "enum" : isRecord() ? "record" : "class";
    }

    public MemberInfo field(String wanted, String desc) {
        return find(fields, wanted, desc);
    }

    public MemberInfo method(String wanted, String desc) {
        return find(methods, wanted, desc);
    }

    /** @param desc null to match any descriptor */
    private static MemberInfo find(List<MemberInfo> members, String wanted, String desc) {
        for (MemberInfo member : members) {
            if (member.name().equals(wanted) && (desc == null || member.desc().equals(desc))) {
                return member;
            }
        }
        return null;
    }
}
