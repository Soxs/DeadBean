package dev.deadbean.mapping;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import dev.deadbean.util.Names;
import org.objectweb.asm.Type;

/** New names for classes, fields and methods. Always read as "current name to new name". */
public final class Mappings {
    /**
     * A field or method before renaming.
     *
     * @param desc null for fields from formats that do not record types
     */
    public record Member(String owner, String name, String desc) implements Comparable<Member> {
        public boolean isMethod() {
            return desc != null && desc.startsWith("(");
        }

        @Override
        public int compareTo(Member other) {
            return toString().compareTo(other.toString());
        }

        @Override
        public String toString() {
            return Names.dotted(owner) + "." + name + (desc == null ? "" : isMethod() ? desc : " " + desc);
        }
    }

    private final Map<String, String> classes = new TreeMap<>();
    private final Map<Member, String> fields = new TreeMap<>();
    private final Map<Member, String> methods = new TreeMap<>();

    /** Accepts names with dots or slashes. A short new name keeps the class in its package or enclosing class. */
    public Mappings renameClass(String from, String to) {
        String current = Names.internal(from);
        String target = Names.internal(to);
        int dollar = current.lastIndexOf('$');
        if (target.indexOf('/') < 0 && target.indexOf('$') < 0 && dollar > current.lastIndexOf('/') + 1) {
            target = current.substring(0, dollar + 1) + target;
        } else if (target.indexOf('/') < 0 && current.indexOf('/') >= 0) {
            target = Names.packageOf(current) + "/" + target;
        }
        return mapClass(current, target);
    }

    /** Records both names exactly as given, in internal form. */
    public Mappings mapClass(String from, String to) {
        if (!from.equals(to)) {
            classes.put(from, to);
        }
        return this;
    }

    public Mappings mapField(String owner, String name, String desc, String to) {
        if (!name.equals(to)) {
            fields.put(new Member(owner, name, desc), to);
        }
        return this;
    }

    public Mappings mapMethod(String owner, String name, String desc, String to) {
        if (!name.equals(to)) {
            methods.put(new Member(owner, name, desc), to);
        }
        return this;
    }

    /** Takes a new name back. */
    void forget(Member member) {
        (member.isMethod() ? methods : fields).remove(member);
    }

    public Map<String, String> classes() {
        return Collections.unmodifiableMap(classes);
    }

    public Map<Member, String> fields() {
        return Collections.unmodifiableMap(fields);
    }

    public Map<Member, String> methods() {
        return Collections.unmodifiableMap(methods);
    }

    /** The new name of a class, or the name itself. Nested classes follow their outer class. */
    public String mapClass(String name) {
        String mapped = classes.get(name);
        if (mapped != null) {
            return mapped;
        }
        int dollar = name.lastIndexOf('$');
        while (dollar > name.lastIndexOf('/') + 1) {
            String outer = classes.get(name.substring(0, dollar));
            if (outer != null) {
                return outer + name.substring(dollar);
            }
            dollar = name.lastIndexOf('$', dollar - 1);
        }
        return name;
    }

    /** The new name of a field declared in exactly this class, or null. */
    public String field(String owner, String name, String desc) {
        String mapped = fields.get(new Member(owner, name, desc));
        return mapped != null ? mapped : fields.get(new Member(owner, name, null));
    }

    /** The new name of a method declared in exactly this class, or null. */
    public String method(String owner, String name, String desc) {
        return methods.get(new Member(owner, name, desc));
    }

    public boolean isEmpty() {
        return classes.isEmpty() && fields.isEmpty() && methods.isEmpty();
    }

    public int size() {
        return classes.size() + fields.size() + methods.size();
    }

    public String mapDescriptor(String desc) {
        if (desc == null) {
            return null;
        }
        if (desc.startsWith("(")) {
            StringBuilder mapped = new StringBuilder("(");
            for (Type argument : Type.getArgumentTypes(desc)) {
                mapped.append(mapDescriptor(argument.getDescriptor()));
            }
            return mapped.append(')').append(mapDescriptor(Type.getReturnType(desc).getDescriptor())).toString();
        }
        int start = desc.indexOf('L');
        return start < 0 ? desc : desc.substring(0, start + 1) + mapClass(desc.substring(start + 1, desc.length() - 1)) + ";";
    }

    /** Mappings that undo these. */
    public Mappings reversed() {
        Mappings reversed = new Mappings();
        classes.forEach((from, to) -> reversed.mapClass(to, from));
        fields.forEach((member, to) -> reversed.mapField(mapClass(member.owner()), to, mapDescriptor(member.desc()), member.name()));
        methods.forEach((member, to) -> reversed.mapMethod(mapClass(member.owner()), to, mapDescriptor(member.desc()), member.name()));
        return reversed;
    }

    /** These mappings followed by others that were made against the renamed code. */
    public Mappings then(Mappings next) {
        Mappings combined = new Mappings();
        classes.forEach((from, to) -> combined.mapClass(from, next.mapClass(to)));
        fields.forEach((member, to) -> {
            String further = next.field(mapClass(member.owner()), to, mapDescriptor(member.desc()));
            combined.mapField(member.owner(), member.name(), member.desc(), further == null ? to : further);
        });
        methods.forEach((member, to) -> {
            String further = next.method(mapClass(member.owner()), to, mapDescriptor(member.desc()));
            combined.mapMethod(member.owner(), member.name(), member.desc(), further == null ? to : further);
        });
        Mappings back = reversed();
        next.classes.forEach((from, to) -> {
            String original = back.mapClass(from);
            if (!combined.classes.containsKey(original) && !classes.containsKey(original)) {
                combined.mapClass(original, to);
            }
        });
        next.fields.forEach((member, to) -> {
            String owner = back.mapClass(member.owner());
            if (back.field(member.owner(), member.name(), member.desc()) == null) {
                combined.mapField(owner, member.name(), back.mapDescriptor(member.desc()), to);
            }
        });
        next.methods.forEach((member, to) -> {
            String owner = back.mapClass(member.owner());
            if (back.method(member.owner(), member.name(), member.desc()) == null) {
                combined.mapMethod(owner, member.name(), back.mapDescriptor(member.desc()), to);
            }
        });
        return combined;
    }

    @Override
    public String toString() {
        return classes.size() + " classes, " + fields.size() + " fields, " + methods.size() + " methods";
    }
}
