package dev.deadbean.mapping;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Proposes readable names for obfuscated code. Real names are recovered where the program still gives them away
 * (source file names, enum constants, {@code toString} text, loggers, Kotlin metadata); everything else gets a
 * unique name that at least says what kind of thing it is.
 */
public final class NameGenerator {
    /**
     * @param everything rename readable names too, not just obfuscated ones
     * @param scope      which classes to look at
     */
    public record Options(boolean everything, SearchService.Scope scope) {
        public static final Options DEFAULT = new Options(false, new SearchService.Scope(null, false));
    }

    /** @param reason where the name comes from; null for numbered names */
    public record Suggestion(String from, String to, String reason) {
    }

    /** @param recovered names that were found in the program, as opposed to made up */
    public record Proposal(Mappings mappings, List<Suggestion> recovered) {
    }

    /** What one class reveals about itself and its fields. */
    private record Hints(String className, String classReason, Map<String, String> fields, Map<String, String> fieldReasons, Map<String, String> getters) {
    }

    private static final Set<String> USELESS_SOURCES = Set.of("SourceFile", "Unknown", "Proguard", "ProGuard", "r8-map-id", "Source", "a", "");
    private static final Set<String> SHORT_WORDS = Set.of("x", "y", "z", "id", "ip", "db", "ui", "io", "os", "to", "on", "of", "up", "in", "is",
            "at", "by", "no", "ok", "go", "pi", "eq", "lt", "gt", "le", "ge", "ne", "tx", "rx", "gl", "vm", "px", "dx", "dy", "dz");
    private static final Pattern STARTS_LIKE_RECORD = Pattern.compile("^([A-Z][A-Za-z0-9_]{2,60})\\s?[\\[({@]");
    private static final Pattern FIELD_LABEL = Pattern.compile("([A-Za-z_][A-Za-z0-9_]{1,40})\\s?[=:]\\s?['\"]?$");

    private final Workspace workspace;
    private final Options options;
    private final Mappings mappings = new Mappings();
    private final List<Suggestion> recovered = new ArrayList<>();
    private final Map<String, Hints> hints = new HashMap<>();

    private NameGenerator(Workspace workspace, Options options) {
        this.workspace = workspace;
        this.options = options;
    }

    public static Proposal propose(Workspace workspace, Options options, Work work) {
        NameGenerator generator = new NameGenerator(workspace, options);
        List<ClassEntry> classes = options.scope().classes(workspace);
        Parallel.map(classes, work, "Reading names", entry -> entry.isReadable() ? Map.entry(entry.name(), read(entry)) : null)
                .forEach(found -> generator.hints.put(found.getKey(), found.getValue()));
        generator.nameClasses(classes);
        generator.nameFields(classes);
        generator.nameMethods(classes);
        return new Proposal(generator.mappings, generator.recovered);
    }

    /** Whether a name looks like the work of an obfuscator. */
    public static boolean isObfuscated(String name) {
        if (name.length() <= 2 || !Names.isJavaIdentifier(name)) {
            return true;
        }
        if (name.chars().anyMatch(c -> c > 0x7F)) {
            return true;
        }
        // Barcode names such as IlIIlIl or O0O0OO
        return name.length() >= 5 && (name.matches("[Il1|]+") || name.matches("[O0o]+") || name.matches("(.)\\1+") || name.matches("[_$]+"));
    }

    // ---- reading hints

