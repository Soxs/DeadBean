package dev.deadbean.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import dev.deadbean.util.Names;
import org.objectweb.asm.Type;

/**
 * Finds classes and members by the names people write.
 *
 * <p>Classes may be written with dots or slashes, nested ones with a dot or a dollar sign, and by their short name
 * when only one class has it. Members may be written as {@code name}, {@code name(int, String)} or {@code name(I)V}.
 * Everything that search results and listings show is understood as well.
 */
public final class Lookup {
    /**
     * What a name stands for.
     *
     * @param container where the class is, or null when it belongs to the platform
     * @param member    null when the class itself is meant
     */
    public record Target(Container container, ClassEntry type, MemberInfo member) {
        /** Whether the class belongs to the opened file, so that it can be changed. */
        public boolean isEditable() {
            return container != null && container.role() != Container.Role.LIBRARY;
        }

        /** @throws IllegalArgumentException when the class cannot be changed */
        public Target requireEditable() {
            if (!isEditable()) {
                throw new IllegalArgumentException(Names.dotted(type.name()) + " is not part of the opened file, so it cannot be changed");
            }
            return this;
        }

        /** @throws IllegalArgumentException when the class itself is meant, or a field */
        public MemberInfo requireMethod() {
            if (member == null || !member.method()) {
                throw new IllegalArgumentException(member == null ? "Say which method of " + Names.dotted(type.name()) + " is meant"
                        : member.name() + " is a field, but this needs a method");
            }
            return member;
        }

        @Override
        public String toString() {
            return Names.dotted(type.name()) + (member == null ? "" : "." + Describe.member(member.id()));
        }
    }

    private Lookup() {
    }

    /**
     * Finds a class, or one of its members.
     *
     * @param type   a class; or a class and a member in one, such as {@code com.example.Main.run()V}
     * @param member a member of the class, or null
     * @throws IllegalArgumentException explaining what does not exist or is ambiguous, with suggestions
     */
    public static Target find(Workspace workspace, String type, String member) {
        String name = type.strip();
        if (member != null && !member.isBlank()) {
            Target target = type(workspace, name);
            return new Target(target.container(), target.type(), member(target.type(), member));
        }
        int parenthesis = name.indexOf('(');
        int separator = name.indexOf('#');
        if (parenthesis < 0 && separator < 0) {
            Target target = search(workspace, name);
            if (target != null) {
                return target;
            }
        }
        if (separator < 0) {
            separator = name.lastIndexOf('.', parenthesis < 0 ? name.length() : parenthesis);
        }
        if (separator > 0 && separator < name.length() - 1) {
            Target target = search(workspace, name.substring(0, separator));
            if (target != null) {
                return new Target(target.container(), target.type(), member(target.type(), name.substring(separator + 1)));
            }
        }
        return type(workspace, separator > 0 && parenthesis > 0 ? name.substring(0, separator) : name);
    }

    /**
     * Finds a class.
     *
     * @throws IllegalArgumentException with suggestions when there is none, or several with this short name
     */
    public static Target type(Workspace workspace, String name) {
        Target target = search(workspace, name.strip());
        if (target != null) {
            return target;
        }
        List<String> known = workspace.classes(true).stream().map(ClassEntry::name).toList();
        String internal = Names.internal(name);
        String closest = Names.closest(internal, known);
        if (closest == null) {
            String simple = Names.closest(Names.simple(internal), known.stream().map(Names::simple).toList());
            closest = simple == null ? null : known.stream().filter(candidate -> Names.simple(candidate).equals(simple)).findFirst().orElse(null);
        }
        throw new IllegalArgumentException("There is no class " + Names.dotted(internal) + " in " + workspace.name()
                + (closest == null ? "" : "; did you mean " + Names.dotted(closest) + "?"));
    }

    /** Null when nothing matches. */
    private static Target search(Workspace workspace, String text) {
        String name = Names.internal(text);
        if (name.isEmpty()) {
            return null;
        }
        // a.b.Outer.Inner may stand for a/b/Outer$Inner.
        for (String candidate = name; candidate != null; candidate = nested(candidate)) {
            Workspace.Location location = workspace.find(candidate);
            if (location != null) {
                return new Target(location.container(), location.entry(), null);
            }
        }
        if (name.indexOf('/') < 0) {
            List<ClassEntry> matches = workspace.classes(true).stream()
                    .filter(entry -> Names.simple(entry.name()).equals(name) || entry.name().endsWith("$" + name)).toList();
            List<ClassEntry> exact = matches.stream().filter(entry -> Names.simple(entry.name()).equals(name)).toList();
            List<ClassEntry> best = exact.isEmpty() ? matches : exact;
            if (best.size() == 1) {
                return new Target(workspace.find(best.get(0).name()).container(), best.get(0), null);
            }
            if (best.size() > 1) {
                throw new IllegalArgumentException(best.size() + " classes are called " + name + ": "
                        + Names.preview(best.stream().map(entry -> Names.dotted(entry.name())).toList(), 10) + ". Write the full name");
            }
        }
        for (String candidate = name; candidate != null; candidate = nested(candidate)) {
            ClassEntry entry = workspace.resolve(candidate);
            if (entry != null) {
                return new Target(null, entry, null);
            }
        }
        return null;
    }