    private static Hints read(ClassEntry entry) {
        ClassNode node = entry.node(ClassReader.SKIP_FRAMES);
        String className = null;
        String reason = null;
        Map<String, String> fields = new HashMap<>();
        Map<String, String> reasons = new HashMap<>();
        Map<String, String> getters = new HashMap<>();
        String source = node.sourceFile;
        if (source != null && entry.info().outer() == null) {
            String stem = source.replaceFirst("\\.(java|kt|groovy|scala)$", "");
            if (!USELESS_SOURCES.contains(stem) && !isObfuscated(stem) && Names.isJavaIdentifier(stem)) {
                className = stem;
                reason = "source file name";
            }
        }
        String kotlin = kotlinName(node);
        if (kotlin != null) {
            className = kotlin;
            reason = "Kotlin metadata";
        }
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                if (entry.info().isEnum()) {
                    readEnumConstants(node, method, fields, reasons);
                }
                String logger = loggerName(method);
                if (className == null && logger != null) {
                    className = logger;
                    reason = "logger name";
                }
            } else if (method.name.equals("toString") && method.desc.equals("()Ljava/lang/String;")) {
                String shown = readToString(node, method, fields, reasons);
                if (className == null && shown != null) {
                    className = shown;
                    reason = "toString text";
                }
            } else {
                String field = simpleGetter(node, method);
                if (field != null) {
                    getters.put(method.name + method.desc, field);
                }
            }
        }
        return new Hints(className, reason, fields, reasons, getters);
    }

    private static String kotlinName(ClassNode node) {
        if (node.visibleAnnotations == null) {
            return null;
        }
        for (AnnotationNode annotation : node.visibleAnnotations) {
            if (!annotation.desc.equals("Lkotlin/Metadata;") || annotation.values == null) {
                continue;
            }
            for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
                if (annotation.values.get(i).equals("d2") && annotation.values.get(i + 1) instanceof List<?> strings && !strings.isEmpty()
                        && strings.get(0) instanceof String first && first.startsWith("L") && first.endsWith(";")) {
                    String simple = Names.simple(first.substring(1, first.length() - 1));
                    String name = simple.substring(simple.lastIndexOf('$') + 1);
                    return isObfuscated(name) ? null : name;
                }
            }
        }
        return null;
    }

    /** {@code new Color("RED", 0)} stored in a static field gives the constant's real name. */
    private static void readEnumConstants(ClassNode node, MethodNode initializer, Map<String, String> fields, Map<String, String> reasons) {
        String text = null;
        boolean expecting = false;
        for (AbstractInsnNode insn : initializer.instructions) {
            if (insn.getOpcode() == Opcodes.NEW) {
                expecting = true;
                text = null;
            } else if (expecting && text == null && insn instanceof LdcInsnNode constant && constant.cst instanceof String value) {
                text = value;
            } else if (insn.getOpcode() == Opcodes.PUTSTATIC && insn instanceof FieldInsnNode field) {
                if (text != null && field.owner.equals(node.name) && field.desc.equals("L" + node.name + ";") && Names.isJavaIdentifier(text)) {
                    fields.put(field.name + ' ' + field.desc, text);
                    reasons.put(field.name + ' ' + field.desc, "enum constant");
                }
                expecting = false;
                text = null;
            }
        }
    }

    private static String loggerName(MethodNode initializer) {
        for (AbstractInsnNode insn : initializer.instructions) {
            if (insn instanceof MethodInsnNode call && call.name.toLowerCase(Locale.ROOT).startsWith("getlog")
                    && insn.getPrevious() instanceof LdcInsnNode constant && constant.cst instanceof String text) {
                String simple = text.substring(text.lastIndexOf('.') + 1);
                return isObfuscated(simple) || !Character.isUpperCase(simple.charAt(0)) ? null : simple;
            }
        }
        return null;
    }

    /** {@code "User{name=" + a + ", age=" + b + "}"} names the class and its fields. Returns the class name. */
    private static String readToString(ClassNode node, MethodNode method, Map<String, String> fields, Map<String, String> reasons) {
        List<String> parts = new ArrayList<>();
        List<FieldInsnNode> values = new ArrayList<>();
        String label = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD && field.owner.equals(node.name)) {
                values.add(field);
                if (label != null) {
                    learnField(field, label, fields, reasons);
                    label = null;
                }
            } else if (insn instanceof LdcInsnNode constant && constant.cst instanceof String text) {
                parts.add(text);
                label = text;
            } else if (insn instanceof InvokeDynamicInsnNode concat && concat.bsm.getName().equals("makeConcatWithConstants")
                    && concat.bsmArgs[0] instanceof String recipe) {
                String[] text = recipe.split("\u0001", -1);
                parts.add(text[0]);
                if (values.size() == text.length - 1) {
                    for (int i = 0; i < values.size(); i++) {
                        learnField(values.get(i), text[i], fields, reasons);
                    }
                }
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        Matcher matcher = STARTS_LIKE_RECORD.matcher(parts.get(0));
        return matcher.find() ? matcher.group(1) : null;
    }

    private static void learnField(FieldInsnNode field, String label, Map<String, String> fields, Map<String, String> reasons) {
        Matcher matcher = FIELD_LABEL.matcher(label);
        if (matcher.find() && Names.isJavaIdentifier(matcher.group(1))) {
            fields.putIfAbsent(field.name + ' ' + field.desc, matcher.group(1));
            reasons.putIfAbsent(field.name + ' ' + field.desc, "toString text");
        }
    }

    /** The field a method does nothing but return, or null. */
    private static String simpleGetter(ClassNode node, MethodNode method) {
        if (!method.desc.startsWith("()") || (method.access & Opcodes.ACC_STATIC) != 0) {
            return null;
        }
        FieldInsnNode field = null;
        int count = 0;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() < 0) {
                continue;
            }
            count++;
            if (insn instanceof FieldInsnNode get && get.getOpcode() == Opcodes.GETFIELD && get.owner.equals(node.name)) {
                field = get;
            }
        }
        return count == 3 && field != null ? field.name + ' ' + field.desc : null;
    }

    // ---- choosing names

    private boolean shouldRename(String name) {
        return options.everything() || isObfuscated(name);
    }

    /** In a class with a readable name, {@code x} and {@code id} are real names; next to {@code a} and {@code b} they are not. */
    private boolean shouldRenameMember(ClassEntry owner, String name) {
        if (options.everything() || !SHORT_WORDS.contains(name)) {
            return shouldRename(name);
        }
        String simple = Names.simple(owner.name());
        return isObfuscated(simple.substring(simple.lastIndexOf('$') + 1));
    }

    private void nameClasses(List<ClassEntry> classes) {
        Set<String> taken = new HashSet<>();
        for (ClassEntry entry : workspace.classes(true)) {
            taken.add(entry.name().toLowerCase(Locale.ROOT));
        }
        Map<String, Integer> counters = new HashMap<>();
        // Outer classes first, because nested names build on them.
        for (ClassEntry entry : classes.stream().sorted((a, b) -> Integer.compare(depth(a), depth(b))).toList()) {
            ClassInfo info = entry.info();
            String simple = Names.simple(info.name());
            String own = info.outer() != null && simple.startsWith(Names.simple(info.outer()) + "$") ? simple.substring(Names.simple(info.outer()).length() + 1) : simple;
            boolean anonymous = info.outer() != null && own.chars().allMatch(Character::isDigit);
            Hints hint = hints.get(info.name());
            String found = hint == null ? null : hint.className();
            boolean useful = found != null && !found.equals(own);
            if (anonymous || info.kind().equals("module") || !shouldRename(own) && !(useful && isObfuscated(own))) {
                continue;
            }
            String pack = Names.packageOf(info.name());
            String base = info.outer() != null && simple.startsWith(Names.simple(info.outer()) + "$") ? mappings.mapClass(info.outer()) + "$" : pack.isEmpty() ? "" : pack + "/";
            String chosen = useful ? unique(base, found, taken) : numbered(base, describe(info), counters, taken);
            mappings.mapClass(info.name(), base + chosen);
            if (useful) {
                recovered.add(new Suggestion(Names.dotted(info.name()), Names.dotted(base + chosen), hint.classReason()));
            }
        }
    }

    private int depth(ClassEntry entry) {
        int depth = 0;
        String outer = entry.info().outer();
        while (outer != null && depth < 20) {
            depth++;
            Workspace.Location location = workspace.find(outer);
            outer = location == null ? null : location.entry().info().outer();
        }
        return depth;
    }

    private static String unique(String base, String name, Set<String> taken) {
        String candidate = name;
        for (int i = 2; !taken.add((base + candidate).toLowerCase(Locale.ROOT)); i++) {
            candidate = name + i;
        }
        return candidate;
    }

    private static String numbered(String base, String stem, Map<String, Integer> counters, Set<String> taken) {
        while (true) {
            String candidate = stem + counters.merge(stem, 1, Integer::sum);
            if (taken.add((base + candidate).toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
    }

    /** A word for what a class is, such as {@code Exception} or {@code RunnableImpl}. */
    private String describe(ClassInfo info) {
        Set<String> ancestors = workspace.hierarchy().ancestors(info.name());
        if (ancestors.contains("java/lang/Throwable")) {
            return ancestors.contains("java/lang/Error") ? "Error" : "Exception";
        }
        if (info.method("main", "([Ljava/lang/String;)V") != null) {
            return "Main";
        }
        switch (info.kind()) {
            case "enum" -> {
                return "Enum";
            }
            case "annotation" -> {
                return "Annotation";
            }
            case "interface" -> {
                return "Interface";
            }
            case "record" -> {
                return "Record";
            }
            default -> {
            }
        }
        if (info.superName() != null && !info.superName().equals(Hierarchy.OBJECT)) {
            String parent = Names.simple(mappings.mapClass(info.superName()));
            String word = parent.substring(parent.lastIndexOf('$') + 1);
            if (!isObfuscated(word) && !Character.isDigit(word.charAt(word.length() - 1))) {
                return word.startsWith("Abstract") ? word.substring(8) + "Impl" : word + "Sub";
            }
        }
        for (String itf : info.interfaces()) {
            String word = Names.simple(itf);
            word = word.substring(word.lastIndexOf('$') + 1);
            if (workspace.find(itf) == null && !isObfuscated(word) && !word.equals("Serializable") && !word.equals("Cloneable")) {
                return word + "Impl";
            }
        }
        return (info.access() & Opcodes.ACC_ABSTRACT) != 0 ? "AbstractClass" : "Class";
    }

    private void nameFields(List<ClassEntry> classes) {
        Hierarchy hierarchy = workspace.hierarchy();
        // Ancestors first, so that nothing hides one of their fields.
        for (ClassEntry entry : classes.stream().sorted(Comparator.comparingInt(type -> hierarchy.ancestors(type.name()).size())).toList()) {
            Hints hint = hints.get(entry.name());
            Set<String> taken = new HashSet<>();
            entry.info().fields().forEach(field -> taken.add(field.name()));
            for (String ancestor : hierarchy.ancestors(entry.name())) {
                ClassEntry parent = workspace.resolve(ancestor);
                for (MemberInfo field : parent == null ? List.<MemberInfo>of() : parent.info().fields()) {
                    if ((field.access() & Opcodes.ACC_PRIVATE) == 0) {
                        String renamed = mappings.field(ancestor, field.name(), field.desc());
                        taken.add(renamed == null ? field.name() : renamed);
                    }
                }
            }
            Map<String, Integer> counters = new HashMap<>();
            for (MemberInfo field : entry.info().fields()) {
                if (field.name().startsWith("serial")) {
                    // serialVersionUID and serialPersistentFields are found by their names.
                    continue;
                }
                String key = field.name() + ' ' + field.desc();
                String found = hint == null ? null : hint.fields().get(key);
                if (found != null && !found.equals(field.name()) && shouldRenameMember(entry, field.name())) {
                    String name = uniqueMember(found, taken);
                    mappings.mapField(entry.name(), field.name(), field.desc(), name);
                    recovered.add(new Suggestion(Names.dotted(entry.name()) + "." + field.name(), name, hint.fieldReasons().get(key)));
                } else if (shouldRenameMember(entry, field.name())) {
                    mappings.mapField(entry.name(), field.name(), field.desc(), numberedMember(typeWord(field.desc()), counters, taken));
                }
            }
        }
    }

    private static String uniqueMember(String name, Set<String> taken) {
        String candidate = name;
        for (int i = 2; !taken.add(candidate); i++) {
            candidate = name + i;
        }
        return candidate;
    }

    private static String numberedMember(String stem, Map<String, Integer> counters, Set<String> taken) {
        while (true) {
            String candidate = stem + counters.merge(stem, 1, Integer::sum);
            if (taken.add(candidate)) {
                return candidate;
            }
        }
    }

    /** {@code Ljava/util/List;} to {@code list}, {@code [I} to {@code ints}. */
    private String typeWord(String desc) {
        Type type = Type.getType(desc);
        boolean array = type.getSort() == Type.ARRAY;
        Type element = array ? type.getElementType() : type;
        String word;
        if (element.getSort() == Type.OBJECT) {
            String simple = Names.simple(mappings.mapClass(element.getInternalName()));
            simple = simple.substring(simple.lastIndexOf('$') + 1).replaceFirst("\\d+$", "");
            word = isObfuscated(simple) ? "object" : Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
        } else {
            word = element.getSort() == Type.BOOLEAN ? "flag" : element.getClassName();
        }
        return array ? word + "s" : word;
    }

    private void nameMethods(List<ClassEntry> classes) {
        OverrideGroups groups = new OverrideGroups(workspace);
        Set<Set<ClassEntry>> kept = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String, Set<String>> chosen = new HashMap<>();
        int number = 0;
        for (ClassEntry entry : classes) {
            for (MemberInfo method : entry.info().methods()) {
                boolean skip = method.name().startsWith("<") || !shouldRenameMember(entry, method.name())
                        || mappings.method(entry.name(), method.name(), method.desc()) != null;
                if (skip) {
                    continue;
                }
                Set<ClassEntry> group = groups.of(new Hierarchy.Declaration(entry, method));
                if (kept.contains(group)) {
                    continue;
                }
                if (group.stream().anyMatch(owner -> !isEditable(owner) || isCalledByName(owner, method))) {
                    kept.add(group);
                    continue;
                }
                String name = getterName(group, method);
                if (name == null || !isFree(group, name, method.desc(), chosen)) {
                    name = "method" + ++number;
                }
                for (ClassEntry owner : group) {
                    mappings.mapMethod(owner.name(), method.name(), method.desc(), name);
                    chosen.computeIfAbsent(owner.name(), key -> new HashSet<>()).add(name + method.desc());
                }
            }
        }
    }

    private boolean isEditable(ClassEntry entry) {
        Workspace.Location location = workspace.find(entry.name());
        return location != null && location.container().role() != Container.Role.LIBRARY;
    }

    /** {@code getUsername} for a method that only returns the field {@code username}. */
    private String getterName(Set<ClassEntry> group, MemberInfo method) {
        for (ClassEntry owner : group) {
            Hints hint = hints.get(owner.name());
            String getter = hint == null ? null : hint.getters().get(method.name() + method.desc());
            if (getter != null) {
                int space = getter.indexOf(' ');
                String field = mappings.field(owner.name(), getter.substring(0, space), getter.substring(space + 1));
                if (field != null) {
                    return (getter.endsWith(" Z") ? "is" : "get") + Character.toUpperCase(field.charAt(0)) + field.substring(1);
                }
            }
        }
        return null;
    }

    /** Whether no class above or below uses the name, because then the methods would override each other. */
    private boolean isFree(Set<ClassEntry> group, String name, String desc, Map<String, Set<String>> chosen) {
        Hierarchy hierarchy = workspace.hierarchy();
        for (ClassEntry owner : group) {
            Set<String> related = new HashSet<>(hierarchy.ancestors(owner.name()));
            related.addAll(hierarchy.descendants(owner.name()));
            related.add(owner.name());
            for (String type : related) {
                ClassEntry entry = workspace.resolve(type);
                if (chosen.getOrDefault(type, Set.of()).contains(name + desc) || entry != null && entry.info().method(name, desc) != null) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Methods that the JVM or the serialization mechanism look for, and that are not declared in any superclass. */
    private static boolean isCalledByName(ClassEntry owner, MemberInfo method) {
        return switch (method.name()) {
            case "main", "premain", "agentmain", "readObject", "writeObject", "readObjectNoData", "readResolve", "writeReplace" -> true;
            default -> (method.access() & Opcodes.ACC_NATIVE) != 0 || MappingApplier.isFoundByName(owner, method);
        };
    }
}