    private static String nested(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? null : name.substring(0, slash) + "$" + name.substring(slash + 1);
    }

    /**
     * Finds one member of a class.
     *
     * @throws IllegalArgumentException when there is none, or several match
     */
    public static MemberInfo member(ClassEntry type, String text) {
        return only(type, text, members(type, text));
    }

    /** Like {@link #find}, where only a method makes sense. A field of the same name does not get in the way. */
    public static Target findMethod(Workspace workspace, String type, String member) {
        if (member == null || member.isBlank()) {
            Target target = find(workspace, type, null);
            target.requireMethod();
            return target;
        }
        Target target = type(workspace, type);
        List<MemberInfo> methods = members(target.type(), member).stream().filter(MemberInfo::method).toList();
        Target found = new Target(target.container(), target.type(), methods.isEmpty() ? member(target.type(), member) : only(target.type(), member, methods));
        found.requireMethod();
        return found;
    }

    private static MemberInfo only(ClassEntry type, String text, List<MemberInfo> matches) {
        if (matches.size() > 1) {
            // The compiler adds bridges next to the method somebody wrote.
            List<MemberInfo> written = matches.stream().filter(member -> !member.isSynthetic()).toList();
            matches = written.isEmpty() ? matches : written;
        }
        if (matches.size() == 1) {
            return matches.get(0);
        }
        ClassInfo info = type.info();
        if (matches.isEmpty()) {
            List<String> names = Stream.concat(info.methods().stream(), info.fields().stream()).map(MemberInfo::name).distinct().toList();
            String wanted = text.strip().replaceFirst("\\(.*", "");
            List<String> sameName = info.methods().stream().filter(method -> method.name().equals(wanted)).map(MemberInfo::id).toList();
            String closest = Names.closest(wanted, names);
            throw new IllegalArgumentException(Names.dotted(info.name()) + " has no member " + text.strip()
                    + (!sameName.isEmpty() ? ", but " + Names.preview(sameName, 10) : closest == null ? "" : "; did you mean " + closest + "?"));
        }
        throw new IllegalArgumentException("Several members of " + Names.dotted(info.name()) + " match " + text.strip() + ": "
                + Names.preview(matches.stream().map(member -> member.method() ? member.id() : member.name() + " : " + Describe.type(Type.getType(member.desc()), true)).toList(), 10)
                + ". Write one of these in full");
    }

    /** All members a text can stand for: every overload when it is only a name. */
    public static List<MemberInfo> members(ClassEntry type, String text) {
        ClassInfo info = type.info();
        String wanted = text.strip();
        String own = Names.dotted(info.name()) + ".";
        if (wanted.startsWith(own)) {
            wanted = wanted.substring(own.length());
        }
        // The notation of listings: name : type, and name(int) : type
        String result = null;
        int colon = wanted.lastIndexOf(" : ");
        if (colon > 0) {
            result = wanted.substring(colon + 3).strip();
            wanted = wanted.substring(0, colon).strip();
        }
        int open = wanted.indexOf('(');
        String name = (open < 0 ? wanted : wanted.substring(0, open)).strip();
        String simple = Names.simple(info.name());
        if (open >= 0 && (name.equals(simple) || name.equals(simple.substring(simple.lastIndexOf('$') + 1))) && info.method(name, null) == null) {
            name = "<init>";
        }
        List<MemberInfo> found = new ArrayList<>();
        for (MemberInfo method : info.methods()) {
            // "name : type" without parentheses can only be a field.
            boolean fits = open < 0 ? result == null : matches(method.desc(), wanted.substring(open)) && (result == null || isCalled(Type.getReturnType(method.desc()), result));
            if (method.name().equals(name) && fits) {
                found.add(method);
            }
        }
        if (open < 0) {
            for (MemberInfo field : info.fields()) {
                if (field.name().equals(name) && (result == null || isCalled(Type.getType(field.desc()), result))) {
                    found.add(field);
                }
            }
        }
        return found;
    }

    /** @param written {@code (I)V}, {@code (int)} or {@code ()} */
    private static boolean matches(String desc, String written) {
        String compact = written.replace(" ", "");
        if (desc.equals(compact) || desc.equals(compact.replace('.', '/'))) {
            return true;
        }
        int close = written.lastIndexOf(')');
        if (close < 0) {
            return false;
        }
        String list = written.substring(1, close).strip();
        // Bytecode knows no generics, and their commas would be in the way.
        for (String shorter = ""; !shorter.equals(list); ) {
            shorter = list;
            list = list.replaceAll("<[^<>]*>", "");
        }
        String[] names = list.isEmpty() ? new String[0] : list.split("\\s*,\\s*");
        Type[] parameters = Type.getArgumentTypes(desc);
        if (names.length != parameters.length) {
            return false;
        }
        for (int i = 0; i < names.length; i++) {
            // Listings may show parameter names; only the type counts.
            String type = names[i].replace("...", "[]").replaceFirst("\\s+[\\w$]+$", "").strip();
            if (!isCalled(parameters[i], type)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isCalled(Type type, String written) {
        String name = type.getClassName();
        String wanted = written.replace('/', '.');
        String simple = Describe.type(type, false);
        return name.equals(wanted) || name.replace('$', '.').equals(wanted) || simple.equals(wanted) || simple.substring(simple.lastIndexOf('$') + 1).equals(wanted);
    }
}
